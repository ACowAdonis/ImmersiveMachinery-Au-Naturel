package immersive_machinery.entity.inventory;

import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * A loader-agnostic read/write view over one block's item storage.
 *
 * <p>Exists because the Bamboo Bee used to test {@code blockEntity instanceof Container}, which is
 * the pre-capability interface. Vanilla storage implements it; almost nothing modern does. Create's
 * {@code ItemVaultBlockEntity} and Sophisticated Storage's {@code StorageBlockEntity} both extend
 * {@code BlockEntity} directly and publish {@code IItemHandler} instead, so neither was visible to
 * the bee -- they could not even be marked. On a Create pack that made the machine nearly useless,
 * since it unlocks at precisely the point storage moves to vaults.
 *
 * <p>The platform implementation resolves the item-handler capability and falls back to wrapping a
 * {@code Container}, so this covers strictly more than the old test did rather than trading one set
 * of blocks for another.
 *
 * <p>Slot semantics follow {@code IItemHandler}: insert and extract report what they would do when
 * simulating, and honour the target's own rules about what may go where. That replaces the bee's
 * hand-rolled stack-merging arithmetic, which only approximated them.
 */
public interface ItemStore {
    int size();

    ItemStack get(int slot);

    /** Inserts what it can into one slot; returns the remainder. */
    ItemStack insert(int slot, ItemStack stack, boolean simulate);

    /** Removes up to {@code amount} from one slot; returns what came out. */
    ItemStack extract(int slot, int amount, boolean simulate);

    void setChanged();

    /**
     * Inserts wherever the target itself decides, when it is capable of deciding.
     *
     * <p>Returns null when it is not, and the caller must then probe slots. Worth having because the
     * probe is brute force for something the better inventories already index: a Sophisticated
     * Storage Controller's own insert consults storages already holding the stack, then memory-slot
     * assignments, then storages holding the same item, all by hash -- it never scans. Probing a
     * network like that slot by slot does badly what it already does well.
     */
    @Nullable
    default ItemStack insertAnywhere(ItemStack stack, boolean simulate) {
        return null;
    }
}
