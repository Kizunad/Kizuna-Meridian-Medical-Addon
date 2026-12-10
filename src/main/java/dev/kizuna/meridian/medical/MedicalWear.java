package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.item.WearableRemoval;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornWearable;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 身上缠着、绑着的东西是 BS3D 的穿戴物：每种 × 每个部位一个只在身上的类型（清单 bs3d/medical/worn.txtpb，
 * 由 scripts/worn_manifest.py 生成），占医疗自己的层，夹板另外挡住同一段的甲层。
 *
 * <p>外治状态（{@link CareState}）仍是计时的依据；这里让 BS3D 身上的那几件跟它对上：缺的穿上，多的卸掉，
 * 能取下的时刻变了就改写那件的数据（BS3D 的「脱掉」列表按它决定先不先提示）。玩家自己从「脱掉」列表取下的，
 * 由每 tick 的核对发现，照「取下」结算后果。
 */
public final class MedicalWear {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_medical");
    /** 穿戴栈 custom_data 里医疗自己的那一节。 */
    private static final String DATA_KEY = "meridian_medical_worn";
    private static final String PART = "part";
    private static final String REMEDY = "remedy";
    private static final String REMOVABLE_AT = "removable_at";
    /** 同一段上夹板时挡住的甲层：上臂连身甲（身甲带袖段）也挡，其余只挡那一段的甲。 */
    private static final Map<String, List<String>> SPLINT_EXCLUDES = Map.ofEntries(
            Map.entry("left_upper_arm", List.of("armor_arms", "armor_body")),
            Map.entry("right_upper_arm", List.of("armor_arms", "armor_body")),
            Map.entry("left_forearm", List.of("armor_arms")), Map.entry("right_forearm", List.of("armor_arms")),
            Map.entry("left_hand", List.of("armor_arms")), Map.entry("right_hand", List.of("armor_arms")),
            Map.entry("left_thigh", List.of("armor_legs")), Map.entry("right_thigh", List.of("armor_legs")),
            Map.entry("left_lower_leg", List.of("armor_legs")), Map.entry("right_lower_leg", List.of("armor_legs")),
            Map.entry("left_foot", List.of("armor_feet")), Map.entry("right_foot", List.of("armor_feet")),
            Map.entry("pelvis", List.of("armor_legs")));
    /** 能缠的部位（布条、绷带）；夹板的部位是上表的键。 */
    static final List<String> WRAP_PARTS = List.of("head", "neck", "chest", "abdomen", "pelvis",
            "left_upper_arm", "right_upper_arm", "left_forearm", "right_forearm", "left_hand", "right_hand",
            "left_thigh", "right_thigh", "left_lower_leg", "right_lower_leg", "left_foot", "right_foot");
    private static boolean syncing;

    private MedicalWear() {
        // 只有静态入口。
    }

    /** 物品登记之后调用：每个身上类型交给 BS3D 时由这里决定取下的提示和取下后回什么。 */
    static void register() {
        for (Remedy remedy : Remedy.wrapped()) {
            for (String partId : WRAP_PARTS) {
                WearableRemoval.register(type(remedy, partId), HANDLER);
            }
        }
        for (String partId : SPLINT_EXCLUDES.keySet()) {
            WearableRemoval.register(type(Remedy.SPLINT, partId), HANDLER);
        }
    }

    private static final WearableRemoval.Handler HANDLER = new WearableRemoval.Handler() {
        @Override
        public WearableRemoval.Warning warning(ItemStack worn) {
            Optional<Entry> entry = entry(worn);
            if (entry.isEmpty()) {
                return null;
            }
            String key = entry.get().remedy() == Remedy.SPLINT
                    ? "meridian_medical.worn.confirm.splint" : "meridian_medical.worn.confirm.wrap";
            return new WearableRemoval.Warning(key, entry.get().removableAt());
        }

        @Override
        public ItemStack takenOff(ItemStack worn) {
            // 夹板的木板还能再用，拆下回背包一件；布条、绷带用过就没了（暂定，挂用户待定）。
            return entry(worn).filter(entry -> entry.remedy() == Remedy.SPLINT)
                    .map(entry -> new ItemStack(MedicalItems.item(Remedy.SPLINT)))
                    .orElse(ItemStack.EMPTY);
        }
    };

