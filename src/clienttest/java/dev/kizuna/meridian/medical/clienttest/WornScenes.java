package dev.kizuna.meridian.medical.clienttest;

import dev.kizuna.meridian.medical.CareState;
import dev.kizuna.meridian.medical.MedicalCare;
import dev.kizuna.meridian.medical.MedicalItems;
import dev.kizuna.meridian.medical.Remedy;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import dev.kizuna.playeranimation.animation.AnimationPlayer;
import dev.kizuna.playeranimation.client.PlayerAnimationClient;
import dev.kizuna.playeranimation.client.PlayerPlayback;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;

/**
 * 身上的包扎、夹板实拍：
 * 左前臂、左小腿各上一副夹板（读条照拍），右大腿缠布条、右前臂缠绷带；
 * 然后第三人称正面近景走、挥拳（镜头拉近到脚刚进画面），绕身一圈（镜头不动、人原地转身，
 * 正、左、背、右各停一下，不显示界面），第一人称低头看自己走、挥拳；
 * 再按 B 开背包，默认是简化视图：右键点左边的人开「已穿戴装备」，点两次（先提示、再确认）取下一件；
 * 换到完整视图，同样右键点人：时间没到的点一次先在底行出提示、再点才取下，这里只点一次看提示；
 * 挪到时间以后逐件点掉，最后同机位绕一圈看干净的身体。蹲下再绕一圈，看弯腿时夹板、绷带跟不跟。
 * 每 2 tick 一张，交给 ffmpeg 拼 mp4。
 */
