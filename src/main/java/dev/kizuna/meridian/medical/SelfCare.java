package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.playeranimation.mobs.MobAnimationServer;
import dev.kizuna.playeranimation.mobs.MobClipIndex;
import dev.kizuna.playeranimation.mobs.MobIdlePoses;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.illager.AbstractIllager;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 生物用自己包里的东西给自己治伤，规矩和玩家一样：中了毒、受了内伤先服对症的药，断骨先上夹板，其余先治最重的一处，
 * 没有外治物了才喝治疗药水；读条按自己的手速，走动、挨打就断，
 * 断了不扣东西，读满才少一件。包扎只加快自然回血，自然回血按 {@link Stomach} 算，肚子空了要再吃。
 *
 * <p>什么时候治、躲到哪去由调用方定（敌对的人、同伴都走这里）；这里不认识背囊，由调用方给 {@link Pack}。
 * 只在服务端主线程调。
 */
public final class SelfCare {
    /** 自己的包：按格看、从某格拿走一件。 */
    public interface Pack {
        int size();

        /** 这一格的副本，空格给空栈。 */
        ItemStack peek(int slot);

        /** 从这一格拿走一件。 */
        void takeOne(int slot);
    }

    public static final AttachmentType<Stomach> STOMACH = AttachmentRegistry.create(MedicalMod.id("stomach"),
            builder -> builder.persistent(Stomach.CODEC));
    private static final Logger LOGGER = LoggerFactory.getLogger(MedicalMod.MOD_ID);
    /** 伤得比这轻（剩余比例）的不值得费东西。 */
    private static final double SCRATCH = 0.9;
    private static final int SECOND_TICKS = 20;
    /** 吃东西每隔这么久嚼一声。 */
    private static final int CHEW_TICKS = 4;
    private static final String ROBED = "_robed";
    /** 放低身子做的剪辑，和里面人从哪一刻到哪一刻在低处。 */
    private static final List<String> LOW = List.of("_seated", "_crouched", "_kneeling");
    private static final int DOWN_TICK = 12;
    /** 剪辑收尾前这么多刻开始起身。 */
    private static final int RISE_TICKS = 20;
    /** 放低身子时被打断：甩开手里的布，撑地起来。 */
    private static final String RISE = "medical_drop_and_rise";
    /** 掌心托着药仰头倒进嘴；第 {@link #SWALLOW_TICK} 刻药进嘴。 */
    static final String SWALLOW = "medicine_swallow";
    public static final int SWALLOW_TICK = 16;
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    /** 身上有包扎、夹板，或者正在养着的生物。 */
    private static final Set<LivingEntity> PATIENTS = new HashSet<>();

    /** 一次读条；remedy 为空就是在吃东西或服药。 */
    private record Session(LivingEntity npc, Pack pack, ItemStack item, Optional<Remedy> remedy, String partId, Vec3 origin,
                           long startedAt, int useTicks, String clip, float rate, List<Integer> beats) {
        /** 此刻正坐、蹲或跪着。 */
        private boolean low() {
            double tick = (npc.level().getGameTime() - startedAt) * rate;
            return LOW.stream().anyMatch(clip::contains) && tick >= DOWN_TICK
                    && tick < rate * useTicks - RISE_TICKS;
        }
    }

    private SelfCare() {
        // 只有静态入口。
    }

