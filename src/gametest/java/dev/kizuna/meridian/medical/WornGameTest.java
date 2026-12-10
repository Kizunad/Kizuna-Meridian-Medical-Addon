package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.MoveRequest;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Wearable;
import dev.kizuna.backpack3d.server.PlayerAccount;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.backpack3d.service.ContainerTree;
import dev.kizuna.backpack3d.service.TransferService;
import dev.kizuna.meridian.healing.fabric.HealingTreatments;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/**
 * 身上缠着、绑着的东西是 BS3D 的穿戴物：读满以后穿到身上，BS3D 的「脱掉」列表带着提前取下的提示和时刻；
 * 玩家从列表取下以后照取下结算（没到时候的包扎回血作废、夹板打回断；到时候的照算）；
 * 夹板绑不到穿着甲的那一段上，读条不开始也不扣东西；取下的夹板、布条、绷带都消耗掉，不回背包。
 * 存档、换维度都还在，死了不带走。
 */
public final class WornGameTest {
    private static final int TIMEOUT = 900;
    private static final int SETTLE_TICKS = 3;
    private static final int SECOND_TICKS = 25;
    /** 前臂伤了一半，手慢到四分之三：3 秒的绷带读 4 秒；腿伤不影响手，夹板照旧 4 秒。都多等几 tick 让结算落地。 */
    private static final int BANDAGE_USE_TICKS = 85;
    private static final int SPLINT_USE_TICKS = 85;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final String FOREARM = "right_forearm";
    private static final String SHIN = "left_lower_leg";
    private static final String THIGH = "left_thigh";
    private static final double SHIN_MAX = 18;
    private static final double THIGH_MAX = 25;
    private static final double FOREARM_HIT = 6;
    private static final boolean DRESSING = false;
    private static final boolean SPLINT = true;

