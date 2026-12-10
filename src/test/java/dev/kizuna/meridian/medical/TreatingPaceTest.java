package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.core.Anatomy.TissueCapacity;
import org.junit.Test;

import java.util.OptionalDouble;

import static org.junit.Assert.assertEquals;

/** 手速的纯计算：三项能力各占三分之一、两条手臂取平均、读条时长的上下限。 */
public class TreatingPaceTest {
    private static final double TOLERANCE = 1e-9;
    private static final TissueCapacity BASE = new TissueCapacity(300, 250, 3000);
    private static final MedicalConfig.Pace LIMITS = new MedicalConfig.Pace(0.4, 1.5);
    private static final int WRAP_CLIP = 40;
    private static final int SPLINT_CLIP = 60;

    @Test
    public void strengthBurstAndEnduranceEachCountForAThird() {
        assertEquals(1, TreatingPace.muscle(BASE, BASE, 1), TOLERANCE);
        assertEquals(5.0 / 6, TreatingPace.muscle(new TissueCapacity(150, 250, 3000), BASE, 1), TOLERANCE);
        assertEquals(5.0 / 6, TreatingPace.muscle(new TissueCapacity(300, 125, 3000), BASE, 1), TOLERANCE);
        assertEquals(5.0 / 6, TreatingPace.muscle(new TissueCapacity(300, 250, 1500), BASE, 1), TOLERANCE);
        assertEquals(0.5, TreatingPace.muscle(BASE, BASE, 0.5), TOLERANCE);
    }

    @Test
    public void armsAverageAndMissingArmsDoNotCount() {
        assertEquals(0.5, TreatingPace.bothArms(OptionalDouble.of(0), OptionalDouble.of(1)), TOLERANCE);
        assertEquals(0.6, TreatingPace.bothArms(OptionalDouble.empty(), OptionalDouble.of(0.6)), TOLERANCE);
        assertEquals(1, TreatingPace.bothArms(OptionalDouble.empty(), OptionalDouble.empty()), TOLERANCE);
    }

    @Test
    public void useTimeFollowsThePaceWithinItsLimits() {
        assertEquals(60, TreatingPace.useTicks(60, WRAP_CLIP, 1, LIMITS));
        assertEquals(120, TreatingPace.useTicks(60, WRAP_CLIP, 0.5, LIMITS));
        // 两条手臂都废了：按最慢的 0.4 算，不会读不完。
        assertEquals(150, TreatingPace.useTicks(60, WRAP_CLIP, 0, LIMITS));
        assertEquals(50, TreatingPace.useTicks(60, WRAP_CLIP, 1.2, LIMITS));
        // 80 ÷ 1.5 = 53，短过上夹板的剪辑，停在 60；布条本来就和剪辑一样长，快不了。
        assertEquals(60, TreatingPace.useTicks(80, SPLINT_CLIP, 9, LIMITS));
        assertEquals(40, TreatingPace.useTicks(40, WRAP_CLIP, 9, LIMITS));
        // 配置得比剪辑还短：常人照配置，慢了照样拉长。
        assertEquals(20, TreatingPace.useTicks(20, WRAP_CLIP, 1.5, LIMITS));
        assertEquals(40, TreatingPace.useTicks(20, WRAP_CLIP, 0.5, LIMITS));
    }
}
