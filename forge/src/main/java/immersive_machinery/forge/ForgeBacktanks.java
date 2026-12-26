package immersive_machinery.forge;

import immersive_machinery.entity.inventory.Backtanks;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;

/**
 * Binds {@link Backtanks} to Create's {@code BacktankUtil} reflectively.
 *
 * <p>Reflection rather than a compile dependency, for the same reason as the item-handler bridge:
 * Create is a soft dependency here and should stay one. The two methods are looked up once at
 * install time, so a call costs a reflective invoke rather than a lookup, and install simply fails
 * quiet when Create is not present.
 */
public final class ForgeBacktanks implements Backtanks.Provider {
    private static final String UTIL = "com.simibubi.create.content.equipment.armor.BacktankUtil";

    private final Method getAir;
    private final Method consumeAir;

    private ForgeBacktanks(Method getAir, Method consumeAir) {
        this.getAir = getAir;
        this.consumeAir = consumeAir;
    }

    /** Installs the provider, or leaves it null when Create is absent or has changed shape. */
    public static void install() {
        try {
            Class<?> util = Class.forName(UTIL);
            Method getAir = util.getMethod("getAir", ItemStack.class);
            Method consumeAir = util.getMethod("consumeAir", LivingEntity.class, ItemStack.class, float.class);
            Backtanks.PROVIDER = new ForgeBacktanks(getAir, consumeAir);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Backtanks.PROVIDER = null;
        }
    }

    @Override
    public float getAir(ItemStack stack) {
        try {
            return (float) getAir.invoke(null, stack);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 0.0f;
        }
    }

    @Override
    public void consumeAir(LivingEntity user, ItemStack stack, float amount) {
        try {
            consumeAir.invoke(null, user, stack, amount);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Nothing useful to do; the air simply is not drawn this tick.
        }
    }
}
