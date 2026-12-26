package immersive_machinery.entity.inventory;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/**
 * Access to Create's backtank air, without a compile dependency on Create.
 *
 * <p>Create's own model is helmet-plus-backtank: {@code DivingHelmetItem} drives breathing and draws
 * from whatever backtanks the wearer has. Requiring a diving helmet inside a submarine makes no
 * sense, so the Copperfin runs its own air logic against the same {@code BacktankUtil} calls rather
 * than registering with Create's. Consumption still goes through {@code consumeAir}, so enchantments
 * and Create's own accounting are respected.
 *
 * <p>{@link #PROVIDER} stays null when Create is absent, and the Copperfin then falls back to the
 * unlimited air it had before. Failing open matters here: failing closed would drown people for
 * having removed a mod.
 */
public final class Backtanks {
    public interface Provider {
        /** Remaining air in a fitted backtank, in seconds. */
        float getAir(ItemStack stack);

        /** Draws {@code amount} seconds from the stack, through Create's own accounting. */
        void consumeAir(LivingEntity user, ItemStack stack, float amount);
    }

    public static Provider PROVIDER;

    private Backtanks() {}

    public static boolean available() {
        return PROVIDER != null;
    }
}
