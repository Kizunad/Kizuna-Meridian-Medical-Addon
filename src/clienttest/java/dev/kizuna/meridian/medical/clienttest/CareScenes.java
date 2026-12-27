package dev.kizuna.meridian.medical.clienttest;

import dev.kizuna.meridian.medical.MedicalCare;
import dev.kizuna.meridian.medical.MedicalItems;
import dev.kizuna.meridian.medical.Remedy;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 真客户端连拍：给自己绑夹板（断了的左大腿）、缠布条（伤了的右前臂），第三人称正面和第一人称各一段，
 * 每 4 tick 一张，交给 ffmpeg 拼 GIF；再拍创造栏的医疗页和暂停菜单里的医疗物品图鉴。
 */
public final class CareScenes implements FabricClientGameTest {
    private static final int FRAME_TICKS = 4;
    private static final int SPLINT_FRAMES = 24;
    /** 前臂伤了一半，手慢到四分之三：布条读 53 tick。 */
    private static final int WRAP_FRAMES = 16;
    private static final int SETTLE_TICKS = 40;
    private static final int SPAWN_GRACE_TICKS = 80;
    /** 医疗页开头几格就是全部外治物。 */
    private static final int ITEM_COUNT = Remedy.values().length;
    /** 原版创造栏面板的尺寸，居中摆；格子坐标从面板左上角算。 */
    private static final int CREATIVE_WIDTH = 195;
    private static final int CREATIVE_HEIGHT = 136;
    private static final int SLOT_CENTER = 8;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!SceneHud.wanted("care")) {
            return;
        }
        try (var world = context.worldBuilder().create()) {
            var host = world.getServer();
            host.runCommand("time set noon");
            host.runCommand("weather clear");
            host.runCommand("gamerule spawn_monsters false");
            host.runOnServer(server -> player(server).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            world.getConnection().waitForChunksRender();
            context.runOnClient(SceneHud::show);
            StringBuilder report = new StringBuilder();

            for (CameraType camera : new CameraType[] {CameraType.THIRD_PERSON_FRONT, CameraType.FIRST_PERSON}) {
                String view = viewName(camera);
                context.runOnClient(client -> client.options.setCameraType(camera));
                host.runOnServer(server -> breakAndHold(server, "left_thigh", Remedy.SPLINT));
                context.waitTicks(SETTLE_TICKS);
                report.append(record(context, "splint-leg-" + view, SPLINT_FRAMES));
                host.runOnServer(server -> healAll(server));
                host.runOnServer(server -> woundAndHold(server, "right_forearm", Remedy.CLOTH_STRIP));
                context.waitTicks(SETTLE_TICKS);
                report.append(record(context, "wrap-arm-" + view, WRAP_FRAMES));
                host.runOnServer(server -> healAll(server));
            }
            context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));

            host.runOnServer(server -> player(server).setGameMode(GameType.CREATIVE));
            context.waitFor(client -> client.player.getAbilities().instabuild);
            context.runOnClient(CareScenes::showTab);
            context.waitTick();
            context.takeScreenshot(TestScreenshotOptions.of("medical-creative").disableCounterPrefix());
            for (int slot = 0; slot < ITEM_COUNT; slot++) {
                hover(context, slot);
                context.takeScreenshot(TestScreenshotOptions.of("medical-tip-" + slot).disableCounterPrefix());
            }
            context.runOnClient(client -> client.gui.setScreen(null));

            openGuide(context);
            context.waitFor(client -> client.gui.screen() != null
                    && client.gui.screen().getTitle().getString().equals(guideTitle()));
            context.takeScreenshot(TestScreenshotOptions.of("medical-guide").disableCounterPrefix());
            Files.writeString(Path.of("care.txt"), report.toString());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * 按住右键连拍一段；这一件用掉就松手，接着拍收手，免得一直按着又起第二下、拍进「没有需要……的地方」。
     * 拍完记下主手还剩什么。
     */
    private static String record(ClientGameTestContext context, String name, int frames) {
        context.runOnClient(SceneHud::clearChat);
        int before = context.computeOnClient(SceneHud::heldCount);
        boolean holding = true;
        boolean started = false;
        context.getInput().holdKey(options -> options.keyUse);
        for (int frame = 0; frame < frames; frame++) {
            context.takeScreenshot(TestScreenshotOptions.of(String.format("%s-%02d", name, frame))
                    .disableCounterPrefix());
            for (int tick = 0; tick < FRAME_TICKS; tick++) {
                // 每刻都看：隔四刻才看的话，原版按住右键的重用间隔一到就起了第二下。
                context.waitTick();
                // 客户端读条一结束就松手：比等主手个数变少早一刻，个数要等服务端同步，原版按住右键在那之前就起了第二下。
                boolean using = context.computeOnClient(SceneHud::using);
                boolean ended = started && !using;
                started |= using;
                if (holding && (ended || context.computeOnClient(SceneHud::heldCount) < before)) {
                    context.getInput().releaseKey(options -> options.keyUse);
                    holding = false;
                }
            }
        }
        if (holding) {
            context.getInput().releaseKey(options -> options.keyUse);
        }
        context.waitTicks(FRAME_TICKS);
        return name + "：" + context.computeOnClient(client -> client.player.getMainHandItem().toString()) + "\n";
    }

    private static void breakAndHold(MinecraftServer server, String partId, Remedy remedy) {
        // 这一处打到零（夹板）或打掉一截（布条），主手拿一件。
        ServerPlayer player = player(server);
        double maximum = VanillaDamageFabric.inspectBody(player).orElseThrow().getStructure().getPartsList().stream()
                .filter(part -> part.getId().equals(partId)).findFirst().orElseThrow().getMaxHp();
        hit(player, partId, maximum);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(MedicalItems.item(remedy), 2));
    }

    private static void woundAndHold(MinecraftServer server, String partId, Remedy remedy) {
        ServerPlayer player = player(server);
        hit(player, partId, 6);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(MedicalItems.item(remedy), 2));
    }

    private static void healAll(MinecraftServer server) {
        // 下一段从干净的身体开始：外治状态清掉，原版命令补满（走原版治疗附属的均分；零 HP 的那处用不着再管）。
        ServerPlayer player = player(server);
        MedicalCare.putState(player, MedicalCare.stateOf(player).endSetting("left_thigh"));
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                "meridian body heal " + player.getScoreboardName());
    }

    private static void hit(ServerPlayer player, String partId, double hp) {
        var source = player.level().damageSources().generic();
        VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player, source, partId, hp))
                .orElseThrow();
    }

    private static ServerPlayer player(MinecraftServer server) {
        return server.getPlayerList().getPlayers().getFirst();
    }

    private static String viewName(CameraType camera) {
        if (camera == CameraType.FIRST_PERSON) {
            return "first";
        }
        return "third";
    }

    private static void showTab(Minecraft client) {
        var screen = new CreativeModeInventoryScreen(client.player, client.level.enabledFeatures(),
                false /* displayOperatorCreativeTab */);
        client.gui.setScreen(screen);
        var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getOptional(MedicalItems.TAB).orElseThrow();
        var pages = (FabricCreativeModeInventoryScreen) screen;
        pages.switchToPage(pages.getPage(tab));
        pages.setSelectedTab(tab);
        var shown = screen.getMenu().slots.subList(0, ITEM_COUNT).stream()
                .map(slot -> slot.getItem().getItem()).toList();
        for (Remedy remedy : Remedy.values()) {
            if (!shown.contains(MedicalItems.item(remedy))) {
                throw new AssertionError("创造栏医疗页缺 " + remedy + "：" + shown);
            }
        }
    }

    /** 指针停到创造栏医疗页的第几格上，让物品说明显示出来。 */
    private static void hover(ClientGameTestContext context, int index) {
        double[] at = context.computeOnClient(client -> {
            var screen = (CreativeModeInventoryScreen) client.gui.screen();
            var slot = screen.getMenu().slots.get(index);
            double scale = client.getWindow().getGuiScale();
            return new double[] {((screen.width - CREATIVE_WIDTH) / 2 + slot.x + SLOT_CENTER) * scale,
                    ((screen.height - CREATIVE_HEIGHT) / 2 + slot.y + SLOT_CENTER) * scale};
        });
        context.getInput().setCursorPos(at[0], at[1]);
        context.waitTicks(2);
    }

    private static String guideTitle() {
        return Component.translatable("guide.meridian_medical.title").getString();
    }

    /**
     * 从暂停菜单打开医疗物品图鉴。只有本附属往暂停菜单加对话框时，图鉴自己占一个按钮；
     * 别的附属也加了的话，原版把它们并进「自定义选项」，要先点进去再找图鉴。
     */
    private static void openGuide(ClientGameTestContext context) {
        context.runOnClient(client -> client.pauseGame(false /* pauseOnly */));
        context.waitFor(client -> client.gui.screen() instanceof PauseScreen);
        boolean guideOnPauseMenu = context.computeOnClient(client -> button(client, guideTitle()).isPresent());
        if (!guideOnPauseMenu) {
            context.runOnClient(client -> press(button(client, customOptionsTitle())
                    .orElseThrow(() -> new AssertionError("暂停菜单里既没有医疗物品图鉴，也没有自定义选项"))));
            context.waitFor(client -> button(client, guideTitle()).isPresent());
        }
        context.runOnClient(client -> press(button(client, guideTitle())
                .orElseThrow(() -> new AssertionError("找不到医疗物品图鉴按钮"))));
    }

    private static String customOptionsTitle() {
        return Component.translatable("menu.custom_options").getString();
    }

    private static Optional<AbstractButton> button(Minecraft client, String label) {
        if (client.gui.screen() == null) {
            return Optional.empty();
        }
        return widgets(client.gui.screen().children())
                .filter(AbstractButton.class::isInstance)
                .map(AbstractButton.class::cast)
                .filter(candidate -> candidate.getMessage().getString().equals(label))
                .findFirst();
    }

    /** 对话框的按钮装在滚动容器里，屏幕的 children() 只列出容器，要一层层往里找。 */
    private static Stream<GuiEventListener> widgets(List<? extends GuiEventListener> listeners) {
        return listeners.stream().flatMap(listener -> {
            if (listener instanceof ContainerEventHandler container) {
                return Stream.concat(Stream.of(listener), widgets(container.children()));
            }
            return Stream.of(listener);
        });
    }

    private static void press(AbstractButton target) {
        target.onPress(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
    }
}
