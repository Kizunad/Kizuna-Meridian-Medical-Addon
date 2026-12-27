package dev.kizuna.meridian.medical;

import java.util.List;
import java.util.Optional;

/**
 * 一趟外治放哪段 PA 剪辑（medical 组）：剪辑名、原长、手正好到位的几刻（那时出声，时刻按剪辑原速数）。
 * 名字带 left/right 的几段按伤在哪边选；其余的，伤在主手对侧用原段，伤在主手同侧用 _off（换另一只手干活），
 * 左主手由 PA 整段镜像。
 */
record CareMotion(String clip, int ticks, List<Integer> beats) {
    /** 拔箭：第 40 刻箭离开身体，后面是抽身、捂住。 */
    static final int ARROW_OUT = 40;
    private static final String OFF = "_off";
    private static final String LEFT = "left_";
    private static final String RIGHT = "right_";

    /** 用这件外治物治这一处。 */
    static CareMotion treating(Remedy remedy, String targetId, CareTargets.Region region, boolean mainArmLeft) {
        boolean left = targetId.startsWith(LEFT);
        String place = place(targetId, region, mainArmLeft);
        return switch (remedy) {
            case CLOTH_STRIP, BANDAGE -> new CareMotion("medical_wrap_" + place, 40, List.of(10, 20, 30));
            case WOUND_SALVE -> new CareMotion("medical_salve_" + place, 60, List.of(18, 30, 42));
            case PLASTER -> new CareMotion("medical_plaster_" + place, 40, List.of(8, 20, 28));
            case SPLINT -> new CareMotion("medical_splint_" + place, 60, List.of(12, 26, 36));
            case TOURNIQUET -> new CareMotion("medical_tourniquet_" + place, 60, List.of(9, 19, 32, 39, 46));
            case ARM_SLING -> new CareMotion("medical_sling_put_on_" + side(left), 60, List.of(12, 30, 48));
            case EYE_OINTMENT -> new CareMotion("medical_eye_salve_" + side(left), 60, List.of(16, 26, 52));
        };
    }

    /** 同一件事放低身子做的那种（坐着缠腿、上夹板，蹲着缠臂，跪着缠躯干）；没有这种做法的为空。生物和站着的换着来。 */
    static Optional<CareMotion> low(Remedy remedy, String targetId, CareTargets.Region region, boolean mainArmLeft) {
        String side = place(targetId, region, mainArmLeft).endsWith(OFF) ? OFF : "";
        if (remedy == Remedy.SPLINT) {
            return switch (region) {
                case LEG -> Optional.of(new CareMotion("medical_splint_leg_seated" + side, 80, List.of(26, 37, 47, 57)));
                case ARM -> Optional.of(new CareMotion("medical_splint_arm_seated" + side, 80, List.of(27, 39, 46, 57)));
                case TORSO -> Optional.empty();
            };
        }
        if (remedy != Remedy.CLOTH_STRIP && remedy != Remedy.BANDAGE) {
            return Optional.empty();
        }
        return Optional.of(switch (region) {
            case LEG -> new CareMotion("medical_wrap_leg_seated" + side, 60, List.of(21, 28, 35, 42));
            case ARM -> new CareMotion("medical_wrap_arm_crouched" + side, 60, List.of(17, 24, 31, 41));
            case TORSO -> new CareMotion("medical_wrap_torso_kneeling", 60, List.of(19, 32, 43));
        });
    }

    static CareMotion pullingArrow(String partId, CareTargets.Region region, boolean mainArmLeft) {
        return new CareMotion("medical_pull_arrow_" + place(partId, region, mainArmLeft), 64, List.of());
    }

    /** 取下这一件；眼罩、蒙眼布另见 {@link #uncovering}，抹的药取不下来。 */
    static Optional<CareMotion> undoing(Remedy remedy, String partId, CareTargets.Region region,
                                        boolean mainArmLeft) {
        String place = place(partId, region, mainArmLeft);
        boolean leg = region == CareTargets.Region.LEG;
        return switch (remedy) {
            case CLOTH_STRIP, BANDAGE -> Optional.of(new CareMotion("medical_unwrap_" + place, leg ? 52 : 48,
                    List.of()));
            case PLASTER -> Optional.of(new CareMotion("medical_peel_plaster_" + place, leg ? 34 : 32, List.of()));
            case TOURNIQUET -> Optional.of(new CareMotion("medical_untie_tourniquet_" + place, leg ? 52 : 48,
                    List.of()));
            case ARM_SLING -> Optional.of(new CareMotion("medical_sling_take_off_" + side(partId.startsWith(LEFT)), 48,
                    List.of()));
            // 夹板只上四肢和骨盆，没有躯干那段。
            case SPLINT -> Optional.of(new CareMotion("medical_unsplint_" + place, leg ? 60 : 56, List.of()));
            case WOUND_SALVE, EYE_OINTMENT -> Optional.empty();
        };
    }

    /** 自己戴上这件眼罩、蒙眼布（{@link EyeCovers#IDS} 里的一件）。 */
    static CareMotion covering(String cover, boolean mainArmLeft) {
        if (cover.equals("blindfold")) {
            return new CareMotion("medical_blindfold_on", 40, List.of());
        }
        return new CareMotion("medical_eyepatch_on" + eye(cover, mainArmLeft), 40, List.of());
    }

    /** 摘下这件眼罩、蒙眼布，自己戴的和敷着药的都一样。 */
    static CareMotion uncovering(String cover, boolean mainArmLeft) {
        if (cover.equals("blindfold")) {
            return new CareMotion("medical_blindfold_doff", 40, List.of());
        }
        return new CareMotion("medical_eyepatch_doff" + eye(cover, mainArmLeft), 32, List.of());
    }

    /** 原段是右手主的人盖着左眼；左主手整段镜像，左右眼跟着对调。 */
    private static String eye(String cover, boolean mainArmLeft) {
        return cover.equals("eyepatch_right") != mainArmLeft ? OFF : "";
    }

    private static String place(String partId, CareTargets.Region region, boolean mainArmLeft) {
        boolean sameSide = partId.startsWith(mainArmLeft ? LEFT : RIGHT);
        return switch (region) {
            case LEG -> sameSide ? "leg" + OFF : "leg";
            case ARM -> sameSide ? "arm" + OFF : "arm";
            case TORSO -> "torso";
        };
    }

    static String side(boolean left) {
        return left ? "left" : "right";
    }
}
