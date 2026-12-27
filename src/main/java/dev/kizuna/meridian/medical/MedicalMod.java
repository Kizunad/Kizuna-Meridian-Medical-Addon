package dev.kizuna.meridian.medical;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;

/** 医疗附属入口：读配置（越界拒绝启动）、登记物品、声音、身体宿主、外治流程和取下请求。 */
public final class MedicalMod implements ModInitializer {
    public static final String MOD_ID = "meridian_medical";
    private static MedicalConfig config;

    @Override
    public void onInitialize() {
        config = MedicalConfig.load(FabricLoader.getInstance().getConfigDir().resolve(MedicalConfig.FILE_NAME));
        MedicalSounds.register();
        MedicalItems.register();
        MedicalBody.bindHosts();
        MedicalCare.register();
        MedicalWear.register();
        GearCover.register();
        BrokenLimbs.register();
    }

    public static MedicalConfig config() {
        return config;
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
