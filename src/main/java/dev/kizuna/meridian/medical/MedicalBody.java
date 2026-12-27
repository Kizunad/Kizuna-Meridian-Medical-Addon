package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HealBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.Healing;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.server.BodyHealthHost;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.entity.LivingEntity;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 经公开健康宿主（meridian_health_host）读身体、提交外治的两种健康命令，不碰 Human 的内部类。
 * 夹板拉回是点名部位的 HealBody：框架本身收零 HP 部位的治疗，「零 HP 不受普通治疗」是原版治疗附属算剂量时的规矩。
 * 打回零是点名部位、剂量等于当前 HP 的 DamageBody。都固定读取时的身体版本，失败不换宿主重发。
 */
final class MedicalBody {
    static final String SPLINT_SOURCE = "meridian_medical:splint";
    static final String EYE_SOURCE = "meridian_medical:eye_ointment";
    static final String REBREAK_SOURCE = "meridian_medical:rebreak";
    private static final String REBREAK_TYPE = "meridian_medical:rebreak";
    /**
     * 宿主「这会儿答不出」的拒绝：身体被暂停（含宿主自己结算出错后暂停的那一下）、死亡结算中、传输冻结、
     * 时间待结清、版本刚被别人改过。每刻、每秒的自动流程碰到这些就跳过这一次，不当作编程错误。
     */
    private static final Set<FailureCode> UNAVAILABLE = EnumSet.of(FailureCode.BODY_PAUSED,
            FailureCode.INTERNAL_ERROR, FailureCode.BODY_DEAD, FailureCode.TRANSPORT_FROZEN,
            FailureCode.PENDING_TIME_EVENT, FailureCode.TIME_REQUIRES_SETTLEMENT, FailureCode.REVISION_CONFLICT);
    private static List<BodyHealthHost> hosts = List.of();

    private MedicalBody() {
        // 宿主在初始化时取一次。
    }

    static void bindHosts() {
        // 缺宿主是装配错误：Human 必装，原版治疗附属启动时已经拦过。
        hosts = List.copyOf(FabricLoader.getInstance().getEntrypoints("meridian_health_host", BodyHealthHost.class));
        if (hosts.isEmpty()) {
            throw new IllegalStateException("医疗附属找不到身体宿主 meridian_health_host");
        }
    }

    /** 这个实体的身体；没有被任何宿主认领时为空。 */
    static Optional<Bound> inspect(LivingEntity entity) {
        // 走宿主的进程内查询：同样结清到当前世界时钟、同一份身体，不再编字节、整份校验、再解回来。
        String subjectId = entity.getStringUUID();
        Bound found = null;
        for (BodyHealthHost host : hosts) {
            Optional<BodySnapshot> body;
            try {
                body = host.inspect(subjectId);
            } catch (BodyHealthHost.Rejected rejected) {
                // 和原来收到 failure 回复同样分两类：「这会儿答不出」跳过这一次，其余当作宿主拒绝。
                throw refused(rejected.code());
            }
            if (body.isEmpty()) {
                continue;
            }
            if (found != null) {
                throw new IllegalStateException("身体宿主重复认领：" + subjectId);
            }
            found = new Bound(host, body.get());
        }
        return Optional.ofNullable(found);
    }

    /** 把这一处补到 targetHp（只补不扣）；返回提交后的身体，并让原版治疗附属按它重算血条和伤势。 */
    static BodySnapshot restorePart(LivingEntity entity, Bound bound, String partId, double targetHp) {
        double current = CareTargets.hp(bound.body()).get(partId);
        HealBody heal = HealBody.newBuilder().setSourceId(SPLINT_SOURCE)
                .addDoses(Healing.newBuilder().setTarget(HealthTarget.newBuilder().setPartId(partId))
                        .setHp(targetHp - current)).build();
        BodySnapshot updated = submit(entity, bound, BodyCommand.newBuilder().setHealBody(heal));
        HealingFabric.sync(entity, updated);
        return updated;
    }

    /** 给几个器官各回这么多 HP（只回不扣，不超过上限由调用方保证）；归零的器官也能回。 */
    static BodySnapshot healOrgans(LivingEntity entity, Bound bound, Map<String, Double> doses) {
        HealBody.Builder heal = HealBody.newBuilder().setSourceId(EYE_SOURCE);
        doses.forEach((organId, hp) -> heal.addDoses(Healing.newBuilder()
                .setTarget(HealthTarget.newBuilder().setOrganId(organId)).setHp(hp)));
        BodySnapshot updated = submit(entity, bound, BodyCommand.newBuilder().setHealBody(heal));
        HealingFabric.sync(entity, updated);
        return updated;
    }

    /** 把这一处剩的 HP 扣光（接骨中挨了重击）；返回提交后的身体。 */
    static BodySnapshot breakPart(LivingEntity entity, Bound bound, String partId) {
        double current = CareTargets.hp(bound.body()).get(partId);
        DamageBody damage = DamageBody.newBuilder().setSourceId(REBREAK_SOURCE).setDamageHp(current)
                .setHit(HealthTarget.newBuilder().setPartId(partId)).setDamageType(REBREAK_TYPE)
                .setKind(DamageKind.BLUNT).build();
        BodySnapshot updated = submit(entity, bound, BodyCommand.newBuilder().setDamageBody(damage));
        HealingFabric.sync(entity, updated);
        return updated;
    }

    private static BodySnapshot submit(LivingEntity entity, Bound bound, BodyCommand.Builder command) {
        // 请求身份、身体身份和版本在读取后固定，宿主拒绝就是失败，不刷新版本重发。
        String requestId = UUID.randomUUID().toString();
        RequestEnvelope envelope = RequestEnvelope.newBuilder().setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId).setBodyCommand(command.setBodyId(bound.body().getId())
                        .setExpectedRevision(bound.body().getRevision())).build();
        HealthHostRequest request = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setSubjectId(entity.getStringUUID()).setEffect(envelope).build();
        HealthHostResponse response = exchange(bound.host(), request);
        if (!response.hasBody() || !response.getBody().getId().equals(bound.body().getId())) {
            throw new IllegalStateException("身体宿主没有返回同一具身体：" + entity.getStringUUID());
        }
        return response.getBody();
    }

    private static HealthHostResponse exchange(BodyHealthHost host, HealthHostRequest request) {
        // 走宿主的进程内对象入口，整份身体不再编字节、解开；请求号和拒绝照旧核，拒绝不当作未绑定。
        HealthHostResponse response = host.handle(request);
        if (!response.getRequestId().equals(request.getRequestId())) {
            throw new IllegalStateException("身体宿主响应身份不匹配");
        }
        if (response.hasFailure()) {
            throw refused(response.getFailure().getCode());
        }
        return response;
    }

    private static RuntimeException refused(FailureCode code) {
        // 宿主拒绝不当作未绑定，免得失败以后还扣了东西。
        if (UNAVAILABLE.contains(code)) {
            return new Unavailable(code);
        }
        return new IllegalStateException("身体宿主拒绝：" + code);
    }

    /** 宿主这会儿答不出这具身体；调用方跳过这一次，下回再查。 */
    static final class Unavailable extends RuntimeException {
        private final FailureCode code;

        Unavailable(FailureCode code) {
            super("身体宿主暂时答不出：" + code, null, false, false);
            this.code = code;
        }

        FailureCode code() {
            return code;
        }
    }

    /** 读到的身体和认领它的宿主。 */
    record Bound(BodyHealthHost host, BodySnapshot body) {
    }
}
