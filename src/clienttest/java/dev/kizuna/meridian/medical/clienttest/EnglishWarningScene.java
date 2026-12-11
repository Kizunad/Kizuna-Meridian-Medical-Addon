package dev.kizuna.meridian.medical.clienttest;

import dev.kizuna.meridian.medical.Remedy;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.CompletableFuture;

/**
 * 英文界面下的取下提示：左前臂一副夹板、右大腿一条绷带，都没到能取的时间。
 * 简化视图和完整视图各开一次「脱掉」列表，两行各点一次，只看提示放不放得下，不取下。
 * 换了语言不换回来，所以排在别的实拍后面。
 */
public final class EnglishWarningScene implements FabricClientGameTest {
    private static final String ENGLISH = "en_us";
    private static final int SPAWN_GRACE_TICKS = 80;
    private static final int RELOAD_TICKS = 1200;
    private static final int WORN_ITEMS = 2;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!SceneHud.wanted("english")) {
            return;
        }
        context.runOnClient(WornScenes::preferSimpleView);
        speakEnglish(context);
        try (var world = context.worldBuilder().create()) {
            var host = world.getServer();
            host.runCommand("time set noon");
            host.runCommand("gamerule spawn_monsters false");
            host.runOnServer(server -> WornScenes.player(server).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            world.getConnection().waitForChunksRender();

            host.runOnServer(server -> WornScenes.breakAndHold(server, "left_forearm", Remedy.SPLINT));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "right_thigh", 0.5));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.player(server)
                    .setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));

            context.getInput().pressKey(GLFW.GLFW_KEY_B);
            context.waitTicks(WornScenes.SETTLE_TICKS);
            context.runOnClient(WornScenes::openStationMenu);
            context.waitTicks(WornScenes.SETTLE_TICKS);
            warnEachRow(context, "english-simple", WornScenes.SIMPLE_MENU_TOP);

            context.runOnClient(WornScenes::switchToFullView);
            context.waitTicks(WornScenes.SETTLE_TICKS);
            context.runOnClient(client -> {
                int[] at = WornScenes.figurePoint(client);
                WornScenes.mouse(client, at[0], at[1], GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            });
            context.waitTicks(WornScenes.SETTLE_TICKS);
            warnEachRow(context, "english-full", WornScenes.FULL_MENU_TOP);

            int left = WornScenes.wornCount(host);
            if (left != WORN_ITEMS) {
                throw new AssertionError("每行只点一次，两件都应当还在身上，实际剩 " + left);
            }
        }
    }

    private static void warnEachRow(ClientGameTestContext context, String name, int menuTop) {
        WornScenes.shots(context, name + "-list");
        for (int row = 0; row < WORN_ITEMS; row++) {
            double y = WornScenes.menuRowY(menuTop, row);
            context.runOnClient(client -> WornScenes.mouse(client, WornScenes.MENU_X, y,
                    GLFW.GLFW_MOUSE_BUTTON_LEFT));
            context.waitTicks(WornScenes.SETTLE_TICKS);
            WornScenes.shots(context, name + "-warning-" + row);
        }
    }

    /** 和在语言设置里换语言一样：记下选择、重载资源，等加载遮罩也收掉。 */
    private static void speakEnglish(ClientGameTestContext context) {
        CompletableFuture<Void> reload = context.computeOnClient(client -> {
            client.options.languageCode = ENGLISH;
            client.getLanguageManager().setSelected(ENGLISH);
            return client.reloadResourcePacks();
        });
        context.waitFor(client -> reload.isDone() && client.gui.overlay() == null, RELOAD_TICKS);
    }
}
