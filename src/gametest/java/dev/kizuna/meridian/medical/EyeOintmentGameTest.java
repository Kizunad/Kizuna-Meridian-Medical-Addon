package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.function.Consumer;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/** 明目膏：伤了眼才能敷，要有东西盖着；盖着慢慢回血，提前摘就作废，摘下的眼罩退回。 */
public final class EyeOintmentGameTest {
    private static final int TIMEOUT = 600;
    private static final int LONG_TIMEOUT = 1800;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final double EYE_HP = 4;
    /** 读条 3 秒，多等几刻。 */
    private static final int SALVED_TICKS = 80;
    /** 敷上后 60 秒（1200 刻）起效：先看起效前几秒，再等过起效、一步结算和一秒对账。 */
    private static final int STILL_BLIND_TICKS = 1080;
    private static final int ONSET_LEFT_TICKS = 280;
    private static final int SETTLED_TICKS = 25;
    private static final int BAG_SLOT = 12;

    @GameTest(maxTicks = LONG_TIMEOUT)
    public void coveredEyeHealsAndSightReturns(GameTestHelper context) {
        // 两眼归零就失明；敷一只、自动蒙上眼，60 秒内仍失明；起效后那只开始回血，失明解除，另一只还是零。
        ready(context, patient -> {
            patient.hurtEye(EyeCovers.LEFT_EYE, EYE_HP);
            patient.hurtEye(EyeCovers.RIGHT_EYE, EYE_HP);
            // 失明在下一次实体 tick 才挂上。
            context.runAfterDelay(2, () -> {
                expect(context, patient.player.hasEffect(MobEffects.BLINDNESS), "两眼归零没有失明");
                carry(patient, "blindfold");
                patient.use(Remedy.EYE_OINTMENT, 2);
                expect(context, patient.player.isUsingItem(), "伤了眼、有蒙眼布，应当能敷");
                context.runAfterDelay(SALVED_TICKS, () -> {
                    CareState care = MedicalCare.stateOf(patient.player);
                    expect(context, care.eyeCover().equals("blindfold") && care.eyes().get(EyeCovers.LEFT_EYE).treating(),
                            "没敷上左眼、没蒙上：" + care);
                    expect(context, patient.held(Remedy.EYE_OINTMENT) == 1, "应当扣一份明目膏");
                    expect(context, patient.player.getInventory().getItem(BAG_SLOT).isEmpty(), "蒙眼布还在物品栏里");
                    patient.player.releaseUsingItem();
                    context.runAfterDelay(STILL_BLIND_TICKS, () -> {
                        expect(context, patient.eyeHp(EyeCovers.LEFT_EYE) == 0
                                && patient.player.hasEffect(MobEffects.BLINDNESS), "还没起效就看得见了");
                        context.runAfterDelay(ONSET_LEFT_TICKS, () -> {
                            expect(context, patient.eyeHp(EyeCovers.LEFT_EYE) > 0, "起效以后没回血");
                            expect(context, patient.eyeHp(EyeCovers.RIGHT_EYE) == 0, "没敷药的那只也回血了");
                            expect(context, !patient.player.hasEffect(MobEffects.BLINDNESS), "一只眼好了些，还在失明");
                            end(context, patient);
                        });
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void needsAnInjuredEyeAndACover(GameTestHelper context) {
        ready(context, patient -> {
            carry(patient, "blindfold");
            refused(context, patient, "meridian_medical.message.no_eye_wound");
            patient.player.getInventory().setItem(BAG_SLOT, ItemStack.EMPTY);
            patient.hurtEye(EyeCovers.LEFT_EYE, 1);
            refused(context, patient, "meridian_medical.message.need_eye_cover");
            carry(patient, "eyepatch_right");
            refused(context, patient, "meridian_medical.message.need_eye_cover");
            end(context, patient);
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takingTheCoverOffEarlyVoidsTheOintment(GameTestHelper context) {
        ready(context, patient -> {
            patient.hurtEye(EyeCovers.LEFT_EYE, EYE_HP);
            carry(patient, "eyepatch_left");
            patient.use(Remedy.EYE_OINTMENT, 1);
            context.runAfterDelay(SALVED_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).treatingEyes(), "没敷上");
                var storage = (PlayerStorage) patient.player;
                storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWornWearables().build());
                context.runAfterDelay(2, () -> {
                    expect(context, !MedicalCare.stateOf(patient.player).treatingEyes(), "提前摘了药还在起效");
                    expect(context, carries(patient, "eyepatch_left"), "摘下的眼罩没退回");
                    expect(context, patient.lastOverlay().equals("meridian_medical.message.take_off.early.eye"),
                            "没提示药效作废：" + patient.lastOverlay());
                    // 起算时刻挪到很早以前，药效要是没作废，下一秒就会回血。
                    CareState off = MedicalCare.stateOf(patient.player);
                    MedicalCare.putState(patient.player, new CareState(off.dressed(), off.setting(), off.worn(),
                            off.tied(), off.slung(), Map.of(EyeCovers.LEFT_EYE, new CareState.EyeCare(0, false,
                            off.eyes().get(EyeCovers.LEFT_EYE).smearUntil())), off.eyeCover()));
                    context.runAfterDelay(SETTLED_TICKS, () -> {
                        expect(context, patient.eyeHp(EyeCovers.LEFT_EYE) == 0, "作废以后还在回血");
                        end(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void swapsAPatchThatDoesNotFitAndHealsFully(GameTestHelper context) {
        // 戴着右眼的眼罩、伤了左眼：换上包里的蒙眼布，右眼罩退回；到时养满，随时能摘。
        ready(context, patient -> {
            try {
                InventoryAccess.wear(patient.player, WearableItems.create(EyeCovers.item("eyepatch_right")), "eyes");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            patient.hurtEye(EyeCovers.LEFT_EYE, 2);
            carry(patient, "blindfold");
            patient.use(Remedy.EYE_OINTMENT, 1);
            context.runAfterDelay(SALVED_TICKS, () -> {
                CareState care = MedicalCare.stateOf(patient.player);
                expect(context, care.eyeCover().equals("blindfold"), "没换成蒙眼布：" + care);
                expect(context, carries(patient, "eyepatch_right") && !carries(patient, "blindfold"),
                        "换下的眼罩没退回，或蒙眼布没用掉");
                // 养满要很久：把起算时刻往前挪一整程，下一秒就该回满。
                long now = patient.player.level().getGameTime();
                MedicalCare.putState(patient.player, care.payEye(EyeCovers.LEFT_EYE,
                        now - MedicalMod.config().eye().healTicks(), false));
                context.runAfterDelay(SETTLED_TICKS, () -> {
                    expect(context, patient.eyeHp(EyeCovers.LEFT_EYE) == EYE_HP, "没养满："
                            + patient.eyeHp(EyeCovers.LEFT_EYE));
                    CareState healed = MedicalCare.stateOf(patient.player);
                    expect(context, !healed.treatingEyes() && healed.items().getFirst().removable(0),
                            "养好了还不能随便摘：" + healed);
                    end(context, patient);
                });
            });
        });
    }

    private static void refused(GameTestHelper context, MedicalTestPlayer patient, String message) {
        patient.use(Remedy.EYE_OINTMENT, 1);
        expect(context, !patient.player.isUsingItem(), "不该能敷：" + message);
        expect(context, patient.held(Remedy.EYE_OINTMENT) == 1, "没敷上却扣了药");
        expect(context, patient.lastOverlay().equals(message), "提示不对：" + patient.lastOverlay());
    }

    private static void carry(MedicalTestPlayer patient, String cover) {
        patient.player.getInventory().setItem(BAG_SLOT, WearableItems.create(EyeCovers.item(cover)));
    }

    private static boolean carries(MedicalTestPlayer patient, String cover) {
        var inventory = patient.player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var type = WearableItems.definition(inventory.getItem(slot));
            if (type != null && type.id().equals(EyeCovers.item(cover))) {
                return true;
            }
        }
        return false;
    }

    private static void ready(GameTestHelper context, Consumer<MedicalTestPlayer> check) {
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> check.accept(patient));
    }

    private static void end(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
