package immersive_machinery.entity;

import immersive_aircraft.resources.bbmodel.BBAnimationVariables;
import immersive_machinery.Blocks;
import immersive_machinery.Common;
import immersive_machinery.Items;
import immersive_machinery.Sounds;
import immersive_machinery.Utils;
import immersive_machinery.config.Config;
import immersive_machinery.entity.inventory.ItemStore;
import immersive_machinery.entity.inventory.ItemStores;
import immersive_machinery.item.BambooBeeItem;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

public class BambooBee extends NavigatingMachine {
    /** Squared horizontal distance from home within which the bee counts as parked. */
    private static final double HOME_RADIUS_SQR = 2.25;

    /** Squared vertical slack allowed when deciding the bee is home. */
    private static final double HOME_VERTICAL_SQR = 16.0;

    /** Ticks between sweeps for a dock, when the bee has none. Rarer than the task scan. */
    private static final int DOCK_SEARCH_INTERVAL = 200;

    /**
     * Hard ceiling on block lookups per dock sweep. The search covers a box around every marked
     * container, so its cost scales with how many the player has marked; this stops a route with
     * dozens of stops turning a background sweep into a stall.
     */
    private static final int DOCK_SEARCH_BUDGET = 24000;

    /**
     * Squared horizontal distance from the dock centre at which the bee stops pathfinding and is
     * flown in directly. The pathfinder resolves to whole blocks and cannot do better than that,
     * which is why an unaided bee came to rest somewhere over a corner.
     */
    private static final double DOCK_ALIGN_SQR = 4.0;

    /** Fraction of the remaining offset closed per tick while settling. */
    private static final double DOCK_APPROACH = 0.5;

    /**
     * Tolerances for calling the bee landed, split because the two axes behave differently.
     *
     * <p>Horizontal has no gravity term, converges geometrically to nothing, and is the error you
     * can actually see on a one-block pad, so it is held tight. Vertical carries a standing sag of
     * {@code gravity / (DOCK_APPROACH * decay)} -- up to 0.3 blocks -- because the servo is
     * proportional and gravity is constant; holding it to the horizontal tolerance would mean never
     * landing at all. It does not need to be tight, because the dock is a solid block and the pin
     * places the bee exactly.
     */
    private static final double DOCK_SNAP_HORIZONTAL_SQR = 0.01;
    private static final double DOCK_SNAP_VERTICAL = 0.4;

    private static final String HOME_TAG = "Home";
    private static final String DOCK_TAG = "Dock";

    private Configuration configuration = new Configuration();
    private final List<ContainerPosition> containerPositions = new LinkedList<>();
    private Task currentTask;
    private int searchCooldown = 0;

    /**
     * Where the bee idles when it has nothing to carry. Set to wherever it was put down, and
     * deliberately kept out of the item tag, so picking it up and placing it elsewhere re-homes it.
     */
    private BlockPos home;

    /** The dock this bee has adopted, if any. Kept so it can be revalidated if someone breaks it. */
    private BlockPos dock;

    private int dockSearchCooldown = 0;

    /** True once the bee is pinned to its dock. Transient: recomputed on load. */
    private boolean docked;

    /** Placement attempts allowed per scan tick. Each one may walk an output's whole slot list. */
    private static final int SCAN_PLACEMENT_ATTEMPTS = 4;

    /**
     * Ceiling on the remembered-rejections list.
     *
     * <p>Every slot read tests the candidate against this list, so an uncapped one turns the scan
     * quadratic: a long pass over a big network accumulates hundreds of rejections and each of the
     * budgeted slot reads then compares against all of them, which costs more than the spike the
     * budget exists to remove. Capped, the list still catches the case it is for -- a handful of
     * item types with nowhere to go -- and the cost stays flat.
     */
    private static final int SCAN_REJECT_MEMORY = 32;

    /**
     * Where to start probing each output for space, keyed by position.
     *
     * <p>An output probe is bounded, so without this a nearly full container would be judged by its
     * first slots forever and free space beyond the window would never be found. The cursor advances
     * only when a probe places nothing, so a destination that works keeps being tried where the room
     * was, and one that does not is swept.
     */
    private final Long2IntOpenHashMap outputProbe = new Long2IntOpenHashMap();

    /** Cursor state for the incremental scan. Snapshotted at pass start, see beginScan. */
    private List<ContainerPosition> scanInputs = List.of();
    private final List<ItemStack> scanRejected = new LinkedList<>();
    private int scanContainer;
    private int scanSlot;
    private boolean scanning;

    /** Ticks the current task has been held. Reset whenever a task is taken or dropped. */
    private int taskTicks;

    /** Ticks spent under power trying to get home. Bounds the trip the way taskTicks bounds a job. */
    private int homeTicks;

    public static final int WORK_SLOT = 0;

