package dev.kizuna.meridian.medical.clienttest;

import net.minecraft.client.Minecraft;

/** 场景录像开关 HUD；26.2 起 HUD 只有切换开关，没有直接设的字段。 */
final class SceneHud {
    private static final boolean KEEP_SENT_HISTORY = false;

    private SceneHud() {
    }

    /** 开拍前清掉聊天栏：第一次受伤的说明、随身口袋的说明这些会盖住人物下半身。 */
    static void clearChat(Minecraft client) {
        client.gui.hud.getChat().clearMessages(KEEP_SENT_HISTORY);
    }

    /** 主手那一摞的个数；用掉一件就少一，拍读条时拿它判断这一下用完了没有。 */
    static int heldCount(Minecraft client) {
        return client.player.getMainHandItem().getCount();
    }

    static void show(Minecraft client) {
        if (client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
    }

    /** 绕身和近景只拍人：关掉 HUD（第一人称镜头下也不再画手）。 */
    static void hide(Minecraft client) {
        if (!client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
    }

    /** 客户端的读条计时已经走完、服务端却还没停：进度条停在满格干等。 */
    static boolean waitingOnFullBar(Minecraft client) {
        return client.player.isUsingItem() && client.player.getUseItemRemainingTicks() <= 0;
    }

    /** 客户端这一刻是否在读条。 */
    static boolean using(Minecraft client) {
        return client.player.isUsingItem();
    }

    /** 只跑一场时用 -PclienttestScene=care|worn|english|gait|wounds|first|eyes|aids；不给就全跑。 */
    static boolean wanted(String scene) {
        String only = System.getProperty("meridian_medical.clienttest.scene");
        return only == null || only.equals(scene);
    }
}
