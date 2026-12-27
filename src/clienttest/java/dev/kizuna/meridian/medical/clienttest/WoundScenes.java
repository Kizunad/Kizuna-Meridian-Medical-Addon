package dev.kizuna.meridian.medical.clienttest;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.meridian.human.fabric.HumanWoundHost;
import dev.kizuna.meridian.human.fabric.WoundView;
import dev.kizuna.meridian.human.fabric.client.HumanClientRules;
import dev.kizuna.meridian.human.fabric.client.HumanClientRules.WoundDisplay;
import dev.kizuna.meridian.human.server.HumanWoundRules;
import dev.kizuna.meridian.human.server.HumanWounds;
import dev.kizuna.meridian.medical.CareState;
import dev.kizuna.meridian.medical.EyeCovers;
import dev.kizuna.meridian.medical.MedicalCare;
import dev.kizuna.meridian.medical.MedicalItems;
import dev.kizuna.meridian.medical.MedicalMod;
import dev.kizuna.meridian.medical.Remedy;
import dev.kizuna.meridian.medical.SceneBodies;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 伤口和治疗物的实拍，每刻一帧（20 fps），一场一件事，用 -PclienttestScene 单独跑：
 * wounds 第三人称：挨刀、抹药、缠绷带、长好、留疤，挨棍，中箭、拔箭；first 同样的前半段从第一人称看手臂；
 * eyes 伤眼、敷药戴眼罩、到时睁眼；aids 止血带、吊臂带、拄拐；
 * marks 伤口各档的近景、「简化」显示、NPC 天生的旧疤；takeoff 取下膏药、止血带、吊臂带、眼罩、蒙眼布；
 * robed 袍装 NPC（头高十格）脸上的合眼、发青、明目膏，看位置对不对。
 * 帧在 screenshots/<场>/<段>-NNN.png，每段此刻身上的状态写在 report.txt。
 */
public final class WoundScenes implements FabricClientGameTest {
    private static final int SPAWN_GRACE_TICKS = 80;
    /** 伤口每秒推一次，再等同步。 */
    private static final int SETTLE_TICKS = 25;
    private static final int LOOK_TICKS = 20;
    private static final int STILL_TICKS = 5;
    private static final int DRESS_TICKS = 50;
    private static final int UNDO_TICKS = 65;
    private static final int HIT_TICKS = 25;
    /** 手伤着也读得完的上限；读完以后再拍一小段收势。 */
    private static final int TREAT_TICKS = 160;
    private static final int AFTER_TICKS = 12;
    private static final int WALK_TICKS = 50;
    private static final int HEIGHT = 200;
    private static final int PLATFORM = 24;
    /** 全身机位：人占画面高的六成多；近景只看上半身。 */
    private static final double FULL_DISTANCE = 1.95;
    private static final double CLOSE_DISTANCE = 1.15;
    private static final double NPC_DISTANCE = 1.0;
    private static final long THREE_DAYS = 72_000;
    private static final String ARM = "left_forearm";
    /** 正面偏左手边、偏右手边：正面占一圈的 0.25～0.5。 */
    private static final double FRONT_LEFT = 0.42;
    private static final double FRONT_RIGHT = 0.33;

    private ClientGameTestContext context;
    private TestServerContext host;
    private Path dir;
    private final StringBuilder report = new StringBuilder();
    private boolean firstPerson;
    private double distance;
    private double height;
    private double turn;
    private volatile double start;
    /** 镜头看谁；空的时候看玩家。 */
    private volatile Vec3 focus;
    private volatile LivingEntity npc;

    @Override
    public void runTest(ClientGameTestContext test) {
        context = test;
        scene("wounds", false, this::wounds);
        scene("first", true, this::first);
        scene("eyes", false, this::eyes);
        scene("aids", false, this::aids);
        scene("marks", false, this::marks);
        scene("takeoff", false, this::takeOff);
        scene("robed", false, this::robed);
    }