    public BambooBee(EntityType<? extends MachineEntity> entityType, Level world) {
        super(entityType, world, false, true, 1);
    }

    @Override
    protected SoundEvent getEngineSound() {
        return Sounds.BAMBOO_BEE.get();
    }

    @Override
    protected float getEnginePitch() {
        float speed = (float) getSpeedVector().length();
        return 0.65f + speed * 1.25f;
    }

    @Override
    protected float getGravity() {
        return (1.0f - getEnginePower()) * super.getGravity();
    }

    @Override
    public void tick() {
        super.tick();

        // Rotate to direction
        if (level().isClientSide) {
            double dx = x - secondLastX;
            double dy = y - secondLastY;
            double dz = z - secondLastZ;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > 0.0f && d2 < 10.0f) {
                float yRot = getYRot();
                setXRot(Utils.lerpAngle(getXRot(), (float) (dy * 45.0f), 2.0f));
                setYRot(Utils.lerpAngle(yRot, (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f, 8.0f));
                setZRot(Utils.lerpAngle(getRoll(), (getYRot() - yRot) * 2.0f, 2.0f));

                // Smoke particles
                if (level().getGameTime() % 4 == 0) {
                    level().addParticle(ParticleTypes.SMOKE, x, y + 0.4, z, 0.0, 0.0, 0.0);
                }
            } else {
                setXRot(Utils.lerpAngle(getXRot(), 0.0f, 5.0f));
                setZRot(Utils.lerpAngle(getRoll(), 0.0f, 5.0f));
            }

            return;
        }

        updateHome();

        if (currentTask == null) {
            // Idle: head back to the perch, and keep the engine lit only while actually flying.
            // Bounded, because "going home" is not a task and the task timeout does not cover it:
            // an unreachable home would otherwise burn the engine indefinitely.
            boolean returning;
            if (homeTicks > Math.max(1, Config.getInstance().bambooBeeTaskTimeout)) {
                navigator.stop();
                returning = false;
            } else {
                returning = returnHome();
                homeTicks = returning ? homeTicks + 1 : 0;
            }
            setEngineTarget(returning ? 1.0f : 0.0f);

            // Find task. A pass in progress continues every tick under a fixed budget; between
            // passes the bee waits out the idle interval.
            if (scanning) {
                currentTask = continueScan();
            } else if (--searchCooldown <= 0) {
                pruneMissingContainers();
                ItemStack carried = getSlot(WORK_SLOT).get();
                if (carried.isEmpty()) {
                    beginScan();
                    currentTask = continueScan();
                } else {
                    currentTask = findHomeForCargo(carried);
                    searchCooldown = Math.max(1, Config.getInstance().bambooBeeIdleScanInterval);
                }
            }
        } else {
            docked = false;
            homeTicks = 0;
            // A pass in flight is abandoned rather than resumed: by the time the bee is idle again
            // the contents it walked past will have moved on anyway.
            scanning = false;
            scanInputs = List.of();
            setEngineTarget(1.0f);

            if (++taskTicks > Math.max(1, Config.getInstance().bambooBeeTaskTimeout)) {
                abandonTask();
                return;
            }

            ItemStack carries = getSlot(WORK_SLOT).get();
            if (carries.isEmpty()) {
                // Fetch item
                if (moveTowards(currentTask.source())) {
                    ItemStore store = ItemStores.at(level(), currentTask.source());
                    if (store == null) {
                        error("Container gone!");
                        currentTask = null;
                    } else {
                        ItemStack taken = takeMatching(store, currentTask);
                        if (taken.isEmpty()) {
                            // Something else got there first. In a factory that is routine, not a
                            // fault, so it is silent: the task is dropped and the next sweep looks
                            // for other work. The old message claimed a mismatch, which was both
                            // wrong and shouted at every player within eight blocks.
                            currentTask = null;
                            taskTicks = 0;
                        } else {
                            getSlot(WORK_SLOT).set(taken);
                            taskTicks = 0;
                            playSound(SoundEvents.BARREL_OPEN);
                            store.setChanged();
                        }
                    }
                }
            } else if (match(carries, currentTask.stack())) {
                // Deposit item
                if (moveTowards(currentTask.target())) {
                    ItemStore store = ItemStores.at(level(), currentTask.target());
                    if (store == null) {
                        error("Container gone!");
                        currentTask = null;
                    } else {
                        int window = probeWindow();
                        ItemStack remainder = ItemStores.insert(store, carries, false,
                                probeStart(currentTask.target(), store.size()), window);
                        boolean moved = remainder.getCount() < carries.getCount();
                        if (!moved) {
                            advanceProbe(currentTask.target(), window);
                        }
                        getSlot(WORK_SLOT).set(remainder);
                        if (moved) {
                            // Sounding the barrel on a failed insert meant a bee at a full output
                            // clacked once a tick for as long as it sat there.
                            playSound(SoundEvents.BARREL_CLOSE);
                            store.setChanged();
                        }
                        if (remainder.isEmpty() || moved) {
                            // Emptied, or partly emptied: either way this trip achieved something.
                            // Drop the task and let the next sweep place whatever is left, which
                            // will pick an output that still has room rather than this one.
                            currentTask = null;
                            taskTicks = 0;
                        } else if (!returnItem()) {
                            // Output full and the source will not have it back either. Retargeting
                            // the source regardless just rebuilt the same task every tick, spinning
                            // on the spot until the task timeout noticed. Carry it home instead and
                            // let the idle sweep place it: getTask offers a carried stack to every
                            // output, so it lands the moment anything has room.
                            currentTask = null;
                            taskTicks = 0;
                        }
                    }
                }
            } else if (!returnItem()) {
                // Carrying something the task did not ask for and the source will not take it back.
                // Drop the task and keep hold of it; the idle sweep will find it a destination.
                currentTask = null;
                taskTicks = 0;
            }
        }
    }

