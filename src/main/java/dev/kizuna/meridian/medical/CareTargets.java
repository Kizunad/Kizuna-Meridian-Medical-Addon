package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.healing.injury.InjuryGroup;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.PartDefinition;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 治哪一处：只从身体快照和伤势配置里的部位分组算，不认识人体。
 * 包扎挑 HP 比例最低的掉了血、没归零、不在接骨中、还没包着的一处（身上缠着包扎或回血加成还在算的都算包着）；夹板只挑断了的四肢和骨盆（HP 不高于上限的 brokenRatio，
 * 归零的、睡一觉自愈回到一点点的都算），不在接骨中，腿在前，惯用手那条臂其次。
 */
public final class CareTargets {
    private CareTargets() {
        // 只有静态规则。
    }

    /** 动作和声音按哪一块身体放：腿（含胯）、手臂（含手）、躯干和头。 */
    public enum Region { LEG, ARM, TORSO }

    public static Optional<String> choose(Remedy remedy, BodySnapshot body, InjuryConfig injury, CareState care,
                                          boolean mainArmLeft, double brokenRatio) {
        // 死了的身体谁也治不了。
        if (body.getVitality().getDead()) {
            return Optional.empty();
        }
        if (remedy.kind() == Remedy.Kind.TOURNIQUET) {
            return Tourniquets.choose(body, care);
        }
        if (remedy.kind() == Remedy.Kind.SLING) {
            return ArmSlings.choose(body, injury, care, mainArmLeft, brokenRatio);
        }
        if (remedy.kind() == Remedy.Kind.EYE) {
            return EyeCovers.choose(body, care);
        }
        if (remedy.kind() == Remedy.Kind.SPLINT) {
            return brokenLimb(body, injury, care, mainArmLeft, brokenRatio);
        }
        return worstWound(remedy, body, care);
    }

    /** 这一处现在还能不能用这件治：读条读满时再核一遍，读条中情况变了就不扣东西。 */
    public static boolean stillTreatable(Remedy remedy, String partId, BodySnapshot body, CareState care,
                                         double brokenRatio) {
        if (body.getVitality().getDead()) {
            return false;
        }
        if (remedy.kind() == Remedy.Kind.TOURNIQUET) {
            return !care.tied().containsKey(partId);
        }
        if (remedy.kind() == Remedy.Kind.SLING) {
            // 读条只有几秒，断臂不会自己好；只核还没吊着别的。
            return care.slung().isEmpty();
        }
        if (remedy.kind() == Remedy.Kind.EYE) {
            return EyeCovers.hurt(body).containsKey(partId) && EyeCovers.treatable(partId, care);
        }
        double hp = hp(body).getOrDefault(partId, -1.0);
        double maximum = maxima(body).getOrDefault(partId, 0.0);
        if (remedy.kind() == Remedy.Kind.SPLINT) {
            return broken(hp, maximum, brokenRatio) && !care.setting().containsKey(partId);
        }
        return hp > 0 && hp < maximum && !care.setting().containsKey(partId) && !dressed(remedy, partId, care);
    }

    /**
     * 这一处已经包着：身上缠着一件包扎，或者回血加成还在算。包着的不再挑，免得一卷卷叠在同一处。
     * 只抹了金疮药的那处，外面还能再缠一层布条或绷带。
     */
    static boolean dressed(Remedy remedy, String partId, CareState care) {
        if (care.worn(partId, false).isPresent()) {
            return true;
        }
        CareState.Dressed dressed = care.dressed().get(partId);
        boolean overSalve = remedy == Remedy.CLOTH_STRIP || remedy == Remedy.BANDAGE;
        return dressed != null && !(overSalve && dressed.salved());
    }