    private void scene(String name, boolean first, Runnable story) {
        if (!SceneHud.wanted(name)) {
            return;
        }
        try (var world = context.worldBuilder().create()) {
            host = world.getServer();
            firstPerson = first;
            for (String command : new String[] {"time set noon", "weather clear", "gamerule spawn_monsters false",
                    "gamerule advance_time false", "gamerule natural_health_regeneration false"}) {
                host.runCommand(command);
            }
            onPlayer(player -> player.setGameMode(GameType.SURVIVAL));
            context.waitTicks(SPAWN_GRACE_TICKS);
            onPlayer(player -> {
                int x = player.getBlockX();
                int z = player.getBlockZ();
                start = z + 0.5;
                command(player.level().getServer(), String.format("fill %d %d %d %d %d %d smooth_stone",
                        x - PLATFORM, HEIGHT - 1, z - PLATFORM, x + PLATFORM, HEIGHT - 1, z + PLATFORM));
                command(player.level().getServer(), String.format("tp @p %d.5 %d %d.5 0 %d", x, HEIGHT, z,
                        first ? 60 : 0));
            });
            context.waitTicks(SETTLE_TICKS);
            context.runOnClient(client -> {
                client.options.setCameraType(first ? CameraType.FIRST_PERSON : CameraType.THIRD_PERSON_BACK);
                SceneHud.clearChat(client);
                if (first) {
                    SceneHud.show(client);
                } else {
                    SceneHud.hide(client);
                }
            });
            dir = context.computeOnClient(client -> client.gameDirectory.toPath().resolve("screenshots/" + name));
            Files.createDirectories(dir);
            report.setLength(0);
            full(25);
            story.run();
            Files.writeString(dir.resolve("report.txt"), report.toString());
            // kz 只数这一层的截图，留一张才判得出跑完了。
            context.takeScreenshot(name + "-done");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            SideCamera.release();
            context.runOnClient(client -> {
                client.options.setCameraType(CameraType.FIRST_PERSON);
                SceneHud.show(client);
            });
        }
    }

    private void wounds() {
        slashTreatAndScar();
        restore();
        full(25);
        // 挨一棍：右臂淤青。
        film("4-club", HIT_TICKS, tick -> {
            if (tick == 5) {
                strike("right_upper_arm", 8, Items.STICK);
            }
        });
        close(-25);
        film("5-bruise", LOOK_TICKS, tick -> { });
        restore();
        full(30);
        film("6-arrow", HIT_TICKS, tick -> {
            if (tick == 5) {
                onPlayer(player -> shoot(player, "left_thigh"));
            }
        });
        treat("7-pull-arrow", Remedy.BANDAGE);
    }

    private void first() {
        slashTreatAndScar();
    }

    private void slashTreatAndScar() {
        film("0-slash", HIT_TICKS, tick -> {
            if (tick == 5) {
                strike(ARM, 7, Items.IRON_SWORD);
            }
        });
        close(35);
        film("0-wound", LOOK_TICKS, tick -> { });
        full(25);
        treat("1-salve", Remedy.WOUND_SALVE);
        treat("2-bandage", Remedy.BANDAGE);
        // 养好：血回满，绷带取下，再过几天只剩疤。
        onPlayer(SceneBodies::restoreAll);
        context.waitTicks(SETTLE_TICKS);
        close(35);
        film("3-healing", LOOK_TICKS, tick -> { });
        onPlayer(player -> SceneBodies.ageWounds(player, THREE_DAYS));
        context.waitTicks(SETTLE_TICKS);
        film("3-scar", LOOK_TICKS, tick -> { });
    }

    private void eyes() {
        close(20);
        film("0-before", LOOK_TICKS, tick -> { });
        onPlayer(player -> {
            SceneBodies.hurtEye(player, EyeCovers.LEFT_EYE, 40);
            player.getInventory().setItem(9, WearableItems.create(MedicalMod.id("eyepatch_left")));
        });
        context.waitTicks(SETTLE_TICKS);
        onPlayer(player -> report.append("伤眼剩余：").append(SceneBodies.eyes(player)).append('\n'));
        film("1-blinded", LOOK_TICKS, tick -> { });
        full(20);
        treat("2-ointment", Remedy.EYE_OINTMENT);
        close(20);
        film("3-covered", LOOK_TICKS, tick -> { });
        onPlayer(player -> SceneBodies.agePatch(player, EyeCovers.LEFT_EYE));
        context.waitTicks(SETTLE_TICKS);
        film("4-healed", LOOK_TICKS * 2, tick -> {
            if (tick == LOOK_TICKS) {
                onPlayer(SceneBodies::takeOffAll);
            }
        });
    }