    /**
     * Keeps {@link #home} pointing at the top of a Bee Dock if one is in range, falling back to
     * wherever the bee was put down. Revalidating an assigned dock is a single block lookup; the
     * sweep only runs when there is no dock to revalidate, and then only every
     * {@link #DOCK_SEARCH_INTERVAL} ticks.
     */
    private void updateHome() {
        // Only invalidate a dock we can actually see. An unloaded chunk is not evidence of removal.
        if (dock != null && level().hasChunkAt(dock) && !level().getBlockState(dock).is(Blocks.BEE_DOCK.get())) {
            dock = null;
            // Home was the top of that dock. Left alone it would send the bee to hover over the
            // gap where it used to be, so fall back to standing still until another is found.
            home = blockPosition();
            docked = false;
        } else if (dock != null && level().hasChunkAt(dock) && !landingCellFree(dock)) {
            // Someone has built over the pad. The dock is abandoned and the sweep re-run at once,
            // and since findDock now ignores roofed docks it will pick a different one or none.
            //
            // Home deliberately stays on this dock's column rather than resetting. If no other dock
            // is in range the bee comes back here anyway and settles on top of the obstruction,
            // which is the pragmatic outcome: still home, just a block higher.
            dock = null;
            docked = false;
            dockSearchCooldown = 0;
        }

        if (dock == null && --dockSearchCooldown <= 0) {
            dockSearchCooldown = DOCK_SEARCH_INTERVAL;
            dock = findDock();
        }

        if (dock != null) {
            home = dock.above();
        } else if (home == null) {
            home = blockPosition();
        }
    }


