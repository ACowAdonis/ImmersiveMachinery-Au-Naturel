package immersive_machinery.item;

import immersive_aircraft.entity.VehicleEntity;
import immersive_aircraft.item.VehicleItem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

/**
 * Placement for a vehicle that is meant to end up <em>inside</em> water rather than floating on it.
 *
 * <p>{@link VehicleItem} raycasts with {@link ClipContext.Fluid#ANY}, which is right for a boat and
 * wrong for a submarine: the ray stops at the first water face it meets. Aiming into a lake from the
 * shore therefore resolves to the top of the water column, and the hull is placed in the air above
 * the surface, where {@code Copperfin.getSpeed} used to return zero. Aiming while already submerged
 * resolves to the entry face of the adjacent water block, roughly at the player's nose, so the
 * bounding box overlaps whatever the player is standing in and placement is refused outright with
 * "not enough space" &mdash; water reported as a blocking hit, exactly as it looked in testing.
 *
 * <p>This class clips with {@link ClipContext.Fluid#NONE} so the ray travels through water to real
 * terrain, then places the hull clear of whatever it hit rather than exactly on the hit point.
 */
public class SubmersibleItem extends VehicleItem {
    /**
     * How far in front of the eyes to place when the ray finds no block, i.e. when aiming at open
     * water. Must stay under the 5-block reach of {@code getPlayerPOVHitResult}.
     */
    private static final double OPEN_WATER_DISTANCE = 3.0;

    /** Upward nudges tried, in order, when the first candidate position is obstructed. */
    private static final double[] NUDGES = {0.0, 0.25, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0};

    private final VehicleConstructor constructor;

    public SubmersibleItem(Properties settings, VehicleConstructor constructor) {
        super(settings, constructor, false);
        this.constructor = constructor;
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(Level level, Player player, @NotNull InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        BlockHitResult hit = getPlayerPOVHitResult(level, player, ClipContext.Fluid.NONE);

        VehicleEntity vehicle = constructor.create(level);
        vehicle.fromItemStack(stack);
        vehicle.setYRot(player.getYRot());

        Vec3 anchor = anchor(player, vehicle, hit);
        Vec3 position = firstFreePosition(level, vehicle, anchor);
        if (position == null) {
            error(player, "immersive_aircraft.tooltip.no_space");
            return InteractionResultHolder.fail(stack);
        }

        vehicle.setPos(position.x, position.y, position.z);

        if (!level.isClientSide()) {
            level.addFreshEntity(vehicle);
            level.gameEvent(player, GameEvent.ENTITY_PLACE, BlockPos.containing(position));
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
        }

        player.awardStat(Stats.ITEM_USED.get(this));
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    /**
     * The point the hull should sit at, before collision testing. Entity positions are feet-centred,
     * so a hull aimed at open water is lowered by half its height to end up centred on the crosshair.
     */
    private Vec3 anchor(Player player, VehicleEntity vehicle, BlockHitResult hit) {
        if (hit.getType() != HitResult.Type.BLOCK) {
            // Open water: place ahead of the eyes, centred on the aim line.
            Vec3 ahead = player.getEyePosition().add(player.getLookAngle().scale(OPEN_WATER_DISTANCE));
            return ahead.subtract(0.0, vehicle.getBbHeight() / 2.0, 0.0);
        }

        Vec3 location = hit.getLocation();
        return switch (hit.getDirection()) {
            // Clicked a floor: feet on it, which is what the hit point already is.
            case UP -> location;
            // Clicked a ceiling: hang the whole hull below it.
            case DOWN -> location.subtract(0.0, vehicle.getBbHeight(), 0.0);
            // Clicked a wall: back off by half the width and centre vertically on the hit.
            default -> {
                Vec3 normal = Vec3.atLowerCornerOf(hit.getDirection().getNormal());
                yield location.add(normal.scale(vehicle.getBbWidth() / 2.0 + 0.1))
                        .subtract(0.0, vehicle.getBbHeight() / 2.0, 0.0);
            }
        };
    }

    /**
     * Returns the first of {@link #NUDGES} at which the hull fits, or null if none do. Water is not a
     * block collision, so a clear water column always passes.
     */
    private Vec3 firstFreePosition(Level level, VehicleEntity vehicle, Vec3 anchor) {
        for (double nudge : NUDGES) {
            Vec3 candidate = anchor.add(0.0, nudge, 0.0);
            vehicle.setPos(candidate.x, candidate.y, candidate.z);
            if (level.noCollision(vehicle, vehicle.getBoundingBox())) {
                return candidate;
            }
        }
        return null;
    }

    private static void error(Player player, String message) {
        player.displayClientMessage(Component.translatable(message).withStyle(ChatFormatting.RED), true);
    }
}
