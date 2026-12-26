package immersive_machinery;

import immersive_aircraft.cobalt.registration.Registration;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import java.util.function.Supplier;

/**
 * The mod's blocks. There is currently one: somewhere for a Bamboo Bee to sit down.
 *
 * <p>Deliberately a plain {@link Block} with no block entity. The dock holds no state -- the bee
 * remembers which dock is its own, not the other way round -- so a block entity would be a tick
 * subscription and a save payload bought for nothing.
 */
public interface Blocks {
    Supplier<Block> BEE_DOCK = register("bee_dock", () -> new Block(BlockBehaviour.Properties.of()
            .mapColor(MapColor.COLOR_ORANGE)
            .strength(2.0f)
            .sound(SoundType.COPPER)
            .requiresCorrectToolForDrops()));

    static void bootstrap() {
    }

    static Supplier<Block> register(String name, Supplier<Block> block) {
        return Registration.register(BuiltInRegistries.BLOCK, Common.locate(name), block);
    }
}
