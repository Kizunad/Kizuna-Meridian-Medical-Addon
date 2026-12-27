package dev.kizuna.meridian.medical;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.fabric.InjuryEffects;
import dev.kizuna.meridian.healing.injury.InjurySign;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissues;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import dev.kizuna.playeranimation.network.AnimationPackets;
import dev.kizuna.playeranimation.protocol.pb.PlayerAnimationProtocol.PlayRequest;
import com.google.protobuf.InvalidProtocolBufferException;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 经过真实登录的生存模式测试玩家：Human 给他绑真的人体（大腿 25、小腿 18、足 10、上臂 15、前臂 12、手 8、胸 40），
 * 只把网络传输层换成内存连接。放在测试场地里，悬空不掉（摔落用例自己调摔落伤害）。
 */
final class MedicalTestPlayer implements AutoCloseable {
    /** 玩家进服后 3 秒无敌（原版出生保护），伤害要等它过去。 */
    static final int SPAWN_GRACE_TICKS = 70;
    private static final int NAME_ID_LENGTH = 8;
    private static final int AIM_TRIES = 4000;
    static final long SEED_STEP = 0x9E3779B97F4A7C15L;
    private static final Set<String> ARM_PARTS = Set.of("left_upper_arm", "left_forearm", "left_hand",
            "right_upper_arm", "right_forearm", "right_hand");
    /**
     * 测试连接不在服务端的连接列表里，没人替玩家调每 tick 的处理；服务端每个 tick 末尾替在场的测试玩家各调一次。
     * 不用 GameTest 的 runAfterDelay 续排：它的排程表边遍历边插入会丢回调，玩家就悄悄停了。
     */
    private static final List<MedicalTestPlayer> LIVE = new ArrayList<>();

    static {
        ServerTickEvents.END_SERVER_TICK.register(server -> List.copyOf(LIVE).forEach(live -> live.player.doTick()));
    }

    final ServerPlayer player;
    private final RecordingConnection connection;

    MedicalTestPlayer(GameTestHelper context, BlockPos spot) {
        this(context, spot, UUID.randomUUID());
    }

    /** 用指定身份登录：同一身份重登，Human 认领回原来那具身体（伤势照旧）。 */
    MedicalTestPlayer(GameTestHelper context, BlockPos spot, UUID playerId) {
        var world = context.getLevel();
        var profile = new GameProfile(playerId, "med_" + playerId.toString().substring(0, NAME_ID_LENGTH));
        player = new ServerPlayer(world.getServer(), world, profile, ClientInformation.createDefault());
        // Human 每 tick 检查必装 UI 接收通道，缺了会暂停身体；PA 的播放、停止包也要有人收。
        connection = new RecordingConnection(List.of(Identifier.parse("meridian:body_view"),
                Identifier.parse("meridian:gathering_response"), Identifier.parse("meridian:opening_response"),
                Identifier.parse("meridian_progression:event"), Identifier.parse("kizuna_players_animation:play"),
                Identifier.parse("kizuna_players_animation:stop")));
        TestPlayers.logIn(player, connection);
        player.setGameMode(GameType.SURVIVAL);
        player.setNoGravity(true /* noGravity */);
        Vec3 position = Vec3.atBottomCenterOf(context.absolutePos(spot));
        player.teleportTo(position.x, position.y, position.z);
        LIVE.add(this);
    }

    BodySnapshot body() {
        return VanillaDamageFabric.inspectBody(player).orElseThrow();
    }

    double hp(String partId) {
        return CareTargets.hp(body()).get(partId);
    }

