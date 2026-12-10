package dev.kizuna.meridian.medical;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** 第一版的四件外治物：三件包扎只加快自然回血，夹板把归零的肢体拉回来。 */
public enum Remedy {
    CLOTH_STRIP("cloth_strip", Kind.DRESSING),
    BANDAGE("bandage", Kind.DRESSING),
    WOUND_SALVE("wound_salve", Kind.DRESSING),
    SPLINT("splint", Kind.SPLINT);

    /** 包扎（受了伤的一处）还是上夹板（归零的一条肢体）。 */
    public enum Kind { DRESSING, SPLINT }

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

    /** 缠在身上、看得见、要到时候才取下的包扎：布条和绷带（金疮药是抹的，不缠）。 */
    static Set<Remedy> wrapped() {
        return EnumSet.of(CLOTH_STRIP, BANDAGE);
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
