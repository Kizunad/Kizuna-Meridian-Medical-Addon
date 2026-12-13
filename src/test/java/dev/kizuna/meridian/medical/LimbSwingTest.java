package dev.kizuna.meridian.medical;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 断臂的摆和断腿的跛：方向、只动断的那侧、上了夹板交还原版、轻重的影响。 */
public final class LimbSwingTest {
    private static final LimbGait RIGHT_ARM = new LimbGait(0, 1, 0, 0);
    private static final LimbGait LEFT_ARM = new LimbGait(1, 0, 0, 0);
    private static final double RUN = 0.28;
    private static final double TURN = Math.toRadians(12);
    private static final double EPSILON = 1e-9;

    @Test
    public void startingToRunSwingsTheBrokenArmBackAndLeavesTheOtherAlone() {
        LimbSwing swing = new LimbSwing();
        swing.tick(0, 0, 0, 0, 0, RIGHT_ARM);
        swing.tick(RUN, 0, 0, 0, 0, RIGHT_ARM);
        assertTrue("一冲断臂应当往后荡", swing.rightX(1) > 0);
        assertEquals("没断的手臂交还原版", 0, swing.leftX(1), EPSILON);
    }

    @Test
    public void stoppingThrowsTheArmForwardAndItKeepsSwingingAfterwards() {
        LimbSwing swing = new LimbSwing();
        for (int tick = 0; tick < 60; tick++) {
            swing.tick(RUN, 0, 0, 0, 0, RIGHT_ARM);
        }
        swing.tick(0, 0, 0, 0, 0, RIGHT_ARM);
        swing.tick(0, 0, 0, 0, 0, RIGHT_ARM);
        assertTrue("急停断臂应当往前甩", swing.rightX(1) < 0);
        int crossings = 0;
        double last = swing.rightX(1);
        for (int tick = 0; tick < 60; tick++) {
            swing.tick(0, 0, 0, 0, 0, RIGHT_ARM);
            double now = swing.rightX(1);
            if (Math.signum(now) != Math.signum(last) && now != 0) {
                crossings++;
            }
            last = now;
        }
        assertTrue("停下以后还要来回晃几下，实际过零 " + crossings + " 次", crossings >= 3);
    }

    @Test
    public void turningLeftThrowsTheArmsOutToTheRight() {
        // 边跑边左转：身子往左加速，断臂甩向身体右侧（z 正）。右臂是向外，左臂是向里但不穿进身子。
        LimbSwing right = new LimbSwing();
        LimbSwing left = new LimbSwing();
        for (int tick = 0; tick < 6; tick++) {
            double side = -RUN * Math.sin(TURN * tick);
            right.tick(RUN, side, -TURN, 0, 1, RIGHT_ARM);
            left.tick(RUN, side, -TURN, 0, 1, LEFT_ARM);
        }
        assertTrue("左转时右臂应当甩向外，实际 " + right.rightZ(1), right.rightZ(1) > LimbSwing.REST_OUT * 2);
        assertTrue("左臂向里摆也只到贴身", left.leftZ(1) <= 0);
    }

    @Test
    public void twistingInPlaceLeavesEachArmBehindItsShoulder() {
        // 原地往右拧：右肩后撤、右臂相对往前（x 负）；左肩前送、左臂相对往后。
        LimbSwing swing = new LimbSwing();
        LimbGait both = new LimbGait(1, 1, 0, 0);
        swing.tick(0, 0, 0, 0, 0, both);
        swing.tick(0, 0, TURN, 0, 0, both);
        assertTrue(swing.rightX(1) < 0);
        assertTrue(swing.leftX(1) > 0);
    }

    @Test
    public void splintingHandsTheArmBackToTheVanillaPose() {
        LimbSwing swing = new LimbSwing();
        for (int tick = 0; tick < 10; tick++) {
            swing.tick(RUN * tick / 10, 0, TURN, tick, 1, RIGHT_ARM);
        }
        swing.tick(RUN, 0, 0, 0, 0, LimbGait.NONE);
        assertEquals(0, swing.rightX(1), EPSILON);
        assertTrue(swing.settled());
    }

    @Test
    public void aHeavierBreakSwingsFurther() {
        LimbSwing light = new LimbSwing();
        LimbSwing heavy = new LimbSwing();
        LimbGait lightGait = new LimbGait(0, LimbGait.MINIMUM, 0, 0);
        light.tick(0, 0, 0, 0, 0, lightGait);
        heavy.tick(0, 0, 0, 0, 0, RIGHT_ARM);
        light.tick(RUN, 0, 0, 0, 0, lightGait);
        heavy.tick(RUN, 0, 0, 0, 0, RIGHT_ARM);
        assertTrue(heavy.rightX(1) > light.rightX(1));
    }

    @Test
    public void severityFollowsStrength() {
        assertEquals(LimbGait.MINIMUM, LimbGait.severity(1), EPSILON);
        assertEquals(1, LimbGait.severity(0), EPSILON);
        assertTrue(LimbGait.severity(0.3) > LimbGait.severity(0.6));
    }

    @Test
    public void theBrokenLegTakesShortStepsAndOnlyBearsWeightOnTheBackSwing() {
        assertEquals(0.35, LimbSwing.limpLegX(1, 1), 1e-6);
        assertEquals(1, LimbSwing.limpLegX(1, 0), EPSILON);
        // 原版腿 x = cos(相位)：相位 3π/2 时腿正往后收（着地吃重），π/2 时往前迈（悬空）。
        assertEquals(1, LimbSwing.stance(3 * Math.PI / 2), 1e-6);
        assertEquals(0, LimbSwing.stance(Math.PI / 2), EPSILON);
        assertEquals(0, LimbSwing.dip(1, 1, 0), EPSILON);
    }
}
