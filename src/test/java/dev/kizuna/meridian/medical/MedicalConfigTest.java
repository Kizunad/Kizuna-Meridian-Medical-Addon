package dev.kizuna.meridian.medical;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 随包配置读得出任务书的起步数；旧文件缺的键补默认并写回；拼错、越界一律拒绝启动，文件不动。 */
public class MedicalConfigTest {
    private static final double TOLERANCE = 1e-12;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void bundledConfigCarriesTheStartingNumbers() throws IOException {
        MedicalConfig config = MedicalConfig.parse(bundled());
        assertDressing(config, Remedy.CLOTH_STRIP, 2, 90, 2);
        assertDressing(config, Remedy.BANDAGE, 3, 150, 3);
        assertDressing(config, Remedy.WOUND_SALVE, 4, 240, 3);
        assertEquals(80, config.splint().useTicks());
        assertEquals(0.05, config.splint().brokenRatio(), TOLERANCE);
        assertEquals(0.10, config.splint().restoreRatio(), TOLERANCE);
        assertEquals(300 * 20, config.splint().settingTicks());
        assertEquals(7, config.splint().rebreakHitHp(), TOLERANCE);
        assertEquals(4, config.splint().rebreakFallBlocks(), TOLERANCE);
        assertEquals(0.3, config.moveTolerance(), TOLERANCE);
        assertEquals(0.4, config.pace().minimum(), TOLERANCE);
        assertEquals(1.5, config.pace().maximum(), TOLERANCE);
        assertEquals(40, config.useTicks(Remedy.CLOTH_STRIP));
        assertEquals(80, config.useTicks(Remedy.SPLINT));
        assertEquals(12, config.wear().dressingSecondsPerHp(), TOLERANCE);
        assertEquals(15, config.wear().splintSecondsPerHp(), TOLERANCE);
        assertEquals(30 * 20, config.wear().minTicks());
        assertEquals(900 * 20, config.wear().maxTicks());
        assertEquals(60, config.useTicks(Remedy.EYE_OINTMENT));
        assertEquals(60 * 20, config.eye().onsetTicks());
        assertEquals(24 * 60 * 20, config.eye().healTicks());
        assertEquals(23 * 60 * 20, config.eye().regrowTicks());
        assertEquals(60 * 20, config.eye().smearTicks());
    }

    @Test
    public void eyeOintmentMustStartWorkingBeforeItFinishes() throws IOException {
        String late = bundled().replace("onset_seconds = 60", "onset_seconds = 1440");
        assertThrows(IllegalArgumentException.class, () -> MedicalConfig.parse(late));
    }

    @Test
    public void wearPeriodFollowsTheMissingHpWithinItsBounds() throws IOException {
        MedicalConfig.Wear wear = MedicalConfig.parse(bundled()).wear();
        double bandageMultiplier = 3;
        double missingHp = 9;
        // 9 HP × 12 秒 ÷ 3 = 36 秒。
        assertEquals(36 * 20, wear.dressingTicks(missingHp, bandageMultiplier));
        // 9 HP × 15 秒 = 135 秒。
        assertEquals(135 * 20, wear.splintTicks(missingHp));
        double scratchHp = 0.5;
        assertEquals(wear.minTicks(), wear.dressingTicks(scratchHp, bandageMultiplier));
        double hugeHp = 1000;
        assertEquals(wear.maxTicks(), wear.splintTicks(hugeHp));
    }

