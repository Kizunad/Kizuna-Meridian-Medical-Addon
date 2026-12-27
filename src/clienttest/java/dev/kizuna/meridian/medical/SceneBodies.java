package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.meridian.human.server.HumanWoundRules;
import dev.kizuna.meridian.human.server.HumanWounds;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** 客户端实拍用：放在医疗的包里，借外治的正式入口把身上每一处补满（零 HP 的也补）、清掉外治状态。 */
public final class SceneBodies {
    private SceneBodies() {
    }

    public static void restoreAll(ServerPlayer player) {
        MedicalCare.putState(player, CareState.EMPTY);
        var bound = MedicalBody.inspect(player).orElseThrow();
        Map<String, Double> maxima = CareTargets.maxima(bound.body());
        for (var part : CareTargets.hp(bound.body()).entrySet()) {
            double maximum = maxima.get(part.getKey());
            if (part.getValue() < maximum) {
                MedicalBody.restorePart(player, MedicalBody.inspect(player).orElseThrow(), part.getKey(), maximum);
            }
        }
    }

    /** 这一处上夹板的结果：接骨中、拉回上限的 restore_ratio（不拍读条）。 */
    public static void splint(ServerPlayer player, String partId) {
        long until = player.level().getGameTime() + 6000;
        MedicalCare.putState(player, MedicalCare.stateOf(player).set(partId, until));
        var bound = MedicalBody.inspect(player).orElseThrow();
        double maximum = CareTargets.maxima(bound.body()).get(partId);
        MedicalBody.restorePart(player, bound, partId, maximum * MedicalMod.config().splint().restoreRatio());
    }

    /** 直接打在一只眼上，剂量是器官 HP。 */
    public static void hurtEye(ServerPlayer player, String organId, double hp) {
        var bound = MedicalBody.inspect(player).orElseThrow();
        String id = UUID.randomUUID().toString();
        var damage = DamageBody.newBuilder().setSourceId("meridian_medical:scene").setDamageHp(hp)
                .setHit(HealthTarget.newBuilder().setOrganId(organId)).setDamageType("minecraft:generic")
                .setKind(DamageKind.PIERCING);
        var envelope = RequestEnvelope.newBuilder().setProtocolVersion(MeridianProtocol.VERSION).setRequestId(id)
                .setBodyCommand(BodyCommand.newBuilder().setBodyId(bound.body().getId())
                        .setExpectedRevision(bound.body().getRevision()).setDamageBody(damage)).build();
        var response = bound.host().handle(HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setSubjectId(player.getStringUUID()).setEffect(envelope).build());
        if (!response.hasBody()) {
            throw new IllegalStateException("伤眼被拒绝：" + response);
        }
        HealingFabric.sync(player, response.getBody());
        // 这里绕过了正式的受伤入口，没人告诉伤口显示：叫它重新看一眼。
        HumanWoundHost.set(player, HumanWoundHost.of(player));
    }

    /** 这一处补到上限的 ratio。 */
    public static void heal(ServerPlayer player, String partId, double ratio) {
        var bound = MedicalBody.inspect(player).orElseThrow();
        MedicalBody.restorePart(player, bound, partId, CareTargets.maxima(bound.body()).get(partId) * ratio);
    }

    /** 贴着膏药、勒着止血带、吊着手臂，直接摆成那样，不拍读条。 */
    public static void plaster(ServerPlayer player, String partId) {
        long now = player.level().getGameTime();
        MedicalCare.putState(player, MedicalCare.stateOf(player).wear(partId, Remedy.PLASTER, now));
    }

    public static void tie(ServerPlayer player, String partId) {
        MedicalCare.putState(player, MedicalCare.stateOf(player).tie(partId, player.level().getGameTime()));
    }

    public static void sling(ServerPlayer player, String partId) {
        MedicalCare.putState(player, MedicalCare.stateOf(player).sling(partId));
    }

    /** 当作这只眼已经盖着养了很久：下一秒结清时回满。 */
    public static void agePatch(ServerPlayer player, String organId) {
        MedicalCare.putState(player, MedicalCare.stateOf(player).payEye(organId, 0, false));
    }

    /** 按正式规则推进到几个游戏日以后：长好的伤口消掉，重的留疤。 */
    public static void ageWounds(ServerPlayer player, long ticks) {
        var body = MedicalBody.inspect(player).orElseThrow().body();
        Map<String, Double> maxima = body.getStructure().getPartsList().stream()
                .collect(Collectors.toMap(part -> part.getId(), part -> part.getMaxHp()));
        var parts = body.getPartStatesList().stream().collect(Collectors.toMap(part -> part.getId(),
                part -> new HumanWounds.Hp(part.getHp(), maxima.get(part.getId()))));
        HumanWoundHost.set(player, HumanWoundHost.of(player)
                .advance(player.level().getGameTime() + ticks, parts, HumanWoundRules.configured()));
    }

    /** 从背包的「脱掉」列表把身上的全取下。 */
    public static void takeOffAll(ServerPlayer player) {
        var storage = (PlayerStorage) player;
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWornWearables().build());
    }

    public static ItemStack crutch() {
        return new ItemStack(Crutches.item());
    }

    /** 两只眼还剩多少，写进实拍记录。 */
    public static String eyes(ServerPlayer player) {
        return EyeCovers.hurt(MedicalBody.inspect(player).orElseThrow().body()).toString();
    }
}
