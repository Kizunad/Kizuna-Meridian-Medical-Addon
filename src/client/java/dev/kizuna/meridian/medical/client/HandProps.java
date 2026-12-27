package dev.kizuna.meridian.medical.client;

import dev.kizuna.meridian.medical.ArmSlings;
import dev.kizuna.meridian.medical.Crutches;
import dev.kizuna.meridian.medical.Handling;
import dev.kizuna.meridian.medical.MedicalMod;
import dev.kizuna.meridian.medical.Postures;
import dev.kizuna.meridian.medical.SelfCare;
import dev.kizuna.playeranimation.client.RenderGuard;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * 治伤动作里两只手拿着什么：药罐、膏药、拔出的箭、布团、绞棍、板子、送进嘴的药和吃的……按剪辑放到的那一刻填进渲染状态的两手，
 * 玩家和给自己治伤的生物都这么画；不动真物品栏，真拿着的那件这时不画。拄拐时拐画在好腿那侧的手里，和另一只手拿的换过来。
 */
public final class HandProps {
    private static final Logger LOG = LoggerFactory.getLogger(HandProps.class);
    private static final String OFF = "_off";
    /** 村民骨架那份剪辑的后缀；手上的东西和时刻跟玩家骨架那份一样。 */
    private static final String ROBED = "_robed";
    /** 动作刚收，用掉的那件要等背包同步过来才没；这几刻里手先空着，免得原物闪一下。 */
    private static final int SYNC_TICKS = 3;
    /** 各人最近一次在做外治动作的世界时刻。 */
    private static final Map<AbstractClientPlayer, Long> LAST = new WeakHashMap<>();
    private static boolean warned;

    private HandProps() {
        // 只有静态调用。
    }

    /** 哪只手：干活的、不干活的，或者认死左右的几段剪辑里的左、右。 */
    private enum Hand { WORKING, OTHER, LEFT, RIGHT }

    /** 从剪辑的第 from 刻到第 until 刻，这只手里拿着 look。 */
    private record Prop(Hand hand, ItemStack look, float from, float until) {
        /** model 是 hand/ 下的物品模型。 */
        private Prop(Hand hand, String model, float from, float until) {
            this(hand, HandProps.look(model), from, until);
        }
    }

    /** 原版填完双手以后调。 */
    public static void fill(LivingEntity entity, ArmedEntityRenderState state, ItemModelResolver resolver,
                            float partialTick) {
        try {
            Handling handling = entity.getAttached(Handling.TYPE);
            long now = entity.level().getGameTime();
            if (handling != null) {
                if (entity instanceof AbstractClientPlayer player) {
                    LAST.put(player, now);
                }
                show(entity, handling, handling.clipTick(now + partialTick), state, resolver);
                return;
            }
            if (!(entity instanceof AbstractClientPlayer player)) {
                return;
            }
            Long last = LAST.get(player);
            if (last != null && now >= last && now - last < SYNC_TICKS) {
                put(player, state, resolver, HumanoidArm.RIGHT, ItemStack.EMPTY);
                put(player, state, resolver, HumanoidArm.LEFT, ItemStack.EMPTY);
                return;
            }
            // 吊着的手拿不了拐：拄不成也换到好的那只手里提着。
            crutchArm(player).ifPresent(arm -> swapCrutch(player, arm, state, resolver));
            if (Postures.crutchLeg(player).isEmpty()) {
                carryCrutch(player, state, resolver);
            }
        } catch (RuntimeException failure) {
            // 和动画仓的渲染兜底同一条规矩：开发和测试照抛；正式包里不崩，这一帧空手，只提示一次。
            if (RenderGuard.strict()) {
                throw failure;
            }
            put(entity, state, resolver, HumanoidArm.RIGHT, ItemStack.EMPTY);
            put(entity, state, resolver, HumanoidArm.LEFT, ItemStack.EMPTY);
            if (!warned) {
                warned = true;
                LOG.warn("外治时手里的东西画不出来，先空着手；只提示这一次", failure);
            }
        }
    }

    /** 生物的手由动画仓画，不看原版填的那份，在那边另问一次；没在治的不管。 */
    static Optional<ItemStack> held(LivingEntity entity, HumanoidArm arm) {
        Handling handling = entity.getAttached(Handling.TYPE);
        if (handling == null) {
            return Optional.empty();
        }
        return Optional.of(inHand(entity, handling, handling.clipTick(entity.level().getGameTime()), arm));
    }

    private static void show(LivingEntity entity, Handling handling, float tick, ArmedEntityRenderState state,
                             ItemModelResolver resolver) {
        for (HumanoidArm arm : HumanoidArm.values()) {
            put(entity, state, resolver, arm, inHand(entity, handling, tick, arm));
        }
    }

