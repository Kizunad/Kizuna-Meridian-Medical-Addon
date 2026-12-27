package dev.kizuna.meridian.medical.client;

import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.meridian.human.fabric.WoundView;
import dev.kizuna.meridian.human.fabric.client.marks.BodyMarks;
import dev.kizuna.meridian.medical.CareState;
import dev.kizuna.meridian.medical.EyeCovers;
import dev.kizuna.meridian.medical.Handling;
import dev.kizuna.meridian.medical.MedicalCare;
import dev.kizuna.meridian.medical.MedicalMod;
import dev.kizuna.meridian.medical.Remedy;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;

/** 抹在身上的药。明目膏的印子见 eyes；金疮药：盖在那处伤口上，过一阵干裂，再过一阵只剩印子；外面缠上布条、绷带就看不见了。 */
final class SalveMarks {
    /** 剩余时间占全程的份额：高于前者是新敷的，高于后者是半干的，再少只剩印子。 */
    private static final double WET = 0.6;
    private static final double DRY = 0.25;
    /** 比伤口贴片高一点（像素），免得闪。 */
    private static final float LIFT = 0.02f;
    /** 找不到伤口时抹在外侧：左肢是左侧面，右肢是右侧面，躯干和头是正面。 */
    private static final double LEFT = 0.625;
    private static final double RIGHT = 0.125;
    private static final double FRONT = 0.375;

    /** 眼上的药印子占脸上几格：右眼（人自己的右）在 0–4 列，左眼翻面放在 4–8 列。 */
    private static final int SMEAR_TOP = 3;
    private static final int SMEAR_BOTTOM = 6;
    private static final int FACE_MIDDLE = 4;
    private static final int FACE_END = 8;
    /** 盖在合眼和眼伤上面。 */
    private static final float SMEAR_LIFT = 0.12f;

    /** 敷眼药的剪辑放到这一刻，遮盖从手里举到了眼前。 */
    static final float COVER_ON_FACE = 42;
    /** 摘眼罩、解蒙眼布的剪辑放到这一刻，东西才离开脸。 */
    static final float EYEPATCH_OFF_FACE = 11;
    static final float BLINDFOLD_OFF_FACE = 20;
    /** 遮盖在脸上占眉到鼻梁这几行。 */
    private static final int COVER_TOP = 2;
    private static final int COVER_BOTTOM = 6;
    private static final float COVER_LIFT = 0.3f;

    private SalveMarks() {
        // 只有静态登记。
    }

    static void register() {
        BodyMarks.register(SalveMarks::collect);
    }

    /** 摘下眼罩、蒙眼布以后，眼上留一会儿明目膏的印子；盖着的时候看不见，不画。 */
    private static void eyes(CareState care, long now, Consumer<BodyMarks.Mark> marks) {
        if (!care.eyeCover().isEmpty()) {
            return;
        }
        Identifier texture = MedicalMod.id("textures/body/eye_salve.png");
        care.eyes().forEach((organId, eye) -> {
            if (eye.smearUntil() <= now) {
                return;
            }
            boolean left = organId.equals(EyeCovers.LEFT_EYE);
            marks.accept(new BodyMarks.Mark("head", BodyMarks.Layer.SKIN, texture, BodyMarks.onFace(
                    left ? FACE_MIDDLE : 0, SMEAR_TOP, left ? FACE_END : FACE_MIDDLE, SMEAR_BOTTOM,
                    left ? new float[] {1, 0, 0, 1} : BodyMarks.FULL_UV, SMEAR_LIFT)));
        });
    }

    /** 敷眼药时两手正往脑后系：遮盖还没穿上身；摘的时候一起手就已经脱下：这两段时间都先画在脸上。 */
    private static void coverInHands(LivingEntity entity, long now, Consumer<BodyMarks.Mark> marks) {
        Handling handling = entity.getAttached(Handling.TYPE);
        if (handling == null || !onFace(handling.clip(), handling.clipTick(now))
                || !MedicalCare.care(entity).eyeCover().isEmpty()) {
            return;
        }
        boolean mirrored = handling.item().equals("eyepatch_left");
        String picture = handling.item().equals("blindfold") ? "blindfold" : "eyepatch";
        marks.accept(new BodyMarks.Mark("head", BodyMarks.Layer.SKIN,
                MedicalMod.id("textures/body/" + picture + "_front.png"), BodyMarks.onFace(0, COVER_TOP, FACE_END,
                COVER_BOTTOM, mirrored ? new float[] {1, 0, 0, 1} : BodyMarks.FULL_UV, COVER_LIFT)));
    }

    private static boolean onFace(String clip, float tick) {
        if (clip.startsWith("medical_eye_salve_")) {
            return tick >= COVER_ON_FACE;
        }
        return clip.startsWith("medical_eyepatch_doff") && tick < EYEPATCH_OFF_FACE
                || clip.equals("medical_blindfold_doff") && tick < BLINDFOLD_OFF_FACE;
    }

    private static void collect(LivingEntity entity, Consumer<BodyMarks.Mark> marks) {
        CareState care = MedicalCare.care(entity);
        long now = entity.level().getGameTime();
        coverInHands(entity, now, marks);
        eyes(care, now, marks);
        if (care.dressed().isEmpty()) {
            return;
        }
        int full = MedicalMod.config().dressings().get(Remedy.WOUND_SALVE).durationTicks();
        care.dressed().forEach((partId, dressed) -> {
            long left = dressed.salvedUntil() - now;
            if (left <= 0 || care.worn(partId, false).isPresent()) {
                return;
            }
            double share = (double) left / full;
            int stage = share > WET ? 1 : share > DRY ? 2 : 3;
            Optional<WoundView.Mark> wound = HumanWoundHost.view(entity).marks().stream()
                    .filter(mark -> mark.partId().equals(partId) && !mark.scar()).findFirst();
            double around = wound.map(WoundView.Mark::around).orElseGet(() -> partId.startsWith("left") ? LEFT
                    : partId.startsWith("right") ? RIGHT : FRONT);
            double down = wound.map(WoundView.Mark::down).orElse(0.5);
            Identifier texture = MedicalMod.id("textures/body/salve_" + stage + ".png");
            marks.accept(new BodyMarks.Mark(partId, BodyMarks.Layer.SKIN, texture,
                    BodyMarks.patch(around, down, LIFT)));
        });
    }
}
