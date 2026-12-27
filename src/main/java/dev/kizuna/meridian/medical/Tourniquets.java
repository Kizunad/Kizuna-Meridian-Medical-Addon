package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.human.server.HumanDamage;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 止血带：勒在上臂或大腿，管从那儿往下的整条肢体。刚勒上的一段时间里，这条肢体挨打不溢到躯干（掉进虚空时不作数）；
 * 勒着的时候整条肢体至少按「受伤」一档使不上力；勒得太久，这条肢体每秒掉血，直到松开或这几处见底。
 */
final class Tourniquets {
    /** 勒的那一处 → 管着的几处，由近到远。 */
    static final Map<String, List<String>> LIMBS = Map.of(
            "left_upper_arm", List.of("left_upper_arm", "left_forearm", "left_hand"),
            "right_upper_arm", List.of("right_upper_arm", "right_forearm", "right_hand"),
            "left_thigh", List.of("left_thigh", "left_lower_leg", "left_foot"),
            "right_thigh", List.of("right_thigh", "right_lower_leg", "right_foot"));
    private static final int SECOND_TICKS = 20;
    private static MinecraftServer server;

    private Tourniquets() {
        // 只有静态规则。
    }

    static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(started -> server = started);
        ServerLifecycleEvents.SERVER_STOPPED.register(stopped -> server = null);
        HumanDamage.registerSeal(Tourniquets::sealed);
    }

    /** 勒哪条：伤得最重的那条肢体（按它几处里 HP 比例最低的一处比），已经勒着的不算。 */
    static Optional<String> choose(BodySnapshot body, CareState care) {
        Map<String, Double> hp = CareTargets.hp(body);
        Map<String, Double> maxima = CareTargets.maxima(body);
        String worst = null;
        double least = 1;
        for (String root : LIMBS.keySet().stream().sorted().toList()) {
            if (care.tied().containsKey(root)) {
                continue;
            }
            for (String partId : LIMBS.get(root)) {
                double ratio = hp.containsKey(partId) ? hp.get(partId) / maxima.get(partId) : 1;
                if (ratio < least) {
                    least = ratio;
                    worst = root;
                }
            }
        }
        return Optional.ofNullable(worst);
    }

    /** 勒着的肢体各处至少按哪一档算伤。 */
    static Map<String, Integer> floors(CareState care, int tier) {
        Map<String, Integer> floors = new HashMap<>();
        care.tied().keySet().forEach(root -> LIMBS.getOrDefault(root, List.of())
                .forEach(partId -> floors.put(partId, tier)));
        return floors;
    }

    private static boolean sealed(String bodyId, String partId) {
        if (server == null) {
            return false;
        }
        ServerPlayer player;
        try {
            player = server.getPlayerList().getPlayer(UUID.fromString(bodyId));
        } catch (IllegalArgumentException notAPlayer) {
            return false;
        }
        // 掉到世界底下的人不封：封着打不穿躯干，四条全勒要在虚空里拖过十秒才死。
        return player != null && player.getY() >= player.level().getMinY() && sealed(MedicalCare.care(player), partId, player.level().getGameTime(),
                MedicalMod.config().tourniquet().sealTicks());
    }

    static boolean sealed(CareState care, String partId, long now, int sealTicks) {
        return care.tied().entrySet().stream().anyMatch(entry -> now - entry.getValue() < sealTicks
                && LIMBS.getOrDefault(entry.getKey(), List.of()).contains(partId));
    }

    /** 每秒一次：勒过了头的掉血，刚过头那一秒提醒一声。 */
    static void second(ServerPlayer player) {
        CareState care = MedicalCare.care(player);
        if (care.tied().isEmpty()) {
            return;
        }
        MedicalConfig.Tourniquet config = MedicalMod.config().tourniquet();
        long now = player.level().getGameTime();
        for (var entry : care.tied().entrySet()) {
            long over = now - entry.getValue() - config.safeTicks();
            if (over < 0) {
                continue;
            }
            if (over < SECOND_TICKS) {
                player.sendOverlayMessage(Component.translatable("meridian_medical.message.tied_too_long"));
            }
            starve(player, LIMBS.getOrDefault(entry.getKey(), List.of()), config.lossHpPerSecond());
        }
    }

    private static void starve(ServerPlayer player, List<String> limb, double loss) {
        // 从远端往近端掉；只扣到见底为止，不让它溢到躯干。
        Optional<BodySnapshot> body = VanillaDamageFabric.inspectBody(player);
        if (body.isEmpty() || body.get().getVitality().getDead()) {
            return;
        }
        Map<String, Double> hp = CareTargets.hp(body.get());
        for (String partId : limb.reversed()) {
            double left = hp.getOrDefault(partId, 0.0);
            if (left > 0) {
                VanillaDamageFabric.damageDirect(new VanillaDamageFabric.DirectDamage(player,
                        player.level().damageSources().generic(), partId, Math.min(left, loss)));
                return;
            }
        }
    }
}
