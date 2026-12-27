package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.OrganDefinition;
import net.minecraft.resources.Identifier;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 明目膏敷哪只眼、用什么盖：眼是器官，左右各算各的；敷了药的眼要用对应那只眼的眼罩或蒙眼布盖着才回血。
 * 眼部只有一层，一次只能戴一件，所以两只都敷着药时只能用蒙眼布。
 */
public final class EyeCovers {
    public static final String LEFT_EYE = "left_eye";
    public static final String RIGHT_EYE = "right_eye";
    /** 能盖眼的几件：编号就是物品路径，和它盖得住的眼；只盖一只的在前。 */
    private static final Map<String, Set<String>> COVERS = Map.of("eyepatch_left", Set.of(LEFT_EYE),
            "eyepatch_right", Set.of(RIGHT_EYE), "blindfold", Set.of(LEFT_EYE, RIGHT_EYE));
    static final List<String> IDS = List.of("eyepatch_left", "eyepatch_right", "blindfold");

    private EyeCovers() {
        // 只有静态规则。
    }

    static Identifier item(String cover) {
        return MedicalMod.id(cover);
    }

    /** 伤得最重、还没敷着药的那只眼；一样重先左眼。没有伤眼时为空。 */
    static Optional<String> choose(BodySnapshot body, CareState care) {
        Map<String, Double> hurt = hurt(body);
        return List.of(LEFT_EYE, RIGHT_EYE).stream()
                .filter(eye -> hurt.containsKey(eye) && treatable(eye, care))
                .min(Comparator.comparingDouble(hurt::get));
    }

    static boolean treatable(String organId, CareState care) {
        CareState.EyeCare eye = care.eyes().get(organId);
        return eye == null || !eye.treating();
    }

    /** 没满血的眼和它剩的比例。 */
    static Map<String, Double> hurt(BodySnapshot body) {
        Map<String, Double> maxima = maxima(body);
        return body.getOrganStatesList().stream()
                .filter(organ -> organ.getId().equals(LEFT_EYE) || organ.getId().equals(RIGHT_EYE))
                .filter(organ -> organ.getHp() < maxima.get(organ.getId()))
                .collect(Collectors.toMap(organ -> organ.getId(), organ -> organ.getHp() / maxima.get(organ.getId())));
    }

    static Map<String, Double> maxima(BodySnapshot body) {
        return body.getStructure().getOrgansList().stream()
                .collect(Collectors.toMap(OrganDefinition::getId, OrganDefinition::getMaxHp));
    }

    /**
     * 敷 organId 要用哪件盖：戴着的（current，没有是空串）盖得住就用它，不然从 carried 里挑。
     * 要盖住这只眼和所有还敷着药的眼；另一只也伤着时先挑蒙眼布，免得敷第二只时再换。挑不出来为空。
     */
    static Optional<String> cover(String organId, CareState care, Set<String> hurt, String current,
                                  Set<String> carried) {
        Set<String> needed = new HashSet<>(Set.of(organId));
        care.eyes().forEach((eye, state) -> {
            if (state.treating()) {
                needed.add(eye);
            }
        });
        if (!current.isEmpty() && COVERS.get(current).containsAll(needed)) {
            return Optional.of(current);
        }
        boolean bothHurt = hurt.size() > 1;
        return IDS.stream().filter(carried::contains).filter(id -> COVERS.get(id).containsAll(needed))
                .min(Comparator.comparingInt(id -> bothHurt ? -COVERS.get(id).size() : COVERS.get(id).size()));
    }
}
