package dev.kizuna.meridian.medical.clienttest;

import net.minecraft.world.phys.Vec3;

/**
 * 实拍用的定机位：原版只在镜头挂在自己身上时才画自己（挂到别的实体上就看不见本人），所以镜头仍挂在玩家身上、
 * 切第三人称，每帧算完镜头以后再把位置和朝向钉到这里给的值上（见 mixin.SideCameraMixin）。null 表示不钉。
 */
public final class SideCamera {
    public record Pin(Vec3 position, float yaw, float pitch) {
    }

    private static volatile Pin pin;

    private SideCamera() {
    }

    public static Pin pin() {
        return pin;
    }

    /** 从 eye 看向 target。 */
    public static void look(Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        pin = new Pin(eye, yaw, pitch);
    }

    public static void release() {
        pin = null;
    }
}
