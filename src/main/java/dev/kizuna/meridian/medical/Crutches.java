package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.fabric.InjuryEffects;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.healing.injury.InjurySign;
import dev.kizuna.meridian.healing.injury.InjuryStrength;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;

/**
 * 拐杖：哪只手拿着都行。只有一条腿断了（或在接骨）时，跛得轻一半、腿伤减掉的走速补回一半；
 * 两条腿都断了、骨盆断了撑不住，不管用。跑和跳照旧由伤势拦着。
 */
public final class Crutches {
    static final Identifier SPEED = MedicalMod.id("crutch_speed");
    private static Item item;

    private Crutches() {
        // 只有静态规则。
    }

    static void register() {
        Identifier id = MedicalMod.id("crutch");
        item = Registry.register(BuiltInRegistries.ITEM, id,
                new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id)).stacksTo(1)));
    }

    public static Item item() {
        return item;
    }

    static boolean held(ServerPlayer player) {
        return player.getMainHandItem().is(item) || player.getOffhandItem().is(item);
    }

    /** 每秒一次：管用就补上走速，不管用就摘掉。 */
    static void project(ServerPlayer player, boolean helping) {
        AttributeInstance speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        double boost = helping ? boost(legFactor(player), MedicalMod.config().crutch().speedShare()) : 1;
        if (boost == 1) {
            speed.removeModifier(SPEED);
            return;
        }
        speed.addOrUpdateTransientModifier(
                new AttributeModifier(SPEED, boost - 1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }

    /** 腿伤把走速压到 factor 倍，补回少掉的那部分的 share：还要再乘多少。 */
    static double boost(double factor, double share) {
        return (factor + (1 - factor) * share) / factor;
    }

    private static double legFactor(ServerPlayer player) {
        // 只看腿伤这一项，肺伤减的走速拐杖补不了。
        InjuryConfig injury = HealingFabric.config().injury();
        MobEffectInstance sign = player.getEffect(InjuryEffects.holder(InjurySign.LEG_INJURY));
        if (!injury.enabled() || sign == null) {
            return 1;
        }
        return injury.strength(sign.getAmplifier() > 0 ? InjuryStrength.LEG_ZERO_SPEED
                : InjuryStrength.LEG_INJURED_SPEED);
    }
}
