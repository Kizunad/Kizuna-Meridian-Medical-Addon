package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.HealingConfig;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodyStructure;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.BodyMessages.PartDefinition;
import dev.kizuna.meridian.protocol.pb.BodyMessages.PartState;
import dev.kizuna.meridian.protocol.pb.BodyMessages.VitalityState;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageSpillover;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 治哪一处、状态怎么叠、一下打在某处的原始伤害。身体照人体的部位上限搭，部位名取原版治疗附属的随包伤势配置。 */
public class CareRulesTest {
    private static final InjuryConfig INJURY = HealingConfig.parse("").injury();
    private static final boolean RIGHT_HANDED = false;
    private static final boolean LEFT_HANDED = true;
    private static final double TOLERANCE = 1e-12;
    private static final double BROKEN_RATIO = 0.05;
    private static final Map<String, Double> MAXIMA = Map.ofEntries(Map.entry("head", 20.0),
            Map.entry("chest", 40.0), Map.entry("abdomen", 30.0), Map.entry("pelvis", 30.0),
            Map.entry("left_upper_arm", 15.0), Map.entry("right_upper_arm", 15.0),
            Map.entry("left_forearm", 12.0), Map.entry("right_forearm", 12.0),
            Map.entry("left_hand", 8.0), Map.entry("right_hand", 8.0),
            Map.entry("left_thigh", 25.0), Map.entry("right_thigh", 25.0),
            Map.entry("left_lower_leg", 18.0), Map.entry("right_lower_leg", 18.0),
            Map.entry("left_foot", 10.0), Map.entry("right_foot", 10.0));

    @Test
    public void dressingPicksTheWorstScratchedPartButNotZeroFullOrSetting() {
        // 胸 39/40 只是擦伤也能包（掉了血就算）；手 4/8 比胸重；归零的足和接骨中的大腿不挑。
        BodySnapshot body = body(Map.of("chest", 39.0, "left_hand", 4.0, "left_foot", 0.0, "right_thigh", 2.5));
        CareState setting = CareState.EMPTY.set("right_thigh", 100);
        assertEquals(Optional.of("left_hand"), choose(Remedy.BANDAGE, body, setting));
        assertEquals(Optional.of("right_thigh"), choose(Remedy.BANDAGE, body, CareState.EMPTY));
        assertEquals(Optional.of("chest"), choose(Remedy.CLOTH_STRIP, body(Map.of("chest", 39.0)), CareState.EMPTY));
        assertEquals(Optional.empty(), choose(Remedy.WOUND_SALVE, body(Map.of()), CareState.EMPTY));
        assertEquals(Optional.empty(), choose(Remedy.WOUND_SALVE, body(Map.of("left_foot", 0.0)), CareState.EMPTY));
    }

    @Test
    public void onlyWrapsGoOverSalve() {
        // 抹了金疮药的胸：布条、绷带还能缠上去；膏药、再抹一次药不行。缠上以后谁都不再挑它。
        var body = body(Map.of("chest", 20.0));
        CareState salved = CareState.EMPTY.dress("chest", 4, 500).salve("chest", 500);
        assertEquals(Optional.of("chest"), choose(Remedy.BANDAGE, body, salved));
        assertEquals(Optional.of("chest"), choose(Remedy.CLOTH_STRIP, body, salved));
        assertEquals(Optional.empty(), choose(Remedy.PLASTER, body, salved));
        assertEquals(Optional.empty(), choose(Remedy.WOUND_SALVE, body, salved));
        CareState wrapped = salved.dress("chest", 3, 400).wear("chest", Remedy.BANDAGE, 100);
        assertEquals(new CareState.Dressed(4, 500, 500), wrapped.dressed().get("chest"));
        assertEquals(Optional.empty(), choose(Remedy.BANDAGE, body, wrapped));
    }

