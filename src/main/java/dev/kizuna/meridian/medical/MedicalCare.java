package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.fabric.HealingTreatments;
import dev.kizuna.meridian.healing.injury.Injuries;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 外治的服务端流程：开始读条（挑一处、记起点、放动作和第一声）、读条中（走动打断、按时刻出声）、读满结算、
 * 每秒结清到期的包扎和接骨、接骨中挨了重击或高处摔下就打回归零；缠上、绑上的东西到了固定期才能自己取下。
 * 只在服务端主线程做事，只给自己治。
 */
public final class MedicalCare {
    public static final AttachmentType<CareState> CARE = AttachmentRegistry.create(MedicalMod.id("care"),
            builder -> builder.persistent(CareState.CODEC)
                    .syncWith(CareState.STREAM_CODEC, AttachmentSyncPredicate.all()));
    /**
     * 最近一次读条定下的时长，只同步给本人：手速在服务端量，客户端的进度条要按同一个时长走。
     * 读条完了也留着，到下一次起手再换，免得收手那一刻进度条跳一下；不存档。
     */
    static final AttachmentType<Integer> USE_TICKS = AttachmentRegistry.create(MedicalMod.id("use_ticks"),
            builder -> builder.syncWith(ByteBufCodecs.VAR_INT, AttachmentSyncPredicate.targetOnly()));
    private static final Logger LOGGER = LoggerFactory.getLogger(MedicalMod.MOD_ID);
    private static final int SECOND_TICKS = 20;
    /** 读条中每隔这么久缠一下（出缠绕声），第一下在开始后半秒；这是常人的时刻，手慢了一起拉长。 */
    private static final int WRAP_INTERVAL_TICKS = 15;
    private static final int FIRST_WRAP_TICKS = 10;
    /** 动作剪辑原长：缠绕 2 秒，上夹板 3 秒；读条更长时按比例放慢（倍率只能放慢）。 */
    static final int WRAP_CLIP_TICKS = 40;
    static final int SPLINT_CLIP_TICKS = 60;
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    /** 按住右键时客户端每 4 tick 重发一次使用；隔得比这更久才算松手后重新按的（留出网络抖动）。 */
    private static final int HELD_REPEAT_TICKS = 10;
    /** 读满以后一直没松手的人：到这个时刻之前的拒绝不提示，免得盖掉「已上夹板」「包扎完成」。 */
    private static final Map<UUID, Long> HELD_SINCE_FINISH = new HashMap<>();
    private static final List<Rebreak> PENDING_REBREAKS = new ArrayList<>();

    private MedicalCare() {
        // 只有静态接线。
    }

    /** 一次读条：用的哪件、治哪一处、从哪儿开始、放的哪段动作、按起手时的手速定下的时长。 */
    record Session(Remedy remedy, String partId, Vec3 origin, String animation, int useTicks) {
        /** 常人读条里的某个时刻，换到这一次读条里。 */
        int scaled(int normalTicks) {
            return Math.max(1, Math.round((float) normalTicks * useTicks / MedicalMod.config().useTicks(remedy)));
        }
    }

    /** 接骨中挨了重击，下一 tick 打回零（不在一次伤害的结算中途再提交身体）。 */
    private record Rebreak(UUID player, String partId) {
    }

