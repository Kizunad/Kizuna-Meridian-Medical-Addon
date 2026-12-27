package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.api.NpcEquipment;
import dev.kizuna.backpack3d.item.WearableItems;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 生物身上缠着、绑着的东西：和玩家同一批穿戴类型，走 BS3D 的 {@link NpcEquipment}。跟着 {@link CareState} 走。 */
final class NpcWear {
    private static final Logger LOGGER = LoggerFactory.getLogger(MedicalMod.MOD_ID);

    private NpcWear() {
        // 只有静态入口。
    }

    /** 身上的跟外治状态对上：多的卸掉，缺的穿上。死着的不动。 */
    static void sync(LivingEntity npc, CareState state) {
        if (!npc.isAlive()) {
            return;
        }
        Set<String> wanted = new HashSet<>();
        state.items().forEach(worn -> wanted.add(key(worn.remedy(), worn.partId())));
        Set<String> present = new HashSet<>();
        Map<String, ItemStack> removed = new HashMap<>();
        for (NpcEquipment.Piece piece : NpcEquipment.worn(npc)) {
            MedicalWear.entry(piece.stack()).map(entry -> key(entry.remedy(), entry.partId())).ifPresent(key -> {
                if (!wanted.contains(key) || !present.add(key)) {
                    removed.put(piece.id(), ItemStack.EMPTY);
                }
            });
        }
        if (!removed.isEmpty()) {
            NpcEquipment.replaceWearables(npc, removed);
        }
        for (CareState.Worn worn : state.items()) {
            Optional<Identifier> type = MedicalWear.typeFor(worn.remedy(), worn.partId());
            if (type.isPresent() && !present.contains(key(worn.remedy(), worn.partId()))) {
                putOn(npc, type.get(), worn);
            }
        }
    }

    /** 夹板要绑的那一段穿着甲：和玩家一样绑不上。 */
    static boolean blocked(LivingEntity npc, Remedy remedy, String partId) {
        if (remedy != Remedy.SPLINT) {
            return false;
        }
        List<String> armor = MedicalWear.SPLINT_EXCLUDES.getOrDefault(partId, List.of());
        return NpcEquipment.worn(npc).stream().flatMap(piece -> piece.layers().stream()).anyMatch(armor::contains);
    }

    private static void putOn(LivingEntity npc, Identifier type, CareState.Worn worn) {
        ItemStack stack = WearableItems.create(type);
        MedicalWear.mark(stack, worn);
        try {
            NpcEquipment.wear(npc, stack);
        } catch (IllegalArgumentException refused) {
            // 状态照记，身上不显示。
            LOGGER.warn("医疗穿戴物穿不上 subject={} type={}：{}", npc.getStringUUID(), type, refused.getMessage());
        }
    }

    private static String key(Remedy remedy, String partId) {
        return remedy.id() + "/" + partId;
    }
}
