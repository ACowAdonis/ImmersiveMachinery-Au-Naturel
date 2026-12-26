package immersive_machinery.forge;

import immersive_machinery.entity.inventory.ItemStore;
import immersive_machinery.entity.inventory.ItemStores;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves a block's item storage through Forge's item-handler capability, falling back to the
 * legacy {@link Container} interface.
 *
 * <p>The fallback matters less than it looks: Forge already wraps most vanilla containers so they
 * publish the capability too. It is kept for any block entity that implements {@code Container}
 * without publishing anything, so this can only ever see more than the old
 * {@code instanceof Container} test, never less.
 */
public final class ForgeItemStores implements ItemStores.Provider {

    /**
     * Sides tried in order. A null side is the general-purpose handler and is what most blocks
     * answer to; the faces are tried afterwards for blocks that only expose sided access, which is
     * common for machines with separate input and output faces.
     */
    private static final Direction[] SIDES = {
            null, Direction.UP, Direction.DOWN,
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    @Override
    @Nullable
    public ItemStore at(Level level, BlockPos pos) {
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null || blockEntity.isRemoved()) {
            return null;
        }

        for (Direction side : SIDES) {
            IItemHandler handler = blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER, side).resolve().orElse(null);
            if (handler != null && handler.getSlots() > 0) {
                return new HandlerStore(handler, blockEntity);
            }
        }

        if (blockEntity instanceof Container container && container.getContainerSize() > 0) {
            return new HandlerStore(new InvWrapper(container), blockEntity);
        }
        return null;
    }

    /**
     * Cache of each handler class's slot-less {@code insertItem(ItemStack, boolean)}, or empty when
     * it has none.
     *
     * <p>Sophisticated Core declares one on {@code IItemHandlerSimpleInserter}, and its
     * implementations resolve a destination by index rather than by scanning. Reached by reflection
     * because this fork has no compile dependency on that mod and should not gain one for a single
     * optional method; the cost is one reflective call per insert, replacing up to a windowful of
     * per-slot calls, so it pays for itself many times over. Keyed by class, so the lookup happens
     * once per handler type rather than per call.
     */
    private static final Map<Class<?>, Optional<Method>> DIRECT_INSERT = new ConcurrentHashMap<>();

    @Nullable
    private static Method directInsert(IItemHandler handler) {
        return DIRECT_INSERT.computeIfAbsent(handler.getClass(), type -> {
            try {
                Method method = type.getMethod("insertItem", ItemStack.class, boolean.class);
                if (!ItemStack.class.isAssignableFrom(method.getReturnType())) {
                    return Optional.empty();
                }
                method.setAccessible(true);
                return Optional.of(method);
            } catch (NoSuchMethodException | RuntimeException e) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private record HandlerStore(IItemHandler handler, BlockEntity blockEntity) implements ItemStore {
        @Override
        public int size() {
            return handler.getSlots();
        }

        @Override
        public ItemStack get(int slot) {
            return handler.getStackInSlot(slot);
        }

        @Override
        public ItemStack insert(int slot, ItemStack stack, boolean simulate) {
            return handler.insertItem(slot, stack, simulate);
        }

        @Override
        public ItemStack extract(int slot, int amount, boolean simulate) {
            return handler.extractItem(slot, amount, simulate);
        }

        @Override
        public ItemStack insertAnywhere(ItemStack stack, boolean simulate) {
            Method direct = directInsert(handler);
            if (direct == null) {
                return null;
            }
            try {
                Object remainder = direct.invoke(handler, stack, simulate);
                return remainder instanceof ItemStack result ? result : null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Fall back to the slot probe rather than failing the transfer.
                return null;
            }
        }

        @Override
        public void setChanged() {
            blockEntity.setChanged();
        }
    }
}
