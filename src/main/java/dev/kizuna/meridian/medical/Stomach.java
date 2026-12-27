package dev.kizuna.meridian.medical;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 生物肚子里的食，只在治伤时用：和玩家同一套数。吃饱（18 以上）才自然回血，撑着时回得快；回多少血就消耗多少。
 * 新出生的算吃饱，和新玩家一样。
 *
 * @param food       饱食度，0–20
 * @param saturation 饱和度，不超过饱食度
 * @param exhaustion 攒着的消耗，满 4 扣一点
 * @param mending    治过伤或吃过东西，正在养着；没养的不回血
 */
public record Stomach(int food, float saturation, float exhaustion, boolean mending) {
    static final int FULL = 20;
    private static final int REGEN_FROM = 18;
    private static final float BORN_SATURATION = 5;
    private static final float EXHAUSTION_PER_POINT = 4;
    private static final float EXHAUSTION_PER_HP = 6;
    /** 撑着时每 10 刻回一次，否则每 80 刻一次。 */
    private static final int FAST_TICKS = 10;
    private static final int SLOW_TICKS = 80;

    public static final Stomach BORN = new Stomach(FULL, BORN_SATURATION, 0, false);
    public static final Codec<Stomach> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("food").forGetter(Stomach::food),
            Codec.FLOAT.fieldOf("saturation").forGetter(Stomach::saturation),
            Codec.FLOAT.fieldOf("exhaustion").forGetter(Stomach::exhaustion),
            Codec.BOOL.fieldOf("mending").forGetter(Stomach::mending)).apply(instance, Stomach::new));

    /** 这一刻该回多少（原版血量）；不到时候、不够饱、没在养着都是 0。 */
    float dose(long time) {
        if (!mending) {
            return 0;
        }
        if (food >= FULL && saturation > 0) {
            return time % FAST_TICKS == 0 ? Math.min(saturation, EXHAUSTION_PER_HP) / EXHAUSTION_PER_HP : 0;
        }
        return food >= REGEN_FROM && time % SLOW_TICKS == 0 ? 1 : 0;
    }

    /** 吃得下：肚子空出一格就能吃，和玩家一样。 */
    boolean hungry() {
        return food < FULL;
    }

    Stomach eat(int nutrition, float gained) {
        int next = Math.min(FULL, food + nutrition);
        return new Stomach(next, Math.min(next, saturation + gained), exhaustion, true);
    }

    /** 真回了这么多血（原版血量），扣相应的消耗。 */
    Stomach healed(double hp) {
        float left = exhaustion + (float) hp * EXHAUSTION_PER_HP;
        float satiety = saturation;
        int level = food;
        while (left > EXHAUSTION_PER_POINT) {
            left -= EXHAUSTION_PER_POINT;
            if (satiety > 0) {
                satiety = Math.max(0, satiety - 1);
            } else {
                level = Math.max(0, level - 1);
            }
        }
        return new Stomach(level, satiety, left, mending);
    }

    Stomach mend(boolean on) {
        return new Stomach(food, saturation, exhaustion, on);
    }
}