    private void aids() {
        onPlayer(player -> hurt(player, "left_lower_leg", 8, player.level().damageSources().generic()));
        treat("0-tourniquet-leg", Remedy.TOURNIQUET);
        restore();
        onPlayer(player -> hurt(player, "right_forearm", 12, player.level().damageSources().generic()));
        context.waitTicks(SETTLE_TICKS);
        treat("1-sling", Remedy.ARM_SLING);
        walk("2-sling-walk");
        restore();
        for (String leg : new String[] {"left", "right"}) {
            onPlayer(player -> {
                hurt(player, leg + "_thigh", 25, player.level().damageSources().generic());
                // 拐一直拿在主手：伤右腿时应当画到左手去。
                player.setItemInHand(InteractionHand.MAIN_HAND, SceneBodies.crutch());
            });
            context.waitTicks(SETTLE_TICKS);
            film("3-crutch-idle-" + leg, LOOK_TICKS, tick -> { });
            walk("4-crutch-walk-" + leg);
            restore();
        }
        // 该拄拐的那只手正好吊着。
        onPlayer(player -> {
            hurt(player, "left_thigh", 25, player.level().damageSources().generic());
            hurt(player, "right_forearm", 12, player.level().damageSources().generic());
            SceneBodies.sling(player, "right_forearm");
            player.setItemInHand(InteractionHand.MAIN_HAND, SceneBodies.crutch());
        });
        context.waitTicks(SETTLE_TICKS);
        film("5-crutch-sling-idle", LOOK_TICKS, tick -> { });
        walk("5-crutch-sling-walk");
        restore();
        hold(SceneBodies.crutch());
        context.waitTicks(SETTLE_TICKS);
        film("7-crutch-carry-idle", LOOK_TICKS, tick -> { });
        walk("7-crutch-carry-walk");
        restore();
        lefty();
    }

    /** 主手是左手的人：缠绷带、勒止血带、拄拐。 */
    private void lefty() {
        mainHand(HumanoidArm.LEFT);
        onPlayer(player -> hurt(player, "right_forearm", 8, player.level().damageSources().generic()));
        context.waitTicks(SETTLE_TICKS);
        treat("6-lefty-bandage", Remedy.BANDAGE);
        restore();
        onPlayer(player -> hurt(player, "left_lower_leg", 8, player.level().damageSources().generic()));
        context.waitTicks(SETTLE_TICKS);
        treat("6-lefty-tourniquet", Remedy.TOURNIQUET);
        restore();
        onPlayer(player -> {
            hurt(player, "left_thigh", 25, player.level().damageSources().generic());
            player.setItemInHand(InteractionHand.MAIN_HAND, SceneBodies.crutch());
        });
        context.waitTicks(SETTLE_TICKS);
        film("6-lefty-crutch", LOOK_TICKS, tick -> { });
        restore();
        mainHand(HumanoidArm.RIGHT);
    }

    private void mainHand(HumanoidArm arm) {
        context.runOnClient(client -> {
            client.options.mainHand().set(arm);
            client.options.broadcastOptions();
        });
        context.waitTicks(SETTLE_TICKS);
    }

