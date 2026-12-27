package dev.kizuna.meridian.medical;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** 外治物：包扎、敷贴的几件只加快自然回血，夹板把归零的肢体拉回来，止血带勒住一条肢体，吊臂带把断臂收在胸前，明目膏敷伤眼。 */
public enum Remedy {
    CLOTH_STRIP("cloth_strip", Kind.DRESSING),
    BANDAGE("bandage", Kind.DRESSING),
    WOUND_SALVE("wound_salve", Kind.DRESSING),
    PLASTER("plaster", Kind.DRESSING),
    SPLINT("splint", Kind.SPLINT),
    TOURNIQUET("tourniquet", Kind.TOURNIQUET),
    ARM_SLING("arm_sling", Kind.SLING),
    EYE_OINTMENT("eye_ointment", Kind.EYE);

    /** 包扎（受了伤的一处）、上夹板（归零的一条肢体），勒住一条肢体，吊起一条手臂，还是敷一只眼。 */
    public enum Kind { DRESSING, SPLINT, TOURNIQUET, SLING, EYE }

    private final String id;
    private final Kind kind;

    Remedy(String id, Kind kind) {
        this.id = id;
        this.kind = kind;
    }

    /** 物品路径，也是配置里的表名。 */
    public String id() {
        return id;
    }

    public Kind kind() {
        return kind;
    }

    /** 按物品路径找；存档里写的就是它。 */
    static Remedy byId(String id) {
        for (Remedy remedy : values()) {
            if (remedy.id.equals(id)) {
                return remedy;
            }
        }
        throw new IllegalArgumentException("未知的外治物：" + id);
    }

    /** 缠着、贴在身上，看得见、要到时候才取下的：布条、绷带、膏药（金疮药是抹的，取不下来）。 */
    static Set<Remedy> wrapped() {
        return EnumSet.of(CLOTH_STRIP, BANDAGE, PLASTER);
    }

    static Set<Remedy> dressings() {
        Set<Remedy> dressings = EnumSet.noneOf(Remedy.class);
        for (Remedy remedy : values()) {
            if (remedy.kind == Kind.DRESSING) {
                dressings.add(remedy);
            }
        }
        return dressings;
    }

    static List<String> dressingIds() {
        return dressings().stream().map(Remedy::id).toList();
    }
}
