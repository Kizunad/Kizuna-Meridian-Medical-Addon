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
public record CareState(Map<String, Dressed> dressed, Map<String, Long> setting, List<Worn> worn,
                        Map<String, Long> tied, String slung, Map<String, EyeCare> eyes, String eyeCover) {
    public static final CareState EMPTY = new CareState(Map.of(), Map.of(), List.of(), Map.of(), "",
            Map.of(), "");
    private static final Codec<Dressed> DRESSED_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.DOUBLE.fieldOf("multiplier").forGetter(Dressed::multiplier),
            Codec.LONG.fieldOf("until").forGetter(Dressed::untilTick),
            Codec.LONG.optionalFieldOf("salved_until", 0L).forGetter(Dressed::salvedUntil))
            .apply(instance, Dressed::new));
    private static final Codec<Worn> WORN_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("part").forGetter(Worn::partId),
            Codec.STRING.xmap(Remedy::byId, Remedy::id).fieldOf("remedy").forGetter(Worn::remedy),
            Codec.LONG.fieldOf("removable_at").forGetter(Worn::removableAt)).apply(instance, Worn::new));
    private static final Codec<EyeCare> EYE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.LONG.fieldOf("paid_to").forGetter(EyeCare::paidTo),
            Codec.BOOL.fieldOf("healed").forGetter(EyeCare::healed),
            Codec.LONG.fieldOf("smear_until").forGetter(EyeCare::smearUntil)).apply(instance, EyeCare::new));
    // 旧存档没有 worn 往后的几栏，读成空。
    public static final Codec<CareState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.unboundedMap(Codec.STRING, DRESSED_CODEC).fieldOf("dressed").forGetter(CareState::dressed),
            Codec.unboundedMap(Codec.STRING, Codec.LONG).fieldOf("setting").forGetter(CareState::setting),
            WORN_CODEC.listOf().optionalFieldOf("worn", List.of()).forGetter(CareState::worn),
            Codec.unboundedMap(Codec.STRING, Codec.LONG).optionalFieldOf("tied", Map.of()).forGetter(CareState::tied),
            Codec.STRING.optionalFieldOf("slung", "").forGetter(CareState::slung),
            Codec.unboundedMap(Codec.STRING, EYE_CODEC).optionalFieldOf("eyes", Map.of()).forGetter(CareState::eyes),
            Codec.STRING.optionalFieldOf("eye_cover", "").forGetter(CareState::eyeCover))
            .apply(instance, CareState::new));
    /** 同步给看得见这个人的客户端：画身上的包扎、夹板，本人的取下界面读剩余时间。 */
    public static final StreamCodec<RegistryFriendlyByteBuf, CareState> STREAM_CODEC =
            ByteBufCodecs.fromCodecWithRegistries(CODEC);

    public CareState {
        dressed = Map.copyOf(dressed);
        setting = Map.copyOf(setting);
        worn = List.copyOf(worn);
        tied = Map.copyOf(tied);
        eyes = Map.copyOf(eyes);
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

    /** 包着的一处：自然回血乘几，到哪一刻为止；抹过金疮药的另记药膏留到哪一刻（没抹是 0）。 */
    public record Dressed(double multiplier, long untilTick, long salvedUntil) {
        public Dressed(double multiplier, long untilTick) {
            this(multiplier, untilTick, 0);
        }

        public boolean salved() {
            return salvedUntil > 0;
        }
    }

    /**
     * 敷过明目膏的一只眼：血已经回到哪一刻（刚敷上时是起效的那一刻）；养好没有；眼罩摘下以后药印子留到哪一刻（还盖着是 0）。
     */
    public record EyeCare(long paidTo, boolean healed, long smearUntil) {
        /** 药还在起效：没养好，也没摘过眼罩。 */
        public boolean treating() {
            return !healed && smearUntil == 0;
        }
    }

    public boolean isEmpty() {
        return dressed.isEmpty() && setting.isEmpty() && worn.isEmpty() && tied.isEmpty() && slung.isEmpty()
                && eyes.isEmpty() && eyeCover.isEmpty();
    }

    /** 勒上止血带：partId 是上臂或大腿，从 now 起算。 */
    public CareState tie(String partId, long now) {
        Map<String, Long> next = new HashMap<>(tied);
        next.put(partId, now);
        return new CareState(dressed, setting, worn, next, slung, eyes, eyeCover);
    }

    /** 松开这一处的止血带。 */
    public CareState untie(String partId) {
        Map<String, Long> next = new HashMap<>(tied);
        next.remove(partId);
        return new CareState(dressed, setting, worn, next, slung, eyes, eyeCover);
    }

    /** 吊起这条手臂，partId 是那一侧的前臂；空串是放下来。一次只吊一条。 */
    public CareState sling(String partId) {
        return new CareState(dressed, setting, worn, tied, partId, eyes, eyeCover);
    }

    /** 给这只眼敷上药，从 onsetAt 起回血；cover 是盖着的那件（{@link EyeCovers} 的编号）。 */
    public CareState salveEye(String organId, String cover, long onsetAt) {
        Map<String, EyeCare> next = new HashMap<>(eyes);
        next.put(organId, new EyeCare(onsetAt, false, 0));
        return new CareState(dressed, setting, worn, tied, slung, next, cover);
    }

    /** 这只眼的血已经回到 paidTo 那一刻；healed 是养好了。 */
    public CareState payEye(String organId, long paidTo, boolean healed) {
        Map<String, EyeCare> next = new HashMap<>(eyes);
        next.put(organId, new EyeCare(paidTo, healed, 0));
        return new CareState(dressed, setting, worn, tied, slung, next, eyeCover);
    }

    /** 摘下盖眼的那件：没养好的药效作废，眼上的药印子留到 smearUntil。 */
    public CareState uncoverEyes(long smearUntil) {
        Map<String, EyeCare> next = new HashMap<>();
        eyes.forEach((organId, eye) -> next.put(organId, new EyeCare(eye.paidTo(), eye.healed(),
                eye.smearUntil() == 0 ? smearUntil : eye.smearUntil())));
        return new CareState(dressed, setting, worn, tied, slung, next, "");
    }

    public boolean treatingEyes() {
        return eyes.values().stream().anyMatch(EyeCare::treating);
    }

    /** 身上所有看得见、能从「脱掉」列表取下的：包扎、夹板，加上随时能取的止血带、吊臂带和盖着药的眼罩。 */
    public List<Worn> items() {
        List<Worn> items = new ArrayList<>(worn);
        tied.keySet().forEach(partId -> items.add(new Worn(partId, Remedy.TOURNIQUET, 0)));
        if (!slung.isEmpty()) {
            items.add(new Worn(slung, Remedy.ARM_SLING, 0));
        }
        if (!eyeCover.isEmpty()) {
            // 药还在起效时怎么摘都算提前；养好了随时能摘。
            items.add(new Worn(eyeCover, Remedy.EYE_OINTMENT, treatingEyes() ? Long.MAX_VALUE : 0));
        }
        return items;
    }

    /** 这一处缠上（或绑上）这件；同一处原来同类的一件换掉（新包扎换旧包扎，新夹板换旧夹板）。 */
    public CareState wear(String partId, Remedy remedy, long removableAt) {
        List<Worn> next = new ArrayList<>(worn);
        boolean splint = remedy.kind() == Remedy.Kind.SPLINT;
        next.removeIf(entry -> entry.partId().equals(partId) && entry.splint() == splint);
        next.add(new Worn(partId, remedy, removableAt));
        return new CareState(dressed, setting, next, tied, slung, eyes, eyeCover);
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
        return new CareState(remaining, setting, next, tied, slung, eyes, eyeCover);
    }

    /** 同一处再包：取倍数大的那个，时间刷新到这次的到期（原来的更晚就留原来的）。 */
    public CareState dress(String partId, double multiplier, long untilTick) {
        Map<String, Dressed> next = new HashMap<>(dressed);
        Dressed previous = next.get(partId);
        long salvedUntil = previous == null ? 0 : previous.salvedUntil();
        if (previous != null) {
            multiplier = Math.max(multiplier, previous.multiplier());
            untilTick = Math.max(untilTick, previous.untilTick());
        }
        next.put(partId, new Dressed(multiplier, untilTick, salvedUntil));
        return new CareState(next, setting, worn, tied, slung, eyes, eyeCover);
    }

    /** 记下这一处抹着金疮药，药膏看得见到 untilTick；要先 {@link #dress}。 */
    public CareState salve(String partId, long untilTick) {
        Map<String, Dressed> next = new HashMap<>(dressed);
        Dressed current = next.get(partId);
        next.put(partId, new Dressed(current.multiplier(), current.untilTick(), untilTick));
        return new CareState(next, setting, worn, tied, slung, eyes, eyeCover);
    }

    /** 这条肢体上了夹板，接骨到 untilTick；原先这一处的包扎作废（归零时本来也不回血）。 */
    public CareState set(String partId, long untilTick) {
        Map<String, Long> next = new HashMap<>(setting);
        next.put(partId, untilTick);
        Map<String, Dressed> remaining = new HashMap<>(dressed);
        remaining.remove(partId);
        return new CareState(remaining, next, worn, tied, slung, eyes, eyeCover);
    }

    /** 接骨结束（期满或打回零）。 */
    public CareState endSetting(String partId) {
        Map<String, Long> next = new HashMap<>(setting);
        next.remove(partId);
        return new CareState(dressed, next, worn, tied, slung, eyes, eyeCover);
    }

    /** 去掉 now 时已经到期的包扎和眼上的药印子（接骨的到期另外处理，要放复位声、重算伤势）。 */
    public CareState dropExpiredDressings(long now) {
        Map<String, Dressed> next = new HashMap<>(dressed);
        next.values().removeIf(entry -> entry.untilTick() <= now);
        Map<String, EyeCare> seen = new HashMap<>(eyes);
        seen.values().removeIf(eye -> eye.smearUntil() > 0 && eye.smearUntil() <= now);
        return new CareState(next, setting, worn, tied, slung, seen, eyeCover);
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
