package appeng.me.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.world.item.Items;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.execution.CraftingSubmitResult;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.helpers.BaseActionSource;
import appeng.util.BootstrapMinecraft;

@BootstrapMinecraft
class CraftingServiceSnapshotTest {
    private final AEItemKey stone = AEItemKey.of(Items.STONE);
    private final AEItemKey dirt = AEItemKey.of(Items.DIRT);
    private final KeyCounter stored = new KeyCounter();
    private final IStorageService storage = mock(IStorageService.class);
    private CraftingService service;

    @BeforeEach
    void setUp() {
        when(storage.getCachedInventory()).thenReturn(stored);
        stored.add(stone, 5);
        stored.add(dirt, 0);
        service = new CraftingService(mock(IGrid.class), storage, mock(IEnergyService.class));
    }

    @Test
    void machinesShareACopyForAFewTicks() {
        var snapshot = service.getMachineSnapshot(storage);
        assertThat(snapshot.get(stone)).isEqualTo(5);
        assertThat(snapshot.keySet()).containsExactly(stone);

        stored.set(stone, 7);
        for (int i = 0; i < CraftingService.MACHINE_SNAPSHOT_TICKS - 1; i++) {
            service.onServerEndTick();
            assertThat(service.getMachineSnapshot(storage)).isSameAs(snapshot);
        }
        assertThat(snapshot.get(stone)).isEqualTo(5);

        service.onServerEndTick();
        assertThat(service.getMachineSnapshot(storage).get(stone)).isEqualTo(7);
    }

    @Test
    void submittingAJobDropsTheCopy() {
        var snapshot = service.getMachineSnapshot(storage);
        stored.set(stone, 1);

        var cpu = mock(CraftingCPUCluster.class);
        when(cpu.submitJob(any(), any(), any(), any())).thenReturn(CraftingSubmitResult.CPU_BUSY);
        service.submitJob(mock(ICraftingPlan.class), null, cpu, false, new BaseActionSource());

        assertThat(service.getMachineSnapshot(storage)).isNotSameAs(snapshot);
        assertThat(service.getMachineSnapshot(storage).get(stone)).isEqualTo(1);
    }
}
