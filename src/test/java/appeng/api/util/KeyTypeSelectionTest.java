package appeng.api.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import appeng.api.stacks.AEKeyType;
import appeng.util.BootstrapMinecraft;

@BootstrapMinecraft
class KeyTypeSelectionTest {
    private static KeyTypeSelection newSelection() {
        return new KeyTypeSelection(() -> {
        }, keyType -> true);
    }

    private static void read(KeyTypeSelection selection, CompoundTag tag) {
        selection.readFromNBT(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, tag));
    }

    /**
     * A part placed from NBT without "enabledKeyTypes" (e.g. an import bus placed by /setblock) must keep every key
     * type enabled, like a freshly placed one. It used to come up with only the first registered type (fluids), so the
     * import bus never imported items.
     */
    @Test
    void missingTagKeepsAllKeyTypesEnabled() {
        var selection = newSelection();
        read(selection, new CompoundTag());

        assertThat(selection.isEnabled(AEKeyType.items())).isTrue();
        assertThat(selection.isEnabled(AEKeyType.fluids())).isTrue();
    }

    @Test
    void savedSelectionIsRestored() {
        var tag = new CompoundTag();
        var list = new ListTag();
        list.add(StringTag.valueOf(AEKeyType.items().getId().toString()));
        tag.put("enabledKeyTypes", list);

        var selection = newSelection();
        read(selection, tag);

        assertThat(selection.enabledSet()).containsExactly(AEKeyType.items());
    }

    @Test
    void roundTrip() {
        var original = newSelection();
        original.setEnabledSet(List.of(AEKeyType.fluids()));

        var output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
        original.writeToNBT(output);

        var copy = newSelection();
        read(copy, output.buildResult());

        assertThat(copy.enabledSet()).containsExactly(AEKeyType.fluids());
    }

    @Test
    void emptySavedListFallsBackToOneKeyType() {
        var tag = new CompoundTag();
        tag.put("enabledKeyTypes", new ListTag());

        var selection = newSelection();
        read(selection, tag);

        assertThat(selection.enabledSet()).hasSize(1);
    }
}