public final class WornScenes implements FabricClientGameTest {
    private static final int FRAME_TICKS = 2;
    private static final int SPAWN_GRACE_TICKS = 80;
    static final int SETTLE_TICKS = 20;
    /** 断了一条手臂给它上夹板：手速一半，读条 160 tick。截图本身也占约 2 tick，55 帧约 220 tick，够拍完收手。 */
    private static final int ARM_SPLINT_TICKS = 110;
    /** 进度条满格以后最多等服务端这么久；再久就是两边时长不一样。 */
    private static final int FULL_BAR_LIMIT_TICKS = 10;
    /** 手臂伤得越多读条越长，最慢的夹板 200 tick；等到这么久还没读完就是出错。 */
    private static final int USE_LIMIT_TICKS = 260;
    private static final int WALK_FRAMES = 30;
    private static final int SWING_FRAMES = 24;
    private static final int SWING_EVERY_FRAMES = 3;
    /** 绕身停四处：正、左、背、右；每处停一会儿，再转到下一处。 */
    private static final int ORBIT_STOPS = 4;
    private static final int ORBIT_HOLD_FRAMES = 8;
    private static final int ORBIT_TURN_FRAMES = 10;
    private static final float FULL_TURN = 360;
    /**
     * 第三人称近景的镜头距离（原版默认 4 格）。镜头平对着眼睛，2.3 格时画面下沿只到膝盖，小腿的夹板拍不到；
     * 3 格时脚下还留一点地面，上下多出来的天和草在出片时裁掉。
     */
    private static final double CLOSE_CAMERA = 3.0;
    /** 再近一档：只看到腰以上，前臂的绷带、夹板占画面一大块。 */
    private static final double NEAR_CAMERA = 1.8;
    /** BS3D 已穿戴装备面板：左上角离视口 8，视口从顶上 42 起，每行 20，第 0 行是标题。 */
    static final double MENU_X = 60;
    /** 「脱掉」列表顶边：完整视图在页眉下面，简化视图贴着屏幕上沿。 */
    static final int FULL_MENU_TOP = 42 + 8;
    static final int SIMPLE_MENU_TOP = 8;
    private static final int MENU_ROW = 20;
    /** 第一下出提示，第二下取下。 */
    private static final int CONFIRM_CLICKS = 2;
    private static final int FIGURE_SCAN_STEP = 4;
    /** 外治剪辑的前缀：读满以后走路时还在放，就是读满没收动作。 */
    private static final String CARE_CLIP_PREFIX = "medical_";
    private static final float LOOK_DOWN = 55;
    private static final int SCREEN_FRAMES = 3;
    private static final int STACK = 2;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!SceneHud.wanted("worn")) {
            return;
        }
        context.runOnClient(WornScenes::preferSimpleView);
        try (var world = context.worldBuilder().create()) {
            var host = world.getServer();
            host.runCommand("time set noon");
            host.runCommand("weather clear");
            host.runCommand("gamerule spawn_monsters false");
            host.runOnServer(server -> player(server).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            world.getConnection().waitForChunksRender();
            context.runOnClient(SceneHud::show);
            context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
            StringBuilder report = new StringBuilder();

            // 上夹板（左前臂，拍读条）、上夹板（左小腿）、缠绷带（右大腿、右前臂），再加左手夹板、右脚夹板、左脚绷带。
            host.runOnServer(server -> hurtAndHold(server, "left_forearm", 12, Remedy.SPLINT));
            context.waitTicks(SETTLE_TICKS);
            recordUse(context, "worn-apply-arm-splint", ARM_SPLINT_TICKS);
            host.runOnServer(server -> hurtAndHold(server, "left_lower_leg", 18, Remedy.SPLINT));
            use(context);
            // orch 12-10：第二批改过的颈绷带（要看得出绕脖子一圈）、胯绷带（看那截是不是真伸出身子）。
            // 包扎挑 HP 比例最低的一处，已包的伤口还算伤口；所以这两处放在别的绷带之前，各自是当时唯一的伤。每处打到比上一处更低的比例，绷带才落在新伤上。
            host.runOnServer(server -> woundAndHold(server, "neck", 0.7));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "pelvis", 0.6));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "right_thigh", 0.5));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "right_forearm", 0.4));
            use(context);
            // orch 12-10：手夹板、脚夹板、脚绷带小而薄，近景里要能看出来。
            host.runOnServer(server -> breakAndHold(server, "left_hand", Remedy.SPLINT));
            use(context);
            host.runOnServer(server -> breakAndHold(server, "right_foot", Remedy.SPLINT));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "left_foot", 0.3));
            use(context);
            // 第三批布条：头、胸、左上臂、右小腿各缠一处，和绷带并排看分不分得开（灰褐、两道、各打结）。
            host.runOnServer(server -> woundAndHold(server, "head", 0.25, Remedy.CLOTH_STRIP));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "chest", 0.2, Remedy.CLOTH_STRIP));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "left_upper_arm", 0.15, Remedy.CLOTH_STRIP));
            use(context);
            host.runOnServer(server -> woundAndHold(server, "right_lower_leg", 0.1, Remedy.CLOTH_STRIP));
            use(context);
            host.runOnServer(server -> player(server).setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));
            report.append("身上：").append(worn(host)).append('\n');

            context.runOnClient(SceneHud::clearChat);
            host.runOnServer(server -> camera(server, CLOSE_CAMERA));
            context.runOnClient(SceneHud::hide);
            context.waitTicks(SETTLE_TICKS);
            TreeSet<String> walking = walk(context, "worn-walk-front");
            report.append("近景走路时在放的动作：").append(walking).append('\n');
            swing(context, "worn-swing-front");
            orbit(context, "worn-orbit");
            context.getInput().holdKey(options -> options.keyShift);
            context.waitTicks(SETTLE_TICKS);
            orbit(context, "worn-orbit-crouch");
            context.getInput().releaseKey(options -> options.keyShift);
            context.waitTicks(SETTLE_TICKS);
            host.runOnServer(server -> camera(server, NEAR_CAMERA));
            context.waitTicks(SETTLE_TICKS);
            orbit(context, "worn-orbit-near");
            host.runOnServer(server -> camera(server, CLOSE_CAMERA));
            context.runOnClient(SceneHud::show);
            host.runOnServer(WornScenes::defaultCamera);
            context.runOnClient(client -> {
                client.options.setCameraType(CameraType.FIRST_PERSON);
                client.player.setXRot(LOOK_DOWN);
            });
            walk(context, "worn-walk-first");
            swing(context, "worn-swing-first");
            context.runOnClient(client -> client.player.setXRot(0));

            takeOneInSimpleView(context, host, report);

            // 时间没到：BS3D 已穿戴装备里点一次，底行出提示、那一行改成「再次点击以取下」，不再点，身上东西不动。
            // 走简化视图「改用完整视图」按钮的同一入口换到三维页。
            context.runOnClient(WornScenes::switchToFullView);
            context.waitTicks(SETTLE_TICKS);
            shots(context, "worn-bag");
            report.append("三维页：").append(screenName(context)).append('\n');
            // 人物不在屏幕正中（三维页把人放在左边），照 BS3D 冒烟测试的做法找胸甲部位真正命中的那一点右键。
            context.runOnClient(client -> {
                int[] at = figurePoint(client);
                mouse(client, at[0], at[1], GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            });
            context.waitTicks(SETTLE_TICKS);
            shots(context, "worn-menu-locked");
            context.runOnClient(client -> mouse(client, MENU_X, menuRowY(FULL_MENU_TOP, 0), GLFW.GLFW_MOUSE_BUTTON_LEFT));
            context.waitTicks(SETTLE_TICKS);
            shots(context, "worn-menu-warning");
            int before = wornCount(host);
            report.append("时间没到点一次以后身上：").append(worn(host)).append('\n');
            // 挪到时间：接骨结束，夹板、包扎都到了能取的时候，逐件点掉（还提示就再点一次）。
            host.runOnServer(WornScenes::makeAllRemovable);
            context.waitTicks(SETTLE_TICKS);
            shots(context, "worn-menu-ready");
            for (int taken = 0, clicks = 0; wornCount(host) > 0 && clicks < before * 2 + 2; clicks++) {
                int left = wornCount(host);
                context.runOnClient(client -> mouse(client, MENU_X, menuRowY(FULL_MENU_TOP, 0), GLFW.GLFW_MOUSE_BUTTON_LEFT));
                context.waitTicks(SETTLE_TICKS);
                if (wornCount(host) < left) {
                    shots(context, String.format("worn-menu-taken-%02d", taken++));
                }
            }
            report.append("取完以后身上：").append(worn(host)).append('\n');
            context.runOnClient(client -> client.gui.setScreen(null));
            // 最后一圈只看身体，手里清空。
            host.runOnServer(server -> player(server).setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));
            context.runOnClient(client -> {
                client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
                SceneHud.hide(client);
            });
            host.runOnServer(server -> camera(server, CLOSE_CAMERA));
            context.waitTicks(SETTLE_TICKS);
            orbit(context, "worn-orbit-clean");
            host.runOnServer(WornScenes::defaultCamera);
            context.runOnClient(SceneHud::show);
            Files.writeString(Path.of("worn.txt"), report.toString());
            List<String> stuck = walking.stream().filter(clip -> clip.startsWith(CARE_CLIP_PREFIX)).toList();
            if (!stuck.isEmpty()) {
                throw new AssertionError("读满以后走路，外治动作还在放：" + stuck);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** 简化视图（B 键缺省开的那一页）里取下一件：右键点左边的人开列表，第一行点两次，先提示、再取下。 */
    private static void takeOneInSimpleView(ClientGameTestContext context, TestServerContext host, StringBuilder report) {
        context.getInput().pressKey(GLFW.GLFW_KEY_B);
        context.waitTicks(SETTLE_TICKS);
        report.append("缺省页：").append(screenName(context)).append('\n');
        shots(context, "worn-simple-page");
        context.runOnClient(WornScenes::openStationMenu);
        context.waitTicks(SETTLE_TICKS);
        shots(context, "worn-simple-menu");
        int before = wornCount(host);
        for (int click = 0; click < CONFIRM_CLICKS && wornCount(host) == before; click++) {
            context.runOnClient(client -> mouse(client, MENU_X, menuRowY(SIMPLE_MENU_TOP, 0), GLFW.GLFW_MOUSE_BUTTON_LEFT));
            context.waitTicks(SETTLE_TICKS);
            shots(context, "worn-simple-click-" + click);
        }
        report.append("简化视图取下一件以后身上：").append(worn(host)).append('\n');
        if (wornCount(host) != before - 1) {
            throw new AssertionError("简化视图里没有取下一件：取前 " + before + "，取后 " + wornCount(host));
        }
    }

    /** 沿人物区域的中线从上往下右键，点到人就开列表。 */
    static void openStationMenu(Minecraft client) {
        try {
            Object screen = client.gui.screen();
            Object panel = stationPanel(screen);
            Object layout = publicCall(screen, "stationLayout");
            Object area = publicCall(layout, "player");
            int x = (int) publicCall(area, "x") + (int) publicCall(area, "width") / 2;
            int top = (int) publicCall(area, "y");
            int height = (int) publicCall(area, "height");
            Object figure = field(panel, "player");
            for (int y = top + height / 2; y < top + height; y += FIGURE_SCAN_STEP) {
                mouse(client, x, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
                if ((boolean) publicCall(figure, "equipmentMenuVisible")) {
                    return;
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("取简化视图人物位置失败", e);
        }
        throw new AssertionError("简化视图上右键点不到人");
    }

    static void switchToFullView(Minecraft client) {
        try {
            Object panel = stationPanel(client.gui.screen());
            java.lang.reflect.Method change = panel.getClass().getDeclaredMethod("switchView");
            change.setAccessible(true);
            change.invoke(panel);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("换到完整视图失败", e);
        }
    }

    // 下面几处走反射：原版背包页两侧的场景在 bs3d-Vanilla-Addon 里，测试编译路径上没有它。
    private static Object stationPanel(Object screen) throws ReflectiveOperationException {
        return publicCall(screen, "stationPanel");
    }

    private static Object publicCall(Object target, String method) throws ReflectiveOperationException {
        if (target == null) {
            throw new AssertionError("没有可调用的对象：" + method);
        }
        return target.getClass().getMethod(method).invoke(target);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    /** 拍读条：用掉这一件就松手，剩下的帧拍收手，不让按住的右键再起第二下。 */
    private static void recordUse(ClientGameTestContext context, String name, int ticks) {
        context.runOnClient(SceneHud::clearChat);
        int before = context.computeOnClient(SceneHud::heldCount);
        boolean holding = true;
        boolean started = false;
        int fullBarTicks = 0;
        context.getInput().holdKey(options -> options.keyUse);
        for (int frame = 0; frame * FRAME_TICKS < ticks; frame++) {
            shot(context, name, frame);
            for (int tick = 0; tick < FRAME_TICKS; tick++) {
                // 每刻都看，赶在原版按住右键的重用间隔之前松手。
                context.waitTick();
                // 客户端读条一结束就松手：比等主手个数变少早一刻，个数要等服务端同步，原版按住右键在那之前就起了第二下。
                boolean using = context.computeOnClient(SceneHud::using);
                boolean ended = started && !using;
                started |= using;
                fullBarTicks += context.computeOnClient(SceneHud::waitingOnFullBar) ? 1 : 0;
                if (holding && (ended || context.computeOnClient(SceneHud::heldCount) < before)) {
                    context.getInput().releaseKey(options -> options.keyUse);
                    holding = false;
                }
            }
        }
        if (holding) {
            context.getInput().releaseKey(options -> options.keyUse);
        }
        if (fullBarTicks > FULL_BAR_LIMIT_TICKS) {
            throw new AssertionError("进度条满了以后还等了 " + fullBarTicks + " tick 才读完");
        }
        context.waitTicks(SETTLE_TICKS);
    }

    /** 按住右键读到读完为止：读条时长随手速变，不按固定时长松手。 */
    static void use(ClientGameTestContext context) {
        boolean started = false;
        boolean ended = false;
        context.getInput().holdKey(options -> options.keyUse);
        for (int tick = 0; tick < USE_LIMIT_TICKS && !ended; tick++) {
            context.waitTick();
            boolean using = context.computeOnClient(SceneHud::using);
            ended = started && !using;
            started |= using;
        }
        context.getInput().releaseKey(options -> options.keyUse);
        if (!ended) {
            throw new AssertionError(started ? "读条一直没读完" : "按住右键没有开始读条");
        }
        context.waitTicks(SETTLE_TICKS);
    }

    /** 走一段，返回这段里 PA 在玩家身上放过的剪辑（查清走路时手的姿势从哪来）。 */
    private static TreeSet<String> walk(ClientGameTestContext context, String name) {
        var playing = new TreeSet<String>();
        context.getInput().holdKey(options -> options.keyUp);
        for (int frame = 0; frame < WALK_FRAMES; frame++) {
            shot(context, name, frame);
            playing.addAll(context.computeOnClient(WornScenes::playing));
            context.waitTicks(FRAME_TICKS);
        }
        context.getInput().releaseKey(options -> options.keyUp);
        context.waitTicks(SETTLE_TICKS);
        return playing;
    }

    private static List<String> playing(Minecraft client) {
        AnimationPlayer player = PlayerAnimationClient.PLAYBACK.player(client.player.getUUID());
        if (player == null) {
            return List.of();
        }
        return player.active(PlayerPlayback.now(0)).stream().map(active -> active.entry().id()).toList();
    }

    private static void swing(ClientGameTestContext context, String name) {
        for (int frame = 0; frame < SWING_FRAMES; frame++) {
            if (frame % SWING_EVERY_FRAMES == 0) {
                context.getInput().pressKey(options -> options.keyAttack);
            }
            shot(context, name, frame);
            context.waitTicks(FRAME_TICKS);
        }
        context.waitTicks(SETTLE_TICKS);
    }

    private static void orbit(ClientGameTestContext context, String name) {
        // 26.2 的 LevelExtractor 在镜头实体不是本地玩家时不画本地玩家，挂别的实体当镜头拍不到人（12-09 拍出来全是草地）。
        // 所以镜头不动（第三人称正面、拉近），每帧截图前把人的身体和头转到要看的那一面：正、左、背、右各停一下。
        float facing = context.computeOnClient(client -> client.player.getYRot());
        float step = FULL_TURN / ORBIT_STOPS;
        int frame = 0;
        for (int stop = 0; stop < ORBIT_STOPS; stop++) {
            for (int hold = 0; hold < ORBIT_HOLD_FRAMES; hold++) {
                frame = orbitShot(context, name, facing + step * stop, frame);
            }
            for (int turn = 1; turn <= ORBIT_TURN_FRAMES; turn++) {
                float angle = step * stop + step * turn / ORBIT_TURN_FRAMES;
                frame = orbitShot(context, name, facing + angle, frame);
            }
        }
        context.waitTick();
        context.runOnClient(client -> turnBody(client, facing));
    }

    private static int orbitShot(ClientGameTestContext context, String name, float yaw, int frame) {
        // 每 tick 原版会把头拉回视线朝向：先走一刻，再转身，紧接着截图（截图只重画、不走 tick）。
        context.waitTick();
        context.runOnClient(client -> turnBody(client, yaw));
        shot(context, name, frame);
        return frame + 1;
    }

    /** 只转身体和头，视线朝向（镜头跟着它）不动；上一帧的值一起改，插值不会把人拉回去。 */
    private static void turnBody(Minecraft client, float yaw) {
        LocalPlayer player = client.player;
        player.yBodyRot = yaw;
        player.yBodyRotO = yaw;
        player.yHeadRot = yaw;
        player.yHeadRotO = yaw;
    }

    private static void camera(MinecraftServer server, double distance) {
        player(server).getAttribute(Attributes.CAMERA_DISTANCE).setBaseValue(distance);
    }

    private static void defaultCamera(MinecraftServer server) {
        var attribute = player(server).getAttribute(Attributes.CAMERA_DISTANCE);
        attribute.setBaseValue(attribute.getAttribute().value().getDefaultValue());
    }

    static void shots(ClientGameTestContext context, String name) {
        for (int frame = 0; frame < SCREEN_FRAMES; frame++) {
            shot(context, name, frame);
            context.waitTicks(FRAME_TICKS);
        }
    }

    private static void shot(ClientGameTestContext context, String name, int frame) {
        context.takeScreenshot(TestScreenshotOptions.of(String.format("%s-%02d", name, frame)).disableCounterPrefix());
    }

    /** 三维页上胸甲部位投影范围里第一个真正命中胸口的像素（GUI 坐标）。 */
    static int[] figurePoint(Minecraft client) {
        // 走反射：三维页的类继承自物品栏界面框架，测试编译路径上没有它，不为一处取坐标把整套界面框架拉进来。
        Object screen = client.gui.screen();
        if (screen == null || !screen.getClass().getName().equals("dev.kizuna.backpack3d.client.VolumeScreen")) {
            throw new AssertionError("右键点人时不在 BS3D 三维页：" + screen);
        }
        int chest = net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE
                + net.minecraft.world.entity.EquipmentSlot.CHEST.getIndex();
        try {
            java.lang.reflect.Method boundsOf = screen.getClass().getMethod("playerSlotBounds", int.class);
            java.lang.reflect.Method slotAt = screen.getClass().getMethod("playerSlotAt", double.class, double.class);
            float[] bounds = (float[]) boundsOf.invoke(screen, chest);
            if (bounds != null) {
                for (int y = (int) Math.ceil(bounds[1]); y < bounds[3]; y++) {
                    for (int x = (int) Math.ceil(bounds[0]); x < bounds[2]; x++) {
                        if ((int) slotAt.invoke(screen, (double) x, (double) y) == chest) {
                            return new int[] {x, y};
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("取三维页人物位置失败", e);
        }
        throw new AssertionError("三维页上找不到人物胸口");
    }

    static double menuRowY(int top, int row) {
        return top + (row + 1) * MENU_ROW + MENU_ROW / 2.0;
    }

    /** 经过界面自己的按下和松开（BS3D 右键点人在松开时开菜单）。 */
    static void mouse(Minecraft client, double x, double y, int button) {
        var screen = client.gui.screen();
        if (screen == null) {
            throw new AssertionError("没有打开的界面可点");
        }
        var event = new MouseButtonEvent(x, y, new MouseButtonInfo(button, 0));
        screen.mouseClicked(event, false);
        screen.mouseReleased(event);
    }

    static int wornCount(TestServerContext host) {
        return host.computeOnServer(server -> MedicalCare.stateOf(player(server)).worn().size());
    }

    private static String screenName(ClientGameTestContext context) {
        return context.computeOnClient(client -> {
            if (client.gui.screen() == null) {
                return "无";
            }
            return client.gui.screen().getClass().getSimpleName();
        });
    }

    private static String worn(TestServerContext host) {
        return host.computeOnServer(server -> MedicalCare.stateOf(player(server)).worn().toString());
    }

    private static void hurtAndHold(MinecraftServer server, String partId, double hp, Remedy remedy) {
        ServerPlayer player = player(server);
        var source = player.level().damageSources().generic();
        VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player, source, partId, hp))
                .orElseThrow();
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(MedicalItems.item(remedy), STACK));
    }

    /** 把一处打到上限的 ratio，再递上包扎物。包扎挑没包过的伤里比例最低的一处，所以一处接一处往低里打。 */
    static void woundAndHold(MinecraftServer server, String partId, double ratio) {
        woundAndHold(server, partId, ratio, Remedy.BANDAGE);
    }

    private static void woundAndHold(MinecraftServer server, String partId, double ratio, Remedy remedy) {
        var part = VanillaDamageFabric.inspectBody(player(server)).orElseThrow().getStructure().getPartsList().stream()
                .filter(definition -> definition.getId().equals(partId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("身上没有 " + partId));
        double hp = VanillaDamageFabric.inspectBody(player(server)).orElseThrow().getPartStatesList().stream()
                .filter(state -> state.getId().equals(partId))
                .findFirst()
                .orElseThrow()
                .getHp();
        hurtAndHold(server, partId, hp - part.getMaxHp() * ratio, remedy);
    }

    /** 把一处打到归零（剂量取它现在的 HP），再递上外治物。 */
    static void breakAndHold(MinecraftServer server, String partId, Remedy remedy) {
        double hp = VanillaDamageFabric.inspectBody(player(server)).orElseThrow().getPartStatesList().stream()
                .filter(part -> part.getId().equals(partId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("身上没有 " + partId))
                .getHp();
        hurtAndHold(server, partId, hp, remedy);
    }

    private static void makeAllRemovable(MinecraftServer server) {
        // 接骨直接结束，每件可取时刻挪到现在（实拍里不等几分钟）。
        ServerPlayer player = player(server);
        long now = player.level().getGameTime();
        CareState state = MedicalCare.stateOf(player);
        for (String partId : state.setting().keySet()) {
            state = state.endSetting(partId);
        }
        for (CareState.Worn worn : state.worn()) {
            state = state.wear(worn.partId(), worn.remedy(), now);
        }
        MedicalCare.putState(player, state);
    }

    static ServerPlayer player(MinecraftServer server) {
        return server.getPlayerList().getPlayers().getFirst();
    }

    /** 一律从简化视图开始：跑过的目录、同一趟里先跑的场景都可能留下完整视图；偏好只在第一次用时读盘，所以走它自己的设置入口。 */
    static void preferSimpleView(Minecraft client) {
        try {
            Object vanilla = Class.forName("dev.kizuna.bs3d.vanilla.client.VanillaClient").getMethod("instance").invoke(null);
            Object volume = publicCall(vanilla, "volume");
            Class<?> views = Class.forName("dev.kizuna.backpack3d.client.BagView");
            volume.getClass().getMethod("bagView", views).invoke(volume, views.getField("SIMPLE").get(null));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("换回简化视图失败", e);
        }
    }
}