    /** 指定部位的直接伤害，剂量就是身体 HP；不吃无敌帧。 */
    void hit(String partId, double hp) {
        var source = player.level().damageSources().generic();
        VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player, source, partId, hp))
                .orElseThrow();
    }

    /**
     * 走原版受伤入口、落在指定部位的一下：整份剂量都进身体，打穿了照常溢到别处（{@link #hit} 会裁到该处剩余 HP）。
     * 落点由目标自己的随机数选，先试出落在这处的随机种子再打。
     */
    void strike(String partId, double hp) {
        var source = player.level().damageSources().generic();
        for (int attempt = 0; attempt < AIM_TRIES; attempt++) {
            // 挨着的种子抽出来的头一个数也挨着，得打散了试，不然有的部位永远轮不到。
            long seed = attempt * SEED_STEP;
            player.getRandom().setSeed(seed);
            if (VanillaDamageFabric.aimedPart(player, source).filter(partId::equals).isEmpty()) {
                continue;
            }
            double before = hp(partId);
            player.getRandom().setSeed(seed);
            player.invulnerableTime = 0;
            player.hurtServer(player.level(), source, (float) VanillaDamageFabric.preferences().vanillaHp(hp));
            if (hp(partId) >= before) {
                throw new IllegalStateException("这一下没落在 " + partId);
            }
            return;
        }
        throw new IllegalStateException("试不出落在 " + partId + " 的随机种子");
    }

    double eyeHp(String organId) {
        return body().getOrganStatesList().stream().filter(organ -> organ.getId().equals(organId))
                .findFirst().orElseThrow().getHp();
    }

    /** 直接打在一只眼上，剂量就是器官 HP。 */
    void hurtEye(String organId, double hp) {
        BodySnapshot body = body();
        String id = UUID.randomUUID().toString();
        var damage = DamageBody.newBuilder().setSourceId("meridian_medical:test").setDamageHp(hp)
                .setHit(HealthTarget.newBuilder().setOrganId(organId)).setDamageType("minecraft:generic")
                .setKind(DamageKind.PIERCING);
        RequestEnvelope envelope = RequestEnvelope.newBuilder().setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(id).setBodyCommand(BodyCommand.newBuilder().setBodyId(body.getId())
                        .setExpectedRevision(body.getRevision()).setDamageBody(damage)).build();
        HealthHostResponse response = MedicalBody.inspect(player).orElseThrow().host()
                .handle(HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(id)
                        .setSubjectId(player.getStringUUID()).setEffect(envelope).build());
        if (!response.hasBody()) {
            throw new IllegalStateException("伤眼被拒绝：" + response);
        }
        HealingFabric.sync(player, response.getBody());
    }

    /** 测试里把一处直接补到 targetHp（经同一个可信入口）。 */
    void restore(String partId, double targetHp) {
        MedicalBody.restorePart(player, MedicalBody.inspect(player).orElseThrow(), partId, targetHp);
    }

    /** 主手拿一叠外治物，走服务端的正式「使用物品」入口按下右键。 */
    void use(Remedy remedy, int count) {
        ItemStack stack = new ItemStack(MedicalItems.item(remedy), count);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.gameMode.useItem(player, player.level(), stack, InteractionHand.MAIN_HAND);
    }

    /** 两条手臂的每块肌肉一口气用掉一半耐力：疲劳到一半。 */
    void tireArms() {
        BodySnapshot body = body();
        var loads = ExertTissues.newBuilder();
        for (var tissue : body.getStructure().getTissuesList()) {
            var capacity = tissue.getCapacity();
            if (!ARM_PARTS.contains(tissue.getPartId()) || capacity.getBurstWatts() <= 0) {
                continue;
            }
            double power = capacity.getBurstWatts() / 2;
            loads.addLoads(ExertTissue.newBuilder().setTissueId(tissue.getId()).setForceNewtons(1)
                    .setPowerWatts(power).setDurationSeconds(capacity.getEnduranceJoules() / 2 / power));
        }
        String id = UUID.randomUUID().toString();
        RequestEnvelope envelope = RequestEnvelope.newBuilder().setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(id).setBodyCommand(BodyCommand.newBuilder().setBodyId(body.getId())
                        .setExpectedRevision(body.getRevision()).setExertTissues(loads)).build();
        HealthHostRequest request = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setSubjectId(player.getStringUUID()).setExertion(envelope).build();
        HealthHostResponse response = HealthHostProtobuf.decodeResponse(MedicalBody.inspect(player).orElseThrow()
                .host().exchange(HealthHostProtobuf.encodeRequest(request)));
        if (!response.hasBody()) {
            throw new IllegalStateException("手臂做功被拒绝：" + response);
        }
    }

    /** 手里的东西不换，再按一下右键：按住不松时客户端就是这样每 4 tick 重发一次。 */
    void useAgain() {
        player.gameMode.useItem(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
    }

    /** 快捷栏上方最后一条提示的翻译键；没有过提示时是空串。 */
    String lastOverlay() {
        String key = "";
        for (var packet : connection.packets()) {
            if (packet instanceof ClientboundSystemChatPacket chat && chat.overlay()
                    && chat.content().getContents() instanceof TranslatableContents text) {
                key = text.getKey();
            }
        }
        return key;
    }

    /** 最后一次发给客户端的这段动作的播放倍率；没放过时抛错。 */
    float playRate(String animation) {
        Float rate = null;
        for (var packet : connection.packets()) {
            if (packet instanceof ClientboundCustomPayloadPacket custom
                    && custom.payload() instanceof AnimationPackets.Payload payload
                    && payload.type() == AnimationPackets.PLAY) {
                PlayRequest request = decode(payload);
                if (request.getAnimationId().equals(animation)) {
                    rate = request.hasPlaybackRate() ? request.getPlaybackRate() : 1f;
                }
            }
        }
        if (rate == null) {
            throw new IllegalStateException("没放过动作 " + animation);
        }
        return rate;
    }

    private static PlayRequest decode(AnimationPackets.Payload payload) {
        try {
            return AnimationPackets.read(payload, PlayRequest.parser());
        } catch (InvalidProtocolBufferException broken) {
            throw new IllegalStateException("动作包解不开", broken);
        }
    }

    int held(Remedy remedy) {
        ItemStack stack = player.getMainHandItem();
        if (!stack.is(MedicalItems.item(remedy))) {
            return 0;
        }
        return stack.getCount();
    }

    /** 这条伤势效果的放大值（0 是 Ⅰ，1 是 Ⅱ）；没挂返回 -1。 */
    int sign(InjurySign sign) {
        MobEffectInstance effect = player.getEffect(InjuryEffects.holder(sign));
        if (effect == null) {
            return -1;
        }
        return effect.getAmplifier();
    }

    /** 客户端撤掉必装的身体视图通道：Human 下一 tick 暂停这具身体，健康宿主对它回 BODY_PAUSED，直到重登。 */
    void dropBodyView() {
        var unregister = new RegistrationPayload(RegistrationPayload.UNREGISTER,
                List.of(Identifier.parse("meridian:body_view")));
        player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(unregister));
    }

    /** 健康宿主对这具身体的 inspect 拒绝码；没被拒绝时为空。 */
    java.util.Optional<FailureCode> inspectFailure() {
        HealthHostRequest request = HealthHostRequest.newBuilder().setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString()).setSubjectId(player.getStringUUID()).setInspect(true)
                .build();
        for (var host : FabricLoader.getInstance().getEntrypoints("meridian_health_host", BodyHealthHost.class)) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(
                    host.exchange(HealthHostProtobuf.encodeRequest(request)));
            if (response.hasFailure()) {
                return java.util.Optional.of(response.getFailure().getCode());
            }
        }
        return java.util.Optional.empty();
    }

    @Override
    public void close() {
        LIVE.remove(this);
        // 真实断线入口让 Human 撤销认领、把玩家移出在线列表。
        connection.disconnectFromClient();
    }
}
