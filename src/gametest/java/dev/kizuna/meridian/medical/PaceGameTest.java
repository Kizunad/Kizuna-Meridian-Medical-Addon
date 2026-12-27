package dev.kizuna.meridian.medical;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/** 手速：断了一条手臂读条翻倍、动作跟着放慢；手臂累了也慢；腿伤不影响手。真的人体、真的读条。 */
public final class PaceGameTest {
    private static final int TIMEOUT = 600;
    private static final int SETTLE_TICKS = 3;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    /** 夹板常人 4 秒；一条手臂断了手速一半，8 秒。 */
    private static final int SPLINT_NORMAL = 80;
    private static final int SPLINT_ONE_ARM = 160;
    private static final int BANDAGE_NORMAL = 60;
    private static final int BANDAGE_TIRED = 120;
    /** 夹板、缠绕剪辑原长 60、40 tick。 */
    private static final float SPLINT_ONE_ARM_RATE = 60f / SPLINT_ONE_ARM;
    private static final float RATE_TOLERANCE = 0.01f;
    /** 读满的结算落地留几 tick。 */
    private static final int MARGIN = 5;

    @GameTest(maxTicks = TIMEOUT)
    public void oneBrokenArmDoublesTheSplintingAndSlowsTheClip(GameTestHelper context) {
        // 右上臂（15）打断，给它上夹板：读条 8 秒。常人的 4 秒过了还在读、没扣夹板；8 秒到了才绑好。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("right_upper_arm", 15);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                int ticks = MedicalCare.useTicks(patient.player, Remedy.SPLINT);
                expect(context, ticks == SPLINT_ONE_ARM, "断了一条手臂，夹板应当读 160 tick，实际 " + ticks);
                expect(context, MedicalCare.USE_TICKS.isSynced()
                                && patient.player.getAttachedOrElse(MedicalCare.USE_TICKS, 0) == SPLINT_ONE_ARM,
                        "这次的时长要同步给本人，进度条才走得准");
                float rate = patient.playRate("medical_splint_arm_off");
                expect(context, Math.abs(rate - SPLINT_ONE_ARM_RATE) < RATE_TOLERANCE,
                        "动作应当放慢到和读条一起走完，实际倍率 " + rate);
                context.runAfterDelay(SPLINT_NORMAL + MARGIN, () -> {
                    expect(context, patient.player.isUsingItem() && patient.held(Remedy.SPLINT) == 1,
                            "常人的 4 秒到了，断臂的人应当还在读条");
                    context.runAfterDelay(SPLINT_ONE_ARM - SPLINT_NORMAL, () -> {
                        expect(context, patient.held(Remedy.SPLINT) == 0, "8 秒到了应当绑好、扣掉夹板");
                        expect(context, MedicalCare.stateOf(patient.player).setting()
                                .containsKey("right_upper_arm"), "右上臂应当在接骨中");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tiredArmsWrapSlower(GameTestHelper context) {
        // 胸口受伤不碍手：绷带照常 3 秒。两条手臂累到一半再来：手速一半，6 秒。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("chest", 5);
            patient.use(Remedy.BANDAGE, 1);
            int rested = MedicalCare.useTicks(patient.player, Remedy.BANDAGE);
            expect(context, rested == BANDAGE_NORMAL, "胸口受伤、手臂不累，绷带应当读 60 tick，实际 " + rested);
            patient.player.releaseUsingItem();
            expect(context, !patient.player.isUsingItem(), "松手应当停下读条");
            patient.tireArms();
            patient.use(Remedy.BANDAGE, 1);
            int tired = MedicalCare.useTicks(patient.player, Remedy.BANDAGE);
            expect(context, Math.abs(tired - BANDAGE_TIRED) <= 2, "手臂累到一半，绷带应当读约 120 tick，实际 " + tired);
            finish(context, patient);
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void brokenLegLeavesTheHandsAtFullPace(GameTestHelper context) {
        // 左大腿（25）打断：手没事，夹板照常 4 秒。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_thigh", 25);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                int ticks = MedicalCare.useTicks(patient.player, Remedy.SPLINT);
                expect(context, ticks == SPLINT_NORMAL, "断腿不碍手，夹板应当读 80 tick，实际 " + ticks);
                finish(context, patient);
            });
        });
    }

    private static void finish(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
