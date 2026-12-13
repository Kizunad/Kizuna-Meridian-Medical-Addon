package dev.kizuna.meridian.medical;

import net.minecraft.server.level.ServerPlayer;

import java.util.Map;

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
}
