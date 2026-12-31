package appeng.blockentity.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;

import com.mojang.serialization.DynamicOps;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.TagValueOutput;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;

import appeng.api.config.Actionable;
import appeng.api.config.FuzzyMode;
import appeng.api.ids.AEComponents;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.StorageCells;
import appeng.api.storage.cells.StorageCell;
import appeng.core.definitions.AEItems;
import appeng.me.helpers.BaseActionSource;
import appeng.util.BootstrapMinecraft;

@BootstrapMinecraft
class PackedCellsTest {
    private final PackedCells packedCells = new PackedCells(2);
    private HolderLookup.Provider registries;
    private DynamicOps<Tag> ops;
    private ItemStack stack;
    private StorageCell cell;

    @BeforeEach
    void setUp() {
        MinecraftServer server = EphemeralTestServerProvider.grabServer();
        registries = server.registryAccess();
        ops = registries.createSerializationContext(NbtOps.INSTANCE);
        use(AEItems.ITEM_CELL_64K.stack());
        insert(AEItemKey.of(Items.DIAMOND), 100);
        insert(AEItemKey.of(damagedSword()), 1);
        assertSavedAsIs();
    }

    @Test
    void unchangedCellIsReused() {
        assertReusable(true);
        assertSavedAsIs();
        assertReusable(true);
        // Another context for the same registries, as each save makes one
        ops = registries.createSerializationContext(NbtOps.INSTANCE);
        assertReusable(true);
    }

    @Test
    void savedFormIsNotShared() {
        // Often enough to get copies made in the background too
        for (int i = 0; i < 1000; i++) {
            save().getCompoundOrEmpty("item0").putString("id", "minecraft:dirt");
            save().getCompoundOrEmpty("item0").getCompoundOrEmpty("components").keySet().clear();
            assertReusable(true);
            assertSavedAsIs();
        }
    }

    @Test
    void insertedAndExtracted() {
        insert(AEItemKey.of(Items.DIAMOND), 1);
        assertChangeIsSaved();
        insert(AEItemKey.of(Items.STICK), 1);
        assertChangeIsSaved();
        extract(AEItemKey.of(Items.DIAMOND), 7);
        assertChangeIsSaved();
        extract(AEItemKey.of(Items.STICK), 1);
        assertChangeIsSaved();
        extract(AEItemKey.of(Items.DIAMOND), Long.MAX_VALUE);
        extract(AEItemKey.of(damagedSword()), 1);
        assertChangeIsSaved();
        assertThat(stack.has(AEComponents.STORAGE_CELL_INV)).isFalse();
    }

    @Test
    void simulatedTransfersChangeNothing() {
        cell.insert(AEItemKey.of(Items.STICK), 1, Actionable.SIMULATE, new BaseActionSource());
        cell.extract(AEItemKey.of(Items.DIAMOND), 1, Actionable.SIMULATE, new BaseActionSource());
        cell.persist();
        assertReusable(true);
        assertSavedAsIs();
    }

    @Test
    void partitionFuzzyModeAndUpgrades() {
        var item = AEItems.ITEM_CELL_64K.get();
        item.getConfigInventory(stack).addFilter(Items.DIAMOND);
        assertChangeIsSaved();
        item.getConfigInventory(stack).clear();
        assertChangeIsSaved();
        item.setFuzzyMode(stack, FuzzyMode.PERCENT_50);
        assertChangeIsSaved();
        item.getUpgrades(stack).addItems(AEItems.VOID_CARD.stack());
        assertChangeIsSaved();
        item.getUpgrades(stack).setItemDirect(0, AEItems.FUZZY_CARD.stack());
        assertChangeIsSaved();
        item.getUpgrades(stack).setItemDirect(0, ItemStack.EMPTY);
        assertChangeIsSaved();
    }

    @Test
    void fluidCell() {
        use(AEItems.FLUID_CELL_64K.stack());
        assertChangeIsSaved();
        insert(AEFluidKey.of(Fluids.LAVA), 40_000L * AEFluidKey.AMOUNT_BUCKET);
        assertChangeIsSaved();
        extract(AEFluidKey.of(Fluids.LAVA), 1);
        assertChangeIsSaved();
    }

    @Test
    void otherCellInTheSlot() {
        // Same content in another kind of cell
        var other = AEItems.ITEM_CELL_256K.stack();
        other.applyComponents(stack.getComponentsPatch());
        use(other);
        assertChangeIsSaved();
        use(AEItems.ITEM_CELL_256K.stack());
        assertChangeIsSaved();
    }

