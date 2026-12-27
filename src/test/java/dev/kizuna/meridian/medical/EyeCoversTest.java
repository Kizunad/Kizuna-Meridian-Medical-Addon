package dev.kizuna.meridian.medical;

import org.junit.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 敷眼用哪件盖、敷药状态怎么走。 */
public class EyeCoversTest {
    private static final Set<String> ALL = Set.copyOf(EyeCovers.IDS);
    private static final Set<String> ONE = Set.of(EyeCovers.LEFT_EYE);
    private static final Set<String> BOTH = Set.of(EyeCovers.LEFT_EYE, EyeCovers.RIGHT_EYE);

    private static Optional<String> cover(CareState care, Set<String> hurt, String current, Set<String> carried) {
        return EyeCovers.cover(EyeCovers.LEFT_EYE, care, hurt, current, carried);
    }

    @Test
    public void oneEyeTakesItsOwnPatch() {
        assertEquals(Optional.of("eyepatch_left"), cover(CareState.EMPTY, ONE, "", ALL));
        assertEquals(Optional.empty(), cover(CareState.EMPTY, ONE, "", Set.of("eyepatch_right")));
        assertEquals(Optional.of("blindfold"), cover(CareState.EMPTY, ONE, "eyepatch_right", Set.of("blindfold")));
    }

    @Test
    public void bothHurtPrefersTheBlindfold() {
        assertEquals(Optional.of("blindfold"), cover(CareState.EMPTY, BOTH, "", ALL));
        assertEquals(Optional.of("eyepatch_left"), cover(CareState.EMPTY, BOTH, "", Set.of("eyepatch_left")));
    }

    @Test
    public void whatIsWornStaysWhenItCovers() {
        assertEquals(Optional.of("blindfold"), cover(CareState.EMPTY, ONE, "blindfold", ALL));
    }

    @Test
    public void secondEyeNeedsSomethingThatCoversBoth() {
        CareState right = CareState.EMPTY.salveEye(EyeCovers.RIGHT_EYE, "eyepatch_right", 0);
        assertEquals(Optional.empty(), cover(right, BOTH, "eyepatch_right", Set.of("eyepatch_left")));
        assertEquals(Optional.of("blindfold"), cover(right, BOTH, "eyepatch_right", ALL));
        // 右眼养好了，眼罩可以换成左眼的。
        assertEquals(Optional.of("eyepatch_left"), cover(right.payEye(EyeCovers.RIGHT_EYE, 1, true), ONE,
                "eyepatch_right", ALL));
    }

    @Test
    public void takingTheCoverOffStopsTheTreatmentAndLeavesASmear() {
        CareState salved = CareState.EMPTY.salveEye(EyeCovers.LEFT_EYE, "eyepatch_left", 10);
        assertTrue(salved.treatingEyes());
        assertFalse(salved.items().getFirst().removable(Long.MAX_VALUE - 1));
        CareState off = salved.uncoverEyes(100);
        assertFalse(off.treatingEyes());
        assertTrue(off.items().isEmpty());
        assertEquals(100, off.eyes().get(EyeCovers.LEFT_EYE).smearUntil());
        assertTrue(off.dropExpiredDressings(100).isEmpty());
    }

    @Test
    public void healedEyeMayBeUncoveredFreely() {
        CareState healed = CareState.EMPTY.salveEye(EyeCovers.LEFT_EYE, "eyepatch_left", 0)
                .payEye(EyeCovers.LEFT_EYE, 50, true);
        assertFalse(healed.treatingEyes());
        assertTrue(healed.items().getFirst().removable(0));
    }
}
