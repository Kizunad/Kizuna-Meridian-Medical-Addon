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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
    static final Map<String, List<String>> SPLINT_EXCLUDES = Map.ofEntries(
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
    private static final String EYES_LAYER = "eyes";
    private static boolean syncing;

    private MedicalWear() {
        // 只有静态入口。
    }

    /** 物品登记之后调用：每个身上类型交给 BS3D 时由这里决定取下的提示；取下的除吊臂带外都消耗掉。 */
    static void register() {
        for (Remedy remedy : Remedy.wrapped()) {
            for (String partId : WRAP_PARTS) {
                WearableRemoval.register(type(remedy, partId), HANDLER);
            }
        }
        for (String partId : SPLINT_EXCLUDES.keySet()) {
            WearableRemoval.register(type(Remedy.SPLINT, partId), HANDLER);
        }
        for (String partId : List.of(ArmSlings.LEFT, ArmSlings.RIGHT)) {
            WearableRemoval.register(type(Remedy.ARM_SLING, partId), HANDLER);
        }
        for (String cover : EyeCovers.IDS) {
            WearableRemoval.register(type(Remedy.EYE_OINTMENT, cover), HANDLER);
        }
        for (String partId : Tourniquets.LIMBS.keySet()) {
            WearableRemoval.register(type(Remedy.TOURNIQUET, partId), HANDLER);
        }
    }

    private static final WearableRemoval.Handler HANDLER = new WearableRemoval.Handler() {
        @Override
        public WearableRemoval.Warning warning(ItemStack worn) {
            Optional<Entry> entry = entry(worn);
            if (entry.isEmpty() || entry.get().remedy() == Remedy.TOURNIQUET
                    || entry.get().remedy() == Remedy.ARM_SLING) {
                // 止血带、吊臂带随时能取，取下没有坏处，不用先问。
                return null;
            }
            String key = "meridian_medical.worn.confirm." + switch (entry.get().remedy()) {
                case SPLINT -> "splint";
                case PLASTER -> "plaster";
                case EYE_OINTMENT -> "eye";
                default -> "wrap";
            };
            return new WearableRemoval.Warning(key, entry.get().removableAt());
        }

        @Override
        public ItemStack takenOff(ItemStack worn) {
            // 用上身的都消耗掉，夹板也不回背包（用户 12-11 定）；只有吊臂带是整块布，取下退回。
            // 眼罩、蒙眼布也退回，但 BS3D 不许这里交出穿戴物，由 MedicalCare 发现摘下以后还。
            boolean sling = entry(worn).filter(entry -> entry.remedy() == Remedy.ARM_SLING).isPresent();
            return sling ? new ItemStack(MedicalItems.item(Remedy.ARM_SLING)) : ItemStack.EMPTY;
        }
    };

    /** 这种、这个部位的身上类型；没有这个部位的类型（比如眼）时为空，那一处就只记状态、不上身。 */
    static Optional<Identifier> typeFor(Remedy remedy, String partId) {
        boolean known = switch (remedy) {
            case SPLINT -> SPLINT_EXCLUDES.containsKey(partId);
            case TOURNIQUET -> Tourniquets.LIMBS.containsKey(partId);
            case EYE_OINTMENT -> EyeCovers.IDS.contains(partId);
            case ARM_SLING -> partId.equals(ArmSlings.LEFT) || partId.equals(ArmSlings.RIGHT);
            default -> Remedy.wrapped().contains(remedy) && WRAP_PARTS.contains(partId);
        };
        return known ? Optional.of(type(remedy, partId)) : Optional.empty();
    }

    static Identifier type(Remedy remedy, String partId) {
        if (remedy == Remedy.EYE_OINTMENT) {
            // 敷着药时换上的那件眼罩、蒙眼布：样子和真的一样，只是摘下要先提示。
            return MedicalMod.id("worn_" + partId);
        }
        return MedicalMod.id("worn_" + remedy.id() + "_" + partId);
    }

    static String layer(Remedy remedy, String partId) {
        if (remedy == Remedy.ARM_SLING) {
            // 左右共一层：一次只吊一条手臂。
            return "kizuna_medical:sling";
        }
        if (remedy == Remedy.EYE_OINTMENT) {
            return EYES_LAYER;
        }
        return "kizuna_medical:" + switch (remedy) {
            case SPLINT -> "splint/";
            case TOURNIQUET -> "tourniquet/";
            case PLASTER -> "plaster/";
            default -> "wrap/";
        } + partId;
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
            List<ItemStack> returned = new ArrayList<>();
            List<Found> rewrite = new ArrayList<>();
            for (Found item : found) {
                Optional<CareState.Worn> wanted = state.items().stream()
                        .filter(entry -> entry.partId().equals(item.entry().partId())
                                && entry.remedy() == item.entry().remedy())
                        .findFirst();
                if (wanted.isEmpty()) {
                    remove.add(item.id());
                    reusable(item.entry()).ifPresent(returned::add);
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
            // 换了一件盖眼的、死后留着物品栏而状态清了：能再用的还给人。
            returned.forEach(player.getInventory()::placeItemBackInInventory);
            for (CareState.Worn wanted : state.items()) {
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
        if (syncing || !player.isAlive() || state.items().isEmpty()) {
            return List.of();
        }
        List<Found> found = worn(player);
        List<CareState.Worn> missing = new ArrayList<>();
        for (CareState.Worn wanted : state.items()) {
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

    /** 取下还能再用的那几件，还给人的真物品；其余用掉了，为空。 */
    private static Optional<ItemStack> reusable(Entry entry) {
        return switch (entry.remedy()) {
            case ARM_SLING -> Optional.of(new ItemStack(MedicalItems.item(Remedy.ARM_SLING)));
            case EYE_OINTMENT -> Optional.of(WearableItems.create(EyeCovers.item(entry.partId())));
            default -> Optional.empty();
        };
    }

    /**
     * 敷这只眼要用哪件盖，挑不出来或戴不上时给出原因（提示的翻译键）。戴着的合用就用戴着的，
     * 不然从原版物品栏里挑；眼部被护目镜这类占着时戴不上。
     */
    static EyeCover eyeCover(ServerPlayer player, String organId, CareState care, Set<String> hurt) {
        Optional<Real> real = realCover(player);
        String current = care.eyeCover().isEmpty() ? real.map(Real::cover).orElse("") : care.eyeCover();
        Set<String> carried = new HashSet<>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            coverId(player.getInventory().getItem(slot)).ifPresent(carried::add);
        }
        Optional<String> chosen = EyeCovers.cover(organId, care, hurt, current, carried);
        if (chosen.isEmpty()) {
            return new EyeCover("", "meridian_medical.message.need_eye_cover");
        }
        // 眼部空着才要问戴不戴得上；已经戴着一件的，换下来就有位置。
        if (current.isEmpty() && InventoryAccess.wearRefusal(player,
                WearableItems.create(type(Remedy.EYE_OINTMENT, chosen.get())), EYES_LAYER).isPresent()) {
            return new EyeCover("", "meridian_medical.message.eye_blocked");
        }
        return new EyeCover(chosen.get(), "");
    }

    /** 盖眼用哪件；refusal 不空就是盖不了的原因。 */
    record EyeCover(String cover, String refusal) {}

    /**
     * 把真的眼罩、蒙眼布收走，腾出眼部：接着写外治状态时 {@link #sync} 会戴上敷药用的那一件。
     * 戴着的正是要用的就收它；戴着别的就还回背包，再从物品栏里扣一件。
     */
    static void takeRealCover(ServerPlayer player, CareState care, String cover) {
        if (care.eyeCover().equals(cover)) {
            return;
        }
        Optional<Real> real = realCover(player);
        real.ifPresent(worn -> write(player, List.of(worn.id()), List.of()));
        if (real.isPresent() && real.get().cover().equals(cover)) {
            return;
        }
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (coverId(stack).filter(cover::equals).isPresent()) {
                player.getInventory().removeItem(slot, 1);
                break;
            }
        }
        real.ifPresent(worn -> player.getInventory().placeItemBackInInventory(worn.stack()));
    }

    /** 摘下的那件眼罩、蒙眼布，还给人的真物品。 */
    static ItemStack eyeCoverItem(String cover) {
        return WearableItems.create(EyeCovers.item(cover));
    }

    private static Optional<Real> realCover(ServerPlayer player) {
        for (WornWearable worn : ((PlayerStorage) player).bs3d$getInventory().getWornWearablesList()) {
            ItemStack stack = StackCodec.decode(worn.getStackNbt(), player.registryAccess());
            Optional<String> cover = coverId(stack);
            if (cover.isPresent()) {
                return Optional.of(new Real(worn.getId(), cover.get(), stack));
            }
        }
        return Optional.empty();
    }

    /** 眼部戴着自己的哪件眼罩、蒙眼布；没戴、戴的是敷着药那件时是空的。 */
    static String ownEyeCover(ServerPlayer player) {
        return realCover(player).map(Real::cover).orElse("");
    }

    /** 这一件是不是真的眼罩、蒙眼布；是哪件。 */
    private static Optional<String> coverId(ItemStack stack) {
        var type = stack.isEmpty() ? null : WearableItems.definition(stack);
        if (type == null) {
            return Optional.empty();
        }
        return EyeCovers.IDS.stream().filter(id -> EyeCovers.item(id).equals(type.id())).findFirst();
    }

    /** 自己戴上的眼罩、蒙眼布。 */
    private record Real(String id, String cover, ItemStack stack) {}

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

    /** 在穿戴栈上记下是哪件、缠在哪、哪一刻起能取下。 */
    static void mark(ItemStack stack, CareState.Worn worn) {
        Entry entry = new Entry(worn.partId(), worn.remedy(), worn.removableAt());
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.put(DATA_KEY, entry.tag()));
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

    static Optional<Entry> entry(ItemStack stack) {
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

    record Entry(String partId, Remedy remedy, long removableAt) {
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
