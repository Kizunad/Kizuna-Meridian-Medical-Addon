package dev.kizuna.meridian.medical;

import dev.kizuna.backpack3d.item.AccessoryItems;
import dev.kizuna.backpack3d.item.OneShotUses;
import dev.kizuna.backpack3d.item.QuickSlots;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.MoveRequest;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Placement;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotFilter;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotRef;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotSpec;
import dev.kizuna.backpack3d.server.HeldRedirect;
import dev.kizuna.backpack3d.server.PlayerAccount;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.backpack3d.service.TransferService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import static dev.kizuna.meridian.medical.SplintGameTest.expect;

/**
 * 医药匣（Quickbar 的挂件）每一格只收 bs3d_quickbar:medicine 标签里的东西。本附属的每一件外治物都要放得进去，
 * 在挂件轮盘上选中就直接用一次（标签 bs3d:one_shot_use，右键自己挑伤处）。
 * 用 Quickbar 的真医药匣（运行装配里有 Quickbar），取用剪辑、读条都走玩家实际走的那条路。
 */
public final class MedicineCaseGameTest {
    private static final Identifier KIT = Identifier.fromNamespaceAndPath("bs3d_quickbar", "medicine_case");
    private static final String KIT_LAYER = "acc_left_arm";
    /** 和 Quickbar items.txtpb 里医药匣的格子声明一致。 */
    private static final QuickSlotSpec CASE_SLOT = QuickSlotSpec.newBuilder()
            .setFilter(QuickSlotFilter.newBuilder().setTag("bs3d_quickbar:medicine"))
            .build();
    private static final int SOURCE_SLOT = 9;
    private static final int STACK = 3;
    private static final int TIMEOUT = 600;
    /** 取用动作几刻，加上布条读条（45 刻，按手速可长可短），留足余量。 */
    private static final int TREAT_WINDOW_TICKS = 200;
    private static final int START_WINDOW_TICKS = 40;
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    /** Quickbar items.txtpb 里医药匣的格数。外治物比格子多时分几个病人装。 */
    private static final int CASE_SLOTS = 3;

