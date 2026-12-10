package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.injury.InjurySign;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * 夹板：断腿拉回 10%、接骨中按腿伤 Ⅰ、期满按 HP 算；拉回的肢体被打光就又断；没打光时重击（≥ 7）和 4 格摔落打回。
 * 数值照用户定的：拉回后的大腿只有 2.5，僵尸一拳（3）就打光；铁剑 6 不打回、斧 9 打回；4 格摔落打回、3 格不打回。
 */
public final class SplintGameTest {
    private static final int TIMEOUT = 600;
    /** 身体同步后伤势在下一个实体 tick 落到实体上；打回零挂在下一 tick 做。留几 tick。 */
    private static final int SETTLE_TICKS = 3;
    /** 每秒结清一次到期的接骨。 */
    private static final int SECOND_TICKS = 25;
    /** 夹板读条 4 秒，多等几 tick 让读满的结算和伤势同步都落地。 */
    private static final int SPLINT_USE_TICKS = 85;
    private static final long LONG_SETTING_TICKS = 6000;
    private static final double TOLERANCE = 1e-9;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final int INJURED = 0;
    private static final int BROKEN = 1;
    private static final int NONE = -1;

    @GameTest(maxTicks = TIMEOUT)
    public void splintSetsBrokenLegKeepsLegInjuryOneAndEndsOnTime(GameTestHelper context) {
        // 左大腿（25）打到零：腿伤 Ⅱ。拿一块夹板读满：拉回 2.5、扣掉夹板、接骨中、腿伤 Ⅰ。
        // 接骨中把它补满也照样是腿伤 Ⅰ（下限）；把到期挪到现在，下一次每秒结清以后腿伤撤掉。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_thigh", 25);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                expect(context, patient.sign(InjurySign.LEG_INJURY) == BROKEN, "大腿归零应当是腿伤 Ⅱ");
                patient.use(Remedy.SPLINT, 1);
                expect(context, patient.player.isUsingItem(), "有断腿时夹板应当开始读条");
                context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                    near(context, patient.hp("left_thigh"), 2.5, "夹板拉回后的大腿");
                    expect(context, patient.held(Remedy.SPLINT) == 0, "读满应当扣掉夹板");
                    expect(context, MedicalCare.stateOf(patient.player).setting().containsKey("left_thigh"),
                            "大腿应当在接骨中");
                    expect(context, patient.sign(InjurySign.LEG_INJURY) == INJURED, "接骨中应当是腿伤 Ⅰ");
                    patient.restore("left_thigh", 25);
                    context.runAfterDelay(SETTLE_TICKS, () -> {
                        expect(context, patient.sign(InjurySign.LEG_INJURY) == INJURED,
                                "接骨中补满了也应当至少按腿伤 Ⅰ 算");
                        long now = context.getLevel().getGameTime();
                        MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player)
                                .set("left_thigh", now));
                        context.runAfterDelay(SECOND_TICKS, () -> {
                            expect(context, MedicalCare.stateOf(patient.player).setting().isEmpty(),
                                    "期满应当撤掉接骨中");
                            expect(context, patient.sign(InjurySign.LEG_INJURY) == NONE,
                                    "期满以后满血的腿不该再挂腿伤");
                            finish(context, patient);
                        });
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void zombiePunchEmptiesTheSplintedLegBackToBroken(GameTestHelper context) {
        // 拉回后的大腿只剩 2.5，一下 3（普通难度僵尸一拳）就打光：回到归零、腿伤 Ⅱ，接骨中作废。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            splinted(context, patient, "left_thigh");
            patient.hit("left_thigh", 3);
            context.runAfterDelay(SECOND_TICKS, () -> {
                near(context, patient.hp("left_thigh"), 0, "挨了一拳的接骨腿");
                expect(context, patient.sign(InjurySign.LEG_INJURY) == BROKEN, "打光以后应当回到腿伤 Ⅱ");
                expect(context, MedicalCare.stateOf(patient.player).setting().isEmpty(), "打光以后接骨中应当作废");
                finish(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void swordSixKeepsTheSplintedArmAxeNineBreaksIt(GameTestHelper context) {
        // 右上臂（15）上了夹板，补满以后挨 6（铁剑）：剩 9，还在接骨中。再补满挨 9（斧）：没打光，但是重击，打回零。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            splinted(context, patient, "right_upper_arm");
            patient.restore("right_upper_arm", 15);
            patient.hit("right_upper_arm", 6);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                near(context, patient.hp("right_upper_arm"), 9, "挨了铁剑的接骨手臂");
                expect(context, MedicalCare.stateOf(patient.player).setting().containsKey("right_upper_arm"),
                        "6 不够重击，手臂应当还在接骨中");
                patient.restore("right_upper_arm", 15);
                patient.hit("right_upper_arm", 9);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    near(context, patient.hp("right_upper_arm"), 0, "挨了斧子的接骨手臂");
                    expect(context, MedicalCare.stateOf(patient.player).setting().isEmpty(),
                            "9 是重击，接骨中应当作废");
                    finish(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void fallFromFourBlocksBreaksTheSplintedLegThreeDoesNot(GameTestHelper context) {
        // 左大腿上夹板、补满。从 3 格摔：原版不掉血，什么也不发生。从 4 格摔：掉 1 点、伤到腿，打回零。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            splinted(context, patient, "left_thigh");
            patient.restore("left_thigh", 25);
            fall(patient, 3);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                near(context, patient.hp("left_thigh"), 25, "3 格摔下来的接骨腿");
                expect(context, MedicalCare.stateOf(patient.player).setting().containsKey("left_thigh"),
                        "3 格摔下来不该打回");
                fall(patient, 4);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    near(context, patient.hp("left_thigh"), 0, "4 格摔下来的接骨腿");
                    expect(context, MedicalCare.stateOf(patient.player).setting().isEmpty(),
                            "4 格摔下来应当打回零");
                    finish(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void splintRefusesWhenNothingIsBroken(GameTestHelper context) {
        // 满血的人拿夹板：不开始读条、不扣东西。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_thigh", 20);
            patient.use(Remedy.SPLINT, 1);
            expect(context, !patient.player.isUsingItem(), "没有归零的四肢时夹板不该开始读条");
            context.runAfterDelay(SETTLE_TICKS, () -> {
                expect(context, patient.held(Remedy.SPLINT) == 1, "没开始的夹板不该扣");
                finish(context, patient);
            });
        });
    }

    /** 直接摆出「这一处刚上了夹板」：打到零、记接骨中、拉回 10%（和读满夹板的结算同一个可信入口）。 */
    private static void splinted(GameTestHelper context, MedicalTestPlayer patient, String partId) {
        double maximum = CareTargets.maxima(patient.body()).get(partId);
        patient.hit(partId, maximum);
        long until = context.getLevel().getGameTime() + LONG_SETTING_TICKS;
        MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).set(partId, until));
        patient.restore(partId, maximum * MedicalMod.config().splint().restoreRatio());
    }

    private static void fall(MedicalTestPlayer patient, double blocks) {
        // 和原版落地结算一样：摔落高度记在实体上，再按高度算摔落伤害。
        patient.player.fallDistance = blocks;
        patient.player.causeFallDamage(blocks, 1, patient.player.level().damageSources().fall());
        patient.player.resetFallDistance();
    }

    private static void finish(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }

    static void expect(GameTestHelper context, boolean condition, String message) {
        context.assertTrue(condition, message);
    }

    static void near(GameTestHelper context, double actual, double expected, String what) {
        context.assertTrue(Math.abs(actual - expected) < TOLERANCE, what + " 应为 " + expected + "，实际 " + actual);
    }
}
