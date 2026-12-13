package dev.kizuna.meridian.medical;

/**
 * 断臂怎么甩、断腿怎么跛：纯计算，客户端每 tick 喂一次身体的运动，渲染时取角度叠到原版走路姿势上。
 * <p>
 * 断臂当成挂在肩上的摆：自己不发力，只被身体带着走。往前一冲它往后荡，一停往前甩；
 * 跑起来每一步的颠簸把它荡起来，但和步子对不上拍；转弯时被甩向弯外，身子原地一拧它就落在后面。
 * 阻尼很小，所以停下以后还要晃几下才垂直。轻重（{@link LimbGait}）越大，被带得越狠、阻尼越小。
 * <p>
 * 角度用原版模型的约定（弧度）：x 正是手臂往后，z 正是向身体右侧摆（右臂向外、左臂向里）。
 * 一个人一份，客户端按实体存着。
 */
public final class LimbSwing {
    /** 摆的回正：周期约一秒（20 tick），手臂垂着自己荡回来的快慢。 */
    static final double SPRING = 0.1;
    /** 重 1 时的阻尼；轻一些控制住一点，阻尼往 {@link #DAMPING_CONTROLLED} 靠。 */
    static final double DAMPING_LOOSE = 0.06;
    static final double DAMPING_CONTROLLED = 0.16;
    /** 身体前后加速度（格/tick²）带出的摆角加速度。 */
    static final double FORWARD_DRIVE = 1.6;
    /** 身体左右加速度（含转弯的向心加速度）带出的侧摆。 */
    static final double SIDE_DRIVE = 2.2;
    /** 身子每 tick 拧多少弧度，挂在肩上的手臂落后多少。 */
    static final double TWIST_DRIVE = 0.35;
    /** 跑步每一步的颠簸：按原版走路相位的两倍频推一下。 */
    static final double STEP_DRIVE = 0.05;
    /** 原版走路相位系数（HumanoidModel 里 walkAnimationPos × 0.6662）。 */
    static final double WALK_PHASE = 0.6662;
    /** 前后最多荡到 ±1.3 弧度（大约 75°），再大就穿进身子或举过肩。 */
    static final double MAX_SWING = 1.3;
    /** 向外最多 0.9，向里只到贴身。 */
    static final double MAX_OUT = 0.9;
    static final double REST_OUT = 0.06;

    private final Arm left = new Arm(-1);
    private final Arm right = new Arm(1);
    private double lastForward;
    private double lastSide;
    private boolean primed;

    /**
     * 一个 tick 的运动，都在身体朝向下量：
     *
     * @param forward    这一 tick 往身体前方走了多少格
     * @param side       往身体右侧走了多少格
     * @param twist      身子这一 tick 往右拧了多少弧度（往左为负）
     * @param walkPos    原版走路相位（walkAnimation.position）
     * @param walkSpeed  原版走路幅度（walkAnimation.speed，0 到 1）
     * @param gait       这个人此刻的姿势通道
     */
    public void tick(double forward, double side, double twist, double walkPos, double walkSpeed, LimbGait gait) {
        if (!primed) {
            // 第一次见到这个人：没有上一刻的速度，当它一直这么走着，不凭空给一个冲量。
            lastForward = forward;
            lastSide = side;
            primed = true;
        }
        double forwardAccel = forward - lastForward;
        double sideAccel = side - lastSide;
        lastForward = forward;
        lastSide = side;
        double step = STEP_DRIVE * walkSpeed * Math.sin(2 * walkPos * WALK_PHASE);
        left.tick(gait.leftArm(), forwardAccel, sideAccel, twist, step);
        right.tick(gait.rightArm(), forwardAccel, sideAccel, twist, step);
    }

    /** 左臂前后、侧摆；partial 是两 tick 之间的插值。 */
    public double leftX(float partial) {
        return left.x(partial);
    }

    public double leftZ(float partial) {
        return left.z(partial);
    }

    public double rightX(float partial) {
        return right.x(partial);
    }

    public double rightZ(float partial) {
        return right.z(partial);
    }