    @Test
    public void outOfRangeTypoAndMissingValuesRefuseToStart() throws IOException {
        String text = bundled();
        for (String bad : new String[] {
                text.replace("multiplier = 2.0", "multiplier = 0.5"),
                text.replace("multiplier = 3.0", "multiplier = 25.0"),
                text.replace("restore_ratio = 0.10", "restore_ratio = 1.0"),
                text.replace("restore_ratio = 0.10", "restore_ratio = 0.0"),
                text.replace("broken_ratio = 0.05", "broken_ratio = 0.10"),
                text.replace("broken_ratio = 0.05", "broken_ratio = -0.01"),
                text.replace("setting_seconds = 300", "setting_seconds = 0"),
                text.replace("rebreak_hit_hp = 7.0", "rebreak_hit_hp = -1.0"),
                text.replace("use_seconds = 4.0", "use_seconds = 0.1"),
                text.replace("move_tolerance = 0.3", "move_tolerance = nan"),
                text.replace("move_tolerance = 0.3", "move_tolerance = \"far\""),
                text.replace("pace_minimum = 0.4", "pace_minimum = 0.0"),
                text.replace("pace_minimum = 0.4", "pace_minimum = 1.1"),
                text.replace("pace_maximum = 1.5", "pace_maximum = 0.9"),
                text.replace("pace_maximum = 1.5", "pace_maximum = 3.5"),
                text.replace("pace_maximum", "pace_max"),
                text.replace("rebreak_fall_blocks", "rebreak_fall_block"),
                text.replace("[dressing.bandage]", "[dressing.gauze]"),
                text + "\n[extra]\nkey = 1\n",
                text.replace("[splint]", "[splints]"),
                text.replace("dressing_seconds_per_hp = 12.0", "dressing_seconds_per_hp = 0"),
                text.replace("splint_seconds_per_hp = 15.0", "splint_seconds_per_hp = 601"),
                text.replace("min_seconds = 30", "min_seconds = 1000"),
                text.replace("max_seconds = 900", "max_seconds = 4000"),
                text.replace("[wear]", "[wearing]"),
                "this is = = not toml"}) {
            assertThrows(bad, IllegalArgumentException.class, () -> MedicalConfig.parse(bad));
        }
    }

    @Test
    public void fileFromBeforeThePaceKeysLoadsAndIsCompletedOnDisk() throws IOException {
        // 0.1.0 首版没有手速两个键；服主还改过走动容差、加过自己的注释。
        Path file = write(beforePaceKeys().replace("move_tolerance = 0.3", "# 服主自己的注释\nmove_tolerance = 0.8"));
        MedicalConfig config = MedicalConfig.load(file);
        assertEquals(0.4, config.pace().minimum(), TOLERANCE);
        assertEquals(1.5, config.pace().maximum(), TOLERANCE);
        assertEquals(0.8, config.moveTolerance(), TOLERANCE);
        String written = Files.readString(file);
        assertTrue(written, written.contains("pace_minimum = 0.4"));
        assertTrue(written, written.contains("pace_maximum = 1.5"));
        assertTrue(written, written.contains("# 服主自己的注释\nmove_tolerance = 0.8"));
        // 写回的文件本身就是全的，第二次启动不再改它。
        assertEquals(config, MedicalConfig.parse(written));
        MedicalConfig.load(file);
        assertEquals(written, Files.readString(file));
    }

    @Test
    public void badValueOrTypoInAnOldFileStillRefusesAndLeavesTheFileAlone() throws IOException {
        for (String bad : new String[] {
                beforePaceKeys().replace("move_tolerance = 0.3", "move_tolerance = 9.0"),
                beforePaceKeys().replace("move_tolerance = 0.3", "move_tolerance = 0.3\npace_max = 1.5")}) {
            Path file = write(bad);
            assertThrows(bad, IllegalArgumentException.class, () -> MedicalConfig.load(file));
            assertEquals(bad, Files.readString(file));
        }
    }

    @Test
    public void firstStartCopiesTheBundledFile() throws IOException {
        Path file = folder.getRoot().toPath().resolve("config").resolve(MedicalConfig.FILE_NAME);
        assertEquals(MedicalConfig.parse(bundled()), MedicalConfig.load(file));
        assertEquals(bundled(), Files.readString(file));
    }

    private Path write(String text) throws IOException {
        return Files.writeString(folder.newFolder().toPath().resolve(MedicalConfig.FILE_NAME), text);
    }

    private static String beforePaceKeys() throws IOException {
        String text = bundled();
        String old = text.replace("pace_minimum = 0.4\n", "").replace("pace_maximum = 1.5\n", "");
        assertNotEquals(text, old);
        return old;
    }

    private static void assertDressing(MedicalConfig config, Remedy remedy, double multiplier, int seconds,
                                       int useSeconds) {
        MedicalConfig.Dressing dressing = config.dressings().get(remedy);
        assertEquals(multiplier, dressing.multiplier(), TOLERANCE);
        assertEquals(seconds * 20, dressing.durationTicks());
        assertEquals(useSeconds * 20, dressing.useTicks());
    }

    private static String bundled() throws IOException {
        try (InputStream stream = MedicalConfigTest.class.getResourceAsStream("/" + MedicalConfig.FILE_NAME)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
