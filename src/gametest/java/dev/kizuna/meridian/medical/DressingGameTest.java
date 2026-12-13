package dev.kizuna.meridian.medical;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

import java.util.Objects;

/**
 * 包扎：读满扣一件、记下这一处的加速；走动、挨打打断不扣；包着的一处不再挑，全包着就不读条；
 * 包着的那一处自然回血按倍数快，饿着谁都不回。
 */
public final class DressingGameTest {
    private static final int TIMEOUT = 600;
    private static final int CROWD_FILLERS = 94;
    private static final int CROWD_WATCH_TICKS = 40;
    /** 布条读条 2 秒，多等几 tick。 */
    private static final int CLOTH_USE_TICKS = 45;
    private static final int BEFORE_INTERRUPT_TICKS = 5;
    /** 看自然回血的时长：高饱和时原版每 10 tick 回一次。 */
    private static final int REGEN_WATCH_TICKS = 80;
    private static final int REFILL_TICKS = 20;
    private static final int SETTLE_TICKS = 3;
    private static final int FULL_FOOD = 20;
    /** 饱和度给满：包着的一处回得多、饥饿消耗也按多回的算，别在看的时长里先耗光。 */
    private static final float SATURATION = 20;
    /** 17 格饱食：原版不回血（要 18），也不挨饿。 */
    private static final int PECKISH_FOOD = 17;
    private static final double BANDAGE_MULTIPLIER = 3;
    /** 包着的一处比没包的至少快这么多倍（理论值 3，留出饱和度先后消耗的差）。 */
    private static final double FASTER_AT_LEAST = 2.5;
    private static final long LONG_DRESSING_TICKS = 6000;
    private static final double MOVE_BLOCKS = 1;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final BlockPos OTHER_SPOT = new BlockPos(3, 2, 3);
    private static final BlockPos THIRD_SPOT = new BlockPos(1, 2, 3);

