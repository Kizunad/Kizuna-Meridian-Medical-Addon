package dev.kizuna.meridian.medical.clienttest;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.kizuna.meridian.medical.BrokenLimbs;
import dev.kizuna.meridian.medical.LimbGait;
import dev.kizuna.meridian.medical.SceneBodies;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 断臂甩、断腿跛的实拍：高空平台上跑直线（起跑、跑、急停后晃）和边跑边左右转弯。镜头钉在跑道旁（SideCamera），
 * 跟着人前后平移、始终从伤的那一侧看过去，看手臂前后荡。每 tick 一帧（重画当前画面，世界不多走），出 20 fps 的片。
 * 依次拍：没伤（对照）、断左臂、断右臂、断左腿，最后右臂上了夹板（应当收住）。帧在 screenshots/gait/，
 * 每段的姿势通道写在 screenshots/gait/report.txt。
 */
public final class BrokenLimbScenes implements FabricClientGameTest {
    private static final int SPAWN_GRACE_TICKS = 80;
    /** 断了以后等每秒的重算落地、同步到客户端。 */
    private static final int GAIT_TICKS = 30;
    private static final int RUN_TICKS = 45;
    private static final int STOP_TICKS = 25;
    private static final int STRAIGHT_TICKS = 10;
    private static final int TURN_TICKS = 20;
    /** 每 tick 转 9°，20 tick 掉头。 */
    private static final float TURN_STEP = 9;
    private static final int HEIGHT = 200;
    private static final int PLATFORM = 22;
    /** 镜头离跑道 6 格，高度到人的胸口；转弯那段人会往右甩出 4 格左右，右侧机位再让开 4 格。 */
    private static final double CAMERA_SIDE = 3;
    private static final double CAMERA_HEIGHT = 1.1;
    /** 面朝 +Z 时左手在 +X 一侧、右手在 -X 一侧：机位放在伤的那一侧。 */
    private static final int LEFT = 1;
    private static final int RIGHT = -1;
    private static final int WIDTH = 960;
    private static final int TALL = 540;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!SceneHud.wanted("gait")) {
            return;
        }
        try (var world = context.worldBuilder().create()) {
            var host = world.getServer();
            host.runCommand("time set noon");
            host.runCommand("weather clear");
            host.runCommand("gamerule spawn_monsters false");
            host.runCommand("gamerule advance_time false");
            host.runOnServer(server -> player(server).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            int[] origin = new int[2];
            host.runOnServer(server -> {
                origin[0] = player(server).getBlockX();
                origin[1] = player(server).getBlockZ();
            });
            int x = origin[0];
            int z = origin[1];
            host.runCommand(String.format("fill %d %d %d %d %d %d smooth_stone", x - PLATFORM, HEIGHT - 1,
                    z - PLATFORM, x + PLATFORM, HEIGHT - 1, z + PLATFORM));
            // 原版只在镜头挂在自己身上时画自己：镜头留在玩家身上，第三人称，再由 SideCamera 钉位置。
            context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_BACK));
            context.runOnClient(SceneHud::hide);
            Path dir = context.computeOnClient(client -> client.gameDirectory.toPath().resolve("screenshots/gait"));
            makeDirectories(dir);
            StringBuilder report = new StringBuilder();

            film(context, host, report, dir, "healthy", x, z, LEFT);
            breakPart(context, host, "left_upper_arm");
            film(context, host, report, dir, "left_arm", x, z, LEFT);
            heal(context, host);
            breakPart(context, host, "right_forearm");
            film(context, host, report, dir, "right_arm", x, z, RIGHT);
            heal(context, host);
            breakPart(context, host, "left_thigh");
            film(context, host, report, dir, "left_leg", x, z, LEFT);
            heal(context, host);
            breakPart(context, host, "right_forearm");
            host.runOnServer(server -> SceneBodies.splint(player(server), "right_forearm"));
            context.waitTicks(GAIT_TICKS);
            run(context, host, report, dir, "right_arm_splinted", x, z, RIGHT);

            SideCamera.release();
            context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
            context.runOnClient(SceneHud::show);
            write(dir.resolve("report.txt"), report.toString());
        }
    }

    private static void film(ClientGameTestContext context, TestServerContext host, StringBuilder report, Path dir,
                             String name, int x, int z, int side) {
        run(context, host, report, dir, name, x, z, side);
        turn(context, host, report, dir, name, x, z, side);
    }

    /** 从跑道一头起跑：疾跑 45 tick，松键急停再拍 25 tick（断臂停下以后还在晃）。 */
    private static void run(ClientGameTestContext context, TestServerContext host, StringBuilder report, Path dir,
                            String name, int x, int z, int side) {
        double offset = side * CAMERA_SIDE;
        start(context, host, report, name + "-run", x, z - 8, offset);
        AtomicInteger frame = new AtomicInteger();
        context.getInput().holdKey(options -> options.keySprint);
        context.getInput().holdKey(options -> options.keyUp);
        for (int tick = 0; tick < RUN_TICKS; tick++) {
            frame(context, dir, name + "-run", frame, offset);
        }
        context.getInput().releaseKey(options -> options.keyUp);
        context.getInput().releaseKey(options -> options.keySprint);
        for (int tick = 0; tick < STOP_TICKS; tick++) {
            frame(context, dir, name + "-run", frame, offset);
        }
    }

    /** 边跑边转：直跑 10 tick，右转掉头 20 tick，左转掉回来 20 tick，再直跑 10 tick。 */
    private static void turn(ClientGameTestContext context, TestServerContext host, StringBuilder report, Path dir,
                             String name, int x, int z, int side) {
        double offset = side * CAMERA_SIDE;
        start(context, host, report, name + "-turn", x - 2, z - 4, offset);
        AtomicInteger frame = new AtomicInteger();
        context.getInput().holdKey(options -> options.keySprint);
        context.getInput().holdKey(options -> options.keyUp);
        for (int tick = 0; tick < STRAIGHT_TICKS; tick++) {
            frame(context, dir, name + "-turn", frame, offset);
        }
        for (float step : new float[] {TURN_STEP, -TURN_STEP}) {
            for (int tick = 0; tick < TURN_TICKS; tick++) {
                context.runOnClient(client -> client.player.setYRot(client.player.getYRot() + step));
                frame(context, dir, name + "-turn", frame, offset);
            }
        }
        for (int tick = 0; tick < STRAIGHT_TICKS; tick++) {
            frame(context, dir, name + "-turn", frame, offset);
        }
        context.getInput().releaseKey(options -> options.keyUp);
        context.getInput().releaseKey(options -> options.keySprint);
    }

    /** 站到起点、面朝 +Z、站稳；记下这一段的姿势通道。 */
    private static void start(ClientGameTestContext context, TestServerContext host, StringBuilder report,
                              String segment, double x, double z, double offset) {
        host.runCommand(String.format("tp @p %.1f %d %.1f 0 0", x + 0.5, HEIGHT, z + 0.5));
        context.waitTicks(STOP_TICKS);
        context.runOnClient(client -> aim(client, offset));
        LimbGait gait = context.computeOnClient(client ->
                client.player.getAttachedOrElse(BrokenLimbs.GAIT, LimbGait.NONE));
        report.append(segment).append("：").append(gait).append('\n');
    }

    /** 走一 tick，把镜头平移到人的正侧面，按 960×540 重画一帧存下。 */
    private static void frame(ClientGameTestContext context, Path dir, String segment, AtomicInteger frame,
                              double offset) {
        context.waitTick();
        context.runOnClient(client -> {
            aim(client, offset);
            capture(client, dir.resolve(String.format("%s-%03d.png", segment, frame.getAndIncrement())));
        });
    }

    /** 镜头始终在人的伤侧 offset 格处（世界 x 方向）、同一个 z，胸口高，看向人的胸口；人转弯时镜头跟着平移，距离不变。 */
    private static void aim(Minecraft client, double offset) {
        var player = client.player.position();
        SideCamera.look(new Vec3(player.x + offset, player.y + CAMERA_HEIGHT, player.z), player.add(0, CAMERA_HEIGHT, 0));
    }

    /** 和 Story 的录像截帧一个做法：按指定尺寸重画一遍当前画面再存图，世界不多走一刻。 */
    private static void capture(Minecraft client, Path path) {
        var renderer = client.gameRenderer;
        var window = client.getWindow();
        int shownWidth = window.getWidth();
        int shownHeight = window.getHeight();
        var target = renderer.mainRenderTarget();
        try {
            window.setWidth(WIDTH);
            window.setHeight(TALL);
            target.resize(WIDTH, TALL);
            renderer.update(DeltaTracker.ONE);
            renderer.extract(DeltaTracker.ONE, true /* renderLevel */);
            renderer.render(DeltaTracker.ONE, true /* renderLevel */);
            RenderSystem.getDevice().createCommandEncoder().submit();
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    image.writeToFile(path);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } finally {
            window.setWidth(shownWidth);
            window.setHeight(shownHeight);
            target.resize(shownWidth, shownHeight);
        }
    }

    private static void breakPart(ClientGameTestContext context, TestServerContext host, String partId) {
        host.runOnServer(server -> {
            ServerPlayer player = player(server);
            double maximum = VanillaDamageFabric.inspectBody(player).orElseThrow().getStructure().getPartsList()
                    .stream().filter(part -> part.getId().equals(partId)).findFirst().orElseThrow().getMaxHp();
            var source = player.level().damageSources().generic();
            VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player, source, partId, maximum))
                    .orElseThrow();
        });
        context.waitTicks(GAIT_TICKS);
    }

    private static void heal(ClientGameTestContext context, TestServerContext host) {
        host.runOnServer(server -> SceneBodies.restoreAll(player(server)));
        context.waitTicks(GAIT_TICKS);
    }

    private static ServerPlayer player(MinecraftServer server) {
        return server.getPlayerList().getPlayers().getFirst();
    }

    private static void makeDirectories(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void write(Path path, String text) {
        try {
            Files.writeString(path, text);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
