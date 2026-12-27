package dev.kizuna.meridian.medical;

import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.minecraft.server.level.ServerPlayer;

/**
 * 外治动作的起和收：放 PA 剪辑，同时把手里该画什么同步出去（{@link Handling}）。剪辑按原长做，
 * 读条比剪辑长时按比例放慢，让最后一下落在读满那一刻；比剪辑短时按原速播。
 */
final class MedicalAnimations {
    private MedicalAnimations() {
        // 只有静态调用。
    }

    static void play(ServerPlayer player, CareMotion motion, String item, int useTicks) {
        // PA 的播放倍率只能放慢 (0, 1]：读条比剪辑短时按原速播，读满时由 release 的 stop 收住。
        float rate = Math.min(1f, (float) motion.ticks() / useTicks);
        long now = player.level().getGameTime();
        ServerPlayerAnimations.playFrom(player, motion.clip(), now, rate);
        player.setAttached(Handling.TYPE, new Handling(motion.clip(), motion.ticks(), item, now, useTicks));
    }

    static void stop(ServerPlayer player, CareMotion motion) {
        ServerPlayerAnimations.stop(player, motion.clip());
        Handling current = player.getAttached(Handling.TYPE);
        if (current != null && current.clip().equals(motion.clip())) {
            player.removeAttached(Handling.TYPE);
        }
    }
}
