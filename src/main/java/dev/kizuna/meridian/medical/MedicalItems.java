package dev.kizuna.meridian.medical;

import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.EnumMap;
import java.util.Map;

/** 外治物、拐杖和内服药的物品身份，和本附属的创造栏页（先外治、后内服）。 */
public final class MedicalItems {
    public static final Identifier TAB = MedicalMod.id("medical");
    private static final int STACK_SIZE = 16;
    private static final Map<Remedy, RemedyItem> ITEMS = new EnumMap<>(Remedy.class);

    private static final Map<Medicine, MedicineItem> MEDICINES = new EnumMap<>(Medicine.class);

    private MedicalItems() {
        // 只通过模组初始化注册。
    }

    static void register() {
        for (Remedy remedy : Remedy.values()) {
            Identifier id = MedicalMod.id(remedy.id());
            Item.Properties properties = new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id))
                    .stacksTo(STACK_SIZE);
            ITEMS.put(remedy, Registry.register(BuiltInRegistries.ITEM, id, new RemedyItem(remedy, properties)));
        }
        for (Medicine medicine : Medicine.values()) {
            Identifier id = MedicalMod.id(medicine.id());
            Item.Properties properties = new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id))
                    .stacksTo(STACK_SIZE).component(DataComponents.CONSUMABLE, medicine.consumable());
            MEDICINES.put(medicine, Registry.register(BuiltInRegistries.ITEM, id,
                    new MedicineItem(medicine, properties)));
        }
        Crutches.register();
        CreativeModeTab tab = FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.meridian_medical.medical"))
                .icon(() -> new ItemStack(item(Remedy.SPLINT)))
                .displayItems((context, output) -> {
                    ITEMS.values().forEach(output::accept);
                    output.accept(Crutches.item());
                    MEDICINES.values().forEach(output::accept);
                })
                .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, TAB, tab);
    }

    public static MedicineItem item(Medicine medicine) {
        return MEDICINES.get(medicine);
    }

    public static RemedyItem item(Remedy remedy) {
        return ITEMS.get(remedy);
    }
}