    public static Region region(String partId, InjuryConfig injury) {
        Map<InjuryGroup, List<String>> parts = injury.parts();
        if (parts.get(InjuryGroup.LEG).contains(partId) || parts.get(InjuryGroup.HIP).contains(partId)) {
            return Region.LEG;
        }
        for (InjuryGroup group : List.of(InjuryGroup.LEFT_ARM, InjuryGroup.RIGHT_ARM, InjuryGroup.LEFT_HAND,
                InjuryGroup.RIGHT_HAND)) {
            if (parts.get(group).contains(partId)) {
                return Region.ARM;
            }
        }
        return Region.TORSO;
    }

    /** 这一处是不是腿（摔落打回只看腿）。 */
    public static boolean isLeg(String partId, InjuryConfig injury) {
        return injury.parts().get(InjuryGroup.LEG).contains(partId);
    }

    /** 这一下打在这一处的原始伤害：这一处扣的（含别处溢过来的），加上从这一处溢出去、它自己没扛住的余量。 */
    public static double rawHit(DamageResolution resolution, String partId) {
        double hit = 0;
        for (HpLoss loss : resolution.getLossesList()) {
            if (loss.getTarget().getPartId().equals(partId)) {
                hit += loss.getHp();
            }
        }
        if (resolution.getSpillover().getSource().getPartId().equals(partId)) {
            hit += resolution.getSpillover().getOverflowHp();
        }
        return hit;
    }

    private static Optional<String> worstWound(Remedy remedy, BodySnapshot body, CareState care) {
        // 掉了血（低于上限）、没归零、不在接骨中、还没包着；比例最低的那处，一样低时按构型顺序取先的。
        Map<String, Double> hp = hp(body);
        List<PartDefinition> wounded = new ArrayList<>();
        for (PartDefinition part : body.getStructure().getPartsList()) {
            double current = hp.getOrDefault(part.getId(), 0.0);
            if (current > 0 && current < part.getMaxHp() && !care.setting().containsKey(part.getId())
                    && !dressed(remedy, part.getId(), care)) {
                wounded.add(part);
            }
        }
        return wounded.stream()
                .min(Comparator.comparingDouble(part -> hp.get(part.getId()) / part.getMaxHp()))
                .map(PartDefinition::getId);
    }

    private static Optional<String> brokenLimb(BodySnapshot body, InjuryConfig injury, CareState care,
                                               boolean mainArmLeft, double brokenRatio) {
        // 按「腿、骨盆、惯用手那条臂、另一条臂、惯用手、另一只手」的次序，取第一处断了、不在接骨中的。
        // 骨盆是用户 12-04 暂定加的（腹、眼不归夹板）。
        Map<String, Double> hp = hp(body);
        Map<String, Double> maxima = maxima(body);
        Map<InjuryGroup, List<String>> parts = injury.parts();
        List<InjuryGroup> order = List.of(InjuryGroup.LEG, InjuryGroup.HIP, InjuryGroup.RIGHT_ARM,
                InjuryGroup.LEFT_ARM, InjuryGroup.RIGHT_HAND, InjuryGroup.LEFT_HAND);
        if (mainArmLeft) {
            order = List.of(InjuryGroup.LEG, InjuryGroup.HIP, InjuryGroup.LEFT_ARM, InjuryGroup.RIGHT_ARM,
                    InjuryGroup.LEFT_HAND, InjuryGroup.RIGHT_HAND);
        }
        for (InjuryGroup group : order) {
            for (String partId : parts.get(group)) {
                boolean present = hp.containsKey(partId);
                if (present && broken(hp.get(partId), maxima.get(partId), brokenRatio)
                        && !care.setting().containsKey(partId)) {
                    return Optional.of(partId);
                }
            }
        }
        return Optional.empty();
    }

    static boolean broken(double hp, double maximum, double brokenRatio) {
        return hp >= 0 && hp <= maximum * brokenRatio;
    }

    static Map<String, Double> hp(BodySnapshot body) {
        return body.getPartStatesList().stream()
                .collect(Collectors.toMap(part -> part.getId(), part -> part.getHp()));
    }

    static Map<String, Double> maxima(BodySnapshot body) {
        return body.getStructure().getPartsList().stream()
                .collect(Collectors.toMap(PartDefinition::getId, PartDefinition::getMaxHp));
    }
}
