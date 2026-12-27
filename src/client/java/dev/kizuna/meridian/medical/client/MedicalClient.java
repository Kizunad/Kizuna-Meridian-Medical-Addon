package dev.kizuna.meridian.medical.client;

import dev.kizuna.meridian.medical.MedicalMod;
import dev.kizuna.meridian.medical.RemedyItem;
import dev.kizuna.playeranimation.client.MobHeldItems;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * 医疗的客户端：
 * 读条（拿着外治物按住右键时，准星下面一根细条，进度只读本机「正在使用」的计时）；
 * 断了没上夹板的手臂甩、腿跛（{@link BrokenLimbMotion}）；
 * 身上缠着、绑着的东西是 BS3D 的穿戴物，由 Gear 画、在 BS3D 的「脱掉」列表里取下，这里不管。
 */
public final class MedicalClient implements ClientModInitializer {
    private static final int BAR_WIDTH = 60;
    private static final int BAR_HEIGHT = 3;
    private static final int BAR_OFFSET_Y = 12;
    private static final int BACKGROUND = 0x80000000;
    private static final int FOREGROUND = 0xFFE8D8B0;

    @Override
    public void onInitializeClient() {
        HudElementRegistry.addLast(MedicalMod.id("use_progress"), (graphics, deltaTracker) -> render(graphics));
        BrokenLimbMotion.register();
        SalveMarks.register();
        MobHeldItems.register(HandProps::held);
    }

    private static void render(GuiGraphicsExtractor graphics) {
        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player == null || !player.isUsingItem() || !(player.getUseItem().getItem() instanceof RemedyItem)) {
            return;
        }
        ItemStack stack = player.getUseItem();
        int total = stack.getUseDuration(player);
        if (total <= 0) {
            return;
        }
        float progress = Math.min(1, (float) (total - player.getUseItemRemainingTicks()) / total);
        int x = (graphics.guiWidth() - BAR_WIDTH) / 2;
        int y = graphics.guiHeight() / 2 + BAR_OFFSET_Y;
        graphics.fill(x, y, x + BAR_WIDTH, y + BAR_HEIGHT, BACKGROUND);
        graphics.fill(x, y, x + Math.round(BAR_WIDTH * progress), y + BAR_HEIGHT, FOREGROUND);
    }
}
