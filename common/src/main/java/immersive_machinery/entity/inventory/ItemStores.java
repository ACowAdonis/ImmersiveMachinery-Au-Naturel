package immersive_machinery.entity.inventory;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Resolves an {@link ItemStore} for a position, and the handful of multi-slot operations the
 * Bamboo Bee needs on top of one.
 *
 * <p>{@link #PROVIDER} is installed by the platform bootstrap, in the same manner as
 * {@code Common.networkManager}, because resolving an inventory means touching loader-specific
 * capability APIs that the common module cannot see.
 */
public final class ItemStores {
    public interface Provider {
        @Nullable
        ItemStore at(Level level, BlockPos pos);
    }

    public static Provider PROVIDER;

    private ItemStores() {}

    /**
     * The store at a position, or null when there is nothing there, nothing that holds items, or
     * the chunk is not loaded. Callers may treat all three the same: the bee cannot use it either
     * way, and forcing the chunk in to find out is what used to stall the server thread.
     */
    @Nullable
    public static ItemStore at(Level level, BlockPos pos) {
        if (PROVIDER == null || !level.hasChunkAt(pos)) {
            return null;
        }
        return PROVIDER.at(level, pos);
    }

    /** True when the position holds items, used to decide whether a container may be marked. */
    public static boolean holdsItems(Level level, BlockPos pos) {
        return at(level, pos) != null;
    }

    /**
     * Inserts into at most {@code limit} slots, beginning at {@code from} and wrapping. Returns what
     * would not fit. Never mutates {@code stack}.
     *
     * <p>There is deliberately no unbounded variant. Walking every slot until a stack fits is fine
     * against a chest and is a spike against a Sophisticated Storage Controller, whose slot count is
     * the whole linked network; leaving an unbounded version available is an invitation to
     * reintroduce that on some future call path. The window makes the cost flat, and the caller
     * moves {@code from} between attempts so the whole inventory is still reachable over time --
     * capping the walk without moving the start would make free space past the cap invisible
     * forever.
     */
    public static ItemStack insert(ItemStore store, ItemStack stack, boolean simulate, int from, int limit) {
        // Let the target place it if it knows how; the window is only for handlers that do not.
        ItemStack direct = store.insertAnywhere(stack, simulate);
        if (direct != null) {
            return direct;
        }

        ItemStack remainder = stack.copy();
        int size = store.size();
        if (size <= 0) {
            return remainder;
        }
        int probes = Math.min(size, Math.max(1, limit));
        int start = Math.floorMod(from, size);
        for (int i = 0; i < probes && !remainder.isEmpty(); i++) {
            remainder = store.insert((start + i) % size, remainder, simulate);
        }
        return remainder;
    }
}