    @Test
    public void dressingSkipsPartsAlreadyDressed() {
        // 手 4/8 最重但缠着绷带，胸 30/40 的加成还在算（金疮药不缠）：都不再挑，挑腿；全都包着就挑不出。
        BodySnapshot body = body(Map.of("left_hand", 4.0, "chest", 30.0, "right_thigh", 20.0));
        CareState handWrapped = CareState.EMPTY.wear("left_hand", Remedy.BANDAGE, 100);
        CareState both = handWrapped.dress("chest", 2, 100);
        assertEquals(Optional.of("chest"), choose(Remedy.BANDAGE, body, handWrapped));
        assertEquals(Optional.of("right_thigh"), choose(Remedy.BANDAGE, body, both));
        assertEquals(Optional.empty(), choose(Remedy.CLOTH_STRIP, body,
                both.wear("right_thigh", Remedy.CLOTH_STRIP, 100)));
        assertFalse(CareTargets.stillTreatable(Remedy.WOUND_SALVE, "chest", body, both, BROKEN_RATIO));
        // 夹板不看包扎：缠着绷带的断腿照样能上夹板。
        BodySnapshot brokenLeg = body(Map.of("left_lower_leg", 0.0));
        assertEquals(Optional.of("left_lower_leg"), choose(Remedy.SPLINT, brokenLeg,
                CareState.EMPTY.wear("left_lower_leg", Remedy.BANDAGE, 100)));
    }

    @Test
    public void splintOnlyTakesBrokenLimbsLegsFirstThenTheMainArm() {
        BodySnapshot arms = body(Map.of("left_forearm", 0.0, "right_upper_arm", 0.0, "chest", 0.5));
        assertEquals(Optional.of("right_upper_arm"), CareTargets.choose(Remedy.SPLINT, arms, INJURY,
                CareState.EMPTY, RIGHT_HANDED, BROKEN_RATIO));
        assertEquals(Optional.of("left_forearm"), CareTargets.choose(Remedy.SPLINT, arms, INJURY,
                CareState.EMPTY, LEFT_HANDED, BROKEN_RATIO));
        BodySnapshot legAndArm = body(Map.of("right_hand", 0.0, "left_lower_leg", 0.0));
        assertEquals(Optional.of("left_lower_leg"), choose(Remedy.SPLINT, legAndArm, CareState.EMPTY));
        // 大腿 25 的 5% 是 1.25：睡醒自愈回到 1.25 还算断，1.3 不算；接骨中的不再上。
        BodySnapshot selfHealed = body(Map.of("left_thigh", 1.25));
        assertEquals(Optional.of("left_thigh"), choose(Remedy.SPLINT, selfHealed, CareState.EMPTY));
        assertEquals(Optional.empty(), choose(Remedy.SPLINT, body(Map.of("left_thigh", 1.3)), CareState.EMPTY));
        CareState setting = CareState.EMPTY.set("left_thigh", 100);
        assertEquals(Optional.empty(), choose(Remedy.SPLINT, body(Map.of("left_thigh", 0.5)), setting));
        // 骨盆归夹板管（排在腿后面）；腹、头、胸不归。
        BodySnapshot hipAndArm = body(Map.of("pelvis", 0.0, "right_upper_arm", 0.0));
        assertEquals(Optional.of("pelvis"), choose(Remedy.SPLINT, hipAndArm, CareState.EMPTY));
        assertEquals(Optional.empty(), choose(Remedy.SPLINT, body(Map.of("abdomen", 0.0)), CareState.EMPTY));
    }

    @Test
    public void deadBodyCannotBeTreated() {
        BodySnapshot dead = body(Map.of("left_thigh", 0.0, "chest", 5.0)).toBuilder()
                .setVitality(VitalityState.newBuilder().setDead(true)).build();
        assertEquals(Optional.empty(), choose(Remedy.SPLINT, dead, CareState.EMPTY));
        assertEquals(Optional.empty(), choose(Remedy.BANDAGE, dead, CareState.EMPTY));
        assertFalse(CareTargets.stillTreatable(Remedy.SPLINT, "left_thigh", dead, CareState.EMPTY, BROKEN_RATIO));
    }

