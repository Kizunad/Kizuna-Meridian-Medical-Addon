package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.UUID;

/**
 * 断肢的姿势通道：断了没上夹板的手臂甩、腿跛，只在断的那一侧；上了夹板收住，接骨中打回零又甩起来；
 * 轻重按身体算，同一条断臂，手臂累了甩得更狠。真的人体、每秒的正式重算。
 */
public final class BrokenLimbGameTest {
    private static final int TIMEOUT = 600;
    /** 每秒重算一次，多等几 tick。 */
    private static final int SECOND_TICKS = 25;
    private static final long LONG_SETTING_TICKS = 6000;
    /** 暂停持续的 tick：至少跑过 40 tick 的正式外治流程（两次每秒结算）。 */
    private static final int PAUSED_TICKS = 60;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);

    @GameTest(maxTicks = TIMEOUT)
    public void brokenRightForearmSwingsTheRightArmUntilSplinted(GameTestHelper context) {
        // 右前臂（12）打断：右臂有值，左臂和两条腿是零，通道同步给所有看得见的人。
        // 上夹板（接骨中、拉回 10%）：收住，通道清空。接骨中又被打光、接骨作废：又甩起来。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("right_forearm", 12);
            context.runAfterDelay(SECOND_TICKS, () -> {
                LimbGait broken = BrokenLimbs.of(patient.player);
                expect(context, broken.rightArm() >= LimbGait.MINIMUM && broken.rightArm() <= 1,
                        "右前臂断了，右臂应当在甩，实际 " + broken);
                expect(context, broken.leftArm() == 0 && broken.leftLeg() == 0 && broken.rightLeg() == 0,
                        "只有右臂该甩，实际 " + broken);
                expect(context, BrokenLimbs.GAIT.isSynced(), "姿势通道要同步给客户端");
                splint(context, patient, "right_forearm");
                context.runAfterDelay(SECOND_TICKS, () -> {
                    expect(context, BrokenLimbs.of(patient.player).isNone()
                                    && !patient.player.hasAttached(BrokenLimbs.GAIT),
                            "上了夹板应当收住，实际 " + BrokenLimbs.of(patient.player));
                    MedicalCare.putState(patient.player,
                            MedicalCare.stateOf(patient.player).endSetting("right_forearm"));
                    patient.hit("right_forearm", patient.hp("right_forearm"));
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, BrokenLimbs.of(patient.player).rightArm() >= LimbGait.MINIMUM,
                                "接骨中打回零、接骨作废，应当又甩起来，实际 " + BrokenLimbs.of(patient.player));
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void brokenLeftThighLimpsTheLeftLegOnly(GameTestHelper context) {
        // 左大腿（25）打断：左腿跛，右腿和两臂是零。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_thigh", 25);
            context.runAfterDelay(SECOND_TICKS, () -> {
                LimbGait gait = BrokenLimbs.of(patient.player);
                expect(context, gait.leftLeg() >= LimbGait.MINIMUM, "左大腿断了，左腿应当跛，实际 " + gait);
                expect(context, gait.rightLeg() == 0 && gait.leftArm() == 0 && gait.rightArm() == 0,
                        "只有左腿该跛，实际 " + gait);
                finish(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tiredArmsSwingTheBrokenArmHarder(GameTestHelper context) {
        // 左上臂（15）打断：记下甩的轻重。再接回去，两条手臂累到一半（断了的肌肉做不了功，要趁好着累），
        // 重新打断再量：没力气控住，甩得更狠。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_upper_arm", 15);
            context.runAfterDelay(SECOND_TICKS, () -> {
                float rested = BrokenLimbs.of(patient.player).leftArm();
                expect(context, rested >= LimbGait.MINIMUM && rested < 1,
                        "不累时断臂应当在甩、但还没到最狠，实际 " + rested);
                patient.restore("left_upper_arm", 15);
                patient.tireArms();
                patient.hit("left_upper_arm", 15);
                context.runAfterDelay(SECOND_TICKS, () -> {
                    float tired = BrokenLimbs.of(patient.player).leftArm();
                    expect(context, tired > rested, "手臂累了断臂应当甩得更狠：不累 " + rested + "，累了 " + tired);
                    finish(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void pausedBodyKeepsTheLastGaitWithoutStoppingTheServer(GameTestHelper context) {
        // 左前臂（12）打断、另记一条接骨中的右前臂，然后撤掉必装通道让 Human 暂停这具身体。
        // 暂停的 60 tick 里每秒的结清和姿势重算都要问宿主、都被回 BODY_PAUSED：跳过这一秒，服务器不停，
        // 姿势保持暂停前那一秒的值。同一身份重登，Human 认领回原来的身体，断臂又甩起来。
        UUID id = UUID.randomUUID();
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT, id);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_forearm", 12);
            context.runAfterDelay(SECOND_TICKS, () -> {
                LimbGait before = BrokenLimbs.of(patient.player);
                expect(context, before.leftArm() >= LimbGait.MINIMUM, "暂停前断臂应当在甩，实际 " + before);
                long until = context.getLevel().getGameTime() + LONG_SETTING_TICKS;
                MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).set("right_forearm", until));
                patient.dropBodyView();
                context.runAfterDelay(PAUSED_TICKS, () -> {
                    expect(context, patient.inspectFailure().orElse(null) == FailureCode.BODY_PAUSED,
                            "撤掉通道后身体应当被暂停，实际 " + patient.inspectFailure());
                    expect(context, BrokenLimbs.of(patient.player).equals(before),
                            "暂停期间应当保持上一秒的值，实际 " + BrokenLimbs.of(patient.player));
                    expect(context, MedicalCare.stateOf(patient.player).setting().containsKey("right_forearm"),
                            "暂停期间读不到身体，不该把接骨中的肢体当成又断了");
                    patient.close();
                    MedicalTestPlayer back = new MedicalTestPlayer(context, SPOT, id);
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, back.inspectFailure().isEmpty(), "重登后身体应当恢复");
                        expect(context, BrokenLimbs.of(back.player).leftArm() >= LimbGait.MINIMUM,
                                "重登后断臂应当又甩起来，实际 " + BrokenLimbs.of(back.player));
                        finish(context, back);
                    });
                });
            });
        });
    }

    private static void splint(GameTestHelper context, MedicalTestPlayer patient, String partId) {
        double maximum = CareTargets.maxima(patient.body()).get(partId);
        long until = context.getLevel().getGameTime() + LONG_SETTING_TICKS;
        MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).set(partId, until));
        patient.restore(partId, maximum * MedicalMod.config().splint().restoreRatio());
    }

    private static void finish(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }

    private static void expect(GameTestHelper context, boolean condition, String message) {
        context.assertTrue(condition, message);
    }
}
