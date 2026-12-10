package dev.kizuna.meridian.medical;

import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.minecraft.server.level.ServerPlayer;

/**
 * 外治动作：PA 的 medical 组五段（缠绕腿、臂、躯干，上夹板腿、臂）。剪辑按原长做，
 * 读条比剪辑长时按比例放慢，让最后一下缠好落在读满那一刻；比剪辑短时按原速播。
 */
final class MedicalAnimations {
    private MedicalAnimations() {
        // 只有静态调用。
    }

    static String clip(Remedy remedy, CareTargets.Region region) {
        // 夹板只上四肢；手、手臂共用臂那段。
        if (remedy.kind() == Remedy.Kind.SPLINT) {
            if (region == CareTargets.Region.LEG) {
                return "medical_splint_leg";
            }
            return "medical_splint_arm";
        }
        return switch (region) {
            case LEG -> "medical_wrap_leg";
            case ARM -> "medical_wrap_arm";
            case TORSO -> "medical_wrap_torso";
        };
    }

    /** 这件外治物的动作剪辑原长。 */
    static int clipTicks(Remedy remedy) {
        return remedy.kind() == Remedy.Kind.SPLINT ? MedicalCare.SPLINT_CLIP_TICKS : MedicalCare.WRAP_CLIP_TICKS;
    }

    static void play(ServerPlayer player, Remedy remedy, String clip, int useTicks) {
        // PA 的播放倍率只能放慢 (0, 1]：读条比剪辑短时按原速播，读满时由 release 的 stop 收住。
        float rate = Math.min(1f, (float) clipTicks(remedy) / useTicks);
        ServerPlayerAnimations.playFrom(player, clip, player.level().getGameTime(), rate);
    }

    static void stop(ServerPlayer player, String clip) {
        ServerPlayerAnimations.stop(player, clip);
    }
}
