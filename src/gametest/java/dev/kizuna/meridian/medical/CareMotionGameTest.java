package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/** 外治动作：用到的剪辑都在动画仓里；箭在拔的那一下离身；取下绷带、吊着手臂、拄着拐各有各的动作。 */
public final class CareMotionGameTest {
    private static final int TIMEOUT = 600;
    private static final int SECOND_TICKS = 25;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);

    @GameTest
    public void everyClipExistsInTheAnimationLibrary(GameTestHelper context) {
        List<String> used = new ArrayList<>();
        for (boolean mainArmLeft : new boolean[] {false, true}) {
            for (Remedy remedy : Remedy.values()) {
                for (String target : targets(remedy)) {
                    var region = region(target);
                    used.add(CareMotion.treating(remedy, target, region, mainArmLeft).clip());
                    CareMotion.undoing(remedy, target, region, mainArmLeft).ifPresent(motion -> used.add(motion.clip()));
                    used.add(CareMotion.pullingArrow(target, region, mainArmLeft).clip());
                }
            }
        }
        for (String cover : EyeCovers.IDS) {
            used.add(CareMotion.covering(cover, false).clip());
            used.add(CareMotion.covering(cover, true).clip());
            used.add(CareMotion.uncovering(cover, false).clip());
            used.add(CareMotion.uncovering(cover, true).clip());
        }
        for (String side : List.of("left", "right")) {
            used.addAll(List.of("medical_sling_hold_" + side, "medical_crutch_walk_" + side,
                    "medical_crutch_idle_" + side));
        }
        Set<String> known = Set.copyOf(ServerPlayerAnimations.animationIds());
        List<String> missing = used.stream().distinct().filter(clip -> !known.contains(clip)).toList();
        expect(context, missing.isEmpty(), "动画仓里没有这些剪辑：" + missing);
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void arrowLeavesTheBodyOnThePullNotAtTheEnd(GameTestHelper context) {
        ready(context, patient -> {
            MedicineGameTest.shoot(patient.player);
            patient.use(Remedy.BANDAGE, 1);
            Handling handling = patient.player.getAttached(Handling.TYPE);
            expect(context, handling != null && handling.clip().startsWith("medical_pull_arrow_"),
                    "没放拔箭的动作：" + handling);
            int pull = CareMotion.ARROW_OUT * handling.useTicks() / handling.clipTicks();
            context.runAfterDelay(pull - 8, () -> expect(context,
                    HumanWoundHost.of(patient.player).lodged().size() == 1, "还没拔箭就没了"));
            context.runAfterDelay(pull + 8, () -> {
                expect(context, HumanWoundHost.of(patient.player).lodged().isEmpty(), "拔出那一刻箭还在身上");
                expect(context, patient.player.isUsingItem(), "箭拔了，动作还没放完就收了");
            });
            context.runAfterDelay(handling.useTicks() + 8, () -> {
                expect(context, patient.player.getAttached(Handling.TYPE) == null, "放完了手里还画着东西");
                expect(context, patient.held(Remedy.BANDAGE) == 1, "拔箭扣了绷带");
                end(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingABandageOffPlaysItsOwnClipAndEndsOnAStep(GameTestHelper context) {
        ready(context, patient -> {
            patient.hit("left_forearm", 3);
            long now = context.getLevel().getGameTime();
            MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player)
                    .wear("left_forearm", Remedy.BANDAGE, now));
            context.runAfterDelay(2, () -> {
                patient.player.setOnGround(true);
                var storage = (PlayerStorage) patient.player;
                storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWornWearables().build());
                context.runAfterDelay(2, () -> {
                    Handling handling = patient.player.getAttached(Handling.TYPE);
                    expect(context, handling != null && handling.clip().equals("medical_unwrap_arm"),
                            "没放取下绷带的动作：" + handling);
                    patient.player.setPos(patient.player.position().add(0.5, 0, 0));
                    context.runAfterDelay(2, () -> {
                        expect(context, patient.player.getAttached(Handling.TYPE) == null, "走开了还在放");
                        end(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingAPlasterOffPlaysItsOwnClip(GameTestHelper context) {
        takesOff(context, (care, now) -> care.wear("chest", Remedy.PLASTER, now), "medical_peel_plaster_torso");
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingATourniquetOffPlaysItsOwnClip(GameTestHelper context) {
        takesOff(context, (care, now) -> care.tie("left_thigh", now), "medical_untie_tourniquet_leg");
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingASlingOffPlaysItsOwnClip(GameTestHelper context) {
        takesOff(context, (care, now) -> care.sling(ArmSlings.RIGHT), "medical_sling_take_off_right");
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingAnEyepatchOffPlaysItsOwnClip(GameTestHelper context) {
        ready(context, patient -> {
            patient.player.setOnGround(true);
            try {
                InventoryAccess.wear(patient.player, WearableItems.create(EyeCovers.item("eyepatch_left")), "eyes");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            context.runAfterDelay(2, () -> strip(context, patient, "medical_eyepatch_doff"));
        });
    }

    /** 身上带着 worn 这一样，从「脱掉」列表取下，看放的是不是 clip。 */
    private static void takesOff(GameTestHelper context, BiFunction<CareState, Long, CareState> worn, String clip) {
        ready(context, patient -> {
            MedicalCare.putState(patient.player, worn.apply(MedicalCare.stateOf(patient.player),
                    context.getLevel().getGameTime()));
            context.runAfterDelay(2, () -> strip(context, patient, clip));
        });
    }

    private static void strip(GameTestHelper context, MedicalTestPlayer patient, String clip) {
        patient.player.setOnGround(true);
        var storage = (PlayerStorage) patient.player;
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWornWearables().build());
        context.runAfterDelay(2, () -> {
            Handling handling = patient.player.getAttached(Handling.TYPE);
            expect(context, handling != null && handling.clip().equals(clip), "该放 " + clip + "，手上是：" + handling);
            end(context, patient);
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void crutchWalksWithTheGroundAndRestsWhenStill(GameTestHelper context) {
        ready(context, patient -> {
            patient.hit("left_thigh", 25);
            patient.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Crutches.item()));
            patient.player.setOnGround(true);
            context.runAfterDelay(SECOND_TICKS, () -> {
                expect(context, "left".equals(patient.player.getAttached(Postures.CRUTCH)), "没拄上拐");
                patient.playRate("medical_crutch_idle_left");
                patient.player.setPos(patient.player.position().add(0, 0, 0.2));
                context.runAfterDelay(2, () -> {
                    patient.playRate("medical_crutch_walk_left");
                    patient.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                    context.runAfterDelay(2, () -> {
                        expect(context, patient.player.getAttached(Postures.CRUTCH) == null, "拐收起来了还拄着");
                        end(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void puttingAnEyepatchOnPlaysItsOwnClip(GameTestHelper context) {
        ready(context, patient -> {
            patient.player.setOnGround(true);
            try {
                InventoryAccess.wear(patient.player, WearableItems.create(EyeCovers.item("eyepatch_right")), "eyes");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            patient.playRate("medical_eyepatch_on_off");
            end(context, patient);
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void slungArmRestsOnTheChest(GameTestHelper context) {
        ready(context, patient -> {
            MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).sling(ArmSlings.RIGHT));
            context.runAfterDelay(2, () -> {
                // 没放过会抛错。
                patient.playRate("medical_sling_hold_right");
                end(context, patient);
            });
        });
    }

    private static List<String> targets(Remedy remedy) {
        return switch (remedy) {
            case ARM_SLING -> List.of(ArmSlings.LEFT, ArmSlings.RIGHT);
            case EYE_OINTMENT -> List.of(EyeCovers.LEFT_EYE, EyeCovers.RIGHT_EYE);
            case TOURNIQUET -> List.copyOf(Tourniquets.LIMBS.keySet());
            case SPLINT -> List.of("left_thigh", "right_thigh", "pelvis", "left_hand", "right_hand");
            default -> List.of("left_thigh", "right_thigh", "left_forearm", "right_forearm", "chest");
        };
    }

    private static CareTargets.Region region(String target) {
        return CareTargets.region(target, HealingFabric.config().injury());
    }

    private static void ready(GameTestHelper context, Consumer<MedicalTestPlayer> then) {
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> then.accept(patient));
    }

    private static void end(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