    /** 两条手臂都垂稳了、不再动：没断的人可以把这份扔掉。 */
    public boolean settled() {
        return left.settled() && right.settled();
    }

    private static final class Arm {
        private static final double STILL = 1e-3;
        /** 右臂 1，左臂 -1：身子右拧时右肩往后走、左肩往前走。 */
        private final int sign;
        private double x;
        private double z;
        private double vx;
        private double vz;
        private double lastX;
        private double lastZ;

        Arm(int sign) {
            this.sign = sign;
            z = rest(0);
            lastZ = z;
        }

        void tick(float weight, double forwardAccel, double sideAccel, double twist, double step) {
            lastX = x;
            lastZ = z;
            if (weight <= 0) {
                // 没断或已上夹板：交还原版姿势，摆的状态归零。
                x = 0;
                z = rest(0);
                vx = 0;
                vz = 0;
                return;
            }
            double damping = DAMPING_LOOSE + (DAMPING_CONTROLLED - DAMPING_LOOSE) * (1 - weight);
            // 往前加速，手臂落在后面（x 正）；往右加速，手臂落向左边（z 负）。
            // 右拧时右肩后撤、手臂相对往前（x 负），左肩前送、手臂相对往后。
            double ax = -SPRING * x - damping * vx
                    + weight * (FORWARD_DRIVE * forwardAccel - sign * TWIST_DRIVE * twist + step);
            double az = -SPRING * (z - rest(weight)) - damping * vz - weight * SIDE_DRIVE * sideAccel;
            vx += ax;
            vz += az;
            x += vx;
            z += vz;
            if (Math.abs(x) > MAX_SWING) {
                x = Math.copySign(MAX_SWING, x);
                vx = 0;
            }
            double outward = z * sign;
            if (outward > MAX_OUT || outward < 0) {
                z = sign * Math.clamp(outward, 0, MAX_OUT);
                vz = 0;
            }
        }

        private double rest(float weight) {
            // 垂着的手臂微微离开身子，断得越重越不贴身。
            return sign * REST_OUT * (1 + weight);
        }

        double x(float partial) {
            return lastX + (x - lastX) * partial;
        }

        double z(float partial) {
            return lastZ + (z - lastZ) * partial;
        }

        boolean settled() {
            return Math.abs(vx) < STILL && Math.abs(vz) < STILL && Math.abs(x) < STILL;
        }
    }

    /**
     * 跛：断腿那一侧步子迈不开、脚往外拖，它着地吃重的那半步上身往下一沉、往这边晃。
     *
     * @param legX      原版这条腿此刻的 x 旋转
     * @param weight    这条腿的轻重（0 是没事）
     * @return 这条腿的 x 旋转
     */
    public static double limpLegX(double legX, float weight) {
        return legX * (1 - STRIDE_LOSS * weight);
    }

    /** 拖着的腿往外撇多少（z，右腿正、左腿负由调用方乘）。 */
    public static double limpLegOut(float weight) {
        return DRAG_OUT * weight;
    }

    /**
     * 这条腿吃重的程度（0 到 1）：原版腿 x 旋转是 cos(相位)，往后收的那半个周期是着地。
     *
     * @param phase  原版走路相位 walkPos × 0.6662；右腿传 phase，左腿传 phase + π
     */
    public static double stance(double phase) {
        return Math.max(0, -Math.sin(phase));
    }

    /** 着地那半步身子往下沉多少（模型像素）。 */
    public static double dip(double stance, float weight, double walkSpeed) {
        return DIP_PIXELS * weight * stance * walkSpeed;
    }

    /** 着地那半步上身往断腿那边晃多少（模型像素，正数，方向由调用方定）：躯干的转轴在脖子，歪着转会和胯脱开，所以整段平移。 */
    public static double lurch(double stance, float weight, double walkSpeed) {
        return LURCH_PIXELS * weight * stance * walkSpeed;
    }

    /** 步子收掉多少：重 1 时只剩三成半。 */
    static final double STRIDE_LOSS = 0.65;
    static final double DRAG_OUT = 0.1;
    static final double DIP_PIXELS = 1.5;
    static final double LURCH_PIXELS = 0.8;
}