    @Test
    public void sameSpotKeepsTheStrongestAndRefreshesTimeSettingZeroesRegen() {
        // 先缠绷带（×3 到 300），再缠布条（×2 到 500）：留 ×3、到 500；接骨中的那条腿自然回血 0。
        CareState state = CareState.EMPTY.dress("chest", 3, 300).dress("chest", 2, 500);
        assertEquals(new CareState.Dressed(3, 500), state.dressed().get("chest"));
        state = state.dress("left_hand", 4, 50).set("left_thigh", 1000);
        assertEquals(Map.of("chest", 3.0, "left_hand", 4.0, "left_thigh", 0.0), state.naturalMultipliers(10));
        assertEquals(Map.of("chest", 3.0, "left_thigh", 0.0), state.naturalMultipliers(50));
        assertFalse(state.dropExpiredDressings(50).dressed().containsKey("left_hand"));
        assertTrue(state.endSetting("left_thigh").setting().isEmpty());
        // 上夹板的那一处原来的包扎作废。
        assertFalse(CareState.EMPTY.dress("left_thigh", 2, 100).set("left_thigh", 9).dressed()
                .containsKey("left_thigh"));
    }

    @Test
    public void rawHitCountsWhatTheLimbTookPlusWhatSpilledOutOfIt() {
        // 大腿剩 2.5 挨了 9：扣 2.5、溢出 6.5 分给别处；打在大腿上的原始伤害是 9。
        DamageResolution resolution = DamageResolution.newBuilder()
                .addLosses(loss("left_thigh", 2.5)).addLosses(loss("pelvis", 3.0))
                .addLosses(loss("left_lower_leg", 3.5))
                .setSpillover(DamageSpillover.newBuilder().setSource(target("left_thigh")).setOverflowHp(6.5)
                        .addLosses(loss("pelvis", 3.0)).addLosses(loss("left_lower_leg", 3.5)))
                .build();
        assertEquals(9, CareTargets.rawHit(resolution, "left_thigh"), TOLERANCE);
        assertEquals(3, CareTargets.rawHit(resolution, "pelvis"), TOLERANCE);
        assertEquals(0, CareTargets.rawHit(resolution, "right_thigh"), TOLERANCE);
    }

    @Test
    public void regionsFollowTheInjuryGroups() {
        assertEquals(CareTargets.Region.LEG, CareTargets.region("left_foot", INJURY));
        assertEquals(CareTargets.Region.LEG, CareTargets.region("pelvis", INJURY));
        assertEquals(CareTargets.Region.ARM, CareTargets.region("right_hand", INJURY));
        assertEquals(CareTargets.Region.TORSO, CareTargets.region("chest", INJURY));
        assertTrue(CareTargets.isLeg("right_lower_leg", INJURY));
        assertFalse(CareTargets.isLeg("pelvis", INJURY));
    }

    private static Optional<String> choose(Remedy remedy, BodySnapshot body, CareState care) {
        return CareTargets.choose(remedy, body, INJURY, care, RIGHT_HANDED, BROKEN_RATIO);
    }

    private static BodySnapshot body(Map<String, Double> partHp) {
        // 没点名的部位都是满的。
        var structure = BodyStructure.newBuilder();
        var body = BodySnapshot.newBuilder();
        Map<String, Double> hp = new LinkedHashMap<>(MAXIMA);
        hp.putAll(partHp);
        hp.forEach((id, value) -> {
            structure.addParts(PartDefinition.newBuilder().setId(id).setMaxHp(MAXIMA.get(id)));
            body.addPartStates(PartState.newBuilder().setId(id).setHp(value));
        });
        return body.setStructure(structure).build();
    }

    private static HpLoss loss(String partId, double hp) {
        return HpLoss.newBuilder().setTarget(target(partId)).setHp(hp).build();
    }

    private static HealthTarget target(String partId) {
        return HealthTarget.newBuilder().setPartId(partId).build();
    }
}
