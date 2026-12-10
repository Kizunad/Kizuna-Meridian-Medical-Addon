package dev.kizuna.meridian.medical;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.level.Level;
import org.slf4j.LoggerFactory;

/**
 * 一件外治物：按住右键读条，读满给自己治一处。读条只在服务端开始——挑不出能治的地方就不开始，
 * 客户端跟着服务端同步来的「正在使用」标记开始和停下，不会先读起来再被拽回去。
 */
public final class RemedyItem extends Item {
    private final Remedy remedy;

    RemedyItem(Remedy remedy, Properties properties) {
        super(properties);
        this.remedy = remedy;
    }

    public Remedy remedy() {
        return remedy;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        // 客户端不自己开始：只吞掉这次右键（不挥手），等服务端的结论。
        if (!(player instanceof ServerPlayer server)) {
            return InteractionResult.CONSUME;
        }
        try {
            if (MedicalCare.start(server, remedy, hand)) {
                return InteractionResult.CONSUME;
            }
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(MedicalMod.MOD_ID).error("外治开始失败 player={}", server.getStringUUID(), failure);
        }
        return InteractionResult.FAIL;
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        // 时长由服务端按起手时的手速定，同步给本人画进度条；客户端不自己读满，只等服务端停。
        if (entity instanceof ServerPlayer player) {
            return MedicalCare.useTicks(player, remedy);
        }
        return entity.getAttachedOrElse(MedicalCare.USE_TICKS, MedicalMod.config().useTicks(remedy));
    }

    @Override
    public ItemUseAnimation getUseAnimation(ItemStack stack) {
        // 手臂全由 PA 的外治剪辑画，不叠原版使用姿态。
        return ItemUseAnimation.NONE;
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseDuration) {
        // 开始使用后的下一 tick 第一次调用，那时剩余为整段时长。
        if (entity instanceof ServerPlayer player) {
            int usedTicks = getUseDuration(stack, entity) - remainingUseDuration + 1;
            MedicalCare.useTick(player, remedy, usedTicks);
        }
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        // 读满才扣一件；创造模式不扣。
        if (entity instanceof ServerPlayer player && MedicalCare.finish(player, remedy)
                && !player.hasInfiniteMaterials()) {
            stack.shrink(1);
        }
        return stack;
    }

    @Override
    public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int remainingUseDuration) {
        // 中途松手：收动作，不扣东西。
        if (entity instanceof ServerPlayer player) {
            MedicalCare.release(player);
        }
        return false;
    }
}