    private void marks() {
        close(35);
        strike(ARM, 7, Items.IRON_SWORD);
        pin(FRONT_LEFT);
        fullAndPlain("0-cut-fresh");
        onPlayer(player -> SceneBodies.heal(player, ARM, 0.85));
        fullAndPlain("1-cut-closing");
        onPlayer(SceneBodies::restoreAll);
        fullAndPlain("2-cut-fading");
        onPlayer(player -> SceneBodies.ageWounds(player, THREE_DAYS));
        fullAndPlain("3-cut-scar");
        skin("zuri");
        fullAndPlain("3-cut-scar-dark");
        restore();
        strike(ARM, 7, Items.IRON_SWORD);
        pin(FRONT_LEFT);
        onPlayer(SceneBodies::restoreAll);
        fullAndPlain("2-cut-fading-dark");
        skin("alex");
        restore();
        close(-25);
        strike("right_upper_arm", 8, Items.STICK);
        pin(FRONT_RIGHT);
        fullAndPlain("4-bruise-fresh");
        restore();
        close(20);
        onPlayer(player -> SceneBodies.hurtEye(player, EyeCovers.LEFT_EYE, 40));
        fullAndPlain("5-eye");
        restore();
        // 天生带疤的人：挑一个疤在正脸上的身份，照正常进世界的路走。测试世界是和平难度，掠夺者待不住，先调开。
        raider(scarredFace());
        context.waitTicks(SETTLE_TICKS);
        onPlayer(player -> {
            var seen = HumanWoundHost.view(npc);
            if (npc.isRemoved() || seen.marks().isEmpty()) {
                throw new IllegalStateException("带疤的掠夺者不在场或身上没疤：" + npc.getRemovalReason() + " " + seen);
            }
            report.append("6-npc：").append(seen).append('\n');
        });
        fullAndPlain("6-npc-scar");
        focus = null;
    }

    /** 只看画的位置：NPC 没有身体时伤眼、中毒走不到这里，直接挂上看得出来的样子。 */
    private void robed() {
        raider(new UUID(1, 1));
        face("0-bare", 0);
        face("1-left-eye", WoundView.LEFT_EYE_SHUT);
        face("2-right-eye", WoundView.RIGHT_EYE_SHUT);
        face("3-poison", WoundView.POISONED);
        face("4-poison-badly", WoundView.POISONED | WoundView.POISONED_BADLY);
        face("5-poison-eye", WoundView.POISONED | WoundView.LEFT_EYE_SHUT);
        onPlayer(player -> MedicalCare.putState(npc, CareState.EMPTY
                .salveEye(EyeCovers.LEFT_EYE, "", 0).uncoverEyes(Long.MAX_VALUE)));
        face("6-salve", 0);
        focus = null;
    }

    private void face(String name, int flags) {
        onPlayer(player -> npc.setAttached(HumanWoundHost.VIEW,
                new WoundView(List.of(), List.of(), List.of(), List.of(), flags)));
        context.waitTicks(SETTLE_TICKS);
        film(name, STILL_TICKS, tick -> { });
    }

    /** 站在玩家斜前方的掠夺者，镜头对着脸。 */
    private void raider(UUID id) {
        host.runCommand("difficulty normal");
        onPlayer(player -> {
            var raider = EntityTypes.PILLAGER.create(player.level(), EntitySpawnReason.COMMAND);
            raider.setUUID(id);
            raider.setNoAi(true);
            // 画谁不画谁按钉机位以前的背后镜头算：站到玩家正侧面会被裁掉，要站在斜前方。
            raider.snapTo(player.getX() - 5, HEIGHT, player.getZ() + 2, 0, 0);
            raider.setYBodyRot(0);
            raider.setYHeadRot(0);
            player.level().addFreshEntity(raider);
            focus = raider.position();
            npc = raider;
        });
        distance = NPC_DISTANCE;
        height = 1.6;
        turn = 15;
    }

    /** 打在哪一面、哪个高低本来是随机的；拍各档对照要看同一处，挪到镜头正对着的地方。 */
    private void pin(double around) {
        onPlayer(player -> {
            var now = HumanWoundHost.of(player);
            HumanWoundHost.set(player, new HumanWounds(now.wounds().stream().map(wound -> new HumanWounds.Wound(
                    new HumanWounds.Spot(wound.spot().partId(), around, 0.5), wound.kind(), wound.severity(),
                    wound.since(), wound.hpAfter(), wound.healed(), wound.closedAt())).toList(),
                    now.lodged(), now.scars()));
        });
    }

