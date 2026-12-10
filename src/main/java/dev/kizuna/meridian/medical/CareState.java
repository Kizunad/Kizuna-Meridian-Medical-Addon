package dev.kizuna.meridian.medical;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 一个人身上外治的状态：哪几处包着（倍数、到哪一刻），哪几条肢体在接骨（到哪一刻），
 * 身上还缠着、绑着什么（看得见，到时候自己取下）。
 * 时刻是服务器游戏刻（各维度共用），随实体存档；人死了不带过去，跟着身体一起清掉。
 */
public record CareState(Map<String, Dressed> dressed, Map<String, Long> setting, List<Worn> worn) {
    public static final CareState EMPTY = new CareState(Map.of(), Map.of(), List.of());
    private static final Codec<Dressed> DRESSED_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.DOUBLE.fieldOf("multiplier").forGetter(Dressed::multiplier),
            Codec.LONG.fieldOf("until").forGetter(Dressed::untilTick)).apply(instance, Dressed::new));
    private static final Codec<Worn> WORN_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("part").forGetter(Worn::partId),
            Codec.STRING.xmap(Remedy::byId, Remedy::id).fieldOf("remedy").forGetter(Worn::remedy),
            Codec.LONG.fieldOf("removable_at").forGetter(Worn::removableAt)).apply(instance, Worn::new));
    // 旧存档没有 worn 一栏，读成空。
    public static final Codec<CareState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.unboundedMap(Codec.STRING, DRESSED_CODEC).fieldOf("dressed").forGetter(CareState::dressed),
            Codec.unboundedMap(Codec.STRING, Codec.LONG).fieldOf("setting").forGetter(CareState::setting),
            WORN_CODEC.listOf().optionalFieldOf("worn", List.of()).forGetter(CareState::worn))
            .apply(instance, CareState::new));
    /** 同步给看得见这个人的客户端：画身上的包扎、夹板，本人的取下界面读剩余时间。 */
    public static final StreamCodec<RegistryFriendlyByteBuf, CareState> STREAM_CODEC =
            ByteBufCodecs.fromCodecWithRegistries(CODEC);

    public CareState {
        dressed = Map.copyOf(dressed);
        setting = Map.copyOf(setting);
        worn = List.copyOf(worn);
    }

    /**
     * 身上的一件：缠在哪一处、是哪件、哪一刻起能取下。同一处最多一件包扎（布条、绷带、金疮药里的一件）加一副夹板；
     * 夹板在接骨中时 removableAt 先记接骨期满的时刻，期满时再按当时的伤重新算。
     */
    public record Worn(String partId, Remedy remedy, long removableAt) {
        public boolean splint() {
            return remedy.kind() == Remedy.Kind.SPLINT;
        }

        public boolean removable(long now) {
            return removableAt <= now;
        }
    }

    /** 包着的一处：自然回血乘几，到哪一刻为止。 */
    public record Dressed(double multiplier, long untilTick) {
    }

    public boolean isEmpty() {
        return dressed.isEmpty() && setting.isEmpty() && worn.isEmpty();
    }

    /** 这一处缠上（或绑上）这件；同一处原来同类的一件换掉（新包扎换旧包扎，新夹板换旧夹板）。 */
    public CareState wear(String partId, Remedy remedy, long removableAt) {
        List<Worn> next = new ArrayList<>(worn);
        boolean splint = remedy.kind() == Remedy.Kind.SPLINT;
        next.removeIf(entry -> entry.partId().equals(partId) && entry.splint() == splint);
        next.add(new Worn(partId, remedy, removableAt));
        return new CareState(dressed, setting, next);
    }

    /** 这一处身上的包扎（splint 为假）或夹板（为真）。 */
    public Optional<Worn> worn(String partId, boolean splint) {
        return worn.stream().filter(entry -> entry.partId().equals(partId) && entry.splint() == splint).findFirst();
    }

    /** 取下一件包扎时，这一处还在算的回血加成：到期取下的照算完（KEEP），提前取下的作废（VOID）。 */
    public enum Dressing { KEEP, VOID }

    /** 取下这一件；dressing 为 VOID 时连带撤掉这一处的回血加成。 */
    public CareState takeOff(Worn entry, Dressing dressing) {
        List<Worn> next = new ArrayList<>(worn);
        next.remove(entry);
        Map<String, Dressed> remaining = new HashMap<>(dressed);
        if (dressing == Dressing.VOID) {
            remaining.remove(entry.partId());
        }
        return new CareState(remaining, setting, next);
    }

    /** 同一处再包：取倍数大的那个，时间刷新到这次的到期（原来的更晚就留原来的）。 */
    public CareState dress(String partId, double multiplier, long untilTick) {
        Map<String, Dressed> next = new HashMap<>(dressed);
        Dressed previous = next.get(partId);
        if (previous != null) {
            multiplier = Math.max(multiplier, previous.multiplier());
            untilTick = Math.max(untilTick, previous.untilTick());
        }
        next.put(partId, new Dressed(multiplier, untilTick));
        return new CareState(next, setting, worn);
    }

    /** 这条肢体上了夹板，接骨到 untilTick；原先这一处的包扎作废（归零时本来也不回血）。 */
    public CareState set(String partId, long untilTick) {
        Map<String, Long> next = new HashMap<>(setting);
        next.put(partId, untilTick);
        Map<String, Dressed> remaining = new HashMap<>(dressed);
        remaining.remove(partId);
        return new CareState(remaining, next, worn);
    }

    /** 接骨结束（期满或打回零）。 */
    public CareState endSetting(String partId) {
        Map<String, Long> next = new HashMap<>(setting);
        next.remove(partId);
        return new CareState(dressed, next, worn);
    }

    /** 去掉 now 时已经到期的包扎（接骨的到期另外处理，要放复位声、重算伤势）。 */
    public CareState dropExpiredDressings(long now) {
        Map<String, Dressed> next = new HashMap<>(dressed);
        next.values().removeIf(entry -> entry.untilTick() <= now);
        return new CareState(next, setting, worn);
    }

    /** 此刻各处自然回血的倍数：包着的按倍数，接骨中的是 0。 */
    public Map<String, Double> naturalMultipliers(long now) {
        Map<String, Double> multipliers = new HashMap<>();
        dressed.forEach((partId, entry) -> {
            if (entry.untilTick() > now) {
                multipliers.put(partId, entry.multiplier());
            }
        });
        setting.keySet().forEach(partId -> multipliers.put(partId, 0.0));
        return multipliers;
    }
}
