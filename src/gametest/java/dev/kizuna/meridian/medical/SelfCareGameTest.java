package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.api.NpcEquipment;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;

import java.util.ArrayList;
import java.util.List;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/** 生物用自己包里的东西治伤：真掠夺者（类人附属给的人体），规矩和玩家一样。 */
public final class SelfCareGameTest {
    private static final int TIMEOUT = 900;
    private static final int BODY_TICKS = 20;
    /** 手最慢时绷带读条 7.5 秒，夹板 10 秒。 */
    private static final int LONGEST_USE = 210;
    private static final int REGEN_WATCH = 200;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final BlockPos OTHER = new BlockPos(5, 2, 5);

    @GameTest(maxTicks = TIMEOUT)
    public void bandagesTheWorstWoundWithOneFromThePackAndMends(GameTestHelper context) {
        // 胸、右大腿都伤了，胸重：包里两卷绷带，读满少一卷，胸上记着、身上看得见，接着慢慢回血。
        Patient hurt = new Patient(context, SPOT, new ItemStack(MedicalItems.item(Remedy.BANDAGE), 2));
        // 对照：一样的伤，没治，不回血。
        Patient left = new Patient(context, OTHER);
        context.runAfterDelay(BODY_TICKS, () -> {
            for (Patient patient : List.of(hurt, left)) {
                patient.hit("chest", 20);
                patient.hit("right_thigh", 5);
            }
            expect(context, SelfCare.begin(hurt.mob, hurt.pack), "有伤有绷带，应当开始治");
            expect(context, hurt.pack.count() == 2, "刚开始不该扣");
            expect(context, !SelfCare.begin(left.mob, left.pack), "包里没东西，不该开始治");
            context.runAfterDelay(LONGEST_USE, () -> {
                expect(context, hurt.pack.count() == 1, "读满应当少一卷：" + hurt.pack.count());
                expect(context, MedicalCare.stateOf(hurt.mob).worn("chest", false).isPresent(),
                        "绷带应当缠在伤得最重的胸上：" + MedicalCare.stateOf(hurt.mob));
                expect(context, NpcEquipment.worn(hurt.mob).stream()
                        .anyMatch(piece -> piece.layers().contains("kizuna_medical:wrap/chest")), "身上应当看得见绷带");
                double before = hurt.hp("chest");
                double untreated = left.hp("chest");
                context.runAfterDelay(REGEN_WATCH, () -> {
                    expect(context, hurt.hp("chest") > before, "包扎以后应当回血");
                    expect(context, left.hp("chest") == untreated, "没治的不该自己回血");
                    context.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void beingHitStopsTheHandsAndWastesNothing(GameTestHelper context) {
        Patient patient = new Patient(context, SPOT, new ItemStack(MedicalItems.item(Remedy.BANDAGE), 1));
        context.runAfterDelay(BODY_TICKS, () -> {
            patient.hit("chest", 15);
            expect(context, SelfCare.begin(patient.mob, patient.pack), "应当开始治");
            context.runAfterDelay(10, () -> {
                patient.hit("left_thigh", 1);
                expect(context, !SelfCare.treating(patient.mob), "挨打应当停手");
                context.runAfterDelay(LONGEST_USE, () -> {
                    expect(context, patient.pack.count() == 1, "打断不该扣绷带");
                    expect(context, MedicalCare.stateOf(patient.mob).isEmpty(), "打断不该包上");
                    context.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void splintsABrokenLegBeforeAnythingElse(GameTestHelper context) {
        Patient patient = new Patient(context, SPOT, new ItemStack(MedicalItems.item(Remedy.BANDAGE), 1),
                new ItemStack(MedicalItems.item(Remedy.SPLINT), 1));
        context.runAfterDelay(BODY_TICKS, () -> {
            patient.hit("chest", 15);
            patient.hit("left_lower_leg", patient.hp("left_lower_leg"));
            expect(context, SelfCare.begin(patient.mob, patient.pack), "断了腿、包里有夹板，应当开始治");
            context.runAfterDelay(LONGEST_USE, () -> {
                expect(context, MedicalCare.stateOf(patient.mob).setting().containsKey("left_lower_leg"),
                        "应当先给断腿上夹板：" + MedicalCare.stateOf(patient.mob));
                expect(context, patient.hp("left_lower_leg") > 0, "上了夹板应当拉回一点");
                expect(context, patient.pack.count() == 1, "只少一副夹板");
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void eatsOnlyWhenHungryAndNeverSpoiledFood(GameTestHelper context) {
        Patient patient = new Patient(context, SPOT, new ItemStack(Items.ROTTEN_FLESH, 1), new ItemStack(Items.BREAD, 1));
        context.runAfterDelay(BODY_TICKS, () -> {
            patient.hit("chest", 15);
            expect(context, !SelfCare.canTreat(patient.mob, patient.pack), "刚吃饱，不该吃");
            patient.mob.setAttached(SelfCare.STOMACH, new Stomach(10, 0, 0, false));
            expect(context, SelfCare.begin(patient.mob, patient.pack), "饿了应当吃面包");
            context.runAfterDelay(LONGEST_USE, () -> {
                expect(context, SelfCare.stomach(patient.mob).food() == 15, "面包加五点：" + SelfCare.stomach(patient.mob));
                expect(context, patient.pack.stacks.getFirst().is(Items.ROTTEN_FLESH)
                        && patient.pack.count() == 1, "吃的应当是面包，不是腐肉");
                expect(context, !SelfCare.canTreat(patient.mob, patient.pack), "只剩腐肉，不吃");
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void takesTheMedicineThatMatchesTheVenomFirst(GameTestHelper context) {
        // 中着毒、胸上又有伤：先服解毒散，手里画着药；没中毒的那个带着同样的药，不服，直接包扎。
        ItemStack powder = new ItemStack(MedicalItems.item(Medicine.ANTIDOTE_POWDER), 1);
        Patient poisoned = new Patient(context, SPOT, new ItemStack(MedicalItems.item(Remedy.BANDAGE), 1), powder.copy());
        Patient clean = new Patient(context, OTHER, new ItemStack(MedicalItems.item(Remedy.BANDAGE), 1), powder.copy());
        context.runAfterDelay(BODY_TICKS, () -> {
            poisoned.hit("chest", 15);
            clean.hit("chest", 15);
            poisoned.mob.addEffect(new MobEffectInstance(MobEffects.POISON, TIMEOUT));
            expect(context, SelfCare.begin(poisoned.mob, poisoned.pack), "中了毒、包里有解毒散，应当服药");
            Handling hands = poisoned.mob.getAttached(Handling.TYPE);
            expect(context, hands == null || hands.item().equals("meridian_medical:antidote_powder"),
                    "手里画的应当是解毒散：" + hands);
            expect(context, SelfCare.begin(clean.mob, clean.pack), "没中毒的应当包扎");
            context.runAfterDelay(LONGEST_USE, () -> {
                expect(context, !poisoned.mob.hasEffect(MobEffects.POISON), "服完毒应当解了");
                expect(context, poisoned.pack.stacks.getLast().isEmpty() && poisoned.pack.count() == 1, "应当只少一包药");
                expect(context, poisoned.mob.getAttached(Handling.TYPE) == null, "服完手里还画着东西");
                expect(context, clean.pack.stacks.getLast().getCount() == 1 && clean.pack.count() == 1,
                        "没中毒的不该服药，该用掉绷带");
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void drinksAHealingPotionButNotAHarmfulOne(GameTestHelper context) {
        Patient good = new Patient(context, SPOT, PotionContents.createItemStack(Items.POTION, Potions.HARMING),
                PotionContents.createItemStack(Items.POTION, Potions.HEALING));
        Patient bad = new Patient(context, OTHER, PotionContents.createItemStack(Items.POTION, Potions.HARMING),
                PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HEALING));
        context.runAfterDelay(BODY_TICKS, () -> {
            good.hit("chest", 15);
            bad.hit("chest", 15);
            double before = good.hp("chest");
            expect(context, !SelfCare.canTreat(bad.mob, bad.pack), "伤害药水、喷溅药水不该喝");
            expect(context, SelfCare.begin(good.mob, good.pack), "带着治疗药水，应当喝");
            context.runAfterDelay(LONGEST_USE, () -> {
                expect(context, good.pack.stacks.getFirst().getCount() == 1 && good.pack.stacks.getLast().isEmpty(),
                        "喝掉的应当是治疗药水");
                expect(context, good.hp("chest") > before, "喝完应当回血");
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void aNearlyBrokenChestIsBadlyHurtThoughTheTotalIsHigh(GameTestHelper context) {
        Patient patient = new Patient(context, SPOT);
        Patient limb = new Patient(context, OTHER);
        context.runAfterDelay(BODY_TICKS, () -> {
            patient.hit("chest", 5);
            limb.hit("left_thigh", 5);
            expect(context, !SelfCare.badlyHurt(patient.mob, 0.5), "胸口擦破点皮不算伤重");
            expect(context, !SelfCare.badlyHurt(limb.mob, 0.5), "腿上擦破点皮不算伤重");
            for (int blow = 0; blow < 4; blow++) {
                patient.hit("chest", 5);
            }
            expect(context, patient.mob.isAlive() && SelfCare.badlyHurt(patient.mob, 0.5),
                    "胸口剩不到一半应当算伤重：" + patient.hp("chest"));
            limb.hit("left_thigh", limb.hp("left_thigh"));
            expect(context, SelfCare.badlyHurt(limb.mob, 0.5), "断了腿应当算伤重");
            context.succeed();
        });
    }

    /** 站着不动的掠夺者和它的包。 */
    private static final class Patient {
        private final Mob mob;
        private final Bag pack;

        private Patient(GameTestHelper context, BlockPos spot, ItemStack... carried) {
            mob = context.spawn(EntityTypes.PILLAGER, spot);
            mob.setNoAi(true);
            mob.setNoGravity(true);
            mob.setPersistenceRequired();
            pack = new Bag(carried);
        }

        private void hit(String partId, double hp) {
            VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(mob,
                    mob.level().damageSources().generic(), partId, hp)).orElseThrow();
        }

        private double hp(String partId) {
            return CareTargets.hp(MedicalBody.inspect(mob).orElseThrow().body()).get(partId);
        }
    }

    private static final class Bag implements SelfCare.Pack {
        private final List<ItemStack> stacks = new ArrayList<>();

        private Bag(ItemStack... carried) {
            stacks.addAll(List.of(carried));
        }

        private int count() {
            return stacks.stream().mapToInt(ItemStack::getCount).sum();
        }

        @Override
        public int size() {
            return stacks.size();
        }

        @Override
        public ItemStack peek(int slot) {
            return stacks.get(slot).copy();
        }

        @Override
        public void takeOne(int slot) {
            stacks.get(slot).shrink(1);
        }
    }
}
