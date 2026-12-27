package dev.kizuna.meridian.medical;

import net.minecraft.world.phys.Vec3;

/** 拄拐的步幅：走了多远、停没停、离没离地。按水平距离数圈，快慢变了拐尖也不打滑。 */
final class Stride {
    /** 拐一下、两脚各一步，一整圈走这么多格（剪辑定的）。 */
    static final double CYCLE_BLOCKS = 0.8;
    /** 位置包到得不匀，下台阶也会离地一两刻：连着这么多刻才算真停、真离地。 */
    static final int GRACE_TICKS = 5;
    private static final double STILL_BLOCKS = 1e-3;
    /** 一刻挪这么远是传送，不算走。 */
    private static final double TELEPORT_BLOCKS = 2;
    private Vec3 previous;
    private double cycles;
    private int still = GRACE_TICKS;
    private int airborne;

    /** 推一刻；yaw 是身体朝向（度）。 */
    void step(Vec3 position, float yaw, boolean onGround) {
        Vec3 moved = previous == null ? Vec3.ZERO : position.subtract(previous);
        previous = position;
        double distance = Math.hypot(moved.x, moved.z);
        airborne = onGround ? 0 : airborne + 1;
        if (distance < STILL_BLOCKS || distance > TELEPORT_BLOCKS) {
            still++;
            return;
        }
        still = 0;
        double radians = Math.toRadians(yaw);
        double forward = -Math.sin(radians) * moved.x + Math.cos(radians) * moved.z;
        // 横着走也按往前算，明显在倒退才倒着推。
        cycles += forward < -distance / 2 ? -distance / CYCLE_BLOCKS : distance / CYCLE_BLOCKS;
    }

    boolean walking() {
        return still < GRACE_TICKS;
    }

    boolean grounded() {
        return airborne < GRACE_TICKS;
    }

    /** 一圈里的进度，[0, 1)。 */
    float progress() {
        // 双精度的小数部分转单精度可能舍入到 1，压回去。
        return Math.min((float) (cycles - Math.floor(cycles)), Math.nextDown(1f));
    }
}
