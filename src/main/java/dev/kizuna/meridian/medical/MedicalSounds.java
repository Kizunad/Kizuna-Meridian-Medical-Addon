package dev.kizuna.meridian.medical;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;

/**
 * 外治的七个声音：撕布、缠绕、敷药、木板夹上、骨头复位，取下布带、解开夹板。都指向原版声音事件，音量音高写在 sounds.json，
 * 不打包第三方录音（来源表见 docs/wiki/Sound-Assets.md）。以施治者为声源，周围的人也听得见。
 */
public final class MedicalSounds {
    public static final SoundEvent TEAR = register("remedy.tear");
    public static final SoundEvent WRAP = register("remedy.wrap");
    public static final SoundEvent SALVE = register("remedy.salve");
    public static final SoundEvent SPLINT = register("remedy.splint");
    public static final SoundEvent BONE_SET = register("remedy.bone_set");
    public static final SoundEvent UNWRAP = register("remedy.unwrap");
    public static final SoundEvent UNSPLINT = register("remedy.unsplint");

    private MedicalSounds() {
        // 只有静态登记。
    }

    static void register() {
        // 触发类加载即完成登记。
    }

    private static SoundEvent register(String path) {
        Identifier id = MedicalMod.id(path);
        return Registry.register(BuiltInRegistries.SOUND_EVENT, id, SoundEvent.createVariableRangeEvent(id));
    }

    static void play(LivingEntity source, SoundEvent sound) {
        source.level().playSound(null, source.getX(), source.getY(), source.getZ(), sound, SoundSource.PLAYERS,
                1, 1);
    }
}
