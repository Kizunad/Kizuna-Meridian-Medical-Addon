package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.server.WearableEquipment;
import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.fabric.HealingTreatments;
import dev.kizuna.meridian.healing.injury.Injuries;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.human.fabric.BodyAppearance;
import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWeaponBinds;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 外治的服务端流程：开始读条（挑一处、记起点、放动作和第一声）、读条中（走动打断、按时刻出声）、读满结算、
 * 每秒结清到期的包扎和接骨、接骨中挨了重击或高处摔下就打回归零；缠上、绑上的东西到了固定期才能自己取下。
 * 只在服务端主线程做事，只给自己治。读条和提示只管玩家，生物自己治伤的读条在 {@link SelfCare}；结清、接骨两边共用。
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
    /** 敷药的眼每隔这么久提交一次回血。 */
    private static final int EYE_STEP_TICKS = 100;
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final Map<UUID, Undoing> UNDOING = new HashMap<>();
    /** 眼上上一回戴的是自己的哪件；比出刚戴上的那一下。 */
    private static final Map<ServerPlayer, String> EYEWEAR = new WeakHashMap<>();
    /** 按住右键时客户端每 4 tick 重发一次使用；隔得比这更久才算松手后重新按的（留出网络抖动）。 */
    private static final int HELD_REPEAT_TICKS = 10;
    /** 读满以后一直没松手的人：到这个时刻之前的拒绝不提示，免得盖掉「已上夹板」「包扎完成」。 */
    private static final Map<UUID, Long> HELD_SINCE_FINISH = new HashMap<>();
    private static final List<Rebreak> PENDING_REBREAKS = new ArrayList<>();
    /** 吊着的手臂接骨中挨了不到门槛的一下：下一 tick 看打光没有，打光了拉回来。 */
    private static final Set<Rebreak> PENDING_HOLDS = new HashSet<>();

    private MedicalCare() {
        // 只有静态接线。
    }

    /** 一次读条：用的哪件、治哪一处、从哪儿开始、放的哪段动作、按起手时的手速定下的时长；这一趟拔不拔箭、拔出来没有。 */
    record Session(Remedy remedy, String partId, Vec3 origin, CareMotion motion, int useTicks, Arrow arrow) {
        /** 剪辑里的某一刻，换到这一次读条里：手慢时整段放慢，读条比剪辑短时按原速。 */
        int scaled(int clipTick) {
            return Math.max(1, Math.round((float) clipTick * Math.max(useTicks, motion.ticks()) / motion.ticks()));
        }

        Session pulled() {
            return new Session(remedy, partId, origin, motion, useTicks, Arrow.OUT);
        }
    }

    /** 没有箭、箭还扎着、已经拔出来。 */
    enum Arrow { NONE, LODGED, OUT }

    /** 正在取下一件，或者自己戴眼罩、蒙眼布：放的哪段、从哪儿开始、放到什么时候。 */
    private record Undoing(CareMotion motion, Vec3 origin, long endsAt) {
    }

    /** 接骨中挨了重击，下一 tick 打回零（不在一次伤害的结算中途再提交身体）。 */
    private record Rebreak(LivingEntity patient, String partId) {
    }

    static void register() {
        Handling.register();
        Postures.register();
        HealingTreatments.register(new HealingTreatments.Treatment() {
            @Override
            public Map<String, Double> naturalMultipliers(LivingEntity entity, BodySnapshot body) {
                Map<String, Double> multipliers = care(entity).naturalMultipliers(entity.level().getGameTime());
                // 箭没拔的那处回到八成就停，包着也不再往上回。
                multipliers.putAll(HumanWoundHost.lodgedCaps(entity, body));
                return multipliers;
            }

            @Override
            public Map<String, Integer> tierFloors(LivingEntity entity, BodySnapshot body) {
                // 接骨中的肢体至少按「受伤」一档算。
                Map<String, Integer> floors = new HashMap<>();
                care(entity).setting().keySet().forEach(partId -> floors.put(partId, Injuries.INJURED));
                // 止血带勒着的整条肢体也是。
                floors.putAll(Tourniquets.floors(care(entity), Injuries.INJURED));
                return floors;
            }
        });
        BodyAppearance.registerCover((entity, partId) -> wrapped(care(entity), partId)
                ? BodyAppearance.Cover.DRESSED : BodyAppearance.Cover.NONE);
        VanillaDamageFabric.registerDamageObserver(MedicalCare::onDamage);
        Tourniquets.register();
        TechniqueWeaponBinds.registerHeldHand(MedicalMod.id("arm_sling"), ArmSlings::holds);
        // 进服时先记下眼上戴着什么，存档里带来的不算刚戴上。
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                EYEWEAR.put(handler.player, MedicalWear.ownEyeCover(handler.player)));
        WearableEquipment.CHANGED.register(MedicalCare::eyewearChanged);
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> onDeath(entity));
        ServerTickEvents.END_SERVER_TICK.register(MedicalCare::tick);
        SelfCare.register();
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            SESSIONS.remove(handler.player.getUUID());
            UNDOING.remove(handler.player.getUUID());
            Postures.forget(handler.player.getUUID());
            HELD_SINCE_FINISH.remove(handler.player.getUUID());
        });
    }

    /** 这一处缠着布条、绷带，贴着膏药、上着夹板，或兜在吊臂带里的前臂：底下的伤口看不见。抹的药膏盖不严，不算。 */
    private static boolean wrapped(CareState care, String partId) {
        return care.worn(partId, false).isPresent() || care.worn(partId, true).isPresent()
                || care.slung().equals(partId);
    }

    public static CareState care(LivingEntity entity) {
        return entity.getAttachedOrElse(CARE, CareState.EMPTY);
    }

    static void store(LivingEntity entity, CareState state) {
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
        } else {
            NpcWear.sync(entity, state);
        }
    }

    /** 只有玩家看得到提示；生物治伤不说话。 */
    private static void tell(LivingEntity entity, Component message) {
        if (entity instanceof ServerPlayer player) {
            player.sendOverlayMessage(message);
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
        // 身上还扎着箭：不管拿的是哪件包扎，先拔箭，这一趟不扣东西。
        Optional<String> arrow = remedy.kind() != Remedy.Kind.DRESSING || bound.get().body().getVitality().getDead()
                ? Optional.empty() : lodgedArrow(player);
        Optional<String> part = arrow.isPresent() ? arrow : CareTargets.choose(remedy, bound.get().body(), injury,
                care(player), mainArmLeft, brokenRatio);
        if (part.isEmpty()) {
            refuse(player, Component.translatable(nothingToTreat(remedy)));
            return false;
        }
        String item = remedy.id();
        if (remedy.kind() == Remedy.Kind.EYE) {
            MedicalWear.EyeCover cover = MedicalWear.eyeCover(player, part.get(), care(player),
                    EyeCovers.hurt(bound.get().body()).keySet());
            if (!cover.refusal().isEmpty()) {
                refuse(player, Component.translatable(cover.refusal(), organName(bound.get().body(), part.get())));
                return false;
            }
            item = cover.cover();
        }
        Optional<String> refusal = arrow.isPresent() ? Optional.empty()
                : MedicalWear.refusal(player, remedy, part.get());
        if (refusal.isPresent()) {
            // 夹板要绑的那一段穿着甲：先卸甲再上，读条不开始、不扣东西。
            refuse(player, Component.translatable("meridian_medical.message.armor_in_way",
                    partName(bound.get().body(), part.get())));
            return false;
        }
        CareTargets.Region region = CareTargets.region(part.get(), injury);
        CareMotion motion = arrow.isPresent() ? CareMotion.pullingArrow(part.get(), region, mainArmLeft)
                : CareMotion.treating(remedy, part.get(), region, mainArmLeft);
        // 拔箭多久由动作定，和手里拿的是哪件无关。手速只在起手时量一次：读条中途受伤会直接打断，不用重算。
        int normalTicks = arrow.isPresent() ? motion.ticks() : MedicalMod.config().useTicks(remedy);
        int useTicks = TreatingPace.useTicks(normalTicks, motion.ticks(),
                TreatingPace.of(bound.get().body(), injury), MedicalMod.config().pace());
        endUndoing(player);
        SESSIONS.put(player.getUUID(), new Session(remedy, part.get(), player.position(), motion, useTicks,
                arrow.isPresent() ? Arrow.LODGED : Arrow.NONE));
        // 先同步时长再开始：客户端收到「正在使用」的那一刻就按它起算。
        player.setAttached(USE_TICKS, useTicks);
        player.startUsingItem(hand);
        MedicalAnimations.play(player, motion, item, useTicks);
        MedicalSounds.play(player, arrow.isPresent() ? MedicalSounds.TEAR : openingSound(remedy));
        return true;
    }

    private static Optional<String> lodgedArrow(ServerPlayer player) {
        return HumanWoundHost.of(player).lodged().stream().findFirst().map(lodged -> lodged.spot().partId());
    }

    /** 拔出一支箭：那处留个新刺口，箭一半机会还能用，收回背包，装不下就掉在脚边。 */
    private static void pullArrow(ServerPlayer player, Session session) {
        String partName;
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (bound.isEmpty()) {
                return;
            }
            partName = partName(bound.get().body(), session.partId());
        } catch (MedicalBody.Unavailable paused) {
            // 宿主这会儿答不出：下一 tick 再拔，读满还拔不了就算了。
            return;
        }
        SESSIONS.replace(player.getUUID(), session.pulled());
        HumanWoundHost.pullArrow(player).ifPresent(arrow -> {
            MedicalSounds.play(player, MedicalSounds.PULL);
            player.sendOverlayMessage(Component.translatable("meridian_medical.message.arrow_pulled", partName));
            if (player.getRandom().nextBoolean()) {
                BuiltInRegistries.ITEM.getOptional(Identifier.parse(arrow.itemId()))
                        .ifPresent(item -> player.getInventory().placeItemBackInInventory(new ItemStack(item)));
            }
        });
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
        if (session.motion().beats().stream().anyMatch(beat -> session.scaled(beat) == usedTicks)) {
            MedicalSounds.play(player, beatSound(session, usedTicks));
        }
        if (session.arrow() == Arrow.LODGED && usedTicks >= session.scaled(CareMotion.ARROW_OUT)) {
            pullArrow(player, session);
        }
    }

    /** 手到位那一下的声音：抹药、点药、按膏药各是各的，其余是布条缠过、拉紧的声音。 */
    private static SoundEvent beatSound(Session session, int usedTicks) {
        return switch (session.remedy()) {
            case WOUND_SALVE -> MedicalSounds.SALVE;
            case PLASTER -> MedicalSounds.PLASTER;
            // 最后一下是把遮盖系紧，前面都是点药。
            case EYE_OINTMENT -> usedTicks >= session.scaled(session.motion().beats().getLast())
                    ? MedicalSounds.WRAP : MedicalSounds.SALVE;
            default -> MedicalSounds.WRAP;
        };
    }

    /** 读满：先收动作，再核一遍这一处还能治，能就结算并返回 true（扣一件）；情况变了返回 false，不扣。 */
    static boolean finish(ServerPlayer player, Remedy remedy) {
        Session session = SESSIONS.remove(player.getUUID());
        if (session == null) {
            return false;
        }
        HELD_SINCE_FINISH.put(player.getUUID(), player.level().getGameTime() + HELD_REPEAT_TICKS);
        // 读满就收动作：腿上那两段停在最后一帧（跪着缠），不收会一直跪着、举着手走路。
        MedicalAnimations.stop(player, session.motion());
        if (session.remedy() != remedy) {
            return false;
        }
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (session.arrow() != Arrow.NONE) {
                // 箭在动作里就拔出来了，这一趟不扣东西。
                if (session.arrow() == Arrow.LODGED) {
                    pullArrow(player, session);
                }
                return false;
            }
            if (bound.isEmpty()
                    || !CareTargets.stillTreatable(remedy, session.partId(), bound.get().body(), care(player),
                            MedicalMod.config().splint().brokenRatio())) {
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.changed"));
                return false;
            }
            if (remedy.kind() == Remedy.Kind.EYE) {
                return salveEye(player, bound.get().body(), session.partId());
            }
            String name = partName(bound.get().body(), session.partId());
            if (remedy.kind() == Remedy.Kind.SPLINT) {
                splint(player, bound.get(), session.partId());
                MedicalSounds.play(player, MedicalSounds.SPLINT);
                MedicalSounds.play(player, MedicalSounds.BONE_SET);
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.splinted", name));
                return true;
            }
            if (remedy.kind() == Remedy.Kind.TOURNIQUET) {
                store(player, care(player).tie(session.partId(), player.level().getGameTime()));
                HealingFabric.refresh(player);
                MedicalSounds.play(player, MedicalSounds.TIGHTEN);
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.tied", name));
                return true;
            }
            if (remedy.kind() == Remedy.Kind.SLING) {
                store(player, care(player).sling(session.partId()));
                BrokenLimbs.refresh(player);
                MedicalSounds.play(player, MedicalSounds.TIE_SLING);
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.slung"));
                return true;
            }
            dress(player, bound.get().body(), remedy, session.partId());
            MedicalSounds.play(player, MedicalSounds.WRAP);
            player.sendOverlayMessage(Component.translatable("meridian_medical.message.dressed", name));
            return true;
        } catch (RuntimeException failure) {
            // 宿主拒绝：不扣东西，记一笔。
            LOGGER.error("外治结算失败 player={}", player.getStringUUID(), failure);
            return false;
        }
    }

    /** 这一处包上（或抹上、贴上）这件：记回血加成，缠着的记固定期。 */
    static void dress(LivingEntity patient, BodySnapshot body, Remedy remedy, String partId) {
        MedicalConfig.Dressing dressing = MedicalMod.config().dressings().get(remedy);
        long now = patient.level().getGameTime();
        CareState dressed = care(patient).dress(partId, dressing.multiplier(), now + dressing.durationTicks());
        if (remedy == Remedy.WOUND_SALVE) {
            dressed = dressed.salve(partId, now + dressing.durationTicks());
        }
        if (Remedy.wrapped().contains(remedy)) {
            double missing = CareTargets.maxima(body).get(partId) - CareTargets.hp(body).get(partId);
            int locked = MedicalMod.config().wear().dressingTicks(missing, dressing.multiplier());
            dressed = dressed.wear(partId, remedy, now + locked);
        }
        store(patient, dressed);
    }

    private static boolean salveEye(ServerPlayer player, BodySnapshot body, String organId) {
        // 读条中可能把眼罩丢了、换戴了别的：再挑一次盖眼的，挑不出就不扣药。
        MedicalWear.EyeCover cover = MedicalWear.eyeCover(player, organId, care(player),
                EyeCovers.hurt(body).keySet());
        if (!cover.refusal().isEmpty()) {
            player.sendOverlayMessage(Component.translatable(cover.refusal(), organName(body, organId)));
            return false;
        }
        // 自己戴的那件这就收走、换成敷着药的，不是摘下来，别放摘的动作。
        EYEWEAR.put(player, "");
        MedicalWear.takeRealCover(player, care(player), cover.cover());
        store(player, care(player).salveEye(organId, cover.cover(), player.level().getGameTime()
                + MedicalMod.config().eye().onsetTicks()));
        MedicalSounds.play(player, MedicalSounds.WRAP);
        player.sendOverlayMessage(Component.translatable("meridian_medical.message.eye_salved",
                organName(body, organId)));
        return true;
    }

    /** 敷着药、盖着的眼起效以后匀速回血：攒够一步才提交一次身体，回满就算养好。 */
    private static void settleEyes(ServerPlayer player) {
        CareState state = care(player);
        if (!state.treatingEyes() || !player.isAlive()) {
            return;
        }
        long now = player.level().getGameTime();
        Map<String, Double> doses = new HashMap<>();
        List<String> healed = new ArrayList<>();
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(player);
            if (bound.isEmpty() || bound.get().body().getVitality().getDead()) {
                return;
            }
            BodySnapshot body = bound.get().body();
            Map<String, Double> maxima = EyeCovers.maxima(body);
            Map<String, Double> hurt = EyeCovers.hurt(body);
            for (var entry : care(player).eyes().entrySet()) {
                String organId = entry.getKey();
                long elapsed = now - entry.getValue().paidTo();
                if (!entry.getValue().treating() || elapsed < EYE_STEP_TICKS && hurt.containsKey(organId)) {
                    continue;
                }
                double maximum = maxima.get(organId);
                double missing = maximum * (1 - hurt.getOrDefault(organId, 1.0));
                double gain = maximum * elapsed / MedicalMod.config().eye().regrowTicks();
                // 还没起效时 elapsed 是负的；眼已经被别的办法治满，也算养好。
                boolean full = missing <= 0 || gain >= missing;
                if (missing > 0) {
                    doses.put(organId, Math.min(gain, missing));
                }
                state = state.payEye(organId, now, full);
                if (full) {
                    healed.add(organId);
                }
            }
            if (!doses.isEmpty()) {
                MedicalBody.healOrgans(player, bound.get(), doses);
            }
            store(player, state);
            if (!healed.isEmpty()) {
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.eye_healed",
                        organName(body, healed.getFirst())));
            }
        } catch (MedicalBody.Unavailable paused) {
            // 宿主这会儿答不出：没记账，下一秒一起补。
            return;
        }
    }

    static void splint(LivingEntity patient, MedicalBody.Bound bound, String partId) {
        // 先记「接骨中」再拉回：拉回以后原版治疗附属立刻重算伤势，要读到这条肢体的下限。
        MedicalConfig.Splint config = MedicalMod.config().splint();
        CareState before = care(patient);
        long settledAt = patient.level().getGameTime() + config.settingTicks();
        // 夹板在接骨期满之前肯定取不下；期满时按那时缺的 HP 再定还要固定多久。
        store(patient, before.set(partId, settledAt).wear(partId, Remedy.SPLINT, settledAt));
        try {
            double maximum = CareTargets.maxima(bound.body()).get(partId);
            MedicalBody.restorePart(patient, bound, partId, maximum * config.restoreRatio());
        } catch (RuntimeException failure) {
            store(patient, before);
            throw failure;
        }
    }

    /** 松手、换手里的东西、被打断：收动作，不扣东西。 */
    static void release(ServerPlayer player) {
        Session session = SESSIONS.remove(player.getUUID());
        if (session != null) {
            MedicalAnimations.stop(player, session.motion());
        }
    }

    private static void interrupt(ServerPlayer player) {
        boolean done = SESSIONS.get(player.getUUID()).arrow() == Arrow.OUT;
        release(player);
        player.stopUsingItem();
        if (done) {
            // 箭已经拔出来，只是没站稳就走，不算打断。
            return;
        }
        player.sendOverlayMessage(Component.translatable("meridian_medical.message.interrupted"));
    }

    private static void onDamage(VanillaDamageFabric.DamageEvent event) {
        // 挨打：读条打断；接骨中的肢体挨了重击、或者从高处摔下伤了腿，下一 tick 打回零。
        LivingEntity patient = event.target();
        if (event.input().damageAfterEffects() <= 0) {
            return;
        }
        if (patient instanceof ServerPlayer player) {
            if (SESSIONS.containsKey(player.getUUID())) {
                interrupt(player);
            }
            endUndoing(player);
        } else {
            SelfCare.interrupted(patient, event.source().getEntity() != null);
        }
        CareState state = care(patient);
        if (state.setting().isEmpty()) {
            return;
        }
        MedicalConfig.Splint config = MedicalMod.config().splint();
        InjuryConfig injury = HealingFabric.config().injury();
        DamageResolution resolution = event.result().health().getDamageResolution();
        boolean fall = event.source().is(DamageTypeTags.IS_FALL) && patient.fallDistance >= config.rebreakFallBlocks();
        for (String partId : state.setting().keySet()) {
            boolean slung = ArmSlings.covers(state, partId, injury);
            double limit = config.rebreakHitHp() * (slung ? MedicalMod.config().sling().rebreakMultiplier() : 1);
            boolean heavy = CareTargets.rawHit(resolution, partId) >= limit;
            boolean fellOnLeg = fall && CareTargets.isLeg(partId, injury);
            if (heavy || fellOnLeg) {
                PENDING_REBREAKS.add(new Rebreak(patient, partId));
            } else if (slung) {
                PENDING_HOLDS.add(new Rebreak(patient, partId));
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
                MedicalAnimations.stop(player, entry.getValue().motion());
            }
            return stale;
        });
        settleUndoing(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Postures.tick(player, SESSIONS.containsKey(player.getUUID()) || UNDOING.containsKey(player.getUUID()));
            // 玩家从 BS3D 的「脱掉」列表取下的：照取下结算（没到时候的有后果）。
            for (CareState.Worn worn : MedicalWear.takenOffByPlayer(player, care(player))) {
                takenOff(player, worn);
            }
        }
        List<Rebreak> rebreaks = List.copyOf(PENDING_REBREAKS);
        PENDING_REBREAKS.clear();
        rebreaks.forEach(MedicalCare::rebreak);
        // 要赶在每秒结清之前拉回：结清看见 0 HP 会当成接骨作废。同一 tick 又挨了重击的，上面已经作废，不拉。
        List<Rebreak> holds = List.copyOf(PENDING_HOLDS);
        PENDING_HOLDS.clear();
        holds.forEach(MedicalCare::hold);
        if (server.getTickCount() % SECOND_TICKS != 0) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!care(player).isEmpty()) {
                settle(player);
            }
            // 每秒对一次身上：死了开着保留物品栏时状态清了、身上那几件还在，这里卸掉。
            MedicalWear.sync(player, care(player));
            Tourniquets.second(player);
            settleEyes(player);
            GearCover.refresh(player);
            // 断了没上夹板的手臂甩、腿跛：每秒按身体重算一次。
            BrokenLimbs.refresh(player);
        }
    }

    private static void hold(Rebreak hold) {
        LivingEntity patient = hold.patient();
        if (patient.isRemoved() || !care(patient).setting().containsKey(hold.partId())) {
            return;
        }
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(patient);
            if (bound.isEmpty() || bound.get().body().getVitality().getDead()
                    || CareTargets.hp(bound.get().body()).get(hold.partId()) > 0) {
                return;
            }
            double maximum = CareTargets.maxima(bound.get().body()).get(hold.partId());
            MedicalBody.restorePart(patient, bound.get(), hold.partId(),
                    maximum * MedicalMod.config().splint().restoreRatio());
        } catch (RuntimeException failure) {
            LOGGER.error("吊着的手臂拉回失败 subject={} part={}", patient.getStringUUID(), hold.partId(), failure);
        }
    }

    private static void rebreak(Rebreak rebreak) {
        LivingEntity patient = rebreak.patient();
        if (patient.isRemoved() || !care(patient).setting().containsKey(rebreak.partId())) {
            return;
        }
        store(patient, loosen(care(patient).endSetting(rebreak.partId()), rebreak.partId(),
                patient.level().getGameTime()));
        try {
            Optional<MedicalBody.Bound> bound = MedicalBody.inspect(patient);
            if (bound.isEmpty() || bound.get().body().getVitality().getDead()) {
                return;
            }
            String name = partName(bound.get().body(), rebreak.partId());
            if (CareTargets.hp(bound.get().body()).get(rebreak.partId()) > 0) {
                MedicalBody.breakPart(patient, bound.get(), rebreak.partId());
            }
            MedicalSounds.play(patient, MedicalSounds.BONE_SET);
            tell(patient, Component.translatable("meridian_medical.message.rebroken", name));
        } catch (RuntimeException failure) {
            LOGGER.error("接骨打回失败 subject={}", patient.getStringUUID(), failure);
        }
    }

    static void settle(LivingEntity patient) {
        // 包扎到期就撤；接骨期满撤「接骨中」、让伤势照 HP 重算；接骨中的肢体已经归零（被打光）也撤。
        long now = patient.level().getGameTime();
        CareState state = care(patient).dropExpiredDressings(now);
        List<String> healed = new ArrayList<>();
        List<String> lost = new ArrayList<>();
        Optional<MedicalBody.Bound> bound = Optional.empty();
        if (!state.setting().isEmpty()) {
            try {
                bound = MedicalBody.inspect(patient);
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
        store(patient, state);
        if (!healed.isEmpty()) {
            MedicalSounds.play(patient, MedicalSounds.BONE_SET);
            tell(patient, Component.translatable("meridian_medical.message.set",
                    partName(bound.get().body(), healed.getFirst())));
        }
        if (settingChanged) {
            HealingFabric.refresh(patient);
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
        if (worn.remedy() == Remedy.EYE_OINTMENT) {
            boolean early = care(player).treatingEyes();
            uncover(player, worn.partId());
            store(player, care(player).uncoverEyes(player.level().getGameTime()
                    + MedicalMod.config().eye().smearTicks()));
            player.getInventory().placeItemBackInInventory(MedicalWear.eyeCoverItem(worn.partId()));
            MedicalSounds.play(player, MedicalSounds.UNWRAP);
            if (early) {
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.take_off.early.eye"));
            }
            return;
        }
        if (worn.remedy() == Remedy.ARM_SLING) {
            undo(player, worn);
            store(player, care(player).sling(""));
            BrokenLimbs.refresh(player);
            MedicalSounds.play(player, MedicalSounds.UNWRAP);
            return;
        }
        if (worn.remedy() == Remedy.TOURNIQUET) {
            undo(player, worn);
            store(player, care(player).untie(worn.partId()));
            HealingFabric.refresh(player);
            MedicalSounds.play(player, MedicalSounds.UNWRAP);
            return;
        }
        CareState state = care(player);
        String partId = worn.partId();
        boolean splint = worn.splint();
        long now = player.level().getGameTime();
        undo(player, worn);
        boolean early = !worn.removable(now) || (splint && state.setting().containsKey(partId));
        if (!early) {
            store(player, state.takeOff(worn, CareState.Dressing.KEEP));
        } else if (splint) {
            store(player, state.endSetting(partId).takeOff(worn, CareState.Dressing.VOID));
            breakAgain(player, partId);
        } else {
            store(player, state.takeOff(worn, CareState.Dressing.VOID));
        }
        MedicalSounds.play(player, switch (worn.remedy()) {
            case SPLINT -> MedicalSounds.UNSPLINT;
            case PLASTER -> MedicalSounds.PEEL;
            default -> MedicalSounds.UNWRAP;
        });
        if (early) {
            player.sendOverlayMessage(Component.translatable(splint
                    ? "meridian_medical.message.take_off.early.splint" : "meridian_medical.message.take_off.early.wrap"));
        }
    }

    /** 取下的动作：东西已经不在身上了，只是把手上这一段放完；站着不动才放，一走、一挨打就收。 */
    private static void undo(ServerPlayer player, CareState.Worn worn) {
        CareMotion.undoing(worn.remedy(), worn.partId(),
                CareTargets.region(worn.partId(), HealingFabric.config().injury()),
                player.getMainArm() == HumanoidArm.LEFT).ifPresent(motion -> act(player, motion, worn.remedy().id()));
    }

    private static void eyewearChanged(ServerPlayer player) {
        String before = EYEWEAR.get(player);
        String now = MedicalWear.ownEyeCover(player);
        if (before == null || now.equals(before)) {
            // 还没进服（正在读存档）、或者动的是别的穿戴。
            return;
        }
        EYEWEAR.put(player, now);
        if (now.isEmpty()) {
            uncover(player, before);
        } else {
            act(player, CareMotion.covering(now, player.getMainArm() == HumanoidArm.LEFT), now);
        }
    }

    private static void uncover(ServerPlayer player, String cover) {
        act(player, CareMotion.uncovering(cover, player.getMainArm() == HumanoidArm.LEFT), cover);
    }

    private static void act(ServerPlayer player, CareMotion motion, String item) {
        if (SESSIONS.containsKey(player.getUUID()) || !player.isAlive() || player.isPassenger()
                || player.isSleeping() || !player.onGround()) {
            return;
        }
        endUndoing(player);
        UNDOING.put(player.getUUID(), new Undoing(motion, player.position(),
                player.level().getGameTime() + motion.ticks()));
        MedicalAnimations.play(player, motion, item, motion.ticks());
    }

    private static void endUndoing(ServerPlayer player) {
        Undoing undoing = UNDOING.remove(player.getUUID());
        if (undoing != null) {
            MedicalAnimations.stop(player, undoing.motion());
        }
    }

    private static void settleUndoing(MinecraftServer server) {
        double tolerance = MedicalMod.config().moveTolerance();
        for (var entry : List.copyOf(UNDOING.entrySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) {
                UNDOING.remove(entry.getKey());
                continue;
            }
            Undoing undoing = entry.getValue();
            if (!player.isAlive() || player.level().getGameTime() >= undoing.endsAt()
                    || player.position().distanceToSqr(undoing.origin()) > tolerance * tolerance) {
                endUndoing(player);
            }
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
        return switch (remedy.kind()) {
            case TOURNIQUET -> "meridian_medical.message.no_limb_wound";
            case SLING -> "meridian_medical.message.no_arm_to_sling";
            case EYE -> "meridian_medical.message.no_eye_wound";
            default -> "meridian_medical.message.no_wound";
        };
    }

    static SoundEvent openingSound(Remedy remedy) {
        // 布条、绷带先撕一下；金疮药先抹药；夹板先缠布条。
        return switch (remedy) {
            case CLOTH_STRIP, BANDAGE -> MedicalSounds.TEAR;
            case WOUND_SALVE, EYE_OINTMENT -> MedicalSounds.SALVE;
            case PLASTER -> MedicalSounds.PLASTER;
            case SPLINT, TOURNIQUET, ARM_SLING -> MedicalSounds.WRAP;
        };
    }

    private static String partName(BodySnapshot body, String partId) {
        // 部位的显示名来自身体构型（人体附属写的中文名）。
        return body.getStructure().getPartsList().stream().filter(part -> part.getId().equals(partId))
                .findFirst().map(part -> part.getDisplayName()).orElse(partId);
    }

    private static String organName(BodySnapshot body, String organId) {
        return body.getStructure().getOrgansList().stream().filter(organ -> organ.getId().equals(organId))
                .findFirst().map(organ -> organ.getDisplayName()).orElse(organId);
    }

    /** 死了：盖着药的眼罩、蒙眼布跟着别的东西一起掉（BS3D 掉不出它）；留着物品栏时由对账还回去。 */
    private static void onDeath(LivingEntity entity) {
        // 重生换了一具身体，姿态从头对。
        Postures.forget(entity.getUUID());
        if (!(entity instanceof ServerPlayer player) || care(player).eyeCover().isEmpty()
                || player.level().getGameRules().get(GameRules.KEEP_INVENTORY)) {
            return;
        }
        player.spawnAtLocation(player.level(), MedicalWear.eyeCoverItem(care(player).eyeCover()));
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
