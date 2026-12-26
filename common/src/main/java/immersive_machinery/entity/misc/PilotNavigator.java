package immersive_machinery.entity.misc;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import immersive_aircraft.entity.InventoryVehicleEntity;
import immersive_aircraft.entity.VehicleEntity;
import immersive_aircraft.item.upgrade.VehicleStat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.*;
import org.joml.Vector3d;

import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Steers a machine along a pathfinder route.
 *
 * <p>Movement is deliberately split in two. {@link #steer} decides which way the machine
 * <em>wants</em> to go; {@link #velocity} is what it is actually doing, and only ever moves towards
 * the former a fraction at a time. Everything that made the old version stutter came from having no
 * such split: it recomputed a velocity from scratch each tick and wrote it straight onto the entity,
 * so every waypoint produced an instantaneous change of direction.
 *
 * <p>The visible symptom, though, was arithmetic. The scale factor was
 * {@code s = min(speed / distance, distance)}, giving a step length of {@code min(speed, distance²)}
 * — quadratic in the distance remaining, not linear. Inside {@code sqrt(speed)} of a node (0.59
 * blocks at the Bamboo Bee's 0.35) the machine slowed as the square of what was left, and since a
 * node counted as reached at 0.1 blocks it crawled the last stretch at about 0.01 blocks/tick before
 * snapping to the next node. That is the stutter, once per waypoint, all the way along the path. The
 * intended clamp is {@code min(speed / distance, 1)} — step {@code min(speed, distance)} — which is
 * what {@link #followThePath} now uses, and only on the final approach.
 */
public class PilotNavigator {
    /** Furthest a path may be requested, and the pathfinder's follow range. */
    private static final int FOLLOW_RANGE = 128;

    /** How much of the gap between current and desired velocity is closed per tick. */
    private static final double ACCELERATION = 0.25;

    /** A node counts as reached at this distance, so the machine turns through corners. */
    private static final double ADVANCE_RADIUS = 0.7;

    /** The last node is held to a tighter tolerance, since it is the one being delivered to. */
    private static final double ARRIVAL_MARGIN = 0.15;

    /** Distance over which the machine eases to a stop at the end of a path. */
    private static final double ARRIVAL_RAMP = 2.5;

    /** Lower bound on the arrival ramp, as a fraction of full speed. */
    private static final double ARRIVAL_FLOOR = 0.2;

    /** How far ahead along the path to aim. Larger cuts corners harder. */
    private static final double LOOK_AHEAD = 1.6;

    private final VehicleEntity vehicle;
    private final boolean isFlying;
    private final int accuracy;
    private final double speed;

    private Mob pilot;
    private PathFinder pathFinder;

    private BlockPos target;
    private Path currentPath;
    private int stuckTime;

    private final Vector3d velocity = new Vector3d();

    record Index(BlockPos pos1, BlockPos pos2) {
    }

    private final Cache<Index, Path> pathCache = CacheBuilder.newBuilder()
            .maximumSize(64)
            .expireAfterWrite(1, TimeUnit.MINUTES)
            .build();

    public PilotNavigator(InventoryVehicleEntity vehicle, boolean isFlying, int accuracy) {
        this.vehicle = vehicle;
        this.speed = vehicle.getProperties().get(VehicleStat.ENGINE_SPEED);
        this.isFlying = isFlying;
        this.accuracy = accuracy;
    }

    /**
     * The pathfinder and its proxy mob are built on first use rather than in the constructor. Both
     * are server-only, and a machine is constructed on the client too — a full {@link Bee}, with its
     * goal selectors and attribute map, was being allocated per machine per side for nothing.
     */
    private Mob pilot() {
        if (pilot == null) {
            // Sized to the machine rather than to a bee. At present this changes nothing --
            // NodeEvaluator.prepare quantises clearance with Mth.floor(width + 1), so 0.7 and 0.8
            // both come out as a 1x1x1 box -- but a proxy that lies about its size is a trap laid
            // for whoever next changes a machine's dimensions across a whole-block boundary.
            pilot = new Bee(EntityType.BEE, vehicle.level()) {
                @Override
                public EntityDimensions getDimensions(Pose pose) {
                    return EntityDimensions.scalable(vehicle.getBbWidth(), vehicle.getBbHeight());
                }
            };
            pilot.refreshDimensions();
            AttributeInstance instance = pilot.getAttributes().getInstance(Attributes.FOLLOW_RANGE);
            if (instance != null) {
                instance.setBaseValue(FOLLOW_RANGE);
            }
        }
        return pilot;
    }

    private PathFinder pathFinder(int maxVisitedNodes) {
        if (pathFinder == null) {
            NodeEvaluator nodeEvaluator = isFlying ? new FlyNodeEvaluator() : new WalkNodeEvaluator();
            pathFinder = new PathFinder(nodeEvaluator, maxVisitedNodes);
        }
        return pathFinder;
    }

    public void moveTo(BlockPos pos) {
        if (!pos.equals(target) && !pos.equals(vehicle.blockPosition())) {
            target = pos;
            stuckTime = 0;
            currentPath = findPath(pos);

            // Do not accept incomplete paths
            if (currentPath != null && currentPath.getDistToTarget() > accuracy + 0.5) {
                currentPath = null;
            }
        }
    }

    private Path findPath(BlockPos pos) {
        Index index = new Index(vehicle.blockPosition(), pos);

        Path path = pathCache.getIfPresent(index);
        if (path == null) {
            BlockPos blockPos = vehicle.blockPosition();

            // Size the search region to the job. The old code always snapshotted a 273-block cube
            // around the machine — some 320 chunks — whether the target was two blocks away or a
            // hundred. Two containers side by side now cost a handful of chunks.
            double distance = Math.sqrt(blockPos.distSqr(pos));
            int radius = (int) Math.min(FOLLOW_RANGE, Math.max(16, distance + 16));

            pilot().setPos(vehicle.getX(), vehicle.getY(), vehicle.getZ());

            PathNavigationRegion region = new PathNavigationRegion(vehicle.level(),
                    blockPos.offset(-radius, -radius, -radius),
                    blockPos.offset(radius, radius, radius));

            path = pathFinder(radius * 8).findPath(region, pilot(), Set.of(pos), FOLLOW_RANGE, accuracy, 1.0f);

            if (path == null) {
                return null;
            }
            pathCache.put(index, path);
        }

        // Clone, because Path carries the mutable cursor the cached copy must not share.
        List<Node> nodes = new LinkedList<>();
        for (int i = 0; i < path.getNodeCount(); i++) {
            nodes.add(path.getNode(i));
        }

        return new Path(nodes, path.getTarget(), false);
    }

    public void tick() {
        if (currentPath != null) {
            followThePath();
            unstuck();
        } else {
            // Coast to a halt rather than dropping the velocity to zero in one tick.
            velocity.mul(1.0 - ACCELERATION);
            applyVelocity();
        }
    }

    protected void followThePath() {
        Vector3d toNode = vectorTo(nodePosition());
        boolean last = isLastNode();

        // Reaching an intermediate node just advances the cursor; only the final one is arrived at.
        if (toNode.length() < (last ? ARRIVAL_MARGIN : ADVANCE_RADIUS)) {
            if (last) {
                currentPath = null;
                target = null;
                velocity.mul(1.0 - ACCELERATION);
                applyVelocity();
                return;
            }
            currentPath.advance();
            stuckTime = 0;
            toNode = vectorTo(nodePosition());
            last = isLastNode();
        }

        Vector3d steer = steer(toNode, last);
        // Close a fraction of the gap to the desired velocity, so heading changes are a curve
        // rather than a step. This is the whole of the smoothing.
        velocity.lerp(steer, ACCELERATION);
        applyVelocity();
    }

    /**
     * Desired velocity: full speed along the path, easing down only over the last
     * {@link #ARRIVAL_RAMP} blocks of the final leg.
     */
    private Vector3d steer(Vector3d toNode, boolean last) {
        Vector3d direction = lookAheadDirection(toNode);
        double length = direction.length();
        if (length < 1.0e-5) {
            return new Vector3d();
        }

        double targetSpeed = speed;
        if (last) {
            // Ease in over the last stretch, but never below a crawl: the entity's own velocity
            // decay would otherwise eat the remainder and leave it hovering short of the target.
            double remaining = toNode.length();
            targetSpeed = Math.max(speed * ARRIVAL_FLOOR, Math.min(speed, speed * (remaining / ARRIVAL_RAMP)));
        }

        return direction.mul(targetSpeed / length);
    }

    /**
     * Blends the heading to the current node with the heading to the one after it, weighted by how
     * close the current node is. A machine therefore starts turning before it arrives instead of
     * flying to each node in turn and pivoting on the spot.
     */
    private Vector3d lookAheadDirection(Vector3d toNode) {
        double distance = toNode.length();
        int next = currentPath.getNextNodeIndex() + 1;
        if (distance >= LOOK_AHEAD || next >= currentPath.getNodeCount()) {
            return new Vector3d(toNode);
        }

        Vector3d toFollowing = vectorTo(currentPath.getNode(next).asBlockPos());
        double following = toFollowing.length();
        if (following < 1.0e-5) {
            return new Vector3d(toNode);
        }
        double blend = 1.0 - distance / LOOK_AHEAD;
        return new Vector3d(toNode).lerp(toFollowing.mul(LOOK_AHEAD / following), blend);
    }

    private BlockPos nodePosition() {
        return currentPath.isDone() ? currentPath.getTarget() : currentPath.getNextNodePos();
    }

    private boolean isLastNode() {
        return currentPath.isDone() || currentPath.getNextNodeIndex() >= currentPath.getNodeCount() - 1;
    }

    private Vector3d vectorTo(BlockPos node) {
        return new Vector3d(
                node.getX() - vehicle.getX() + 0.5,
                isFlying ? node.getY() - (vehicle.getY() + vehicle.getBbHeight() / 2) + 0.5 : 0,
                node.getZ() - vehicle.getZ() + 0.5
        );
    }

    /** Kept for {@link immersive_machinery.entity.NavigatingMachine} and external callers. */
    public Vector3d getDirection() {
        return currentPath == null ? new Vector3d() : vectorTo(nodePosition());
    }

    private void applyVelocity() {
        vehicle.setDeltaMovement(velocity.x, velocity.y, velocity.z);
    }

    private void unstuck() {
        stuckTime++;
        if (stuckTime >= 100 && currentPath != null) {
            currentPath = null;
            target = null;
        }
    }

    /**
     * Abandons the current path. Used when the caller takes direct control of the machine, so the
     * navigator is not still steering towards a waypoint underneath it.
     */
    public void stop() {
        currentPath = null;
        target = null;
    }

    public boolean hasPath() {
        return currentPath != null;
    }

    public boolean isFlying() {
        return isFlying;
    }
}
