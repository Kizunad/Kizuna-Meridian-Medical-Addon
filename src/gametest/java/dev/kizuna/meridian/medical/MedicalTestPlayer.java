package dev.kizuna.meridian.medical;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.healing.fabric.InjuryEffects;
import dev.kizuna.meridian.healing.injury.InjurySign;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * 经过真实登录的生存模式测试玩家：Human 给他绑真的人体（大腿 25、小腿 18、足 10、上臂 15、前臂 12、手 8、胸 40），
 * 只把网络传输层换成内存连接。放在测试场地里，悬空不掉（摔落用例自己调摔落伤害）。
 */
final class MedicalTestPlayer implements AutoCloseable {
    /** 玩家进服后 3 秒无敌（原版出生保护），伤害要等它过去。 */
    static final int SPAWN_GRACE_TICKS = 70;
    private static final int NAME_ID_LENGTH = 8;
    private static final int NEXT_TICK = 1;
    final ServerPlayer player;
    private final RecordingConnection connection;
    private final GameTestHelper context;
    private boolean closed;

    MedicalTestPlayer(GameTestHelper context, BlockPos spot) {
        this.context = context;
        var world = context.getLevel();
        UUID playerId = UUID.randomUUID();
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
        driveTick();
    }

    /** 测试连接不在服务端的连接列表里，没人替玩家调每 tick 的处理；这里每个游戏 tick 替他调一次。 */
    private void driveTick() {
        context.runAfterDelay(NEXT_TICK, () -> {
            if (closed) {
                return;
            }
            player.doTick();
            driveTick();
        });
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

    @Override
    public void close() {
        closed = true;
        // 真实断线入口让 Human 撤销认领、把玩家移出在线列表。
        connection.disconnectFromClient();
    }
}
