package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.server.BodyHealthHost;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.LoggerFactory;

/**
 * 医疗读身体改走宿主进程内入口（BODY-INSPECT-ROLLOUT，orch 12-17）：同一刻 MedicalBody.inspect 读到的，
 * 必须和改前经字节入口挨个问全部宿主读到的一样（认领与否、哪个宿主、身体）；顺带量两种读法每次的耗时，
 * 打进日志「MEDREAD-BENCH」行，只看数不卡快慢。
 */
public final class MedicalInspectGameTest {
    private static final int TIMEOUT = MedicalTestPlayer.SPAWN_GRACE_TICKS + 200;
    private static final int SETTLE_TICKS = 20;
    private static final int WARMUP = 20;
    private static final int READS = 100;
    private static final int WRITES = 40;
    private static final String LIMB = "left_thigh";
    private static final double RESTORED_HP = 2;

    @GameTest(maxTicks = TIMEOUT)
    public void medicalReadMatchesTheByteRoundTripOfTheSameTick(GameTestHelper context) {
        MedicalTestPlayer patient = new MedicalTestPlayer(context, new BlockPos(1, 2, 1));
        List<LivingEntity> subjects = new ArrayList<>();
        subjects.add(patient.player);
        subjects.add(context.spawn(EntityTypes.VILLAGER, new BlockPos(3, 2, 3)));
        subjects.add(context.spawn(EntityTypes.ZOMBIE, new BlockPos(5, 2, 5)));
        subjects.add(context.spawn(EntityTypes.COW, new BlockPos(5, 2, 2)));
        List<BodyHealthHost> hosts = FabricLoader.getInstance()
                .getEntrypoints("meridian_health_host", BodyHealthHost.class);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            // 带伤的身体才像真用法：右上臂打断、左小腿打一半。
            patient.hit("right_upper_arm", 15);
            patient.hit("left_lower_leg", 9);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                int claimed = 0;
                for (LivingEntity subject : subjects) {
                    Optional<MedicalBody.Bound> direct = MedicalBody.inspect(subject);
                    Optional<Old> bytes = byteRoundTrip(hosts, subject.getStringUUID());
                    String who = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(subject.getType()).getPath();
                    context.assertTrue(direct.isPresent() == bytes.isPresent(),
                            "认领不一致：" + who + " 进程内 " + direct.isPresent() + " / 字节 " + bytes.isPresent());
                    if (direct.isPresent()) {
                        claimed++;
                        context.assertTrue(direct.get().host() == bytes.get().host(), "认领的宿主不同：" + who);
                        context.assertTrue(direct.get().body().equals(bytes.get().body()), "身体不同：" + who
                                + " 修订号 " + direct.get().body().getRevision() + " / " + bytes.get().body().getRevision());
                    }
                }
                context.assertTrue(MedicalBody.inspect(patient.player).isPresent(), "带伤玩家应当被认领");
                context.assertTrue(claimed >= 2, "至少玩家和一个类人要被认领，实际 " + claimed);
                var log = LoggerFactory.getLogger("meridian_medical_test");
                var line = new StringBuilder("MEDREAD-BENCH claimed=").append(claimed);
                for (LivingEntity subject : subjects) {
                    if (MedicalBody.inspect(subject).isEmpty()) {
                        continue;
                    }
                    for (int index = 0; index < WARMUP; index++) {
                        MedicalBody.inspect(subject);
                        byteRoundTrip(hosts, subject.getStringUUID());
                    }
                    long[] directNanos = new long[READS];
                    long[] byteNanos = new long[READS];
                    for (int index = 0; index < READS; index++) {
                        long start = System.nanoTime();
                        MedicalBody.inspect(subject);
                        directNanos[index] = System.nanoTime() - start;
                        start = System.nanoTime();
                        byteRoundTrip(hosts, subject.getStringUUID());
                        byteNanos[index] = System.nanoTime() - start;
                    }
                    line.append(' ').append(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(subject.getType()).getPath())
                            .append(" inspect[ms] median=").append(ms(directNanos, 50)).append(" p90=").append(ms(directNanos, 90))
                            .append(" bytes[ms] median=").append(ms(byteNanos, 50)).append(" p90=").append(ms(byteNanos, 90))
                            .append(';');
                }
                log.info(line.toString());
                patient.close();
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void medicalWritesMatchTheByteEntry(GameTestHelper context) {
        // 打断、拉回各交一次：走对象入口的和只给字节入口的，改的字段、版本步进、这一处的 HP 都相同。
        LivingEntity direct = context.spawn(EntityTypes.VILLAGER, new BlockPos(2, 2, 2));
        LivingEntity bytes = context.spawn(EntityTypes.VILLAGER, new BlockPos(5, 2, 5));
        context.runAfterDelay(SETTLE_TICKS, () -> {
            int[] handled = new int[1];
            for (boolean restore : new boolean[] {false, true}) {
                var byObject = write(direct, restore, host -> counting(host, handled));
                var byBytes = write(bytes, restore, host -> host::exchange);
                String step = restore ? "拉回" : "打断";
                context.assertTrue(!changed(byObject.before(), byObject.after()).isEmpty(), step + "什么都没改");
                context.assertTrue(changed(byObject.before(), byObject.after())
                        .equals(changed(byBytes.before(), byBytes.after())), step + "改的字段不同："
                        + changed(byObject.before(), byObject.after()) + " / " + changed(byBytes.before(), byBytes.after()));
                context.assertTrue(byObject.after().getRevision() - byObject.before().getRevision()
                        == byBytes.after().getRevision() - byBytes.before().getRevision(), step + "的版本步进不同");
                context.assertTrue(CareTargets.hp(byObject.after()).get(LIMB)
                        .equals(CareTargets.hp(byBytes.after()).get(LIMB)), step + "后的 HP 不同");
            }
            context.assertTrue(handled[0] == 2, "两次提交都该走对象入口，实际 " + handled[0]);
            long[] objectNanos = new long[WRITES];
            long[] byteNanos = new long[WRITES];
            for (int index = 0; index < WRITES; index++) {
                boolean restore = index % 2 == 1;
                objectNanos[index] = write(direct, restore, host -> host).nanos();
                byteNanos[index] = write(bytes, restore, host -> host::exchange).nanos();
            }
            LoggerFactory.getLogger("meridian_medical_test").info(
                    "MEDWRITE-BENCH object[ms] median={} p90={} bytes[ms] median={} p90={}",
                    ms(objectNanos, 50), ms(objectNanos, 90), ms(byteNanos, 50), ms(byteNanos, 90));
            direct.discard();
            bytes.discard();
            context.succeed();
        });
    }

    private record Written(BodySnapshot before, BodySnapshot after, long nanos) {
    }

    private static Written write(LivingEntity entity, boolean restore,
                                 java.util.function.UnaryOperator<BodyHealthHost> entry) {
        // 读身体不计时，只量一次提交（含提交后的血条同步，两边都有）。
        MedicalBody.Bound bound = MedicalBody.inspect(entity).orElseThrow();
        var through = new MedicalBody.Bound(entry.apply(bound.host()), bound.body());
        long start = System.nanoTime();
        BodySnapshot after = restore ? MedicalBody.restorePart(entity, through, LIMB, RESTORED_HP)
                : MedicalBody.breakPart(entity, through, LIMB);
        return new Written(bound.body(), after, System.nanoTime() - start);
    }

    private static BodyHealthHost counting(BodyHealthHost inner, int[] handled) {
        return new BodyHealthHost() {
            @Override
            public byte[] exchange(byte[] request) {
                throw new IllegalStateException("写身体走了字节入口");
            }

            @Override
            public HealthHostResponse handle(HealthHostRequest request) {
                handled[0]++;
                return inner.handle(request);
            }
        };
    }

    /** 两份身体之间变了哪些字段；两个人体质可以不同，比变了什么、不比绝对值。 */
    private static java.util.Set<String> changed(BodySnapshot before, BodySnapshot after) {
        var names = new java.util.TreeSet<String>();
        for (var field : BodySnapshot.getDescriptor().getFields()) {
            if (!before.getField(field).equals(after.getField(field))) {
                names.add(field.getName());
            }
        }
        return names;
    }

    private record Old(BodyHealthHost host, BodySnapshot body) {
    }

    /** 改前的读法：编一份 INSPECT 请求字节问每个宿主，未绑定的跳过，认领的那个算数。 */
    private static Optional<Old> byteRoundTrip(List<BodyHealthHost> hosts, String subjectId) {
        String requestId = UUID.randomUUID().toString();
        byte[] payload = HealthHostProtobuf.encodeRequest(HealthHostRequest.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION).setRequestId(requestId)
                .setSubjectId(subjectId).setInspect(true).build());
        Old found = null;
        for (BodyHealthHost host : hosts) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            if (!response.getRequestId().equals(requestId) || response.hasFailure()) {
                throw new IllegalStateException("字节入口拒绝：" + subjectId);
            }
            if (response.hasUnbound()) {
                continue;
            }
            found = new Old(host, response.getBody());
        }
        return Optional.ofNullable(found);
    }

    private static String ms(long[] nanos, int percentile) {
        long[] sorted = nanos.clone();
        Arrays.sort(sorted);
        return String.format("%.3f", sorted[Math.min(sorted.length - 1, sorted.length * percentile / 100)] / 1e6);
    }
}
