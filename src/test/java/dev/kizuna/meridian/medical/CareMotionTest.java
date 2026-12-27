package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.medical.CareTargets.Region;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 放哪段剪辑、拄拐的进度怎么推。 */
public final class CareMotionTest {
    private static final float EPSILON = 1e-4f;

    @Test
    public void woundOnTheMainSideIsTreatedByTheOtherHand() {
        // 左右主手 × 左右伤四种：伤在主手同侧才换 _off。
        assertEquals("medical_salve_arm", clip(Remedy.WOUND_SALVE, "left_forearm", Region.ARM, false));
        assertEquals("medical_salve_arm_off", clip(Remedy.WOUND_SALVE, "right_forearm", Region.ARM, false));
        assertEquals("medical_salve_arm_off", clip(Remedy.WOUND_SALVE, "left_forearm", Region.ARM, true));
        assertEquals("medical_salve_arm", clip(Remedy.WOUND_SALVE, "right_forearm", Region.ARM, true));
        assertEquals("medical_plaster_torso", clip(Remedy.PLASTER, "chest", Region.TORSO, false));
        assertEquals("medical_splint_leg", clip(Remedy.SPLINT, "pelvis", Region.LEG, false));
    }

    @Test
    public void slingAndEyeFollowTheHurtSideWhateverTheMainHand() {
        for (boolean mainArmLeft : new boolean[] {false, true}) {
            assertEquals("medical_sling_put_on_right",
                    clip(Remedy.ARM_SLING, ArmSlings.RIGHT, Region.ARM, mainArmLeft));
            assertEquals("medical_eye_salve_left",
                    clip(Remedy.EYE_OINTMENT, EyeCovers.LEFT_EYE, Region.TORSO, mainArmLeft));
        }
    }

    @Test
    public void eyepatchClipLandsOnTheEyeItCovers() {
        // 左主手整段镜像：同一只眼要用另一段。
        assertEquals("medical_eyepatch_on", CareMotion.covering("eyepatch_left", false).clip());
        assertEquals("medical_eyepatch_on_off", CareMotion.covering("eyepatch_right", false).clip());
        assertEquals("medical_eyepatch_on_off", CareMotion.covering("eyepatch_left", true).clip());
        assertEquals("medical_blindfold_on", CareMotion.covering("blindfold", true).clip());
    }

    @Test
    public void everyWornThingHasItsOwnTakeOffClip() {
        assertEquals("medical_peel_plaster_torso", undone(Remedy.PLASTER, "chest", Region.TORSO, false));
        assertEquals("medical_peel_plaster_leg_off", undone(Remedy.PLASTER, "right_thigh", Region.LEG, false));
        assertEquals("medical_untie_tourniquet_arm", undone(Remedy.TOURNIQUET, "left_upper_arm", Region.ARM, false));
        assertEquals("medical_untie_tourniquet_arm_off", undone(Remedy.TOURNIQUET, "left_upper_arm", Region.ARM, true));
        for (boolean mainArmLeft : new boolean[] {false, true}) {
            assertEquals("medical_sling_take_off_left",
                    undone(Remedy.ARM_SLING, ArmSlings.LEFT, Region.ARM, mainArmLeft));
            assertEquals("medical_blindfold_doff", CareMotion.uncovering("blindfold", mainArmLeft).clip());
        }
        assertEquals("medical_eyepatch_doff", CareMotion.uncovering("eyepatch_left", false).clip());
        assertEquals("medical_eyepatch_doff_off", CareMotion.uncovering("eyepatch_right", false).clip());
        assertEquals("medical_eyepatch_doff_off", CareMotion.uncovering("eyepatch_left", true).clip());
    }

    @Test
    public void crutchFollowsTheGroundCovered() {
        Stride stride = new Stride();
        stride.step(Vec3.ZERO, 0, true);
        assertFalse("还没动", stride.walking());
        // 朝南走半圈，再倒退四分之一圈。
        stride.step(new Vec3(0, 0, 0.4), 0, true);
        assertTrue(stride.walking());
        assertEquals(0.5f, stride.progress(), EPSILON);
        stride.step(new Vec3(0, 0, 0.2), 0, true);
        assertEquals(0.25f, stride.progress(), EPSILON);
        // 传送不推进度；一两刻没动还算在走，停够了才算站住。
        stride.step(new Vec3(100, 0, 0), 0, true);
        assertEquals(0.25f, stride.progress(), EPSILON);
        assertTrue(stride.walking());
        for (int tick = 0; tick < Stride.GRACE_TICKS; tick++) {
            stride.step(new Vec3(100, 0, 0), 0, false);
        }
        assertFalse(stride.walking());
        assertFalse(stride.grounded());
    }

    @Test
    public void crutchNeedsTheArmOnTheGoodSide() {
        assertTrue(ArmSlings.onGoodSide(ArmSlings.RIGHT, "left"));
        assertFalse(ArmSlings.onGoodSide(ArmSlings.LEFT, "left"));
        assertFalse(ArmSlings.onGoodSide("", "left"));
    }

    private static String undone(Remedy remedy, String target, Region region, boolean mainArmLeft) {
        return CareMotion.undoing(remedy, target, region, mainArmLeft).orElseThrow().clip();
    }

    private static String clip(Remedy remedy, String target, Region region, boolean mainArmLeft) {
        return CareMotion.treating(remedy, target, region, mainArmLeft).clip();
    }
}
