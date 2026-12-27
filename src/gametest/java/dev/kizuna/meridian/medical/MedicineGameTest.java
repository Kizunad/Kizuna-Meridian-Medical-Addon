package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.meridian.human.fabric.BodyAppearance;
import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/** 内服的药对症才吃、吃了就解；膏药贴上看得见；敷过金疮药的那处外面还能缠绷带。 */
public final class MedicineGameTest {
    private static final int TIMEOUT = 600;
    private static final String POISON = "meridian_technique:poison";
    private static final String INTERNAL = "meridian_technique:internal_injury";
    private static final long LONG_MILLIS = 60_000;
    /** 服药 1.6 秒，多等几刻。 */
    private static final int TAKEN_TICKS = 40;
    private static final int DRESSED_TICKS = 110;
    /** 盖住哪些部位每秒算一次。 */
    private static final int COVER_TICKS = 25;
    /** 大腿 25：打得穿，溢出的不至于当场死人。 */
    private static final double OVERKILL = 32;
    private static final double VOID_SHARE = 0.2;
    private static final int VOID_TRIALS = 8;
    /** 每半秒一下，十下是五秒。 */
    private static final int VOID_LIMIT = 10;
    private static final double VOID_DEPTH = 1;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);

    @GameTest(maxTicks = TIMEOUT)
    public void antidoteCuresTechniquePoisonAndSpendsOne(GameTestHelper context) {
        // 中了毒爪那种毒：解毒散服下就解，扣一包；再吃，没有症状，不让吃、不扣。
        ready(context, patient -> {
            poison(patient.player);
            take(patient, Medicine.ANTIDOTE_POWDER, 2);
            expect(context, patient.player.isUsingItem(), "中着毒，解毒散应当能服");
            context.runAfterDelay(TAKEN_TICKS, () -> {
                expect(context, !has(patient.player, POISON), "服了解毒散毒还在");
                expect(context, patient.player.getMainHandItem().getCount() == 1, "应当扣一包解毒散");
                patient.useAgain();
                expect(context, !patient.player.isUsingItem(), "毒解了还能接着吃");
                expect(context, patient.lastOverlay().equals("meridian_medical.message.no_symptom"),
                        "没提示没有症状：" + patient.lastOverlay());
                end(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void snakebiteTonicOnlyWorksOnVenom(GameTestHelper context) {
        // 蛇药：功法的毒吃不了；虫蛇咬的（原版中毒）服下就解。
        ready(context, patient -> {
            poison(patient.player);
            take(patient, Medicine.SNAKEBITE_TONIC, 1);
            expect(context, !patient.player.isUsingItem(), "蛇药不该治功法的毒");
            patient.player.addEffect(new MobEffectInstance(MobEffects.POISON, TIMEOUT));
            take(patient, Medicine.SNAKEBITE_TONIC, 1);
            expect(context, patient.player.isUsingItem(), "被虫蛇咬了，蛇药应当能服");
            context.runAfterDelay(TAKEN_TICKS, () -> {
                expect(context, !patient.player.hasEffect(MobEffects.POISON), "服了蛇药咬伤的毒还在");
                expect(context, has(patient.player, POISON), "蛇药把功法的毒也解了");
                end(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void stasisPillHealsInternalInjury(GameTestHelper context) {
        ready(context, patient -> {
            TechniqueAfflictions.apply(patient.player, status(INTERNAL).build(), 1);
            expect(context, has(patient.player, INTERNAL), "没挂上内伤");
            take(patient, Medicine.ANTIDOTE_POWDER, 1);
            expect(context, !patient.player.isUsingItem(), "解毒散不该治内伤");
            take(patient, Medicine.STASIS_PILL, 1);
            context.runAfterDelay(TAKEN_TICKS, () -> {
                expect(context, !has(patient.player, INTERNAL), "服了化瘀丸内伤还在");
                end(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void bandageGoesOverSalveAndCoversTheWound(GameTestHelper context) {
        // 前臂挨一下：抹金疮药，旁人看不出包着；外面缠上绷带，才看得出包着。
        ready(context, patient -> {
            patient.hit("left_forearm", 4);
            patient.use(Remedy.WOUND_SALVE, 1);
            context.runAfterDelay(DRESSED_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).dressed().get("left_forearm").salved(),
                        "没记下抹着金疮药");
                expect(context, cover(patient) == BodyAppearance.Cover.NONE, "抹药不该算包着");
                patient.use(Remedy.BANDAGE, 1);
                expect(context, patient.player.isUsingItem(), "抹过金疮药的那处应当还能缠绷带");
                context.runAfterDelay(DRESSED_TICKS, () -> {
                    expect(context, MedicalCare.stateOf(patient.player).worn("left_forearm", false).isPresent(),
                            "绷带没缠上");
                    expect(context, cover(patient) == BodyAppearance.Cover.DRESSED, "缠了绷带应当看得出包着");
                    end(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void plasterIsWornAndShows(GameTestHelper context) {
        ready(context, patient -> {
            patient.hit("left_forearm", 4);
            patient.use(Remedy.PLASTER, 1);
            context.runAfterDelay(DRESSED_TICKS, () -> {
                CareState.Worn worn = MedicalCare.stateOf(patient.player).worn("left_forearm", false).orElseThrow();
                expect(context, worn.remedy() == Remedy.PLASTER, "贴上的不是膏药：" + worn);
                expect(context, cover(patient) == BodyAppearance.Cover.DRESSED, "贴了膏药应当看得出");
                context.runAfterDelay(2, () -> {
                    expect(context, MedicalCare.stateOf(patient.player).worn("left_forearm", false).isPresent(),
                            "身上没有膏药这件穿戴物，被当成自己揭了");
                    end(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void lodgedArrowIsPulledFirstWithoutSpendingTheDressing(GameTestHelper context) {
        // 身上插着箭：手里拿绷带，先把箭拔了，绷带一卷不少；箭没了再用，才缠上、才扣。
        ready(context, patient -> {
            shoot(patient.player);
            expect(context, HumanWoundHost.of(patient.player).lodged().size() == 1, "箭没留在身上");
            patient.use(Remedy.BANDAGE, 2);
            context.runAfterDelay(DRESSED_TICKS, () -> {
                expect(context, HumanWoundHost.of(patient.player).lodged().isEmpty(), "箭没拔出来");
                expect(context, patient.player.getMainHandItem().getCount() == 2, "拔箭扣了绷带");
                expect(context, MedicalCare.stateOf(patient.player).worn().isEmpty(), "拔箭时把绷带也缠上了");
                patient.player.releaseUsingItem();
                patient.use(Remedy.BANDAGE, 2);
                context.runAfterDelay(DRESSED_TICKS, () -> {
                    expect(context, patient.player.getMainHandItem().getCount() == 1, "缠绷带没扣一卷");
                    expect(context, MedicalCare.stateOf(patient.player).worn().size() == 1, "绷带没缠上");
                    end(context, patient);
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void armourHidesThePartsItCovers(GameTestHelper context) {
        // 穿上身甲：胸口和上臂旁人看不见，前臂还看得见；脱掉就都看得见。
        ready(context, patient -> {
            var type = Identifier.parse("bs3d_gear:feng_tie_ma_bu_chen");
            try {
                InventoryAccess.wear(patient.player, WearableItems.create(type), "armor_body");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            context.runAfterDelay(COVER_TICKS, () -> {
                expect(context, BodyAppearance.cover(patient.player, "chest") == BodyAppearance.Cover.CLOTHED,
                        "穿着身甲，胸口还看得见");
                expect(context, BodyAppearance.cover(patient.player, "left_upper_arm")
                        == BodyAppearance.Cover.CLOTHED, "穿着身甲，上臂还看得见");
                expect(context, cover(patient) == BodyAppearance.Cover.NONE, "身甲不该盖住前臂");
                var storage = (PlayerStorage) patient.player;
                storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWornWearables().build());
                context.runAfterDelay(COVER_TICKS, () -> {
                    expect(context, BodyAppearance.cover(patient.player, "chest") == BodyAppearance.Cover.NONE,
                            "脱了身甲，胸口还算盖着");
                    end(context, patient);
                });
            });
        });
    }

    static void shoot(ServerPlayer player) {
        // 从背后平着飞来一箭，撞上那一刻走原版的命中。起点离身 1.2 格：再远就在场地的围墙里，箭飞不出来。
        player.setYRot(0);
        player.setYBodyRot(0);
        var arrow = new Arrow(player.level(), player.getX(), player.getY() + 1.1, player.getZ() - 1.2,
                new ItemStack(Items.ARROW), null);
        arrow.setBaseDamage(4);
        arrow.setNoGravity(true);
        arrow.setDeltaMovement(0, 0, 1.5);
        player.level().addFreshEntity(arrow);
        for (int tick = 0; tick < 5 && !arrow.isRemoved(); tick++) {
            arrow.tick();
        }
        arrow.discard();
        // 测试玩家没重力，中箭的那一推会让人一直滑，读条就被当成走动打断。
        player.setDeltaMovement(Vec3.ZERO);
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tourniquetKeepsLimbDamageOffTheTorso(GameTestHelper context) {
        // 左腿伤了，勒上止血带：整条腿使不上力；大腿挨一下打穿的重伤，别处一点血不掉。过了时限再挨，就溢出去。
        ready(context, patient -> {
            patient.hit("left_lower_leg", 6);
            patient.use(Remedy.TOURNIQUET, 1);
            expect(context, patient.player.isUsingItem(), "腿伤了，应当能勒止血带");
            context.runAfterDelay(DRESSED_TICKS, () -> {
                expect(context, MedicalCare.stateOf(patient.player).tied().keySet().equals(Set.of("left_thigh")),
                        "没勒在左大腿：" + MedicalCare.stateOf(patient.player));
                expect(context, patient.player.getMainHandItem().isEmpty(), "没扣止血带");
                double others = others(patient);
                patient.strike("left_thigh", OVERKILL);
                expect(context, patient.hp("left_thigh") == 0, "大腿没打穿");
                expect(context, others(patient) == others, "勒着止血带，伤害还是溢到了别处");
                long now = patient.player.level().getGameTime();
                MedicalCare.putState(patient.player, CareState.EMPTY.tie("left_thigh",
                        now - MedicalMod.config().tourniquet().sealTicks()));
                patient.restore("left_thigh", 2);
                patient.strike("left_thigh", OVERKILL / 2);
                expect(context, others(patient) < others, "过了时限，伤害应当照常溢出去");
                end(context, patient);
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tourniquetsDoNotKeepAnyoneAliveInTheVoid(GameTestHelper context) {
        // 掉虚空每半秒扣身体总量两成（生人仓的 VoidPace，这里照那个剂量打）。在世界底下止血带不封口，
        // 勒几条都不该死得慢：不勒、勒一条、四条全勒各打几个人，量出各挨几下。随机种子固定，每回跑出来一样。
        List<Set<String>> ties = List.of(Set.of(), Set.of("left_thigh"), Tourniquets.LIMBS.keySet());
        List<MedicalTestPlayer> people = new ArrayList<>();
        for (int index = 0; index < ties.size() * VOID_TRIALS; index++) {
            people.add(new MedicalTestPlayer(context, SPOT));
        }
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            int[] worst = new int[ties.size()];
            for (int index = 0; index < people.size(); index++) {
                int group = index / VOID_TRIALS;
                int hits = fall(people.get(index), ties.get(group), index % VOID_TRIALS);
                System.out.println("[void] 勒 " + ties.get(group).size() + " 条，挨了 " + hits + " 下");
                worst[group] = Math.max(worst[group], hits);
            }
            people.forEach(MedicalTestPlayer::close);
            for (int group = 0; group < worst.length; group++) {
                expect(context, worst[group] <= VOID_LIMIT, "勒 " + ties.get(group).size() + " 条，最多的挨了 "
                        + worst[group] + " 下虚空才死，过了五秒");
            }
            context.succeed();
        });
    }

    /** 照虚空的剂量一下一下打到死，返回挨了几下。 */
    private static int fall(MedicalTestPlayer patient, Set<String> tied, int trial) {
        ServerPlayer player = patient.player;
        CareState care = CareState.EMPTY;
        for (String root : tied) {
            care = care.tie(root, player.level().getGameTime());
        }
        MedicalCare.putState(player, care);
        double total = CareTargets.maxima(patient.body()).values().stream().mapToDouble(Double::doubleValue).sum();
        float dose = (float) VanillaDamageFabric.preferences().vanillaHp(total * VOID_SHARE);
        player.getRandom().setSeed(trial * MedicalTestPlayer.SEED_STEP);
        player.setPos(player.getX(), player.level().getMinY() - VOID_DEPTH, player.getZ());
        int hits = 0;
        while (player.isAlive() && hits < 2 * VOID_LIMIT) {
            player.invulnerableTime = 0;
            player.hurtServer(player.level(), player.damageSources().fellOutOfWorld(), dose);
            hits++;
        }
        return hits;
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tourniquetLeftOnTooLongStarvesTheLimb(GameTestHelper context) {
        ready(context, patient -> {
            long now = patient.player.level().getGameTime();
            MedicalCare.putState(patient.player, CareState.EMPTY.tie("left_upper_arm",
                    now - MedicalMod.config().tourniquet().safeTicks()));
            double hand = patient.hp("left_hand");
            double chest = patient.hp("chest");
            context.runAfterDelay(COVER_TICKS * 2, () -> {
                expect(context, patient.hp("left_hand") < hand, "勒过了头，手没掉血");
                expect(context, patient.hp("chest") == chest, "勒过了头，胸口不该掉血");
                MedicalCare.putState(patient.player, CareState.EMPTY);
                double loosened = patient.hp("left_hand");
                context.runAfterDelay(COVER_TICKS * 2, () -> {
                    expect(context, patient.hp("left_hand") >= loosened, "松开以后手还在掉血");
                    end(context, patient);
                });
            });
        });
    }

    private static double others(MedicalTestPlayer patient) {
        return CareTargets.hp(patient.body()).entrySet().stream().filter(part -> !part.getKey().equals("left_thigh"))
                .mapToDouble(Map.Entry::getValue).sum();
    }

    private static BodyAppearance.Cover cover(MedicalTestPlayer patient) {
        return BodyAppearance.cover(patient.player, "left_forearm");
    }

    private static void take(MedicalTestPlayer patient, Medicine medicine, int count) {
        ItemStack stack = new ItemStack(MedicalItems.item(medicine), count);
        patient.player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        patient.useAgain();
    }

    private static void poison(ServerPlayer player) {
        TechniqueAfflictions.apply(player, status(POISON).setDurationMillis(LONG_MILLIS).build(), 1);
    }

    private static TargetStatus.Builder status(String id) {
        return TargetStatus.newBuilder().setStatusId(id)
                .setStrength(Quantity.newBuilder().setValue(1).setUnit(Unit.RATIO));
    }

    private static boolean has(ServerPlayer player, String id) {
        return player.hasEffect(BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(id)).orElseThrow());
    }

    private static void ready(GameTestHelper context, java.util.function.Consumer<MedicalTestPlayer> check) {
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> check.accept(patient));
    }

    private static void end(GameTestHelper context, MedicalTestPlayer patient) {
        patient.close();
        context.succeed();
    }
}
