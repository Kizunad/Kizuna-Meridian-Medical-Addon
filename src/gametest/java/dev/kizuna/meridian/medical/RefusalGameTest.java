package dev.kizuna.meridian.medical;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/**
 * 拒绝的几种情形：死了的身体治不了；读条中人死了不扣东西；读满后没松手不拿拒绝提示盖掉结果；越界的配置在游戏里同样拒绝启动。
 */
public final class RefusalGameTest {
    private static final int TIMEOUT = 600;
    private static final int CLOTH_USE_TICKS = 45;
    private static final int SETTLE_TICKS = 3;
    /** 小腿断了不影响手，夹板读 4 秒；多等几 tick 让结算落地。 */
    private static final int SPLINT_USE_TICKS = 82;
    private static final int HELD_REPEAT_TICKS = 4;
    private static final int HELD_REPEATS = 6;
    private static final int LET_GO_TICKS = 15;
    private static final String SHIN = "left_lower_leg";
    private static final double SHIN_MAX = 18;
    private static final String SPLINTED = "meridian_medical.message.splinted";
    private static final String NO_BREAK = "meridian_medical.message.no_break";
    private static final int STACK_SIZE = 3;
    private static final double OVERKILL_HP = 1000;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);

    @GameTest(maxTicks = TIMEOUT)
    public void deadBodyCannotBeTreatedAndDeathDuringUseConsumesNothing(GameTestHelper context) {
        // 一个人在读条时死了：读满也不扣布条、不记包扎；另一个已死的身体根本开始不了。
        MedicalTestPlayer dying = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            dying.hit("chest", 5);
            dying.use(Remedy.CLOTH_STRIP, STACK_SIZE);
            expect(context, dying.player.isUsingItem(), "胸掉了血，布条应当开始读条");
            // 人死了背包会掉出去，所以认准这一叠本身：被扣过它的数量才会变。
            ItemStack stack = dying.player.getMainHandItem();
            dying.hit("head", OVERKILL_HP);
            expect(context, dying.body().getVitality().getDead(), "头被打穿应当死亡");
            context.runAfterDelay(CLOTH_USE_TICKS, () -> {
                expect(context, stack.getCount() == STACK_SIZE, "死在读条里不该扣布条");
                expect(context, MedicalCare.stateOf(dying.player).dressed().isEmpty(), "死在读条里不该记包扎");
                expect(context, !MedicalCare.start(dying.player, Remedy.CLOTH_STRIP, InteractionHand.MAIN_HAND),
                        "死了的身体不该能开始治");
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    expect(context, stack.getCount() == STACK_SIZE, "没开始的治疗不该扣东西");
                    dying.close();
                    context.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void holdingOnAfterTheSplintKeepsItsMessage(GameTestHelper context) {
        // 上好夹板还按着右键：提示一直是「已上夹板」；松手以后再按，才提示没有断处。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(SHIN, SHIN_MAX);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, STACK_SIZE);
                context.runAfterDelay(SPLINT_USE_TICKS, () -> keepHolding(context, patient, HELD_REPEATS));
            });
        });
    }

    private static void keepHolding(GameTestHelper context, MedicalTestPlayer patient, int repeats) {
        if (repeats > 0) {
            patient.useAgain();
            expect(context, patient.lastOverlay().equals(SPLINTED),
                    "没松手时提示应当还是已上夹板，实际 " + patient.lastOverlay());
            context.runAfterDelay(HELD_REPEAT_TICKS, () -> keepHolding(context, patient, repeats - 1));
            return;
        }
        expect(context, patient.held(Remedy.SPLINT) == STACK_SIZE - 1, "按着不放不该多扣夹板");
        context.runAfterDelay(LET_GO_TICKS, () -> {
            patient.useAgain();
            expect(context, patient.lastOverlay().equals(NO_BREAK),
                    "松手以后再按应当提示没有断处，实际 " + patient.lastOverlay());
            patient.close();
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void outOfRangeConfigRefusesToStartInTheRunningGame(GameTestHelper context) {
        // 随包的配置是这局游戏实际读进来的；把倍数改到上限之外、或夹板拉回改成 100%，同一个入口拒绝。
        expect(context, MedicalMod.config().splint().restoreRatio() == 0.10, "随包配置的拉回应当是 10%");
        for (String bad : new String[] {"[dressing.cloth_strip]\nmultiplier = 25.0\n",
                "[splint]\nrestore_ratio = 1.0\n", "[unknown]\nkey = 1\n"}) {
            boolean refused = false;
            try {
                MedicalConfig.parse(bad);
            } catch (IllegalArgumentException expected) {
                refused = true;
            }
            expect(context, refused, "越界或多余的配置应当拒绝：" + bad);
        }
        context.succeed();
    }
}
