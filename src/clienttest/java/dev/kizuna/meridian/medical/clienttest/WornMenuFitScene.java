package dev.kizuna.meridian.medical.clienttest;

import dev.kizuna.meridian.medical.Remedy;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

/**
 * 身上八件包扎时，简化视图的「已穿戴装备」列表放不放得下（orch 12-14 回归看图：列表压在快捷栏和负重栏上）。
 * 原版默认窗口 854×480 按界面比例 2（能缩到的最小界面，427×240）和 1 各开一次，再按回归截图那一档 1280×720、比例 3 开一次。
 * 每次核对：列表不出屏幕；不压看得见的原版物品格（连同格子外框）和页面上的按钮；标题一行放得下，每件的行名在一行高里放得下。
 */
public final class WornMenuFitScene implements FabricClientGameTest {
    private static final int SPAWN_GRACE_TICKS = 80;
    /** 原版物品格外框比物品图标往外多出这么多。 */
    private static final int SLOT_FRAME = 7;
    private static final int SLOT_ICON = 16;
    /** 列表里字离面板左右边的距离（BS3D EquipmentMenu 的 TEXT_INSET_PIXELS）。 */
    private static final int TEXT_INSET = 5;
    /** 一行高里最多叠两行字。 */
    private static final int LABEL_LINES = 2;
    private static final List<Size> SIZES = List.of(new Size(854, 480, 2), new Size(854, 480, 1), new Size(1280, 720, 3));

    private record Size(int width, int height, int scale) {
        String name() {
            return width + "x" + height + "-s" + scale;
        }
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!SceneHud.wanted("worn_fit")) {
            return;
        }
        context.runOnClient(WornScenes::preferSimpleView);
        try (var world = context.worldBuilder().create()) {
            var host = world.getServer();
            host.runCommand("time set noon");
            host.runCommand("gamerule spawn_monsters false");
            host.runOnServer(server -> WornScenes.player(server).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            world.getConnection().waitForChunksRender();
            // 和 WornScenes 同一套：每处打到比上一处更低的比例，包扎才落在新伤上。
            host.runOnServer(server -> WornScenes.woundAndHold(server, "neck", 0.7));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "pelvis", 0.6));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "right_thigh", 0.5));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "right_forearm", 0.4));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "left_foot", 0.3));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "head", 0.25, Remedy.CLOTH_STRIP));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "chest", 0.2, Remedy.CLOTH_STRIP));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.woundAndHold(server, "left_upper_arm", 0.15, Remedy.CLOTH_STRIP));
            WornScenes.use(context);
            host.runOnServer(server -> WornScenes.player(server).setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));

            List<String> failures = new ArrayList<>();
            for (Size size : SIZES) {
                context.getInput().resizeWindow(size.width(), size.height());
                context.runOnClient(client -> {
                    client.options.guiScale().set(size.scale());
                    client.resizeGui();
                });
                context.waitTicks(WornScenes.SETTLE_TICKS);
                context.getInput().pressKey(GLFW.GLFW_KEY_B);
                context.waitTicks(WornScenes.SETTLE_TICKS);
                context.runOnClient(WornScenes::openStationMenu);
                context.waitTicks(WornScenes.SETTLE_TICKS);
                WornScenes.shots(context, "worn-fit-" + size.name());
                List<String> found = context.computeOnClient(WornMenuFitScene::problems);
                found.forEach(problem -> failures.add(size.name() + "：" + problem));
                context.runOnClient(client -> client.gui.setScreen(null));
                context.waitTicks(WornScenes.SETTLE_TICKS);
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("「已穿戴装备」列表放不下：\n" + String.join("\n", failures));
            }
        }
    }

    /** 列表这一帧实际画在哪、压没压别的东西；全对就是空表。 */
    private static List<String> problems(Minecraft client) {
        List<String> problems = new ArrayList<>();
        try {
            if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) {
                problems.add("没开背包页：" + client.gui.screen());
                return problems;
            }
            Object menu = WornScenes.field(WornScenes.field(WornScenes.stationPanel(screen), "player"), "equipment");
            Object panel = WornScenes.field(menu, "panel");
            if (!(boolean) WornScenes.field(menu, "visible") || panel == null) {
                problems.add("右键点人没开出列表");
                return problems;
            }
            Box box = new Box((int) WornScenes.publicCall(panel, "x"), (int) WornScenes.publicCall(panel, "y"),
                    (int) WornScenes.publicCall(panel, "width"), (int) WornScenes.publicCall(panel, "height"));
            if (box.x < 0 || box.y < 0 || box.right() > screen.width || box.bottom() > screen.height) {
                problems.add("列表 " + box + " 出了屏幕 " + screen.width + "×" + screen.height);
            }
            int left = (int) WornScenes.publicCall(screen, "stationLeft");
            int top = (int) WornScenes.publicCall(screen, "stationTop");
            var visible = Class.forName("dev.kizuna.bs3d.vanilla.client.PlayerInventoryView")
                    .getMethod("visible", AbstractContainerScreen.class, Slot.class);
            for (Slot slot : screen.getMenu().slots) {
                if (!slot.isActive() || !(boolean) visible.invoke(null, screen, slot)) {
                    continue;
                }
                Box framed = new Box(left + slot.x - SLOT_FRAME, top + slot.y - SLOT_FRAME,
                        SLOT_ICON + SLOT_FRAME * 2, SLOT_ICON + SLOT_FRAME * 2);
                if (box.overlaps(framed)) {
                    problems.add("列表 " + box + " 压住物品格 " + slot.index + "（连外框 " + framed + "）");
                    break;
                }
            }
            for (var child : screen.children()) {
                if (child instanceof AbstractWidget widget && widget.visible) {
                    Box area = new Box(widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight());
                    if (box.overlaps(area)) {
                        problems.add("列表 " + box + " 压住按钮 " + widget.getClass().getSimpleName() + " " + area);
                    }
                }
            }
            var font = client.font;
            int inner = box.width - TEXT_INSET * 2;
            String title = Component.translatable("bs3d.equipment.title").getString();
            if (font.width(title) > inner) {
                problems.add("标题「" + title + "」宽 " + font.width(title) + "，列表里只有 " + inner);
            }
            for (Object entry : (List<?>) WornScenes.field(menu, "entries")) {
                String label = Component.translatable("bs3d.equipment.take_off",
                        (String) title(entry)).getString();
                int lines = font.getSplitter().splitLines(FormattedText.of(label), inner,
                        net.minecraft.network.chat.Style.EMPTY).size();
                if (lines > LABEL_LINES) {
                    problems.add("「" + label + "」要折 " + lines + " 行，一行高里只放得下 " + LABEL_LINES + " 行");
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("读列表位置失败", e);
        }
        return problems;
    }

    /** 列表的一项是 BS3D 包内的记录，取名字要先放开访问。 */
    private static Object title(Object entry) throws ReflectiveOperationException {
        var method = entry.getClass().getDeclaredMethod("title");
        method.setAccessible(true);
        return method.invoke(entry);
    }

    private record Box(int x, int y, int width, int height) {
        int right() {
            return x + width;
        }

        int bottom() {
            return y + height;
        }

        boolean overlaps(Box other) {
            return x < other.right() && other.x < right() && y < other.bottom() && other.y < bottom();
        }
    }
}
