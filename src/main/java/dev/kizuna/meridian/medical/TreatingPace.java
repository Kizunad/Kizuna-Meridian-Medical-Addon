package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.healing.injury.InjuryGroup;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;

import java.util.HashSet;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * 给自己包扎、上夹板的手速，常人无伤不累是 1。看两条手臂（含手）上能发力的肌肉：每块取此刻的力量、爆发、耐力
 * 各自和基础值之比的平均，再乘动作速度曲线；伤势、疲劳、训练成长和增减益已由 Framework 算进这三项。
 * 一条手臂按最慢的那块算，两条手臂取平均——伤了一只手，另一只照常，合起来慢下来。
 */
public final class TreatingPace {
    /** 没有手臂肌肉的身体按常人算。 */
    public static final double NORMAL = 1;
    private static final int CAPACITIES = 3;

    private TreatingPace() {
        // 纯计算。
    }

    public static double of(BodyMessages.BodySnapshot message, InjuryConfig injury) {
        BodySnapshot body = BodyProtobuf.fromMessage(message);
        OptionalDouble left = arm(body, partsOf(injury, InjuryGroup.LEFT_ARM, InjuryGroup.LEFT_HAND));
        OptionalDouble right = arm(body, partsOf(injury, InjuryGroup.RIGHT_ARM, InjuryGroup.RIGHT_HAND));
        return bothArms(left, right);
    }

    /** 两条手臂取平均；构型里只有一条就按那条算。 */
    static double bothArms(OptionalDouble left, OptionalDouble right) {
        if (left.isEmpty() && right.isEmpty()) {
            return NORMAL;
        }
        double present = left.isPresent() && right.isPresent() ? 2 : 1;
        return (left.orElse(0) + right.orElse(0)) / present;
    }

    /** 一块肌肉的快慢：三项能力各占三分之一，再乘动作速度曲线。 */
    static double muscle(Anatomy.TissueCapacity now, Anatomy.TissueCapacity base, double tempo) {
        double sum = now.strengthNewtons() / base.strengthNewtons() + now.burstWatts() / base.burstWatts()
                + now.enduranceJoules() / base.enduranceJoules();
        return sum / CAPACITIES * tempo;
    }

    /**
     * 这一次读条多少 tick：常人时长除以手速，手速先夹进配置范围。动作剪辑只能放慢不能加快，
     * 所以手再快也不短过剪辑原长，读条和动作始终一起走完；配置本身就比剪辑短的，以配置为最短。
     */
    static int useTicks(int normalTicks, int clipTicks, double pace, MedicalConfig.Pace limits) {
        double clamped = Math.clamp(pace, limits.minimum(), limits.maximum());
        int shortest = Math.min(normalTicks, clipTicks);
        return Math.max(shortest, (int) Math.round(normalTicks / clamped));
    }

    private static OptionalDouble arm(BodySnapshot body, Set<String> parts) {
        // 皮肤、骨骼这类不发力的组织三项都是零，不算。
        return body.structure().tissues().stream()
                .filter(tissue -> parts.contains(tissue.partId().value()) && working(tissue.capacity()))
                .mapToDouble(tissue -> muscle(TissueCapabilities.available(body, tissue.id()), tissue.capacity(),
                        TissueCapabilities.tempoMultiplier(body, tissue.id())))
                .min();
    }

    private static boolean working(Anatomy.TissueCapacity capacity) {
        return capacity.strengthNewtons() > 0 && capacity.burstWatts() > 0 && capacity.enduranceJoules() > 0;
    }

    private static Set<String> partsOf(InjuryConfig injury, InjuryGroup arm, InjuryGroup hand) {
        Set<String> parts = new HashSet<>(injury.parts().get(arm));
        parts.addAll(injury.parts().get(hand));
        return parts;
    }
}
