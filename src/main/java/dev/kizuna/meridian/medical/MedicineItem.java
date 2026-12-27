package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** 内服的药：身上没有对得上的症状就不吃、不浪费；服完解掉对得上的那几样。 */
public final class MedicineItem extends Item {
    private final Medicine medicine;

    MedicineItem(Medicine medicine, Properties properties) {
        super(properties);
        this.medicine = medicine;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        // 自己身上的状态两端都有，两端同判。
        if (!treats(player, player.getItemInHand(hand))) {
            if (player instanceof ServerPlayer server) {
                server.sendOverlayMessage(Component.translatable("meridian_medical.message.no_symptom"));
            }
            return InteractionResult.FAIL;
        }
        return super.use(level, player, hand);
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (!level.isClientSide()) {
            // 先解再扣：扣完可能是空堆，对不上标签。
            TechniqueAfflictions.cure(entity, stack);
            if (medicine.venom()) {
                entity.removeEffect(MobEffects.POISON);
            }
            if (entity instanceof ServerPlayer player) {
                player.sendOverlayMessage(Component.translatable(
                        "meridian_medical.message.relieved." + medicine.id()));
            }
        }
        return super.finishUsingItem(stack, level, entity);
    }

    /** 身上有没有这药对得上的症状。 */
    boolean treats(LivingEntity entity, ItemStack stack) {
        return TechniqueAfflictions.curable(entity, stack)
                || medicine.venom() && entity.hasEffect(MobEffects.POISON);
    }
}
