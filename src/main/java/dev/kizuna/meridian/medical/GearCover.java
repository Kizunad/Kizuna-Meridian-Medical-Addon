package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.SavedInventory;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.meridian.human.fabric.BodyAppearance;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/**
 * BS3D 身上穿的衣甲盖住了哪些部位，交给人体附属：盖住的伤旁人看不见。
 * 人体附属和 Gear 互不依赖，两边都依赖的是医疗，所以由这里搭桥。每秒看一次，穿戴没变就不重算、不同步。
 */
final class GearCover {
    /** 甲层、衣层各盖住哪些部位。头盔露着脸，不算；零件（肩、腕、披风这些）盖不严，也不算。 */
    private static final Map<String, List<String>> COVERED = Map.of(
            "armor_body", List.of("chest", "abdomen", "left_upper_arm", "right_upper_arm"),
            "cloth_body", List.of("chest", "abdomen", "left_upper_arm", "right_upper_arm"),
            "armor_arms", List.of("left_upper_arm", "right_upper_arm", "left_forearm", "right_forearm"),
            "armor_legs", List.of("pelvis", "left_thigh", "right_thigh", "left_lower_leg", "right_lower_leg"),
            "cloth_legs", List.of("pelvis", "left_thigh", "right_thigh", "left_lower_leg", "right_lower_leg"),
            "armor_feet", List.of("left_foot", "right_foot"));
    private static final int MAX_PARTS = 32;
    private static final AttachmentType<List<String>> PARTS = AttachmentRegistry.create(MedicalMod.id("gear_cover"),
            builder -> builder.syncWith(ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list(MAX_PARTS)).cast(),
                    AttachmentSyncPredicate.all()));
    /** 上次算的是哪一份存档；存档不可变，同一份就不用再解。 */
    private static final Map<ServerPlayer, SavedInventory> SEEN = new WeakHashMap<>();

    private GearCover() {
        // 只有静态接线。
    }

    static void register() {
        BodyAppearance.registerCover((entity, partId) -> entity.getAttachedOrElse(PARTS, List.of()).contains(partId)
                ? BodyAppearance.Cover.CLOTHED : BodyAppearance.Cover.NONE);
    }

    static void refresh(ServerPlayer player) {
        SavedInventory saved = ((PlayerStorage) player).bs3d$getInventory();
        if (SEEN.put(player, saved) == saved) {
            return;
        }
        var layers = new ArrayList<String>();
        for (var worn : saved.getWornWearablesList()) {
            var type = WearableItems.definition(StackCodec.decode(worn.getStackNbt(), player.registryAccess()));
            if (type != null) {
                type.slots().forEach(slot -> layers.add(slot.getLayer()));
            }
        }
        cover(player, layers);
    }

    /** 按身上占着的层记下盖住的部位；没变就不写、不同步。 */
    private static void cover(LivingEntity entity, List<String> layers) {
        var covered = new TreeSet<String>();
        layers.forEach(layer -> covered.addAll(COVERED.getOrDefault(layer, List.of())));
        List<String> parts = List.copyOf(covered);
        if (parts.equals(entity.getAttachedOrElse(PARTS, List.of()))) {
            return;
        }
        if (parts.isEmpty()) {
            entity.removeAttached(PARTS);
        } else {
            entity.setAttached(PARTS, parts);
        }
    }
}