    @Test
    void count() {
        stack.setCount(2);
        assertChangeIsSaved();
    }

    /**
     * A portable cell has more than the known components (its power), so it is packed each time.
     */
    @Test
    void portableCell() {
        var item = AEItems.PORTABLE_ITEM_CELL1K.get();
        use(new ItemStack(item));
        for (int i = 0; i < 5; i++) {
            item.injectAEPower(stack, 100, Actionable.MODULATE);
            assertSavedAsIs();
            assertReusable(false);
            insert(AEItemKey.of(Items.DIAMOND), 3);
            assertSavedAsIs();
            extract(AEItemKey.of(Items.DIAMOND), 1);
            assertSavedAsIs();
        }
    }

    @Test
    void componentOfAnotherMod() {
        for (int i = 0; i < 5; i++) {
            var data = new CompoundTag();
            data.putInt("number", i);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
            assertSavedAsIs();
            assertReusable(false);
        }
    }

    /**
     * The value of this component can change without being replaced, so that cell is always packed again.
     */
    @Test
    void componentThatChangesInPlace() {
        var name = Component.literal("cell");
        stack.set(DataComponents.CUSTOM_NAME, name);
        assertSavedAsIs();
        assertReusable(false);
        name.append(" of diamonds");
        assertSavedAsIs();
        assertReusable(false);
        stack.remove(DataComponents.CUSTOM_NAME);
        assertChangeIsSaved();
    }

    @Test
    void contentThatWasReplacedIsPackedAgain() {
        stack.set(AEComponents.STORAGE_CELL_INV,
                List.of(new GenericStack(AEItemKey.of(AEItems.MISSING_CONTENT.stack()), 1)));
        assertSavedAsIs();
        assertReusable(false);
    }

    @Test
    void otherRegistries() {
        assertThat(packedCells.isReusable(NbtOps.INSTANCE, 0, stack)).isFalse();
        assertThat(packedCells.isReusable(ops, 1, stack)).isFalse();
    }

    @Test
    void randomChanges() {
        var random = new Random(42);
        AEKey[] keys = List.<ItemLike>of(Items.DIAMOND, Items.STICK, Items.DIRT, Items.STONE, Items.APPLE).stream()
                .map(AEItemKey::of).toArray(AEKey[]::new);
        var item = AEItems.ITEM_CELL_64K.get();
        for (int i = 0; i < 20_000; i++) {
            var key = keys[random.nextInt(keys.length)];
            switch (random.nextInt(12)) {
                case 0, 1, 2 -> insert(key, 1 + random.nextInt(50));
                case 3, 4, 5 -> extract(key, 1 + random.nextInt(50));
                case 6 -> {
                    item.getConfigInventory(stack).setStack(random.nextInt(63), new GenericStack(key, 0));
                    use(stack);
                }
                case 7 -> {
                    item.getConfigInventory(stack).clear();
                    use(stack);
                }
                case 8 -> {
                    item.getUpgrades(stack).setItemDirect(0,
                            random.nextBoolean() ? AEItems.VOID_CARD.stack() : ItemStack.EMPTY);
                    use(stack);
                }
                case 9 -> use(stack.copy());
                default -> {
                }
            }
            assertSavedAsIs();
        }
    }

    private static ItemStack damagedSword() {
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.setDamageValue(5);
        sword.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return sword;
    }

    /**
     * Put this cell into the slot, as the drive does it: what is not yet on the stack of the old one is written first.
     */
    private void use(ItemStack newStack) {
        if (cell != null) {
            cell.persist();
        }
        stack = newStack;
        cell = StorageCells.getCellInventory(stack, () -> {
        });
        assertThat(cell).isNotNull();
    }

    private void insert(AEKey what, long amount) {
        cell.insert(what, amount, Actionable.MODULATE, new BaseActionSource());
    }

    private void extract(AEKey what, long amount) {
        cell.extract(what, amount, Actionable.MODULATE, new BaseActionSource());
    }

    private void assertReusable(boolean expected) {
        assertThat(packedCells.isReusable(ops, 0, stack)).isEqualTo(expected);
    }

    private void assertChangeIsSaved() {
        cell.persist();
        assertReusable(false);
        assertSavedAsIs();
        assertReusable(true);
        assertSavedAsIs();
    }

    private void assertSavedAsIs() {
        cell.persist();
        var expected = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        expected.store("item0", ItemStack.OPTIONAL_CODEC, stack);
        assertThat(save()).isEqualTo(expected.buildResult());
    }

    private CompoundTag save() {
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        packedCells.store(output, 0, "item0", stack);
        return output.buildResult();
    }
}