    static void register() {
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof LivingEntity npc && !(npc instanceof Player)
                    && (npc.hasAttached(MedicalCare.CARE) || npc.hasAttached(STOMACH))) {
                PATIENTS.add(npc);
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            SESSIONS.remove(entity.getUUID());
            if (entity instanceof LivingEntity npc) {
                PATIENTS.remove(npc);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            SESSIONS.clear();
            PATIENTS.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            List.copyOf(SESSIONS.values()).forEach(SelfCare::advance);
            List.copyOf(PATIENTS).forEach(SelfCare::mend);
        });
    }

    /** 此刻正在治（或在吃）。 */
    public static boolean treating(LivingEntity npc) {
        return SESSIONS.containsKey(npc.getUUID());
    }

    /** 包里有没有这会儿用得上的东西。 */
    public static boolean canTreat(LivingEntity npc, Pack pack) {
        return choose(npc, pack).isPresent();
    }

    /** 从包里挑一件，开始治一处（或吃一口）；没有伤、没有合用的东西返回 false。 */
    public static boolean begin(LivingEntity npc, Pack pack) {
        if (npc instanceof Player) {
            throw new IllegalArgumentException("玩家治伤走物品的右键，不走生物的入口");
        }
        if (treating(npc)) {
            return true;
        }
        Optional<Choice> chosen = choose(npc, pack);
        if (chosen.isEmpty()) {
            return false;
        }
        Choice choice = chosen.get();
        boolean left = npc.getMainArm() == HumanoidArm.LEFT;
        ItemStack picked = pack.peek(choice.slot());
        String clip;
        String shownItem;
        List<Integer> beats;
        int clipTicks;
        int useTicks;
        if (choice.remedy().isPresent()) {
            Remedy remedy = choice.remedy().get();
            InjuryConfig injury = HealingFabric.config().injury();
            CareMotion motion = motion(npc, remedy, choice.partId(), left);
            clip = motion.clip();
            shownItem = remedy.id();
            clipTicks = motion.ticks();
            useTicks = TreatingPace.useTicks(MedicalMod.config().useTicks(remedy), clipTicks,
                    TreatingPace.of(choice.body(), injury), MedicalMod.config().pace());
            // 放低身子做的一趟比站着长，要做完站起来才算完。
            useTicks = Math.max(useTicks, clipTicks);
            float slow = (float) useTicks / clipTicks;
            beats = motion.beats().stream().map(beat -> Math.max(1, Math.round(beat * slow))).toList();
            MedicalSounds.play(npc, MedicalCare.openingSound(remedy));
        } else {
            clip = mouthful(npc, picked);
            shownItem = BuiltInRegistries.ITEM.getKey(picked.getItem()).toString();
            useTicks = consumable(picked).consumeTicks();
            clipTicks = useTicks;
            beats = List.of();
        }
        float rate = (float) clipTicks / useTicks;
        String shown = play(npc, clip, rate);
        long now = npc.level().getGameTime();
        if (!shown.isEmpty()) {
            npc.setAttached(Handling.TYPE, new Handling(shown, clipTicks, shownItem, now, useTicks));
        }
        SESSIONS.put(npc.getUUID(), new Session(npc, pack, picked.copyWithCount(1), choice.remedy(),
                choice.partId(), npc.position(), now, useTicks, shown, rate, beats));
        return true;
    }

    /** 停手：不扣东西；正坐、蹲、跪着的甩开布撑起来。 */
    public static void stop(LivingEntity npc) {
        Session session = SESSIONS.get(npc.getUUID());
        if (session == null) {
            return;
        }
        end(session);
        if (session.low() && npc.isAlive() && !npc.isRemoved()) {
            play(npc, RISE, 1);
        }
    }

    private static void end(Session session) {
        SESSIONS.remove(session.npc().getUUID());
        session.npc().removeAttached(Handling.TYPE);
        if (!session.clip().isEmpty() && !session.npc().isRemoved()) {
            MobAnimationServer.stop(session.npc(), session.clip());
        }
    }

    /** 掉了血。包扎、上夹板一掉血就断；吃喝、服药只有被人打才断，毒发、烧伤不断，不然中了毒的永远服不完解药。 */
    static void interrupted(LivingEntity npc, boolean struck) {
        Session session = SESSIONS.get(npc.getUUID());
        if (session != null && (struck || session.remedy().isPresent())) {
            stop(npc);
        }
    }

    /** 包里有没有对得上身上症状的内服药。 */
    public static boolean canDose(LivingEntity npc, Pack pack) {
        return dose(npc, pack) >= 0;
    }

    private static int dose(LivingEntity npc, Pack pack) {
        for (int slot = 0; slot < pack.size(); slot++) {
            ItemStack stack = pack.peek(slot);
            if (stack.getItem() instanceof MedicineItem medicine && medicine.treats(npc, stack)) {
                return slot;
            }
        }
        return -1;
    }

    /**
     * 伤得重：头颈躯干有一处、或者全身合计剩不到 ratio，或者断了手脚。
     * 不能只看总血：胸口快打穿时，总血还剩八成。
     */
    public static boolean badlyHurt(LivingEntity npc, double ratio) {
        BodySnapshot body;
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(npc);
            if (bound.isEmpty()) {
                return false;
            }
            body = bound.get().body();
        } catch (MedicalBody.Unavailable paused) {
            return false;
        }
        InjuryConfig injury = HealingFabric.config().injury();
        double brokenRatio = MedicalMod.config().splint().brokenRatio();
        Map<String, Double> hp = CareTargets.hp(body);
        double left = 0;
        double whole = 0;
        for (Map.Entry<String, Double> part : CareTargets.maxima(body).entrySet()) {
            double now = hp.getOrDefault(part.getKey(), 0.0);
            boolean torso = CareTargets.region(part.getKey(), injury) == CareTargets.Region.TORSO;
            if (torso ? now < part.getValue() * ratio : CareTargets.broken(now, part.getValue(), brokenRatio)) {
                return true;
            }
            left += now;
            whole += part.getValue();
        }
        return left < whole * ratio;
    }

    /** 肚子里的食；没治过伤的按刚出生算。 */
    public static Stomach stomach(LivingEntity npc) {
        return npc.getAttachedOrElse(STOMACH, Stomach.BORN);
    }

    /** 挑中的：哪一格、是哪件外治物（空是吃的、喝的、内服的药）、治哪一处。 */
    private record Choice(int slot, Optional<Remedy> remedy, String partId, BodySnapshot body) {
    }

    private static Optional<Choice> choose(LivingEntity npc, Pack pack) {
        if (!npc.isAlive()) {
            return Optional.empty();
        }
        BodySnapshot body;
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(npc);
            if (bound.isEmpty() || bound.get().body().getVitality().getDead()) {
                return Optional.empty();
            }
            body = bound.get().body();
        } catch (MedicalBody.Unavailable paused) {
            return Optional.empty();
        }
        int dose = dose(npc, pack);
        if (dose >= 0) {
            return Optional.of(new Choice(dose, Optional.empty(), "", body));
        }
        // 夹板最先，包扎按回血倍数从大到小。
        Map<Remedy, Integer> carried = new HashMap<>();
        for (int slot = 0; slot < pack.size(); slot++) {
            if (pack.peek(slot).getItem() instanceof RemedyItem item) {
                carried.putIfAbsent(item.remedy(), slot);
            }
        }
        List<Remedy> order = carried.keySet().stream()
                .filter(remedy -> remedy.kind() == Remedy.Kind.SPLINT || remedy.kind() == Remedy.Kind.DRESSING)
                .sorted(Comparator.comparingDouble(SelfCare::worth).reversed()).toList();
        for (Remedy remedy : order) {
            Optional<String> part = CareTargets.choose(remedy, body, HealingFabric.config().injury(),
                    MedicalCare.care(npc), npc.getMainArm() == HumanoidArm.LEFT,
                    MedicalMod.config().splint().brokenRatio());
            if (part.isPresent() && worthIt(remedy, body, part.get()) && !NpcWear.blocked(npc, remedy, part.get())) {
                return Optional.of(new Choice(carried.get(remedy), Optional.of(remedy), part.get(), body));
            }
        }
        if (!hurt(body)) {
            return Optional.empty();
        }
        for (int slot = 0; slot < pack.size(); slot++) {
            if (heals(npc, pack.peek(slot))) {
                return Optional.of(new Choice(slot, Optional.empty(), "", body));
            }
        }
        if (!stomach(npc).hungry()) {
            return Optional.empty();
        }
        for (int slot = 0; slot < pack.size(); slot++) {
            ItemStack stack = pack.peek(slot);
            FoodProperties food = stack.get(DataComponents.FOOD);
            // 吃了会中毒、反胃的（腐肉、毒土豆这类带附加效果的）不碰。
            Consumable consumable = stack.get(DataComponents.CONSUMABLE);
            if (food != null && consumable != null && consumable.onConsumeEffects().isEmpty()) {
                return Optional.of(new Choice(slot, Optional.empty(), "", body));
            }
        }
        return Optional.empty();
    }

    /** 能喝的治疗、再生药水；正在再生的不接着喝，喷溅、滞留的是拿来扔的。 */
    private static boolean heals(LivingEntity npc, ItemStack stack) {
        PotionContents potion = stack.get(DataComponents.POTION_CONTENTS);
        if (potion == null || !stack.has(DataComponents.CONSUMABLE) || npc.hasEffect(MobEffects.REGENERATION)) {
            return false;
        }
        boolean good = false;
        for (MobEffectInstance effect : potion.getAllEffects()) {
            if (!effect.getEffect().value().isBeneficial()) {
                return false;
            }
            good |= effect.is(MobEffects.INSTANT_HEALTH) || effect.is(MobEffects.REGENERATION);
        }
        return good;
    }

    private static Consumable consumable(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CONSUMABLE, Consumable.builder().build());
    }

    /** 喝的放喝；药丸、药粉在托着吞和送进嘴里嚼之间随机挑；吃的放吃。左撇子由动画仓整段镜像。 */
    private static String mouthful(LivingEntity npc, ItemStack stack) {
        if (consumable(stack).animation() == ItemUseAnimation.DRINK) {
            return "drink";
        }
        return stack.getItem() instanceof MedicineItem && MobClipIndex.has(shown(npc, SWALLOW))
                && npc.getRandom().nextBoolean() ? SWALLOW : "eat";
    }

    private static double worth(Remedy remedy) {
        return remedy.kind() == Remedy.Kind.SPLINT ? Double.MAX_VALUE
                : MedicalMod.config().dressings().get(remedy).multiplier();
    }

    private static boolean worthIt(Remedy remedy, BodySnapshot body, String partId) {
        return remedy.kind() == Remedy.Kind.SPLINT
                || CareTargets.hp(body).get(partId) < CareTargets.maxima(body).get(partId) * SCRATCH;
    }

    private static boolean hurt(BodySnapshot body) {
        // 归零的部位自然回血救不回来，不算。
        Map<String, Double> maxima = CareTargets.maxima(body);
        return CareTargets.hp(body).entrySet().stream()
                .anyMatch(part -> part.getValue() > 0 && part.getValue() < maxima.get(part.getKey()));
    }

    private static void advance(Session session) {
        LivingEntity npc = session.npc();
        double tolerance = MedicalMod.config().moveTolerance();
        if (!npc.isAlive() || npc.isRemoved()
                || npc.position().distanceToSqr(session.origin()) > tolerance * tolerance) {
            stop(npc);
            return;
        }
        int used = (int) (npc.level().getGameTime() - session.startedAt());
        if (session.remedy().isEmpty()) {
            ingest(session, used);
        } else if (session.beats().contains(used)) {
            MedicalSounds.play(npc, MedicalCare.openingSound(session.remedy().get()) == MedicalSounds.TEAR
                    ? MedicalSounds.WRAP : MedicalCare.openingSound(session.remedy().get()));
        }
        if (used >= session.useTicks()) {
            end(session);
            finish(session);
        }
    }

    /** 嘴里的声音：吞药只在药进嘴那一刻响一声，吃喝隔几刻一声。 */
    private static void ingest(Session session, int used) {
        boolean swallow = session.clip().startsWith(SWALLOW);
        if (swallow ? used == SWALLOW_TICK : used % CHEW_TICKS == 0) {
            MedicalSounds.play(session.npc(), consumable(session.item()).sound().value());
        }
    }

    private static void finish(Session session) {
        LivingEntity npc = session.npc();
        int slot = find(session.pack(), session.item());
        if (slot < 0) {
            // 读条中被偷、被换走了。
            return;
        }
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(npc);
            if (bound.isEmpty()) {
                return;
            }
            if (session.remedy().isEmpty()) {
                ItemStack taken = session.pack().peek(slot).copyWithCount(1);
                FoodProperties food = taken.get(DataComponents.FOOD);
                if (food != null) {
                    npc.setAttached(STOMACH, stomach(npc).eat(food.nutrition(), food.saturation()));
                } else {
                    taken.finishUsingItem(npc.level(), npc);
                }
            } else {
                Remedy remedy = session.remedy().get();
                if (!CareTargets.stillTreatable(remedy, session.partId(), bound.get().body(), MedicalCare.care(npc),
                        MedicalMod.config().splint().brokenRatio())) {
                    return;
                }
                if (remedy.kind() == Remedy.Kind.SPLINT) {
                    MedicalCare.splint(npc, bound.get(), session.partId());
                    MedicalSounds.play(npc, MedicalSounds.SPLINT);
                    MedicalSounds.play(npc, MedicalSounds.BONE_SET);
                } else {
                    MedicalCare.dress(npc, bound.get().body(), remedy, session.partId());
                    MedicalSounds.play(npc, MedicalSounds.WRAP);
                }
                npc.setAttached(STOMACH, stomach(npc).mend(true));
            }
            session.pack().takeOne(slot);
            PATIENTS.add(npc);
        } catch (RuntimeException failure) {
            // 宿主拒绝：不扣东西，记一笔。
            LOGGER.error("自己治伤结算失败 subject={}", npc.getStringUUID(), failure);
        }
    }

    private static int find(Pack pack, ItemStack item) {
        // 连组件一起比：治疗药水和伤害药水是同一种物品。
        for (int slot = 0; slot < pack.size(); slot++) {
            if (ItemStack.isSameItemSameComponents(pack.peek(slot), item)) {
                return slot;
            }
        }
        return -1;
    }

    /** 养伤：自然回血，每秒结清包扎、接骨，到时候的取下来。 */
    private static void mend(LivingEntity npc) {
        if (!npc.isAlive() || !(npc.level() instanceof ServerLevel level)) {
            return;
        }
        long now = level.getGameTime();
        regenerate(npc, level, now);
        if (now % SECOND_TICKS != 0) {
            return;
        }
        if (!MedicalCare.care(npc).isEmpty()) {
            MedicalCare.settle(npc);
            for (CareState.Worn worn : MedicalCare.care(npc).items()) {
                CareState state = MedicalCare.care(npc);
                boolean working = worn.splint() ? state.setting().containsKey(worn.partId())
                        : state.dressed().containsKey(worn.partId());
                if (worn.removable(now) && !working) {
                    MedicalCare.store(npc, state.takeOff(worn, CareState.Dressing.KEEP));
                    MedicalSounds.play(npc, worn.splint() ? MedicalSounds.UNSPLINT : MedicalSounds.UNWRAP);
                }
            }
        }
        if (MedicalCare.care(npc).isEmpty() && !stomach(npc).mending()) {
            PATIENTS.remove(npc);
        }
    }

    private static void regenerate(LivingEntity npc, ServerLevel level, long now) {
        float dose = stomach(npc).dose(now);
        if (dose == 0 || !HealingFabric.naturalRegeneration(level.getGameRules())) {
            return;
        }
        try {
            var binding = HealingFabric.inspect(npc);
            if (binding.isEmpty()) {
                return;
            }
            if (!hurt(binding.get().body())) {
                npc.setAttached(STOMACH, stomach(npc).mend(false));
                return;
            }
            double healed = HealingFabric.healNaturally(npc, binding.get(),
                    dose * HealingFabric.config().naturalMultiplier());
            npc.setAttached(STOMACH, stomach(npc).healed(healed));
        } catch (RuntimeException failure) {
            HealingFabric.report(npc, failure);
        }
    }

    /** 站着做还是放低身子做，两种都有就随机挑；这副骨架只有一种就用那一种。 */
    private static CareMotion motion(LivingEntity npc, Remedy remedy, String partId, boolean left) {
        CareTargets.Region region = CareTargets.region(partId, HealingFabric.config().injury());
        CareMotion standing = CareMotion.treating(remedy, partId, region, left);
        Optional<CareMotion> low = CareMotion.low(remedy, partId, region, left)
                .filter(motion -> MobClipIndex.has(shown(npc, motion.clip())));
        if (low.isPresent() && (!MobClipIndex.has(shown(npc, standing.clip())) || npc.getRandom().nextBoolean())) {
            return low.get();
        }
        return standing;
    }

    /** 这副骨架放的是哪一份：穿袍的用 _robed。 */
    private static String shown(LivingEntity npc, String clip) {
        boolean robed = !npc.entityTags().contains(MobIdlePoses.PLAYER_SKELETON_TAG)
                && (npc instanceof AbstractVillager || npc instanceof Witch || npc instanceof AbstractIllager);
        return robed ? clip + ROBED : clip;
    }

    /** 放一段；这副骨架没有这段剪辑就不放，返回空串。 */
    private static String play(LivingEntity npc, String clip, float rate) {
        String shown = shown(npc, clip);
        if (!MobClipIndex.has(shown)) {
            return "";
        }
        MobAnimationServer.playFrom(npc, shown, npc.level().getGameTime(), rate);
        return shown;
    }
}