    private static ItemStack inHand(LivingEntity entity, Handling handling, float tick, HumanoidArm arm) {
        ItemStack shown = ItemStack.EMPTY;
        String clip = handling.clip().endsWith(ROBED)
                ? handling.clip().substring(0, handling.clip().length() - ROBED.length()) : handling.clip();
        boolean workingRight = (entity.getMainArm() == HumanoidArm.RIGHT) != clip.endsWith(OFF);
        for (Prop prop : props(clip, handling.item())) {
            if (tick < prop.from() || tick >= prop.until()) {
                continue;
            }
            boolean onRight = switch (prop.hand()) {
                case WORKING -> workingRight;
                case OTHER -> !workingRight;
                case LEFT -> false;
                case RIGHT -> true;
            };
            if (onRight == (arm == HumanoidArm.RIGHT)) {
                shown = prop.look();
            }
        }
        return shown;
    }

    /** 每段剪辑里手上的东西；时刻照剪辑的关键刻定。 */
    private static List<Prop> props(String clip, String item) {
        String wad = "wad_" + item;
        List<Prop> props = new ArrayList<>();
        if (clip.startsWith("medical_salve_")) {
            props.add(new Prop(Hand.OTHER, "salve_jar", 0, Float.MAX_VALUE));
        } else if (clip.startsWith("medical_plaster_")) {
            // 第 20 刻贴到身上，手里就没了。
            props.add(new Prop(Hand.WORKING, "plaster", 5, 20));
        } else if (clip.startsWith("medical_pull_arrow_")) {
            // 手臂、腿是拇指朝外攥，箭头在小指那头；躯干反过来。
            props.add(new Prop(Hand.WORKING, clip.endsWith("_torso") ? "arrow_thumb" : "arrow_little", 40, 56));
        } else if (clip.startsWith("medical_tourniquet_")) {
            props.add(new Prop(Hand.WORKING, wad, 7, 22));
            props.add(new Prop(Hand.WORKING, "windlass", 22, Float.MAX_VALUE));
        } else if (clip.startsWith("medical_sling_put_on_")) {
            props.add(new Prop(clip.endsWith("_left") ? Hand.RIGHT : Hand.LEFT, wad, 4, 49));
        } else if (clip.startsWith("medical_eye_salve_")) {
            // 药点在指尖；第 38 刻两手拿起遮盖，举到眼前以后画在脸上（SalveMarks）。
            props.add(new Prop(clip.endsWith("_left") ? Hand.RIGHT : Hand.LEFT, "eye_dab", 4, 28));
            String cover = item.equals("blindfold") ? "blindfold" : "eyepatch";
            props.add(new Prop(Hand.RIGHT, cover, 36, SalveMarks.COVER_ON_FACE));
            props.add(new Prop(Hand.LEFT, cover, 36, SalveMarks.COVER_ON_FACE));
        } else if (clip.startsWith("medical_wrap_leg_seated")) {
            // 坐、蹲、跪下去才掏出布，缠完掖住、打上结就松手。
            props.add(new Prop(Hand.WORKING, wad, 12, 42));
        } else if (clip.startsWith("medical_wrap_arm_crouched")) {
            props.add(new Prop(Hand.WORKING, wad, 11, 41));
        } else if (clip.startsWith("medical_wrap_torso_kneeling")) {
            props.add(new Prop(Hand.WORKING, wad, 12, 43));
        } else if (clip.startsWith("medical_wrap_")) {
            props.add(new Prop(Hand.WORKING, wad, 0, 34));
        } else if (clip.startsWith("medical_unwrap_")) {
            props.add(new Prop(Hand.WORKING, wad, 10, 39));
        } else if (clip.startsWith("medical_peel_plaster_")) {
            // 先捏住揭起的一角，扯下来甩掉。
            boolean leg = clip.contains("_leg");
            props.add(new Prop(Hand.WORKING, "plaster", leg ? 13 : 12, leg ? 25 : 23));
        } else if (clip.startsWith("medical_untie_tourniquet_")) {
            boolean leg = clip.contains("_leg");
            props.add(new Prop(Hand.WORKING, "windlass", leg ? 11 : 10, leg ? 29 : 26));
            props.add(new Prop(Hand.WORKING, wad, leg ? 34 : 32, leg ? 42 : 39));
        } else if (clip.startsWith("medical_sling_take_off_")) {
            // 颈后先扯开布头，再抽出兜布。
            Hand good = clip.endsWith("_left") ? Hand.RIGHT : Hand.LEFT;
            props.add(new Prop(good, wad, 13, 22));
            props.add(new Prop(good, wad, 36, 43));
        } else if (clip.startsWith("medical_eyepatch_doff")) {
            props.add(new Prop(Hand.WORKING, "eyepatch", SalveMarks.EYEPATCH_OFF_FACE, 27));
        } else if (clip.equals("medical_blindfold_doff")) {
            props.add(new Prop(Hand.WORKING, "blindfold", SalveMarks.BLINDFOLD_OFF_FACE, 36));
            props.add(new Prop(Hand.OTHER, "blindfold", SalveMarks.BLINDFOLD_OFF_FACE, 29));
        } else if (clip.startsWith("medical_splint_leg_seated") || clip.startsWith("medical_splint_arm_seated")) {
            // 坐稳了拿起板子，最后一道勒紧才松手。
            props.add(new Prop(Hand.WORKING, "board", 16, 57));
        } else if (clip.startsWith("medical_splint_")) {
            props.add(new Prop(Hand.WORKING, "board", 0, 36));
        } else if (clip.startsWith("medical_unsplint_leg")) {
            props.add(new Prop(Hand.WORKING, "board", 28, 38));
            props.add(new Prop(Hand.OTHER, "board", 28, 38));
        } else if (clip.startsWith("medical_unsplint_")) {
            props.add(new Prop(Hand.WORKING, "board", 27, 40));
        } else if (clip.equals("medicine_swallow")) {
            // 药倒进嘴，手里就没了。
            props.add(new Prop(Hand.WORKING, carried(item), 0, SelfCare.SWALLOW_TICK));
        } else if (clip.equals("eat") || clip.equals("drink")) {
            props.add(new Prop(Hand.WORKING, carried(item), 0, Float.MAX_VALUE));
        }
        return props;
    }