    /** 这种、这个部位的身上类型；没有这个部位的类型（比如眼）时为空，那一处就只记状态、不上身。 */
    static Optional<Identifier> typeFor(Remedy remedy, String partId) {
        boolean known = remedy == Remedy.SPLINT ? SPLINT_EXCLUDES.containsKey(partId)
                : Remedy.wrapped().contains(remedy) && WRAP_PARTS.contains(partId);
        return known ? Optional.of(type(remedy, partId)) : Optional.empty();
    }

    static Identifier type(Remedy remedy, String partId) {
        return MedicalMod.id("worn_" + remedy.id() + "_" + partId);
    }

    static String layer(Remedy remedy, String partId) {
        return "kizuna_medical:" + (remedy == Remedy.SPLINT ? "splint/" : "wrap/") + partId;
    }

    /**
     * 读条开始前问一声：这件这一处现在穿不穿得上（夹板会不会被同一段的甲挡住）。穿不上返回原因。
     * 已经缠着同一层的旧包扎不算挡：上新的时候先卸旧的。
     */
    static Optional<String> refusal(ServerPlayer player, Remedy remedy, String partId) {
        Optional<Identifier> type = typeFor(remedy, partId);
        if (type.isEmpty()) {
            return Optional.empty();
        }
        String layer = layer(remedy, partId);
        boolean replacing = worn(player).stream().anyMatch(found -> found.entry().layer().equals(layer));
        if (replacing) {
            return Optional.empty();
        }
        return InventoryAccess.wearRefusal(player, WearableItems.create(type.get()), layer);
    }

    /** 让身上的 BS3D 穿戴物跟外治状态对上；外治状态每次写完都调一次。 */
    static void sync(ServerPlayer player, CareState state) {
        // 死着的人身上不动：BS3D 不让给死人穿脱，死亡掉落由它自己按取下处理。
        if (syncing || !player.isAlive()) {
            return;
        }
        syncing = true;
        try {
            List<Found> found = worn(player);
            List<Found> keep = new ArrayList<>();
            List<String> remove = new ArrayList<>();
            List<Found> rewrite = new ArrayList<>();
            for (Found item : found) {
                Optional<CareState.Worn> wanted = state.worn().stream()
                        .filter(entry -> entry.partId().equals(item.entry().partId())
                                && entry.remedy() == item.entry().remedy())
                        .findFirst();
                if (wanted.isEmpty()) {
                    remove.add(item.id());
                } else {
                    keep.add(item);
                    if (wanted.get().removableAt() != item.entry().removableAt()) {
                        rewrite.add(new Found(item.id(), new Entry(item.entry().partId(), item.entry().remedy(),
                                wanted.get().removableAt()), item.stack()));
                    }
                }
            }
            if (!remove.isEmpty() || !rewrite.isEmpty()) {
                write(player, remove, rewrite);
            }
            for (CareState.Worn wanted : state.worn()) {
                boolean present = keep.stream().anyMatch(item -> item.entry().partId().equals(wanted.partId())
                        && item.entry().remedy() == wanted.remedy());
                Optional<Identifier> type = typeFor(wanted.remedy(), wanted.partId());
                if (!present && type.isPresent()) {
                    putOn(player, type.get(), new Entry(wanted.partId(), wanted.remedy(), wanted.removableAt()));
                }
            }
        } finally {
            syncing = false;
        }
    }

