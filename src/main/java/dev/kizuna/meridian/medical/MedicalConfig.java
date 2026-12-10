package dev.kizuna.meridian.medical;

import org.tomlj.Toml;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * meridian-medical.toml：每件包扎物的倍数、时长、读条，夹板的拉回比例、接骨时长和打回门槛，读条的走动容差和手速范围，
 * 缠上、绑上以后多久才能取下。
 * 拼错的键、类型不对、越界的值一律拒绝启动，不悄悄落回初值。
 */
public record MedicalConfig(Map<Remedy, Dressing> dressings, Splint splint, double moveTolerance, Pace pace,
                            Wear wear) {
    public static final String FILE_NAME = "meridian-medical.toml";
    private static final String DEFAULT_RESOURCE = "/" + FILE_NAME;
    private static final Set<String> ROOT_KEYS = Set.of("dressing", "splint", "use", "wear");
    private static final Set<String> DRESSING_KEYS = Set.of("multiplier", "seconds", "use_seconds");
    private static final Set<String> SPLINT_KEYS = Set.of("use_seconds", "broken_ratio", "restore_ratio",
            "setting_seconds", "rebreak_hit_hp", "rebreak_fall_blocks");
    private static final Set<String> USE_KEYS = Set.of("move_tolerance", "pace_minimum", "pace_maximum");
    private static final Set<String> WEAR_KEYS = Set.of("dressing_seconds_per_hp", "splint_seconds_per_hp",
            "min_seconds", "max_seconds");
    private static final double MAX_SECONDS_PER_HP = 600;
    private static final double MAX_MULTIPLIER = 20;
    private static final double MAX_SECONDS = 3600;
    private static final double MIN_USE_SECONDS = 0.5;
    private static final double MAX_USE_SECONDS = 30;
    private static final double MAX_REBREAK_HP = 1000;
    private static final double MAX_FALL_BLOCKS = 256;
    private static final double MAX_MOVE_TOLERANCE = 4;
    private static final double MAX_PACE = 3;
    private static final int TICKS_PER_SECOND = 20;

    public MedicalConfig {
        dressings = Map.copyOf(dressings);
        if (!dressings.keySet().equals(Remedy.dressings())) {
            throw new IllegalArgumentException("[dressing] 必须写全 " + Remedy.dressings());
        }
        within("use.move_tolerance", moveTolerance, 0, MAX_MOVE_TOLERANCE);
    }

    /** 一种包扎物：这一处自然回血乘几、管多少 tick、读条多少 tick。 */
    public record Dressing(double multiplier, int durationTicks, int useTicks) {
    }

    /** 夹板：读条、算「断了」的比例、拉回比例、接骨 tick、重击门槛（身体 HP）、摔落门槛（格）。 */
    public record Splint(int useTicks, double brokenRatio, double restoreRatio, int settingTicks,
                         double rebreakHitHp, double rebreakFallBlocks) {
        public Splint {
            // 拉回以后必须高过「断了」的线，不然刚上的夹板又能再上一次。
            if (brokenRatio >= restoreRatio) {
                throw new IllegalArgumentException("医疗配置 splint.broken_ratio 必须小于 splint.restore_ratio");
            }
        }
    }

    /** 手速夹在这个范围里，1 是常人无伤不累。 */
    public record Pace(double minimum, double maximum) {
    }

    /**
     * 固定期：包扎按这一处缺的 HP 乘「每 HP 几秒」再除以回血倍数（好得越快、拆得越早），
     * 夹板按接骨期满时这条肢体缺的 HP 乘「每 HP 几秒」；都夹在上下限之间。
     */
    public record Wear(double dressingSecondsPerHp, double splintSecondsPerHp, int minTicks, int maxTicks) {
        public Wear {
            if (minTicks > maxTicks) {
                throw new IllegalArgumentException("医疗配置 wear.min_seconds 大于 wear.max_seconds");
            }
        }

        public int dressingTicks(double missingHp, double multiplier) {
            return clamp(missingHp * dressingSecondsPerHp / multiplier);
        }

        public int splintTicks(double missingHp) {
            return clamp(missingHp * splintSecondsPerHp);
        }

        private int clamp(double seconds) {
            long ticks = Math.round(seconds * TICKS_PER_SECOND);
            return (int) Math.max(minTicks, Math.min(maxTicks, ticks));
        }
    }

    /** 常人无伤不累时的读条时长；实际时长按手速算，见 {@link TreatingPace#useTicks}。 */
    public int useTicks(Remedy remedy) {
        if (remedy == Remedy.SPLINT) {
            return splint.useTicks();
        }
        return dressings.get(remedy).useTicks();
    }

    public static MedicalConfig load(Path path) {
        // 首次启动复制随包文件；之后只读，不覆盖服主改过的文件。
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.getParent());
                try (InputStream bundled = MedicalConfig.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                    Files.copy(bundled, path);
                }
            }
            return parse(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了医疗配置 " + path, failure);
        }
    }

    public static MedicalConfig parse(String text) {
        // 读、校验键，再逐项取值；每一项都必须写。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException("医疗配置写法有错：" + toml.errors());
        }
        onlyKeys("", toml, ROOT_KEYS);
        TomlTable dressingTable = table(toml, "dressing");
        Map<Remedy, Dressing> dressings = new EnumMap<>(Remedy.class);
        for (Remedy remedy : Remedy.dressings()) {
            String name = "dressing." + remedy.id();
            TomlTable entry = table(dressingTable, remedy.id(), name);
            onlyKeys(name, entry, DRESSING_KEYS);
            dressings.put(remedy, new Dressing(
                    within(name + ".multiplier", number(entry, "multiplier", name), 1, MAX_MULTIPLIER),
                    ticks(name + ".seconds", number(entry, "seconds", name), 1, MAX_SECONDS),
                    ticks(name + ".use_seconds", number(entry, "use_seconds", name), MIN_USE_SECONDS,
                            MAX_USE_SECONDS)));
        }
        if (!Remedy.dressingIds().containsAll(dressingTable.keySet())) {
            throw new IllegalArgumentException("[dressing] 只认 " + Remedy.dressingIds() + "：" + dressingTable.keySet());
        }
        TomlTable splintTable = table(toml, "splint");
        onlyKeys("splint", splintTable, SPLINT_KEYS);
        Splint splint = new Splint(
                ticks("splint.use_seconds", number(splintTable, "use_seconds", "splint"), MIN_USE_SECONDS,
                        MAX_USE_SECONDS),
                closedOpen("splint.broken_ratio", number(splintTable, "broken_ratio", "splint"), 0, 1),
                open("splint.restore_ratio", number(splintTable, "restore_ratio", "splint"), 0, 1),
                ticks("splint.setting_seconds", number(splintTable, "setting_seconds", "splint"), 1, MAX_SECONDS),
                within("splint.rebreak_hit_hp", number(splintTable, "rebreak_hit_hp", "splint"), 0, MAX_REBREAK_HP),
                within("splint.rebreak_fall_blocks", number(splintTable, "rebreak_fall_blocks", "splint"), 0,
                        MAX_FALL_BLOCKS));
        TomlTable use = table(toml, "use");
        onlyKeys("use", use, USE_KEYS);
        TomlTable wearTable = table(toml, "wear");
        onlyKeys("wear", wearTable, WEAR_KEYS);
        Wear wear = new Wear(
                within("wear.dressing_seconds_per_hp", number(wearTable, "dressing_seconds_per_hp", "wear"), 0,
                        MAX_SECONDS_PER_HP),
                within("wear.splint_seconds_per_hp", number(wearTable, "splint_seconds_per_hp", "wear"), 0,
                        MAX_SECONDS_PER_HP),
                ticks("wear.min_seconds", number(wearTable, "min_seconds", "wear"), 1, MAX_SECONDS),
                ticks("wear.max_seconds", number(wearTable, "max_seconds", "wear"), 1, MAX_SECONDS));
        // 下限 (0, 1]、上限 [1, 3]：常人的 1 总在范围里。
        Pace pace = new Pace(within("use.pace_minimum", number(use, "pace_minimum", "use"), 0, 1),
                closed("use.pace_maximum", number(use, "pace_maximum", "use"), 1, MAX_PACE));
        return new MedicalConfig(dressings, splint, number(use, "move_tolerance", "use"), pace, wear);
    }

    private static TomlTable table(TomlTable parent, String key) {
        return table(parent, key, key);
    }

    private static TomlTable table(TomlTable parent, String key, String name) {
        if (!(parent.get(key) instanceof TomlTable table)) {
            throw new IllegalArgumentException("医疗配置缺少表 [" + name + "]");
        }
        return table;
    }

    private static void onlyKeys(String name, TomlTable table, Set<String> keys) {
        if (!keys.containsAll(table.keySet())) {
            throw new IllegalArgumentException("医疗配置 [" + name + "] 有不认识的键：" + table.keySet());
        }
    }

    private static double number(TomlTable table, String key, String name) {
        // 整数和小数都收；别的类型、缺键都拒绝。
        Object value = table.get(key);
        if (value instanceof Double decimal) {
            return decimal;
        }
        if (value instanceof Long integer) {
            return integer;
        }
        throw new IllegalArgumentException("医疗配置 " + name + "." + key + " 必须是数");
    }

    private static double within(String name, double value, double exclusiveMinimum, double inclusiveMaximum) {
        // (下限, 上限]，非有限数拒绝。
        if (!Double.isFinite(value) || value <= exclusiveMinimum || value > inclusiveMaximum) {
            throw new IllegalArgumentException("医疗配置 " + name + " 越界：" + value);
        }
        return value;
    }

    private static double open(String name, double value, double exclusiveMinimum, double exclusiveMaximum) {
        if (!Double.isFinite(value) || value <= exclusiveMinimum || value >= exclusiveMaximum) {
            throw new IllegalArgumentException("医疗配置 " + name + " 越界：" + value);
        }
        return value;
    }

    private static double closedOpen(String name, double value, double inclusiveMinimum, double exclusiveMaximum) {
        if (!Double.isFinite(value) || value < inclusiveMinimum || value >= exclusiveMaximum) {
            throw new IllegalArgumentException("医疗配置 " + name + " 越界：" + value);
        }
        return value;
    }

    private static double closed(String name, double value, double inclusiveMinimum, double inclusiveMaximum) {
        if (!Double.isFinite(value) || value < inclusiveMinimum || value > inclusiveMaximum) {
            throw new IllegalArgumentException("医疗配置 " + name + " 越界：" + value);
        }
        return value;
    }

    private static int ticks(String name, double seconds, double minimum, double maximum) {
        // [下限, 上限] 秒，换成 tick。
        if (!Double.isFinite(seconds) || seconds < minimum || seconds > maximum) {
            throw new IllegalArgumentException("医疗配置 " + name + " 越界：" + seconds);
        }
        return (int) Math.round(seconds * TICKS_PER_SECOND);
    }
}
