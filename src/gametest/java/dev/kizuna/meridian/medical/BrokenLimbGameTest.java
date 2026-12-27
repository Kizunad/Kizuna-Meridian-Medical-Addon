package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.fabric.InjuryEffects;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWeaponBinds;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;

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
    public void armSlingStopsTheSwingAndHoldsThatHand(GameTestHelper context) {
        // 左前臂打断：吊上以后左臂不甩，占着的是副手（惯用右手）；放下来又甩、手也松开。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("left_forearm", 12);
            context.runAfterDelay(SECOND_TICKS, () -> {
                expect(context, BrokenLimbs.of(patient.player).leftArm() >= LimbGait.MINIMUM, "断臂应当在甩");
                patient.use(Remedy.ARM_SLING, 1);
                expect(context, patient.player.isUsingItem(), "断了手臂，应当能挂吊臂带");
                context.runAfterDelay(MedicalMod.config().sling().useTicks() * 3, () -> {
                    expect(context, MedicalCare.stateOf(patient.player).slung().equals("left_forearm"),
                            "没吊上左臂：" + MedicalCare.stateOf(patient.player));
                    expect(context, BrokenLimbs.of(patient.player).leftArm() == 0, "吊着的手臂不该再甩");
                    expect(context, ArmSlings.holds(patient.player, InteractionHand.OFF_HAND)
                            && !ArmSlings.holds(patient.player, InteractionHand.MAIN_HAND), "只该占着左手");
                    expect(context, TechniqueWeaponBinds.locked(patient.player, InteractionHand.OFF_HAND)
                            && !TechniqueWeaponBinds.locked(patient.player, InteractionHand.MAIN_HAND),
                            "功法那边应当拦下吊着的手、放行另一只手");
                    MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).sling(""));
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, BrokenLimbs.of(patient.player).leftArm() >= LimbGait.MINIMUM
                                && !ArmSlings.holds(patient.player, InteractionHand.OFF_HAND), "放下来应当复原");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void slungArmKeepsSettingThroughAHitThatVoidsAnUnslungOne(GameTestHelper context) {
        // 右前臂接骨中，同一下 8 点（过了 7，不到 10.5）：吊着的打光了拉回一成、接骨还在；放下来再挨同一下就作废。
        // 吊着挨 11 点也作废。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        String arm = "right_forearm";
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(arm, 12);
            splint(context, patient, arm);
            double restored = patient.hp(arm);
            MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).sling(arm));
            double chest = patient.hp("chest");
            patient.strike(arm, 8);
            context.runAfterDelay(SECOND_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).setting().containsKey(arm)
                        && Math.abs(patient.hp(arm) - restored) < 0.01, "吊着的手臂挨 8 点，接骨应当继续、拉回一成："
                        + patient.hp(arm) + " " + MedicalCare.stateOf(patient.player));
                expect(context, patient.hp("chest") < chest, "溢到躯干的伤害应当照算");
                MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).sling(""));
                patient.strike(arm, 8);
                context.runAfterDelay(SECOND_TICKS, () -> {
                    expect(context, !MedicalCare.stateOf(patient.player).setting().containsKey(arm)
                            && patient.hp(arm) == 0, "没吊着，同一下应当作废");
                    splint(context, patient, arm);
                    MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).sling(arm));
                    patient.strike(arm, 11);
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, !MedicalCare.stateOf(patient.player).setting().containsKey(arm)
                                && patient.hp(arm) == 0, "到了门槛，吊着也应当作废");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void crutchHalvesOneBrokenLegButNotTwo(GameTestHelper context) {
        // 左大腿打断：拿上拐杖，跛行减半、走速升一半的缺口，跑照旧被拦；收起来复原。右腿也断了，拐杖不管用。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            double healthy = patient.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            patient.hit("left_thigh", 25);
            context.runAfterDelay(SECOND_TICKS, () -> {
                float limp = BrokenLimbs.of(patient.player).leftLeg();
                double slow = patient.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
                expect(context, limp >= LimbGait.MINIMUM && slow < healthy, "断腿应当又跛又慢：" + limp + " " + slow);
                patient.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Crutches.item()));
                context.runAfterDelay(SECOND_TICKS, () -> {
                    double share = MedicalMod.config().crutch().speedShare();
                    double aided = patient.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
                    expect(context, Math.abs(BrokenLimbs.of(patient.player).leftLeg()
                                    - limp * MedicalMod.config().crutch().limpShare()) < 0.011,
                            "拄拐应当跛得轻一半：" + limp + " → " + BrokenLimbs.of(patient.player));
                    expect(context, Math.abs(aided - (slow + (healthy - slow) * share)) < 1e-4,
                            "走速应当补回一半：" + healthy + " " + slow + " " + aided);
                    expect(context, InjuryEffects.blocksSprint(patient.player), "拄拐也不能跑");
                    patient.hit("right_thigh", 25);
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, BrokenLimbs.of(patient.player).rightLeg() >= LimbGait.MINIMUM
                                        && Math.abs(patient.player.getAttributeValue(Attributes.MOVEMENT_SPEED)
                                        - slow) < 1e-4,
                                "两条腿都断了，拐杖不该管用：" + BrokenLimbs.of(patient.player));
                        finish(context, patient);
                    });
                });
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
