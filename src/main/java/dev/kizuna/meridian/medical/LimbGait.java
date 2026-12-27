package dev.kizuna.meridian.medical;

/**
 * 断肢的姿势通道：两条手臂各甩多狠、两条腿各跛多重，0 是没事（没断，或已上夹板在接骨）。
 * 断了的那一侧在 {@link #MINIMUM} 到 1 之间，越没力气越接近 1。服务端算（{@link BrokenLimbs}），
 * 客户端照它把甩动和跛行叠到走路姿势上。
 */
public record LimbGait(float leftArm, float rightArm, float leftLeg, float rightLeg) {
    public static final LimbGait NONE = new LimbGait(0, 0, 0, 0);
    /** 断了的肢体最轻也有这么重：断就是断，再有力气也控不住。 */
    public static final float MINIMUM = 0.4f;
    /** 力气每满一份，轻掉这么多。 */
    private static final double CONTROL_WEIGHT = 0.6;
    /** 同步值取到百分位：每秒重算，力气小小浮动不必每次都发。 */
    private static final float STEP = 100;

    public boolean isNone() {
        return leftArm == 0 && rightArm == 0 && leftLeg == 0 && rightLeg == 0;
    }

    /** 拄着拐：两条腿各剩 share 那么跛，手臂不变。 */
    public LimbGait onCrutch(double share) {
        return new LimbGait(leftArm, rightArm, Math.round(leftLeg * share * STEP) / STEP,
                Math.round(rightLeg * share * STEP) / STEP);
    }

    /** 断肢还有多少力气（0 到 1，常人无伤不累是 1，可以超过）时有多重。 */
    public static float severity(double control) {
        double raw = 1 - CONTROL_WEIGHT * Math.clamp(control, 0, 1);
        return Math.round(Math.clamp(raw, MINIMUM, 1) * STEP) / STEP;
    }
}