    static void register() {
        HealingTreatments.register(new HealingTreatments.Treatment() {
            @Override
            public Map<String, Double> naturalMultipliers(LivingEntity entity, BodySnapshot body) {
                return care(entity).naturalMultipliers(entity.level().getGameTime());
            }

            @Override
            public Map<String, Integer> tierFloors(LivingEntity entity, BodySnapshot body) {
                // 接骨中的肢体至少按「受伤」一档算。
                Map<String, Integer> floors = new HashMap<>();
                care(entity).setting().keySet().forEach(partId -> floors.put(partId, Injuries.INJURED));
                return floors;
            }
        });
        VanillaDamageFabric.registerDamageObserver(MedicalCare::onDamage);
        ServerTickEvents.END_SERVER_TICK.register(MedicalCare::tick);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            SESSIONS.remove(handler.player.getUUID());
            HELD_SINCE_FINISH.remove(handler.player.getUUID());
        });
    }

    static CareState care(LivingEntity entity) {
        return entity.getAttachedOrElse(CARE, CareState.EMPTY);
    }

    private static void store(LivingEntity entity, CareState state) {
        // 没变就不写：每写一次都会同步给看得见这个人的客户端。
        if (state.equals(care(entity))) {
            return;
        }
        if (state.isEmpty()) {
            entity.removeAttached(CARE);
        } else {
            entity.setAttached(CARE, state);
        }
        if (entity instanceof ServerPlayer player) {
            MedicalWear.sync(player, state);
        }
    }

    /** 右键开始读条；挑不出能治的地方就提示、不开始。返回是否开始了。 */
    static boolean start(ServerPlayer player, Remedy remedy, InteractionHand hand) {
        Optional<MedicalBody.Bound> bound;
        try {
            bound = MedicalBody.inspect(player);
        } catch (MedicalBody.Unavailable paused) {
            // 身体被宿主暂停这类：不开始，宿主自己会提示怎么恢复。
            return false;
        }
        if (bound.isEmpty()) {
            return false;
        }
        InjuryConfig injury = HealingFabric.config().injury();
        boolean mainArmLeft = player.getMainArm() == HumanoidArm.LEFT;
        double brokenRatio = MedicalMod.config().splint().brokenRatio();
        Optional<String> part = CareTargets.choose(remedy, bound.get().body(), injury, care(player), mainArmLeft,
                brokenRatio);
        if (part.isEmpty()) {
            refuse(player, Component.translatable(nothingToTreat(remedy)));
            return false;
        }
        Optional<String> refusal = MedicalWear.refusal(player, remedy, part.get());
        if (refusal.isPresent()) {
            // 夹板要绑的那一段穿着甲：先卸甲再上，读条不开始、不扣东西。
            refuse(player, Component.translatable("meridian_medical.message.armor_in_way",
                    partName(bound.get().body(), part.get())));
            return false;
        }
        String animation = MedicalAnimations.clip(remedy, CareTargets.region(part.get(), injury));
        // 手速只在起手时量一次：读条中途受伤会直接打断，不用重算。
        int useTicks = TreatingPace.useTicks(MedicalMod.config().useTicks(remedy), MedicalAnimations.clipTicks(remedy),
                TreatingPace.of(bound.get().body(), injury), MedicalMod.config().pace());
        SESSIONS.put(player.getUUID(), new Session(remedy, part.get(), player.position(), animation, useTicks));
        // 先同步时长再开始：客户端收到「正在使用」的那一刻就按它起算。
        player.setAttached(USE_TICKS, useTicks);
        player.startUsingItem(hand);
        MedicalAnimations.play(player, remedy, animation, useTicks);
        MedicalSounds.play(player, openingSound(remedy));
        return true;
    }

    /** 提示为什么没开始；读满以后没松手引出来的重复使用不提示，并接着等到松手。 */
    private static void refuse(ServerPlayer player, Component message) {
        long now = player.level().getGameTime();
        Long until = HELD_SINCE_FINISH.get(player.getUUID());
        if (until != null && now < until) {
            HELD_SINCE_FINISH.put(player.getUUID(), now + HELD_REPEAT_TICKS);
            return;
        }
        HELD_SINCE_FINISH.remove(player.getUUID());
        player.sendOverlayMessage(message);
    }

    /** 这名玩家这次读条的时长；没在用这件读条时是常人的时长。 */
    static int useTicks(ServerPlayer player, Remedy remedy) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || session.remedy() != remedy) {
            return MedicalMod.config().useTicks(remedy);
        }
        return session.useTicks();
    }

    /** 读条中每 tick 一次：走动了就打断；到点出缠绕声。usedTicks 从 1 数起。 */
    static void useTick(ServerPlayer player, Remedy remedy, int usedTicks) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || session.remedy() != remedy) {
            player.stopUsingItem();
            return;
        }
        double tolerance = MedicalMod.config().moveTolerance();
        if (player.position().distanceToSqr(session.origin()) > tolerance * tolerance) {
            interrupt(player);
            return;
        }
        int sinceFirst = usedTicks - session.scaled(FIRST_WRAP_TICKS);
        if (sinceFirst >= 0 && sinceFirst % session.scaled(WRAP_INTERVAL_TICKS) == 0) {
            MedicalSounds.play(player, MedicalSounds.WRAP);
        }
    }

    /** 读满：先收动作，再核一遍这一处还能治，能就结算并返回 true（扣一件）；情况变了返回 false，不扣。 */
    static boolean finish(ServerPlayer player, Remedy remedy) {
        Session session = SESSIONS.remove(player.getUUID());
        if (session == null) {
            return false;
        }
        HELD_SINCE_FINISH.put(player.getUUID(), player.level().getGameTime() + HELD_REPEAT_TICKS);
        // 读满就收动作：腿上那两段停在最后一帧（跪着缠），不收会一直跪着、举着手走路。
        MedicalAnimations.stop(player, session.animation());
        if (session.remedy() != remedy) {
            return false;
        }
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (bound.isEmpty()
                    || !CareTargets.stillTreatable(remedy, session.partId(), bound.get().body(), care(player),
                            MedicalMod.config().splint().brokenRatio())) {
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.changed"));
                return false;
            }
            String name = partName(bound.get().body(), session.partId());
            if (remedy.kind() == Remedy.Kind.SPLINT) {
                splint(player, bound.get(), session.partId());
                MedicalSounds.play(player, MedicalSounds.SPLINT);
                MedicalSounds.play(player, MedicalSounds.BONE_SET);
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.splinted", name));
                return true;
            }
            MedicalConfig.Dressing dressing = MedicalMod.config().dressings().get(remedy);
            long now = player.level().getGameTime();
            CareState dressed = care(player).dress(session.partId(), dressing.multiplier(),
                    now + dressing.durationTicks());
            if (Remedy.wrapped().contains(remedy)) {
                double missing = CareTargets.maxima(bound.get().body()).get(session.partId())
                        - CareTargets.hp(bound.get().body()).get(session.partId());
                int locked = MedicalMod.config().wear().dressingTicks(missing, dressing.multiplier());
                dressed = dressed.wear(session.partId(), remedy, now + locked);
            }
            store(player, dressed);
            MedicalSounds.play(player, MedicalSounds.WRAP);
            player.sendOverlayMessage(Component.translatable("meridian_medical.message.dressed", name));
            return true;
        } catch (RuntimeException failure) {
            // 宿主拒绝：不扣东西，记一笔。
            LOGGER.error("外治结算失败 player={}", player.getStringUUID(), failure);
            return false;
        }
    }

    private static void splint(ServerPlayer player, MedicalBody.Bound bound, String partId) {
        // 先记「接骨中」再拉回：拉回以后原版治疗附属立刻重算伤势，要读到这条肢体的下限。
        MedicalConfig.Splint config = MedicalMod.config().splint();
        CareState before = care(player);
        long settledAt = player.level().getGameTime() + config.settingTicks();
        // 夹板在接骨期满之前肯定取不下；期满时按那时缺的 HP 再定还要固定多久。
        store(player, before.set(partId, settledAt).wear(partId, Remedy.SPLINT, settledAt));
        try {
            double maximum = CareTargets.maxima(bound.body()).get(partId);
            MedicalBody.restorePart(player, bound, partId, maximum * config.restoreRatio());
        } catch (RuntimeException failure) {
            store(player, before);
            throw failure;
        }
    }

    /** 松手、换手里的东西、被打断：收动作，不扣东西。 */
    static void release(ServerPlayer player) {
        Session session = SESSIONS.remove(player.getUUID());
        if (session != null) {
            MedicalAnimations.stop(player, session.animation());
        }
    }

    private static void interrupt(ServerPlayer player) {
        release(player);
        player.stopUsingItem();
        player.sendOverlayMessage(Component.translatable("meridian_medical.message.interrupted"));
    }

    private static void onDamage(VanillaDamageFabric.DamageEvent event) {
        // 挨打：读条打断；接骨中的肢体挨了重击、或者从高处摔下伤了腿，下一 tick 打回零。
        if (!(event.target() instanceof ServerPlayer player) || event.input().damageAfterEffects() <= 0) {
            return;
        }
        if (SESSIONS.containsKey(player.getUUID())) {
            interrupt(player);
        }
        CareState state = care(player);
        if (state.setting().isEmpty()) {
            return;
        }
        MedicalConfig.Splint config = MedicalMod.config().splint();
        InjuryConfig injury = HealingFabric.config().injury();
        DamageResolution resolution = event.result().health().getDamageResolution();
        boolean fall = event.source().is(DamageTypeTags.IS_FALL) && player.fallDistance >= config.rebreakFallBlocks();
        for (String partId : state.setting().keySet()) {
            boolean heavy = CareTargets.rawHit(resolution, partId) >= config.rebreakHitHp();
            boolean fellOnLeg = fall && CareTargets.isLeg(partId, injury);
            if (heavy || fellOnLeg) {
                PENDING_REBREAKS.add(new Rebreak(player.getUUID(), partId));
            }
        }
    }

    private static void tick(MinecraftServer server) {
        // 每 tick：读条已经停了（换了东西、死了）的收掉动作；挂起的打回零交出去。每秒：结清到期的包扎和接骨。
        SESSIONS.entrySet().removeIf(entry -> {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            boolean stale = player == null || !player.isUsingItem()
                    || !(player.getUseItem().getItem() instanceof RemedyItem);
            if (stale && player != null) {
                MedicalAnimations.stop(player, entry.getValue().animation());
            }
            return stale;
        });
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            // 玩家从 BS3D 的「脱掉」列表取下的：照取下结算（没到时候的有后果）。
            for (CareState.Worn worn : MedicalWear.takenOffByPlayer(player, care(player))) {
                takenOff(player, worn);
            }
        }
        List<Rebreak> rebreaks = List.copyOf(PENDING_REBREAKS);
        PENDING_REBREAKS.clear();
        rebreaks.forEach(rebreak -> rebreak(server, rebreak));
        if (server.getTickCount() % SECOND_TICKS != 0) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!care(player).isEmpty()) {
                settle(player);
            }
            // 每秒对一次身上：死了开着保留物品栏时状态清了、身上那几件还在，这里卸掉。
            MedicalWear.sync(player, care(player));
            // 断了没上夹板的手臂甩、腿跛：每秒按身体重算一次。
            BrokenLimbs.refresh(player);
        }
    }

    private static void rebreak(MinecraftServer server, Rebreak rebreak) {
        ServerPlayer player = server.getPlayerList().getPlayer(rebreak.player());
        if (player == null || !care(player).setting().containsKey(rebreak.partId())) {
            return;
        }
        store(player, loosen(care(player).endSetting(rebreak.partId()), rebreak.partId(),
                player.level().getGameTime()));
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (bound.isEmpty() || bound.get().body().getVitality().getDead()) {
                return;
            }
            String name = partName(bound.get().body(), rebreak.partId());
            if (CareTargets.hp(bound.get().body()).get(rebreak.partId()) > 0) {
                MedicalBody.breakPart(player, bound.get(), rebreak.partId());
            }
            MedicalSounds.play(player, MedicalSounds.BONE_SET);
            player.sendOverlayMessage(Component.translatable("meridian_medical.message.rebroken", name));
        } catch (RuntimeException failure) {
            LOGGER.error("接骨打回失败 player={}", player.getStringUUID(), failure);
        }
    }

    private static void settle(ServerPlayer player) {
        // 包扎到期就撤；接骨期满撤「接骨中」、让伤势照 HP 重算；接骨中的肢体已经归零（被打光）也撤。
        long now = player.level().getGameTime();
        CareState state = care(player).dropExpiredDressings(now);
        List<String> healed = new ArrayList<>();
        List<String> lost = new ArrayList<>();
        Optional<MedicalBody.Bound> bound = Optional.empty();
        if (!state.setting().isEmpty()) {
            try {
                bound = MedicalBody.inspect(player);
            } catch (MedicalBody.Unavailable paused) {
                // 宿主这会儿答不出：这一秒什么都不结（读不到 HP 会把接骨中的肢体误判成又断了），下一秒再来。
                return;
            }
        }
        Map<String, Double> hp = bound.map(found -> CareTargets.hp(found.body())).orElse(Map.of());
        for (var entry : state.setting().entrySet()) {
            if (hp.getOrDefault(entry.getKey(), 0.0) == 0) {
                lost.add(entry.getKey());
            } else if (entry.getValue() <= now) {
                healed.add(entry.getKey());
            }
        }
        MedicalConfig.Wear wear = MedicalMod.config().wear();
        Map<String, Double> maxima = bound.map(found -> CareTargets.maxima(found.body())).orElse(Map.of());
        for (String partId : healed) {
            state = state.endSetting(partId);
            // 骨头接上了，夹板再按这条肢体还缺多少 HP 固定一段。
            Optional<CareState.Worn> splint = state.worn(partId, true);
            if (splint.isPresent()) {
                int locked = wear.splintTicks(maxima.get(partId) - hp.get(partId));
                state = state.wear(partId, Remedy.SPLINT, now + locked);
            }
        }
        for (String partId : lost) {
            state = loosen(state.endSetting(partId), partId, now);
        }
        boolean settingChanged = !healed.isEmpty() || !lost.isEmpty();
        store(player, state);
        if (!healed.isEmpty()) {
            MedicalSounds.play(player, MedicalSounds.BONE_SET);
            player.sendOverlayMessage(Component.translatable("meridian_medical.message.set",
                    partName(bound.get().body(), healed.getFirst())));
        }
        if (settingChanged) {
            HealingFabric.refresh(player);
        }
    }

    private static CareState loosen(CareState state, String partId, long now) {
        // 接骨失败（又断了）：夹板白绑了，随时可以取下重上。
        Optional<CareState.Worn> splint = state.worn(partId, true);
        if (splint.isEmpty()) {
            return state;
        }
        return state.wear(partId, Remedy.SPLINT, now);
    }

    /**
     * 玩家从「脱掉」列表取下了这一件（BS3D 已经卸下，取下前列表上先提示过后果）。到了固定期，包扎剩下的回血加成照算到期；
     * 没到固定期（夹板接骨中也算）：包扎的回血加成作废，夹板那一处打回「断」。
     */
    private static void takenOff(ServerPlayer player, CareState.Worn worn) {
        CareState state = care(player);
        String partId = worn.partId();
        boolean splint = worn.splint();
        long now = player.level().getGameTime();
        boolean early = !worn.removable(now) || (splint && state.setting().containsKey(partId));
        if (!early) {
            store(player, state.takeOff(worn, CareState.Dressing.KEEP));
        } else if (splint) {
            store(player, state.endSetting(partId).takeOff(worn, CareState.Dressing.VOID));
            breakAgain(player, partId);
        } else {
            store(player, state.takeOff(worn, CareState.Dressing.VOID));
        }
        MedicalSounds.play(player, splint ? MedicalSounds.UNSPLINT : MedicalSounds.UNWRAP);
        if (early) {
            player.sendOverlayMessage(Component.translatable(splint
                    ? "meridian_medical.message.take_off.early.splint" : "meridian_medical.message.take_off.early.wrap"));
        }
    }

    private static void breakAgain(ServerPlayer player, String partId) {
        // 夹板提前拆：骨头还没长牢，这一处打回零（断），伤势照新的 HP 重算。
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (bound.isPresent() && CareTargets.hp(bound.get().body()).get(partId) > 0) {
                MedicalBody.breakPart(player, bound.get(), partId);
            }
        } catch (RuntimeException failure) {
            LOGGER.error("提前拆夹板打回失败 player={} part={}", player.getStringUUID(), partId, failure);
        }
        HealingFabric.refresh(player);
    }

    private static String nothingToTreat(Remedy remedy) {
        if (remedy.kind() == Remedy.Kind.SPLINT) {
            return "meridian_medical.message.no_break";
        }
        return "meridian_medical.message.no_wound";
    }

    private static SoundEvent openingSound(Remedy remedy) {
        // 布条、绷带先撕一下；金疮药先抹药；夹板先缠布条。
        return switch (remedy) {
            case CLOTH_STRIP, BANDAGE -> MedicalSounds.TEAR;
            case WOUND_SALVE -> MedicalSounds.SALVE;
            case SPLINT -> MedicalSounds.WRAP;
        };
    }

    private static String partName(BodySnapshot body, String partId) {
        // 部位的显示名来自身体构型（人体附属写的中文名）。
        return body.getStructure().getPartsList().stream().filter(part -> part.getId().equals(partId))
                .findFirst().map(part -> part.getDisplayName()).orElse(partId);
    }

    /** 测试用：这名玩家此刻有没有在读条。 */
    public static boolean inSession(ServerPlayer player) {
        return SESSIONS.containsKey(player.getUUID());
    }

    /** 测试用：这名玩家的外治状态。 */
    public static CareState stateOf(LivingEntity entity) {
        return care(entity);
    }

    /** 测试用：直接写外治状态（例如把接骨到期时刻挪到现在）。 */
    public static void putState(LivingEntity entity, CareState state) {
        store(entity, state);
    }
}