    /**
     * Looks for a dock around every point the bee has business at, not just around one.
     *
     * <p>The old search was anchored on {@code home}, which is set to the placement position on the
     * first tick and then never moves. A dock built next to the chests -- the obvious place to put
     * one -- was invisible unless the bee happened to have been dropped beside it.
     *
     * <p>Candidates are scored by distance to the origin that found them, so a dock sitting against
     * a marked container wins over a more distant one, and the bee ends up parking where it works.
     */
    private BlockPos findDock() {
        int radius = Math.max(1, Config.getInstance().bambooBeeDockSearchRadius);
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        LongOpenHashSet visited = new LongOpenHashSet();
        int budget = DOCK_SEARCH_BUDGET;

        for (BlockPos origin : dockSearchOrigins(radius)) {
            for (BlockPos pos : BlockPos.betweenClosed(
                    origin.offset(-radius, -radius / 2, -radius),
                    origin.offset(radius, radius / 2, radius))) {
                if (budget-- <= 0) {
                    return best;
                }
                // Boxes around neighbouring containers overlap heavily; only pay for each cell once.
                if (!visited.add(pos.asLong())) {
                    continue;
                }
                if (!level().hasChunkAt(pos) || !level().getBlockState(pos).is(Blocks.BEE_DOCK.get())
                        || !landingCellFree(pos)) {
                    continue;
                }
                double distance = pos.distSqr(origin);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    // betweenClosed hands out one recycled mutable position, so this must be copied.
                    best = pos.immutable();
                }
            }
        }
        return best;
    }

    /**
     * Where to look: the bee itself, its current home, and every marked container.
     *
     * <p>Origins closer together than one search radius are dropped, because their boxes would
     * overlap almost entirely. That is an optimisation rather than a correctness measure -- the
     * visited set already makes overlap free to search -- but it keeps a wall of adjacent barrels
     * from costing one full box each in wasted hash lookups.
     */
    private List<BlockPos> dockSearchOrigins(int radius) {
        List<BlockPos> origins = new LinkedList<>();
        origins.add(blockPosition());
        if (home != null) {
            origins.add(home);
        }
        for (ContainerPosition position : containerPositions) {
            origins.add(position.pos());
        }

        List<BlockPos> distinct = new LinkedList<>();
        double spacing = (double) radius * radius;
        for (BlockPos origin : origins) {
            if (distinct.stream().noneMatch(kept -> kept.distSqr(origin) < spacing)) {
                distinct.add(origin);
            }
        }
        return distinct;
    }

    /**
     * Gives up on a task that is going nowhere.
     *
     * <p>The failure this exists for is a container beyond the pathfinder's 128-block reach:
     * {@code findPath} returns null, the bee never arrives, the task never completes, and there was
     * previously nothing to end it. A bee that had already collected its cargo held it indefinitely
     * with the engine running.
     *
     * <p>Cargo is put back where it came from when that container is still loaded. When it is not,
     * the bee keeps hold of it rather than dropping it -- nothing is lost, the bee returns to its
     * dock visibly carrying something, and {@link #getTask} will look for somewhere to put it down
     * rather than fetching anything more.
     */
    private void abandonTask() {
        ItemStack carried = getSlot(WORK_SLOT).get();
        if (!carried.isEmpty()) {
            ItemStore source = ItemStores.at(level(), currentTask.source());
            if (source != null) {
                getSlot(WORK_SLOT).set(ItemStores.insert(source, carried, false,
                        probeStart(currentTask.source(), source.size()), probeWindow()));
                source.setChanged();
            }
        }

        error("gui.immersive_machinery.bamboo_bee.task_unreachable");
        currentTask = null;
        taskTicks = 0;
        searchCooldown = Math.max(1, Config.getInstance().bambooBeeIdleScanInterval);
    }

    /**
     * Sends the bee home, and returns whether it is still under power.
     *
     * <p>With a dock, the last couple of blocks are flown directly rather than by pathfinder. Two
     * reasons. The pathfinder works in whole blocks, so it cannot centre the bee on anything; and
     * arriving used to cut the engine and leave the rest to gravity, which only ever produced a
     * slow sag towards whatever was underneath. Neither lands a bee squarely on a pad.
     */
    private boolean returnHome() {
        if (home == null || !Config.getInstance().bambooBeeReturnHome) {
            return false;
        }

        if (dock != null) {
            Vec3 rest = dockRestPosition();
            double dx = rest.x - getX();
            double dz = rest.z - getZ();
            // The shortcut is only safe when nothing is in the way. Taking it blind was the whole
            // problem: settleOnDock switches the pathfinder off, so a roof over the pad turned into
            // a bee pressed against it forever, never close enough vertically to count as landed.
            if (dx * dx + dz * dz <= DOCK_ALIGN_SQR && hasClearApproach(rest)) {
                settleOnDock(rest);
                return !docked;
            }
            docked = false;
            moveTowards(home);
            return true;
        }

        if (isAtHome()) {
            return false;
        }
        moveTowards(home);
        return true;
    }

    /** Whether a dock's landing cell is open, i.e. whether the bee could occupy it at all. */
    private boolean landingCellFree(BlockPos dockPos) {
        BlockPos above = dockPos.above();
        return level().getBlockState(above).getCollisionShape(level(), above).isEmpty();
    }

    /**
     * Whether the bee can fly straight to the resting pose without meeting anything solid.
     *
     * <p>Cast between centres rather than between feet: the resting pose sits exactly on the dock's
     * top face, and a ray ending on a block boundary reports a hit against the dock itself.
     */
    private boolean hasClearApproach(Vec3 rest) {
        double eye = getBbHeight() / 2.0;
        Vec3 from = position().add(0.0, eye, 0.0);
        Vec3 to = rest.add(0.0, eye, 0.0);
        if (from.distanceToSqr(to) < 1.0e-4) {
            return true;
        }
        return level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
                .getType() == HitResult.Type.MISS;
    }

    /** Dead centre of the dock, sitting on its top face. Entity positions are feet-centred. */
    private Vec3 dockRestPosition() {
        return new Vec3(dock.getX() + 0.5, dock.getY() + 1.0, dock.getZ() + 0.5);
    }

    /**
     * Closes on the resting pose a fixed fraction per tick, then pins the bee once it is near
     * enough. The approach is proportional to the error left, so the vehicle's own velocity decay
     * and residual gravity are corrected rather than fought; the pin then removes the last of the
     * sag those would otherwise leave, and holds the bee exactly on the pad.
     */
    private void settleOnDock(Vec3 rest) {
        // Direct control from here: the navigator would otherwise keep steering for its last
        // waypoint underneath the servo.
        navigator.stop();

        double dx = rest.x - getX();
        double dy = rest.y - getY();
        double dz = rest.z - getZ();

        if (dx * dx + dz * dz <= DOCK_SNAP_HORIZONTAL_SQR && Math.abs(dy) <= DOCK_SNAP_VERTICAL) {
            docked = true;
            setPos(rest.x, rest.y, rest.z);
            setDeltaMovement(Vec3.ZERO);
            return;
        }

        docked = false;
        setDeltaMovement(dx * DOCK_APPROACH, dy * DOCK_APPROACH, dz * DOCK_APPROACH);
    }

    /**
     * Measured horizontally, with the vertical test relaxed once the bee is standing on something.
     *
     * <p>A plain 3D distance check does not work here, and this is the bug that made an idle bee
     * drop where it stood. Arriving home cuts the engine, cutting the engine restores gravity, and
     * the bee falls -- straight out of a spherical home radius. It then reads as "not home", relights
     * the engine, climbs back, cuts out and falls again. With no dock under it there was nothing to
     * land on, so the only stable outcome was wherever it happened to hit the floor. Treating any
     * grounded bee inside the home column as home is what makes the landing stick.
     */
    private boolean isAtHome() {
        double dx = home.getX() + 0.5 - getX();
        double dz = home.getZ() + 0.5 - getZ();
        if (dx * dx + dz * dz > HOME_RADIUS_SQR) {
            return false;
        }
        double dy = home.getY() + 0.5 - getY();
        double allowed = onGround() ? HOME_VERTICAL_SQR * 4 : HOME_VERTICAL_SQR;
        return dy * dy <= allowed;
    }

    public BlockPos getHome() {
        return home;
    }

    public BlockPos getDock() {
        return dock;
    }

    /**
     * Always drops as an item when broken, whatever Immersive Aircraft's {@code dropAircraft}
     * setting says. It is false in this pack, which is a reasonable rule for an aircraft you flew
     * into a mountain and the wrong one for a courier.
     *
     * <p>A Bamboo Bee carries its entire route in its item tag -- every marked container, which are
     * inputs, which are outputs, the filter and the ordering. Letting the item evaporate discards
     * the setup, not merely the machine, and it is also the only way to recover cargo from a bee
     * that has stranded itself somewhere awkward.
     */
    @Override
    protected void drop() {
        ItemStack stack = new ItemStack(asItem());
        addItemTag(stack.getOrCreateTag());
        spawnAtLocation(stack);
    }

    @Override
    public boolean isVehicle() {
        return true;
    }

    /**
     * Whether the bee is obstructed by other entities. This is the one that matters for a courier,
     * and the one that was missing.
     *
     * <p>{@code canBeCollidedWith} and {@code isPushable} below only govern the other direction --
     * whether something else is stopped by, or can shove, the bee. What stops the bee is
     * {@code VehicleEntity.canCollideWith}, which resolves to
     * {@code other.canBeCollidedWith() || other.isPushable()}. Every living mob is pushable, so a
     * vehicle hard-collides with every mob it meets, and a bee that met a cow simply stopped there.
     */
    @Override
    public boolean canCollideWith(@NotNull Entity entity) {
        return !Config.getInstance().bambooBeeNoCollision && super.canCollideWith(entity);
    }

    /**
     * A courier that other entities can shove is a courier that loses its path. These are
     * config-gated because they also stop the bee blocking a doorway, which some players will want.
     */
    @Override
    public boolean canBeCollidedWith() {
        return !Config.getInstance().bambooBeeNoCollision && super.canBeCollidedWith();
    }

    @Override
    public boolean isPushable() {
        return !Config.getInstance().bambooBeeNoCollision && super.isPushable();
    }

    @Override
    public void push(@NotNull Entity entity) {
        if (Config.getInstance().bambooBeeNoCollision) {
            return;
        }
        super.push(entity);
    }

    @Override
    protected void handleNetherPortal() {
        // Do nothing
    }


    /**
     * Retargets the current task at its own source, to put cargo back where it came from.
     *
     * <p>Returns false, changing nothing, when the source cannot take it -- gone, unloaded, or full
     * itself. The caller must then stop rather than retry: rebuilding an identical task every tick
     * is how a bee ends up hovering at a full container until the timeout rescues it.
     */
    private boolean returnItem() {
        ItemStack carries = getSlot(WORK_SLOT).get();
        ItemStore source = ItemStores.at(level(), currentTask.source());
        if (source == null) {
            return false;
        }
        ItemStack remainder = ItemStores.insert(source, carries, true,
                probeStart(currentTask.source(), source.size()), probeWindow());
        if (!remainder.isEmpty()) {
            return false;
        }
        currentTask = new Task(currentTask.source(), currentTask.slot(), carries.copy(), currentTask.source());
        return true;
    }

    private void error(String message) {
        MutableComponent error = Component.translatable("entity.immersive_machinery.bamboo_bee")
                .withStyle(ChatFormatting.ITALIC, ChatFormatting.GOLD)
                .append(": ")
                .append(Component.translatable(message));
        level().players().stream()
                .filter(player -> player.distanceToSqr(this) < 64)
                .forEach(player -> player.displayClientMessage(error, false));
    }

    private List<ContainerPosition> getPositions(boolean input) {
        List<ContainerPosition> positions = new LinkedList<>();
        for (ContainerPosition position : containerPositions) {
            if (position.input() == input) {
                positions.add(position);
            }
        }

        // Round-robin
        if (configuration.order == Configuration.Order.ROUND_ROBIN) {
            Collections.rotate(positions, (int) level().getGameTime());
        }

        return positions;
    }

    /**
     * Forgets marked containers that are confirmed gone, so a bee degrades to doing less rather
     * than to carrying a list of places that no longer exist.
     *
     * <p>Absence is only ever concluded from a <em>loaded</em> chunk. An unloaded one is silence,
     * not evidence: pruning on it would quietly forget half a base the moment a player walked away
     * from it. Runs on the idle sweep only, so it can never remove a position the current task is
     * using.
     */
    private void pruneMissingContainers() {
        Iterator<ContainerPosition> iterator = containerPositions.iterator();
        int removed = 0;
        while (iterator.hasNext()) {
            BlockPos pos = iterator.next().pos();
            if (!level().hasChunkAt(pos) || ItemStores.at(level(), pos) != null) {
                continue;
            }
            iterator.remove();
            removed++;
        }
        if (removed > 0) {
            error("gui.immersive_machinery.bamboo_bee.container_removed");
        }
    }

    /**
     * Looks for something to move.
     *
     * <p>This is the only expensive thing the bee does, and it used to be far more expensive than it
     * needed to be: {@link #findTask} re-resolved every output store for every candidate stack, and
     * resolving a store can probe seven capability faces. Two chests feeding two chests cost 110
     * store resolutions per sweep where four suffice. The stores are now resolved once.
     *
     * <p>The other trap is a route where nothing can move -- full outputs, or items no destination
     * accepts. Without the reject list below, every one of the input's stacks would be offered to
     * every output in turn, and each offer walks the output's slots until the stack fits or runs
     * out. Against a large Create vault that is tens of thousands of simulated inserts for a sweep
     * that was always going to find nothing.
     */
    /**
     * Starts a scan pass: a walk of every slot of every marked input, spread over as many ticks as
     * the budget requires.
     *
     * <p>The input list is snapshotted because {@link #getPositions} rotates by game time for
     * round-robin. Re-reading it each tick would reshuffle the containers underneath the cursor and
     * the pass would revisit some inputs and skip others.
     */
    private void beginScan() {
        scanInputs = getPositions(true);
        scanRejected.clear();
        scanContainer = 0;
        scanSlot = 0;
        scanning = true;
    }

    private void endScan() {
        scanning = false;
        scanInputs = List.of();
        searchCooldown = Math.max(1, Config.getInstance().bambooBeeIdleScanInterval);
    }

    /**
     * Advances the scan by at most one tick's worth of work, resuming where the last tick stopped.
     *
     * <p>Two separate ceilings, because the two halves of the job cost very different amounts. Slot
     * reads are cheap and bounded by {@code bambooBeeScanBudget}. Finding a destination is not: one
     * failed placement walks an output's slots until the stack fits or they run out, so at most
     * {@link #SCAN_PLACEMENT_ATTEMPTS} of those happen per tick however many candidates turn up.
     *
     * <p>Returns a task when it finds one, otherwise null with the cursor left where it stopped.
     * A pass that reaches the end without finding work calls {@link #endScan}, which starts the
     * interval before the next pass.
     */
    private Task continueScan() {
        int budget = Math.max(1, Config.getInstance().bambooBeeScanBudget);
        int attempts = SCAN_PLACEMENT_ATTEMPTS;

        List<ItemStack> filters = getSlots(Common.SLOT_FILTER);
        boolean unfiltered = isEmpty(filters);
        List<Destination> outputs = null;

        while (scanContainer < scanInputs.size()) {
            ItemStore store = ItemStores.at(level(), scanInputs.get(scanContainer).pos());
            if (store == null) {
                scanContainer++;
                scanSlot = 0;
                continue;
            }

            int size = store.size();
            while (scanSlot < size) {
                if (budget-- <= 0) {
                    return null;
                }

                int slot = scanSlot++;
                ItemStack item = store.get(slot);
                if (item.isEmpty() || !(unfiltered || matchesAny(filters, item))) {
                    continue;
                }
                if (matchesAny(scanRejected, item)) {
                    continue;
                }
                // Ask what would actually come out rather than assuming the whole stack will:
                // a handler may refuse extraction outright, or cap it.
                ItemStack available = store.extract(slot, item.getCount(), true);
                if (available.isEmpty()) {
                    continue;
                }

                if (attempts-- <= 0) {
                    return null;
                }
                if (outputs == null) {
                    outputs = resolve(getPositions(false));
                    if (outputs.isEmpty()) {
                        endScan();
                        return null;
                    }
                }
                Task task = findTask(outputs, scanInputs.get(scanContainer).pos(), slot, available, false);
                if (task != null) {
                    endScan();
                    return task;
                }
                if (scanRejected.size() < SCAN_REJECT_MEMORY) {
                    scanRejected.add(available);
                }
            }

            scanContainer++;
            scanSlot = 0;
        }

        endScan();
        return null;
    }

    /**
     * Placing cargo the bee is already holding needs no input walk at all -- only a destination --
     * so it stays a single cheap check rather than going through a scan pass.
     */
    private Task findHomeForCargo(ItemStack carried) {
        List<Destination> outputs = resolve(getPositions(false));
        if (outputs.isEmpty()) {
            return null;
        }
        // Partial fits count here: a bee with 64 items and three outputs holding 30 each would
        // otherwise deliver nothing and be stuck for good, despite ninety slots of room.
        return findTask(outputs, blockPosition(), WORK_SLOT, carried, true);
    }

    private int probeStart(BlockPos pos, int size) {
        return size <= 0 ? 0 : Math.floorMod(outputProbe.get(pos.asLong()), size);
    }

    private void advanceProbe(BlockPos pos, int window) {
        outputProbe.put(pos.asLong(), outputProbe.get(pos.asLong()) + window);
    }

    private int probeWindow() {
        return Math.max(1, Config.getInstance().bambooBeeScanBudget);
    }

    /** A marked container that currently resolves to something holding items. */
    private record Destination(BlockPos pos, ItemStore store) {
    }

    private List<Destination> resolve(List<ContainerPosition> positions) {
        List<Destination> resolved = new LinkedList<>();
        for (ContainerPosition position : positions) {
            ItemStore store = ItemStores.at(level(), position.pos());
            if (store != null) {
                resolved.add(new Destination(position.pos(), store));
            }
        }
        return resolved;
    }

    private boolean matchesAny(List<ItemStack> stacks, ItemStack stack) {
        for (ItemStack other : stacks) {
            if (match(stack, other)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Takes the task's stack out of a store, preferring the slot it was found in but falling back
     * to a scan. Contents shift between the scan and the arrival -- a Create vault is written to by
     * half the factory -- and the old code treated a moved stack as a hard error and dropped the job.
     */
    private ItemStack takeMatching(ItemStore store, Task task) {
        int size = store.size();
        if (size <= 0) {
            return ItemStack.EMPTY;
        }

        int recorded = task.slot();
        int count = task.stack().getCount();
        if (recorded >= 0 && recorded < size && match(store.get(recorded), task.stack())) {
            return store.extract(recorded, count, false);
        }

        // Bounded fallback, searching outwards from where the stack used to be.
        //
        // Contents shift between the scan that found the item and the bee arriving, and against a
        // Sophisticated Storage Controller a change to the network -- one barrel added or removed --
        // renumbers every global slot after it, so a stale index is routine rather than exceptional.
        // Searching the whole handler would then walk the entire linked network in a single tick,
        // which is exactly the spike the scan budget exists to prevent, reintroduced on the arrival
        // path. Starting at the recorded slot is the best single guess, because a small mutation
        // moves an item only a little. If it is not close by, the task is dropped silently and the
        // next pass finds the item wherever it has ended up.
        int limit = Math.min(size, Math.max(1, Config.getInstance().bambooBeeScanBudget));
        int start = Math.max(0, Math.min(recorded, size - 1));
        for (int i = 0; i < limit; i++) {
            int slot = (start + i) % size;
            if (match(store.get(slot), task.stack())) {
                return store.extract(slot, count, false);
            }
        }
        return ItemStack.EMPTY;
    }

    /**
     * Picks a destination. {@code partial} chooses which acceptance rule applies, and the asymmetry
     * is deliberate: a bee choosing new work insists the whole stack will fit, while a bee already
     * holding cargo takes anywhere that will take some of it.
     */
    private Task findTask(List<Destination> outputs, BlockPos source, int slot, ItemStack item, boolean partial) {
        int window = probeWindow();
        for (Destination output : outputs) {
            int from = probeStart(output.pos(), output.store().size());
            ItemStack remainder = ItemStores.insert(output.store(), item, true, from, window);
            boolean fits = partial ? remainder.getCount() < item.getCount() : remainder.isEmpty();
            if (fits) {
                return new Task(source, slot, item.copy(), output.pos());
            }
            // Nothing fitted in this window; look elsewhere in it next time.
            advanceProbe(output.pos(), window);
        }
        return null;
    }



    private boolean isEmpty(List<ItemStack> slots) {
        return slots.stream().allMatch(ItemStack::isEmpty);
    }

    private boolean match(ItemStack stack, ItemStack other) {
        if (configuration.compareTag) {
            return ItemStack.isSameItemSameTags(stack, other);
        } else {
            return ItemStack.isSameItem(stack, other);
        }
    }

    @Override
    protected void addAdditionalSaveData(@NotNull CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        writeConfiguration(tag);
        if (home != null) {
            tag.putLong(HOME_TAG, home.asLong());
        }
        if (dock != null) {
            tag.putLong(DOCK_TAG, dock.asLong());
        }
    }

    @Override
    protected void readAdditionalSaveData(@NotNull CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        readConfiguration(tag);
        home = tag.contains(HOME_TAG) ? BlockPos.of(tag.getLong(HOME_TAG)) : null;
        dock = tag.contains(DOCK_TAG) ? BlockPos.of(tag.getLong(DOCK_TAG)) : null;
    }

    @Override
    protected void addItemTag(@NotNull CompoundTag tag) {
        super.addItemTag(tag);
        writeConfiguration(tag);
    }

    @Override
    protected void readItemTag(@NotNull CompoundTag tag) {
        super.readItemTag(tag);
        readConfiguration(tag);
    }

    private void readConfiguration(CompoundTag tag) {
        // Read container positions. Cleared first: this runs from both readItemTag and
        // readAdditionalSaveData, and appending blindly duplicated every marked container.
        containerPositions.clear();
        if (tag.contains(BambooBeeItem.TAG)) {
            ListTag list = tag.getList(BambooBeeItem.TAG, 10);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag containerTag = list.getCompound(i);
                containerPositions.add(ContainerPosition.fromTag(containerTag));
            }
        }

        configuration.read(tag);
    }

    private void writeConfiguration(CompoundTag tag) {
        // Save container positions
        ListTag list = new ListTag();
        for (ContainerPosition position : containerPositions) {
            list.add(position.toTag());
        }
        tag.put(BambooBeeItem.TAG, list);

        configuration.write(tag);
    }

    @Override
    public void setAnimationVariables(float tickDelta) {
        super.setAnimationVariables(tickDelta);

        BBAnimationVariables.set("grabber", getInventory().getItem(WORK_SLOT).isEmpty() ? -45.0f : 0.0f);
    }

    @Override
    public Item asItem() {
        return Items.BAMBOO_BEE.get();
    }

    public Configuration getConfiguration() {
        return configuration;
    }

    public void setConfiguration(Configuration configuration) {
        this.configuration = configuration;
    }

    public record Task(BlockPos source, int slot, ItemStack stack, BlockPos target) {
    }

    public record ContainerPosition(BlockPos pos, String name, boolean input) {
        public CompoundTag toTag() {
            CompoundTag tag = new CompoundTag();
            tag.putLong("pos", getPos());
            tag.putString("name", name());
            tag.putBoolean("input", input());
            return tag;
        }

        public static ContainerPosition fromTag(CompoundTag tag) {
            BlockPos pos = BlockPos.of(tag.getLong("pos"));
            String name = tag.getString("name");
            boolean input = tag.getBoolean("input");
            return new ContainerPosition(pos, name, input);
        }

        public long getPos() {
            return pos().asLong();
        }
    }

    public static class Configuration {
        public boolean blacklist;
        public boolean compareTag;
        public Order order = Order.ROUND_ROBIN;
        private boolean dirty;

        public void read(CompoundTag tag) {
            if (tag.contains("Order")) {
                blacklist = tag.getBoolean("Blacklist");
                compareTag = tag.getBoolean("CompareTag");
                order = Order.valueOf(tag.getString("Order"));
            }
        }

        public void write(CompoundTag tag) {
            tag.putBoolean("Blacklist", blacklist);
            tag.putBoolean("CompareTag", compareTag);
            tag.putString("Order", order.name());
        }

        public void setDirty() {
            dirty = true;
        }

        public boolean isDirty() {
            return dirty;
        }

        public enum Order {
            FIRST,
            ROUND_ROBIN;

            public Order next() {
                return switch (this) {
                    case FIRST -> ROUND_ROBIN;
                    case ROUND_ROBIN -> FIRST;
                };
            }
        }

        public void encode(FriendlyByteBuf b) {
            b.writeBoolean(blacklist);
            b.writeBoolean(compareTag);
            b.writeEnum(order);
        }

        public void decode(FriendlyByteBuf b) {
            blacklist = b.readBoolean();
            compareTag = b.readBoolean();
            order = b.readEnum(Order.class);
        }
    }
}
