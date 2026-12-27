package dev.kizuna.meridian.medical;

import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.component.Consumable;

/** 内服的药：解毒散解各种毒，蛇药只解虫蛇咬出来的毒，化瘀丸治内伤。能解什么功法状态由物品标签定。 */
public enum Medicine {
    ANTIDOTE_POWDER("antidote_powder", true, ItemUseAnimation.EAT),
    SNAKEBITE_TONIC("snakebite_tonic", true, ItemUseAnimation.DRINK),
    STASIS_PILL("stasis_pill", false, ItemUseAnimation.EAT);

    private static final float SECONDS = 1.6f;

    private final String id;
    private final boolean venom;
    private final ItemUseAnimation animation;

    Medicine(String id, boolean venom, ItemUseAnimation animation) {
        this.id = id;
        this.venom = venom;
        this.animation = animation;
    }

    public String id() {
        return id;
    }

    /** 解不解原版的中毒（虫蛇、药水）。 */
    public boolean venom() {
        return venom;
    }

    /** 服药用公共的吃、喝动作和声音，不冒碎屑。 */
    Consumable consumable() {
        return Consumable.builder().consumeSeconds(SECONDS).animation(animation)
                .sound(animation == ItemUseAnimation.DRINK ? SoundEvents.GENERIC_DRINK : SoundEvents.GENERIC_EAT)
                .hasConsumeParticles(false).build();
    }
}