    /** 真物品本来的样子；药水画成治疗药水的颜色。 */
    private static ItemStack carried(String id) {
        ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.parse(id)));
        if (stack.has(DataComponents.POTION_CONTENTS)) {
            stack.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.HEALING));
        }
        return stack;
    }

    private static ItemStack look(String model) {
        ItemStack stack = new ItemStack(Items.STICK);
        stack.set(DataComponents.ITEM_MODEL, MedicalMod.id("hand/" + model));
        return stack;
    }

    /** 拐该画在哪只手里：拄着时伤左腿在右手、伤右腿在左手；没拄时避开吊着的那只；都不是就不管。 */
    private static Optional<HumanoidArm> crutchArm(AbstractClientPlayer player) {
        Optional<HumanoidArm> leaning = Postures.crutchLeg(player)
                .map(leg -> leg.equals("left") ? HumanoidArm.RIGHT : HumanoidArm.LEFT);
        if (leaning.isPresent()) {
            return leaning;
        }
        if (ArmSlings.holds(player, InteractionHand.MAIN_HAND)) {
            return Optional.of(player.getMainArm().getOpposite());
        }
        return ArmSlings.holds(player, InteractionHand.OFF_HAND) ? Optional.of(player.getMainArm()) : Optional.empty();
    }

    /** 拐真拿在另一只手里时，两手画的东西对调。 */
    private static void swapCrutch(AbstractClientPlayer player, HumanoidArm good, ArmedEntityRenderState state,
                                   ItemModelResolver resolver) {
        ItemStack here = player.getItemHeldByArm(good);
        ItemStack there = player.getItemHeldByArm(good.getOpposite());
        if (here.is(Crutches.item()) || !there.is(Crutches.item())) {
            return;
        }
        put(player, state, resolver, good, there);
        put(player, state, resolver, good.getOpposite(), here);
    }

    /** 没拄着的拐攥着拐身横提在身侧：照拄着的样子竖着拿，手一垂拐身就穿进腿里。 */
    private static void carryCrutch(AbstractClientPlayer player, ArmedEntityRenderState state,
                                    ItemModelResolver resolver) {
        if (state.rightHandItemStack.is(Crutches.item())) {
            put(player, state, resolver, HumanoidArm.RIGHT, look("crutch_carried"));
        }
        if (state.leftHandItemStack.is(Crutches.item())) {
            put(player, state, resolver, HumanoidArm.LEFT, look("crutch_carried"));
        }
    }

    private static void put(LivingEntity entity, ArmedEntityRenderState state, ItemModelResolver resolver,
                            HumanoidArm arm, ItemStack stack) {
        boolean right = arm == HumanoidArm.RIGHT;
        resolver.updateForLiving(right ? state.rightHandItemState : state.leftHandItemState, stack,
                right ? ItemDisplayContext.THIRD_PERSON_RIGHT_HAND : ItemDisplayContext.THIRD_PERSON_LEFT_HAND, entity);
        if (right) {
            state.rightHandItemStack = stack;
        } else {
            state.leftHandItemStack = stack;
        }
    }
}