    /**
     * 外治状态里记着、身上却没有了的那几件：玩家从「脱掉」列表取下的（死了的人状态一起清掉，不走这里）。
     * 只看有身上类型的；正在对的时候不算。
     */
    static List<CareState.Worn> takenOffByPlayer(ServerPlayer player, CareState state) {
        if (syncing || !player.isAlive() || state.worn().isEmpty()) {
            return List.of();
        }
        List<Found> found = worn(player);
        List<CareState.Worn> missing = new ArrayList<>();
        for (CareState.Worn wanted : state.worn()) {
            if (typeFor(wanted.remedy(), wanted.partId()).isEmpty()) {
                continue;
            }
            boolean present = found.stream().anyMatch(item -> item.entry().partId().equals(wanted.partId())
                    && item.entry().remedy() == wanted.remedy());
            if (!present) {
                missing.add(wanted);
            }
        }
        return missing;
    }

    private static void putOn(ServerPlayer player, Identifier type, Entry entry) {
        ItemStack stack = WearableItems.create(type);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.put(DATA_KEY, entry.tag()));
        try {
            InventoryAccess.wear(player, stack, entry.layer());
        } catch (IllegalArgumentException | IOException refused) {
            // 读条前查过；走到这里多半是读条中途换上了甲。状态照记，身上不显示，记一笔。
            LOGGER.warn("医疗穿戴物穿不上 player={} type={}：{}", player.getStringUUID(), type,
                    refused.getMessage());
        }
    }

    /** 卸掉这几件、改写这几件的能取下时刻；修订号加一，已打开的背包页面随之重发。 */
    private static void write(ServerPlayer player, List<String> remove, List<Found> rewrite) {
        var storage = (PlayerStorage) player;
        var previous = storage.bs3d$getInventory();
        var next = previous.toBuilder()
                .setRevision(Math.addExact(previous.getRevision(), 1))
                .clearWornWearables();
        for (WornWearable worn : previous.getWornWearablesList()) {
            if (remove.contains(worn.getId())) {
                continue;
            }
            Optional<Found> changed = rewrite.stream().filter(item -> item.id().equals(worn.getId())).findFirst();
            if (changed.isEmpty()) {
                next.addWornWearables(worn);
                continue;
            }
            ItemStack stack = changed.get().stack().copy();
            CustomData.update(DataComponents.CUSTOM_DATA, stack,
                    root -> root.put(DATA_KEY, changed.get().entry().tag()));
            next.addWornWearables(worn.toBuilder().setStackNbt(StackCodec.encode(stack, player.registryAccess())));
        }
        storage.bs3d$setInventory(next.build());
    }

    /** 身上医疗的那几件（按 BS3D 存档解出的副本）。 */
    private static List<Found> worn(ServerPlayer player) {
        List<Found> result = new ArrayList<>();
        for (WornWearable worn : ((PlayerStorage) player).bs3d$getInventory().getWornWearablesList()) {
            ItemStack stack = StackCodec.decode(worn.getStackNbt(), player.registryAccess());
            entry(stack).ifPresent(entry -> result.add(new Found(worn.getId(), entry, stack)));
        }
        return result;
    }

    private static Optional<Entry> entry(ItemStack stack) {
        var type = WearableItems.definition(stack);
        if (type == null || !type.id().getNamespace().equals(MedicalMod.MOD_ID)) {
            return Optional.empty();
        }
        CompoundTag root = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        return root.getCompound(DATA_KEY).flatMap(tag -> {
            Optional<String> part = tag.getString(PART);
            Optional<String> remedy = tag.getString(REMEDY);
            Optional<Long> removableAt = tag.getLong(REMOVABLE_AT);
            if (part.isEmpty() || remedy.isEmpty() || removableAt.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new Entry(part.get(), Remedy.byId(remedy.get()), removableAt.get()));
        });
    }

    private record Entry(String partId, Remedy remedy, long removableAt) {
        String layer() {
            return MedicalWear.layer(remedy, partId);
        }

        CompoundTag tag() {
            CompoundTag tag = new CompoundTag();
            tag.putString(PART, partId);
            tag.putString(REMEDY, remedy.id());
            tag.putLong(REMOVABLE_AT, removableAt);
            return tag;
        }
    }

    private record Found(String id, Entry entry, ItemStack stack) {}
}