    @GameTest
    public void everyRemedyIsRegisteredForTheMedicineCase(GameTestHelper context) {
        // 按物品注册表找：以后新加的外治物漏了标签，这里就红。
        var remedies = new ArrayList<Item>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item instanceof RemedyItem) {
                remedies.add(item);
            }
        }
        expect(context, remedies.size() == Remedy.values().length, "注册表里的外治物数不对：" + remedies.size());
        for (Item item : remedies) {
            ItemStack stack = new ItemStack(item, 2);
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            expect(context, QuickSlots.fits(CASE_SLOT, ItemStack.EMPTY, stack), id + " 放不进医药匣的格子");
            expect(context, OneShotUses.oneShot(stack), id + " 没登记成挂件栏一次性取用");
        }
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void everyRemedyGoesIntoAWornMedicineCase(GameTestHelper context) {
        // 走玩家在界面里放进挂件格的同一笔转移：每件各放一格，挂件里照样留着。医药匣三格，每三件换一个病人。
        Remedy[] remedies = Remedy.values();
        for (int first = 0; first < remedies.length; first += CASE_SLOTS) {
            MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT.east(2 * (first / CASE_SLOTS)));
            String kit = wearKit(patient);
            int count = Math.min(CASE_SLOTS, remedies.length - first);
            for (int slot = 0; slot < count; slot++) {
                storeQuick(patient, new ItemStack(MedicalItems.item(remedies[first + slot]), STACK), kit, slot);
            }
            List<ItemStack> contents = kitContents(patient);
            for (int slot = 0; slot < count; slot++) {
                Remedy remedy = remedies[first + slot];
                expect(context, contents.get(slot).is(MedicalItems.item(remedy))
                        && contents.get(slot).getCount() == STACK, remedy.id() + " 没进医药匣第 " + slot + " 格");
            }
            patient.close();
        }
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void pickingClothStripOnTheWheelTreatsAtOnce(GameTestHelper context) {
        // 胸口有伤，轮盘选中医药匣里的布条：取到手就自己开始包扎，读满扣一条、记上包扎，自动回到原版栏。
        MedicalTestPlayer patient = new MedicalTestPlayer(context, SPOT);
        context.runAfterDelay(MedicalTestPlayer.SPAWN_GRACE_TICKS, () -> {
            patient.hit("chest", 5);
            String kit = wearKit(patient);
            storeQuick(patient, new ItemStack(MedicalItems.item(Remedy.CLOTH_STRIP), STACK), kit, 0);
            HeldRedirect.switchBar(patient.player, true, QuickSlotRef.newBuilder().setAccessory(kit).setSlot(0).build());
            context.runAfterDelay(START_WINDOW_TICKS, () -> expect(context, patient.player.isUsingItem()
                    || !MedicalCare.stateOf(patient.player).dressed().isEmpty(), "选中布条后没自己开始包扎"));
            context.runAfterDelay(TREAT_WINDOW_TICKS, () -> {
                expect(context, !MedicalCare.stateOf(patient.player).dressed().isEmpty(), "读满了却没记上包扎");
                expect(context, kitContents(patient).getFirst().getCount() == STACK - 1,
                        "医药匣里的布条没少一条：" + kitContents(patient).getFirst().getCount());
                expect(context, !HeldRedirect.active(patient.player), "包扎完没回到原版栏");
                patient.close();
                context.succeed();
            });
        });
    }

    private static String wearKit(MedicalTestPlayer patient) {
        var player = patient.player;
        ItemStack kit = AccessoryItems.create(KIT);
        player.getInventory().setItem(SOURCE_SLOT, kit.copy());
        commit(patient, request(patient)
                .setPlayerSlot(SOURCE_SLOT)
                .setStackFingerprint(StackCodec.fingerprint(kit, player.registryAccess()))
                .setTarget(Volumes.WORN)
                .setWornTarget(Placement.newBuilder().setWearableLayer(KIT_LAYER))
                .build());
        return new PlayerAccount(player).data().getWornAccessoriesList().stream()
                .filter(worn -> worn.getLayer().equals(KIT_LAYER))
                .findFirst()
                .orElseThrow(() -> new AssertionError("医药匣没挂上"))
                .getId();
    }

    private static void storeQuick(MedicalTestPlayer patient, ItemStack stack, String kit, int slot) {
        var player = patient.player;
        player.getInventory().setItem(SOURCE_SLOT, stack.copy());
        commit(patient, request(patient)
                .setPlayerSlot(SOURCE_SLOT)
                .setStackFingerprint(StackCodec.fingerprint(stack, player.registryAccess()))
                .setTarget(Volumes.QUICK)
                .setQuickTarget(QuickSlotRef.newBuilder().setAccessory(kit).setSlot(slot))
                .build());
    }

    private static List<ItemStack> kitContents(MedicalTestPlayer patient) {
        var player = patient.player;
        var worn = new PlayerAccount(player).data().getWornAccessoriesList().stream()
                .filter(value -> value.getLayer().equals(KIT_LAYER))
                .findFirst()
                .orElseThrow(() -> new AssertionError("身上没有医药匣"));
        ItemStack stack = StackCodec.decode(worn.getStackNbt(), player.registryAccess());
        return AccessoryItems.contents(stack, player.registryAccess());
    }

    private static MoveRequest.Builder request(MedicalTestPlayer patient) {
        return MoveRequest.newBuilder()
                .setOperation(UUID.randomUUID().toString())
                .setRevision(new PlayerAccount(patient.player).data().getRevision());
    }

    private static void commit(MedicalTestPlayer patient, MoveRequest request) {
        try {
            new TransferService(stack -> VolumeServer.RULES.material(stack).size())
                    .commit(new PlayerAccount(patient.player), request);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }
}