    @GameTest(maxTicks = TIMEOUT)
    public void clothStripDressesTheWoundAndMovingOrBeingHitWastesNothing(GameTestHelper context) {
        // 胸挨了 5：拿 3 条布条读满，扣一条，胸记下 ×2。再读一次中途挪一格：打断、不扣；再读一次中途挨一下：打断、不扣。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("chest", 5);
            patient.use(Remedy.CLOTH_STRIP, 3);
            expect(context, patient.player.isUsingItem(), "胸掉了血，布条应当开始读条");
            context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                expect(context, patient.held(Remedy.CLOTH_STRIP) == 2, "读满应当扣一条布条");
                CareState.Dressed chest = MedicalCare.stateOf(patient.player).dressed().get("chest");
                expect(context, chest != null && chest.multiplier() == 2, "胸应当记下 ×2：" + chest);
                // 胸包着了不再挑；右大腿再挨一下，后两次读条都冲它去。
                patient.hit("right_thigh", 5);
                patient.use(Remedy.CLOTH_STRIP, 2);
                expect(context, patient.player.isUsingItem(), "右大腿掉了血，布条应当开始读条");
                context.runAfterDelay(BEFORE_INTERRUPT_TICKS, () -> {
                    var at = patient.player.position();
                    patient.player.teleportTo(at.x + MOVE_BLOCKS, at.y, at.z);
                    context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                        expect(context, !patient.player.isUsingItem() && !MedicalCare.inSession(patient.player),
                                "走动以后读条应当打断");
                        expect(context, patient.held(Remedy.CLOTH_STRIP) == 2, "走动打断不该扣布条");
                        patient.use(Remedy.CLOTH_STRIP, 2);
                        expect(context, patient.player.isUsingItem(), "打断过的右大腿应当还能再读条");
                        context.runAfterDelay(BEFORE_INTERRUPT_TICKS, () -> {
                            patient.hit("chest", 1);
                            context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                                expect(context, !MedicalCare.inSession(patient.player), "挨打以后读条应当打断");
                                expect(context, patient.held(Remedy.CLOTH_STRIP) == 2, "挨打打断不该扣布条");
                                finish(context, patient);
                            });
                        });
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void clothStripRefusesAnUnhurtBody(GameTestHelper context) {
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.use(Remedy.CLOTH_STRIP, 1);
            expect(context, !patient.player.isUsingItem(), "满血时布条不该开始读条");
            context.runAfterDelay(SETTLE_TICKS, () -> {
                expect(context, patient.held(Remedy.CLOTH_STRIP) == 1, "没开始的布条不该扣");
                finish(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void dressingSkipsTheWoundAlreadyDressedAndRefusesWhenAllAre(GameTestHelper context) {
        // 胸、右大腿都挨了；胸更重先包上。下一条布条冲右大腿去，不再叠到胸上；两处都包着以后再拿布条：不读条、不扣。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("chest", 10);
            patient.hit("right_thigh", 2);
            patient.use(Remedy.CLOTH_STRIP, 3);
            context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).dressed().containsKey("chest"), "先包最重的胸");
                patient.use(Remedy.CLOTH_STRIP, 2);
                expect(context, patient.player.isUsingItem(), "右大腿还没包，布条应当开始读条");
                context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                    CareState state = MedicalCare.stateOf(patient.player);
                    expect(context, state.dressed().containsKey("right_thigh"), "第二条应当包在右大腿：" + state);
                    expect(context, state.worn().stream().filter(entry -> entry.partId().equals("chest")).count() == 1,
                            "胸上只该缠着一件：" + state.worn());
                    expect(context, patient.held(Remedy.CLOTH_STRIP) == 1, "两次读满扣两条");
                    patient.use(Remedy.CLOTH_STRIP, 1);
                    expect(context, !patient.player.isUsingItem(), "伤处都包着了，布条不该开始读条");
                    context.runAfterDelay(SETTLE_TICKS, () -> {
                        expect(context, patient.held(Remedy.CLOTH_STRIP) == 1, "没开始的布条不该扣");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void bandagedPartRegeneratesFasterAndHungryNobodyRegenerates(GameTestHelper context) {
        // 三个人左大腿都打到 10（缺 15）。甲没包；乙包着 ×3；丙包着 ×3 但只有 17 格饱食（原版不回血）。
        // 同样吃饱的甲乙看 80 tick：乙回的至少是甲的 2.5 倍；丙一点不回。
        MedicalTestPlayer plain = new MedicalTestPlayer(context, SPOT);
        MedicalTestPlayer dressed = new MedicalTestPlayer(context, OTHER_SPOT);
        MedicalTestPlayer hungry = new MedicalTestPlayer(context, THIRD_SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            long until = context.getLevel().getGameTime() + LONG_DRESSING_TICKS;
            for (MedicalTestPlayer patient : new MedicalTestPlayer[] {plain, dressed, hungry}) {
                patient.hit("left_thigh", 15);
            }
            MedicalCare.putState(dressed.player, CareState.EMPTY.dress("left_thigh", BANDAGE_MULTIPLIER, until));
            MedicalCare.putState(hungry.player, CareState.EMPTY.dress("left_thigh", BANDAGE_MULTIPLIER, until));
            plain.player.getFoodData().setFoodLevel(FULL_FOOD);
            plain.player.getFoodData().setSaturation(SATURATION);
            dressed.player.getFoodData().setFoodLevel(FULL_FOOD);
            dressed.player.getFoodData().setSaturation(SATURATION);
            hungry.player.getFoodData().setFoodLevel(PECKISH_FOOD);
            hungry.player.getFoodData().setSaturation(0);
            // Healing 按实际回的 HP 收饱食，包着的人饱和掉得快三倍；每 20 tick 两人一起补满，比的只是回血倍数。
            for (int tick = REFILL_TICKS; tick < REGEN_WATCH_TICKS; tick += REFILL_TICKS) {
                context.runAfterDelay(tick, () -> {
                    plain.player.getFoodData().setSaturation(SATURATION);
                    dressed.player.getFoodData().setSaturation(SATURATION);
                });
            }
            double plainBefore = plain.hp("left_thigh");
            double dressedBefore = dressed.hp("left_thigh");
            double hungryBefore = hungry.hp("left_thigh");
            context.runAfterDelay(REGEN_WATCH_TICKS, () -> {
                double plainGain = plain.hp("left_thigh") - plainBefore;
                double dressedGain = dressed.hp("left_thigh") - dressedBefore;
                double hungryGain = hungry.hp("left_thigh") - hungryBefore;
                expect(context, plainGain > 0, "吃饱的人没包也该自然回血：" + plainGain);
                expect(context, dressedGain >= plainGain * FASTER_AT_LEAST,
                        "包着 ×3 的一处应当快得多：没包 " + plainGain + "，包着 " + dressedGain);
                expect(context, hungryGain == 0, "饿着包着也不该回：" + hungryGain);
                plain.close();
                dressed.close();
                hungry.close();
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void testPlayerKeepsTickingWhenSchedulerIsCrowded(GameTestHelper context) {
        // GameTest 的排程表边遍历边插入会扩容出错（跳过、丢掉回调或直接崩服）：测试玩家的逐 tick 处理不能靠它续排。
        // 占位回调把表填到扩容线（128 槽 × 0.75），排在用例结束之后，永远轮不到。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        patient.player.addEffect(new MobEffectInstance(MobEffects.SPEED, TIMEOUT));
        for (int filler = 0; filler < CROWD_FILLERS; filler++) {
            int slot = filler;
            // 要捕获变量：不捕获的 lambda 是同一个实例，排程表按实例去重，占不满。
            context.runAfterDelay(TIMEOUT - 1 - filler, () -> Objects.checkIndex(slot, CROWD_FILLERS));
        }
        context.runAfterDelay(CROWD_WATCH_TICKS, () -> {
            int driven = TIMEOUT - patient.player.getEffect(MobEffects.SPEED).getDuration();
            expect(context, Math.abs(driven - CROWD_WATCH_TICKS) <= 1,
                    "测试玩家应当每个游戏 tick 处理一次：" + CROWD_WATCH_TICKS + " tick 里处理了 " + driven);
            finish(context, patient);
        });
    }

    private static void finish(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