    private void fullAndPlain(String name) {
        context.waitTicks(SETTLE_TICKS);
        film(name, STILL_TICKS, tick -> { });
        display(WoundDisplay.PLAIN);
        film(name + "-plain", STILL_TICKS, tick -> { });
        display(WoundDisplay.FULL);
    }

    /** 换成原版自带的一套细臂皮肤，看深肤色上的疤。 */
    private void skin(String name) {
        context.runOnClient(client -> {
            try {
                var defaults = DefaultPlayerSkin.class.getDeclaredField("DEFAULT_SKINS");
                defaults.setAccessible(true);
                PlayerSkin chosen = Arrays.stream((PlayerSkin[]) defaults.get(null))
                        .filter(skin -> skin.toString().contains("slim/" + name)).findFirst().orElseThrow();
                var lookup = PlayerInfo.class.getDeclaredField("skinLookup");
                lookup.setAccessible(true);
                Supplier<PlayerSkin> fixed = () -> chosen;
                lookup.set(client.getConnection().getPlayerInfo(client.player.getUUID()), fixed);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    /** 设置只在启动时读一次；拍对照要当场换，直接换掉读好的那份。 */
    private void display(WoundDisplay display) {
        context.runOnClient(client -> {
            try {
                var field = HumanClientRules.class.getDeclaredField("configured");
                field.setAccessible(true);
                field.set(null, new HumanClientRules(HumanClientRules.configured().drillCameraTravel(), display));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private static UUID scarredFace() {
        for (long index = 1; ; index++) {
            var id = new UUID(index * 0x9E3779B97F4A7C15L, index);
            var spot = HumanWoundRules.configured().bornScar(id).map(HumanWounds.Scar::spot);
            if (spot.filter(at -> at.partId().equals("head") && at.around() > 0.3 && at.around() < 0.45).isPresent()) {
                return id;
            }
        }
    }

    private void takeOff() {
        takeOff("0-plaster-arm", player -> SceneBodies.plaster(player, ARM));
        takeOff("1-plaster-torso", player -> SceneBodies.plaster(player, "chest"));
        takeOff("2-tourniquet-leg", player -> SceneBodies.tie(player, "left_thigh"));
        takeOff("3-tourniquet-arm", player -> SceneBodies.tie(player, "left_upper_arm"));
        takeOff("4-sling-right", player -> SceneBodies.sling(player, "right_forearm"));
        takeOff("5-eyepatch-left", player -> wear(player, "eyepatch_left"));
        takeOff("6-blindfold", player -> wear(player, "blindfold"));
    }

    private void takeOff(String name, Consumer<ServerPlayer> dress) {
        onPlayer(dress);
        // 自己戴上眼罩也有一段动作，等它放完。
        context.waitTicks(DRESS_TICKS);
        film(name, UNDO_TICKS, tick -> {
            if (tick == 5) {
                onPlayer(SceneBodies::takeOffAll);
            }
        });
        restore();
    }

    private static void wear(ServerPlayer player, String cover) {
        try {
            InventoryAccess.wear(player, WearableItems.create(MedicalMod.id(cover)), "eyes");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void walk(String name) {
        // 每段都从台子中间起步，免得几段连着走下台子。
        onPlayer(player -> player.teleportTo(player.getBlockX() + 0.5, HEIGHT, start - PLATFORM / 2.0));
        context.waitTicks(SETTLE_TICKS);
        context.getInput().holdKey(options -> options.keyUp);
        film(name, WALK_TICKS, tick -> { });
        context.getInput().releaseKey(options -> options.keyUp);
        film(name + "-stop", LOOK_TICKS, tick -> { });
    }

    /** 主手拿两件，按住右键拍到读完。读完就松手，免得接着起第二下。 */
    private void treat(String name, Remedy remedy) {
        // 只给一份：多给的那份用完以后会露在手里，挡着脸。
        hold(new ItemStack(MedicalItems.item(remedy)));
        context.waitTicks(LOOK_TICKS);
        context.getInput().holdKey(options -> options.keyUse);
        int[] ended = {-1};
        boolean[] started = {false};
        for (int tick = 0; tick < TREAT_TICKS && (ended[0] < 0 || tick < ended[0] + AFTER_TICKS); tick++) {
            frame(name, tick);
            boolean using = context.computeOnClient(SceneHud::using);
            if (started[0] && !using && ended[0] < 0) {
                context.getInput().releaseKey(options -> options.keyUse);
                ended[0] = tick;
            }
            started[0] |= using;
        }
        if (ended[0] < 0) {
            context.getInput().releaseKey(options -> options.keyUse);
        }
        report.append(name).append("：读条").append(started[0] ? "，第 " + ended[0] + " 刻读完" : "没开始").append('\n');
        note(name);
        hold(ItemStack.EMPTY);
    }

    private void film(String name, int ticks, Consumer<Integer> each) {
        for (int tick = 0; tick < ticks; tick++) {
            each.accept(tick);
            frame(name, tick);
        }
        note(name);
    }

    private void frame(String name, int index) {
        context.waitTick();
        context.runOnClient(client -> {
            if (!firstPerson) {
                aim(client);
            }
            ClientFrames.capture(client, dir.resolve(String.format("%s-%03d.png", name, index)));
        });
    }

    private void note(String name) {
        String seen = context.computeOnClient(client -> String.valueOf(HumanWoundHost.view(client.player)));
        report.append(name).append("：").append(seen).append('\n');
    }

    private void full(double degrees) {
        distance = FULL_DISTANCE;
        height = 0.95;
        turn = degrees;
    }

    private void close(double degrees) {
        distance = CLOSE_DISTANCE;
        height = 1.3;
        turn = degrees;
    }

    /** 镜头在人正前方偏 turn 度（正数偏人的左手边），跟着人走。 */
    private void aim(Minecraft client) {
        Vec3 target = (focus == null ? client.player.position() : focus).add(0, height, 0);
        double yaw = Math.toRadians(turn);
        SideCamera.look(target.add(Math.sin(yaw) * distance, 0.1, Math.cos(yaw) * distance), target);
    }

    private void hold(ItemStack stack) {
        onPlayer(player -> player.setItemInHand(InteractionHand.MAIN_HAND, stack));
    }

    private void restore() {
        onPlayer(player -> {
            SceneBodies.restoreAll(player);
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            HumanWoundHost.set(player, HumanWounds.NONE);
        });
        context.waitTicks(SETTLE_TICKS);
    }

    /** 面前站一个拿着 weapon 的尸壳，打在 partId 上；打完就撤，不挡镜头。 */
    private void strike(String partId, double hp, Item weapon) {
        onPlayer(player -> {
            var foe = EntityTypes.HUSK.create(player.level(), EntitySpawnReason.COMMAND);
            foe.setNoAi(true);
            foe.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(weapon));
            foe.setPos(player.position().add(0, 0, 1.5));
            player.level().addFreshEntity(foe);
            hurt(player, partId, hp, player.level().damageSources().mobAttack(foe));
            foe.discard();
        });
    }

    private static void hurt(ServerPlayer player, String partId, double hp,
                             DamageSource source) {
        VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player, source, partId, hp))
                .orElseThrow();
    }

    /** 从身前飞来的一箭扎在 partId 上；真射的箭落在哪一处是随机的，拍片要定死。 */
    private static void shoot(ServerPlayer player, String partId) {
        var arrow = new Arrow(player.level(), player.getX(), player.getY() + 0.8, player.getZ() + 1,
                new ItemStack(Items.ARROW), null);
        arrow.setDeltaMovement(0, 0, -1.5);
        hurt(player, partId, 6, player.level().damageSources().arrow(arrow, null));
    }

    private void onPlayer(Consumer<ServerPlayer> action) {
        host.runOnServer(server -> action.accept(server.getPlayerList().getPlayers().getFirst()));
    }

    private static void command(MinecraftServer server, String line) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), line);
    }
}