    @GameTest(maxTicks = TIMEOUT)
    public void bandageGoesOnTheBodyAndComesOffFromTheBackpack(GameTestHelper context) {
        // 右前臂（12）挨 6，缠绷带：BS3D 身上多一件右前臂绷带，列表提示到可取时刻为止；到时候取下：
        // 绷带没了、不回背包，回血加成照算到期。
        expect(context, MedicalCare.CARE.isSynced(), "外治状态要同步给看得见的客户端");
        expect(context, !MedicalCare.CARE.copyOnDeath(), "死了不该把身上的包扎带到重生以后");
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(FOREARM, FOREARM_HIT);
            patient.use(Remedy.BANDAGE, 1);
            long started = context.getLevel().getGameTime();
            context.runAfterDelay(BANDAGE_USE_TICKS, () -> {
                Optional<CareState.Worn> worn = MedicalCare.stateOf(patient.player).worn(FOREARM, DRESSING);
                expect(context, worn.isPresent() && worn.get().remedy() == Remedy.BANDAGE, "前臂上应当缠着绷带");
                long locked = worn.get().removableAt() - started;
                int minimum = MedicalMod.config().wear().minTicks();
                expect(context, locked >= minimum && locked <= minimum + BANDAGE_USE_TICKS,
                        "固定期应当夹到下限 30 秒，实际 " + locked + " tick");
                Wearable listed = listed(patient, Remedy.BANDAGE, FOREARM);
                expect(context, listed.getRemovalWarning().equals("meridian_medical.worn.confirm.wrap")
                                && listed.getRemovalWarningUntil() == worn.get().removableAt(),
                        "「脱掉」列表应当提示到可取时刻为止，实际 " + listed.getRemovalWarning() + " "
                                + listed.getRemovalWarningUntil());
                makeRemovable(patient, FOREARM, Remedy.BANDAGE);
                expect(context, listed(patient, Remedy.BANDAGE, FOREARM).getRemovalWarningUntil()
                        == MedicalCare.stateOf(patient.player).worn(FOREARM, DRESSING).get().removableAt(),
                        "可取时刻改了，身上那件的提示时刻应当跟着改");
                takeOffInBackpack(patient, Remedy.BANDAGE, FOREARM);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    CareState after = MedicalCare.stateOf(patient.player);
                    expect(context, after.worn().isEmpty(), "取下以后状态里不该还有绷带");
                    expect(context, after.dressed().containsKey(FOREARM), "到期取下的绷带，回血加成应当照算到期");
                    expect(context, wornId(patient, Remedy.BANDAGE, FOREARM).isEmpty(), "身上不该还有绷带");
                    expect(context, wornStacksInInventory(patient) == 0, "绷带用掉了，不该回背包");
                    finish(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void splintIsHeldThroughSettingAndForAWhileAfter(GameTestHelper context) {
        // 左小腿（18）打断，上夹板：身上一副夹板，可取时刻就是接骨期满。
        // 接骨期满（挪到现在）：按那时缺的 HP（18 - 1.8 = 16.2）× 15 秒再固定 243 秒，身上那件的提示跟着延；到时间取下，夹板回背包。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(SHIN, SHIN_MAX);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                    CareState state = MedicalCare.stateOf(patient.player);
                    Optional<CareState.Worn> splint = state.worn(SHIN, SPLINT);
                    expect(context, splint.isPresent(), "小腿上应当绑着夹板");
                    expect(context, splint.get().removableAt() == state.setting().get(SHIN),
                            "接骨中夹板的可取时刻应当是接骨期满");
                    expect(context, listed(patient, Remedy.SPLINT, SHIN).getRemovalWarning()
                            .equals("meridian_medical.worn.confirm.splint"), "夹板的提示应当是拆夹板那一句");
                    expect(context, HealingTreatments.suspended(patient.player, patient.body(), SHIN),
                            "接骨中的小腿应当停了自愈（Human 睡醒那一笔读这个）");
                    expect(context, !HealingTreatments.suspended(patient.player, patient.body(), FOREARM),
                            "别处不该停自愈");
                    long now = context.getLevel().getGameTime();
                    // 接骨中不自愈，期满那一刻的 HP 就是现在的 HP；期满后小腿开始回血，所以要在这里记下。
                    double hpWhenSet = patient.hp(SHIN);
                    MedicalCare.putState(patient.player, state.set(SHIN, now));
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        CareState set = MedicalCare.stateOf(patient.player);
                        expect(context, set.setting().isEmpty(), "期满应当撤掉接骨中");
                        Optional<CareState.Worn> held = set.worn(SHIN, SPLINT);
                        long expected = MedicalMod.config().wear().splintTicks(SHIN_MAX - hpWhenSet);
                        long left = held.map(CareState.Worn::removableAt).orElse(0L)
                                - context.getLevel().getGameTime();
                        expect(context, held.isPresent() && left > expected - SECOND_TICKS && left <= expected,
                                "接上以后夹板应当再固定 " + expected + " tick，实际还剩 " + left);
                        expect(context, listed(patient, Remedy.SPLINT, SHIN).getRemovalWarningUntil()
                                == held.get().removableAt(), "身上那件的提示应当延到新的可取时刻");
                        makeRemovable(patient, SHIN, Remedy.SPLINT);
                        double hpBefore = patient.hp(SHIN);
                        takeOffInBackpack(patient, Remedy.SPLINT, SHIN);
                        context.runAfterDelay(SETTLE_TICKS, () -> {
                            expect(context, MedicalCare.stateOf(patient.player).worn().isEmpty(), "取下以后不该还有夹板");
                            expect(context, patient.hp(SHIN) >= hpBefore, "到时候拆夹板不该打回断");
                            expectSplintConsumed(context, patient);
                            finish(context, patient);
                        });
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void bandageTakenOffEarlyLosesItsHealing(GameTestHelper context) {
        // 右前臂挨 6，缠绷带；固定期没到，玩家在列表里认了提示照取：绷带没了，这一处的回血加成作废。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(FOREARM, FOREARM_HIT);
            patient.use(Remedy.BANDAGE, 1);
            context.runAfterDelay(BANDAGE_USE_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).dressed().containsKey(FOREARM),
                        "缠上绷带应当有回血加成");
                takeOffInBackpack(patient, Remedy.BANDAGE, FOREARM);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    CareState after = MedicalCare.stateOf(patient.player);
                    expect(context, after.worn().isEmpty(), "提前取下以后身上不该还有绷带");
                    expect(context, !after.dressed().containsKey(FOREARM), "提前取下的绷带，回血加成应当作废");
                    finish(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void splintTakenOffEarlyBreaksTheBoneAgain(GameTestHelper context) {
        // 左小腿打断、上夹板，接骨中玩家在列表里拆掉：接骨中作废，夹板没了，小腿打回零（断）。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(SHIN, SHIN_MAX);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                    expect(context, patient.hp(SHIN) > 0, "上了夹板小腿应当拉回一部分 HP");
                    takeOffInBackpack(patient, Remedy.SPLINT, SHIN);
                    context.runAfterDelay(SETTLE_TICKS, () -> {
                        CareState after = MedicalCare.stateOf(patient.player);
                        expect(context, after.worn().isEmpty(), "拆下以后不该还有夹板");
                        expect(context, after.setting().isEmpty(), "提前拆夹板应当作废接骨中");
                        expectSplintConsumed(context, patient);
                        expect(context, patient.hp(SHIN) == 0, "提前拆夹板，小腿应当打回断，实际 HP " + patient.hp(SHIN));
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void rebrokenLimbLetsTheSplintComeOffAtOnce(GameTestHelper context) {
        // 左大腿上了夹板，挨一拳（3）又断：接骨中作废，夹板白绑了，身上那件不再提示，随时能取下重上。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(THIGH, THIGH_MAX);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                    patient.hit(THIGH, 3);
                    context.runAfterDelay(SECOND_TICKS, () -> {
                        expect(context, MedicalCare.stateOf(patient.player).setting().isEmpty(), "又断了应当作废接骨中");
                        expect(context, listed(patient, Remedy.SPLINT, THIGH).getRemovalWarningUntil()
                                <= context.getLevel().getGameTime(), "又断了的夹板不该再提示");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void splintWillNotGoOverLegArmor(GameTestHelper context) {
        // 穿着原版铁护腿，左小腿断了上夹板：读条不开始、夹板不扣；脱了护腿再上就行。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit(SHIN, SHIN_MAX);
            patient.player.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
            context.runAfterDelay(SETTLE_TICKS, () -> {
                patient.use(Remedy.SPLINT, 1);
                context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                    expect(context, MedicalCare.stateOf(patient.player).worn().isEmpty(), "穿着护腿不该绑上夹板");
                    expect(context, patient.player.getInventory().countItem(MedicalItems.item(Remedy.SPLINT)) == 1,
                            "没绑上的夹板不该扣掉");
                    patient.player.setItemSlot(EquipmentSlot.LEGS, ItemStack.EMPTY);
                    patient.use(Remedy.SPLINT, 1);
                    context.runAfterDelay(SPLINT_USE_TICKS, () -> {
                        expect(context, MedicalCare.stateOf(patient.player).worn(SHIN, SPLINT).isPresent(),
                                "脱了护腿应当绑得上夹板");
                        expect(context, wornId(patient, Remedy.SPLINT, SHIN).isPresent(), "身上应当多一副夹板");
                        finish(context, patient);
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void wornItemsSurviveSavingAndChangingDimension(GameTestHelper context) {
        // 存档：一个身上缠着绷带、绑着夹板的生物写进存档再读回来，两件都在、时刻不变。
        // 换维度：玩家缠着绷带去下界再回来，绷带还在。
        ServerLevel level = context.getLevel();
        long now = level.getGameTime();
        CareState worn = CareState.EMPTY.wear(SHIN, Remedy.SPLINT, now + SECOND_TICKS)
                .wear(FOREARM, Remedy.BANDAGE, now + SETTLE_TICKS);
        Zombie saved = context.spawn(EntityTypes.ZOMBIE, SPOT);
        MedicalCare.putState(saved, worn);
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        saved.saveWithoutId(output);
        Zombie loaded = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.LOAD);
        loaded.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), output.buildResult()));
        expect(context, MedicalCare.stateOf(loaded).worn().equals(worn.worn()), "读档以后身上的东西应当原样还在");
        saved.discard();
        MedicalTestPlayer traveller = new MedicalTestPlayer(context, SPOT);
        MedicalCare.putState(traveller.player, worn);
        Vec3 home = traveller.player.position();
        ServerLevel nether = level.getServer().getLevel(Level.NETHER);
        traveller.player.teleport(new TeleportTransition(nether, Vec3.ZERO, Vec3.ZERO, 0, 0,
                TeleportTransition.DO_NOTHING));
        context.runAfterDelay(SETTLE_TICKS, () -> {
            expect(context, traveller.player.level() == nether, "玩家应当到了下界");
            expect(context, MedicalCare.stateOf(traveller.player).worn().equals(worn.worn()), "换了维度身上的东西应当还在");
            traveller.player.teleport(new TeleportTransition(level, home, Vec3.ZERO, 0, 0,
                    TeleportTransition.DO_NOTHING));
            context.runAfterDelay(SETTLE_TICKS, () -> finish(context, traveller));
        });
    }

    /** BS3D 身上这一种、这一处的那件的实例 ID。 */
    private static Optional<String> wornId(MedicalTestPlayer patient, Remedy remedy, String partId) {
        var type = MedicalWear.type(remedy, partId);
        for (var worn : ((PlayerStorage) patient.player).bs3d$getInventory().getWornWearablesList()) {
            var stack = StackCodec.decode(worn.getStackNbt(), patient.player.registryAccess());
            var definition = WearableItems.definition(stack);
            if (definition != null && definition.id().equals(type)) {
                return Optional.of(worn.getId());
            }
        }
        return Optional.empty();
    }

    /** 本人快照里「脱掉」列表读的那一条。 */
    private static Wearable listed(MedicalTestPlayer patient, Remedy remedy, String partId) {
        String id = wornId(patient, remedy, partId).orElseThrow(() -> new AssertionError("身上没有 " + remedy + " " + partId));
        var account = new PlayerAccount(patient.player);
        return new ContainerTree(patient.player.registryAccess(), account.data(), account.inventory()).wearables().stream()
                .filter(worn -> worn.getId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("快照里没有这一件"));
    }

    /** 照 BS3D「脱掉」列表发的那一笔：取回原版背包。 */
    private static void takeOffInBackpack(MedicalTestPlayer patient, Remedy remedy, String partId) {
        var account = new PlayerAccount(patient.player);
        var request = MoveRequest.newBuilder()
                .setOperation(UUID.randomUUID().toString())
                .setRevision(account.data().getRevision())
                .setItem(wornId(patient, remedy, partId).orElseThrow())
                .setTarget(Volumes.PLAYER)
                .setAutoPlace(true)
                .build();
        try {
            new TransferService(stack -> VolumeServer.RULES.material(stack).size()).commit(account, request);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void expectSplintConsumed(GameTestHelper context, MedicalTestPlayer patient) {
        int splints = patient.player.getInventory().countItem(MedicalItems.item(Remedy.SPLINT));
        expect(context, splints == 0 && wornStacksInInventory(patient) == 0,
                "取下的夹板应当消耗掉，背包里却有 " + splints + " 件");
        expect(context, wornId(patient, Remedy.SPLINT, SHIN).isEmpty(), "取下的夹板不该还在身上");
    }

    private static long wornStacksInInventory(MedicalTestPlayer patient) {
        long count = 0;
        for (ItemStack stack : patient.player.getInventory()) {
            if (WearableItems.definition(stack) != null) {
                count++;
            }
        }
        return count;
    }

    private static void makeRemovable(MedicalTestPlayer patient, String partId, Remedy remedy) {
        long now = patient.player.level().getGameTime();
        MedicalCare.putState(patient.player, MedicalCare.stateOf(patient.player).wear(partId, remedy, now));
    }

    private static void finish(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
