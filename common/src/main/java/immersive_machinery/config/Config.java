package immersive_machinery.config;

import immersive_aircraft.config.JsonConfig;
import immersive_aircraft.config.configEntries.BooleanConfigEntry;
import immersive_aircraft.config.configEntries.FloatConfigEntry;
import immersive_aircraft.config.configEntries.IntegerConfigEntry;
import immersive_machinery.Common;

/**
 * Every field is initialised in Java as well as annotated, and the class has a no-argument
 * constructor. Both are load-bearing, and neither is optional.
 *
 * <p>{@code JsonConfig.loadOrCreate} only uses the instance handed to it when no config file exists
 * yet. When one does, it discards that instance and calls {@code Gson.fromJson}, which populates
 * only the keys actually present in the file. So the annotation defaults apply on a fresh install
 * and never again -- add a field to a mod that is already deployed and it silently arrives as the
 * JVM zero: {@code 0}, or {@code false}.
 *
 * <p>That is exactly what happened here. Six fields were added to an existing install and every one
 * loaded as zero, which turned the Bamboo Bee's return-to-dock off, turned its collision opt-out
 * off, dropped the Tunnel Digger's per-block fuel charge to nothing, left the Copperfin no surface
 * thrust, and set the idle container scan to every single tick.
 *
 * <p>The Java initialisers fix it, but only in company with the no-argument constructor: Gson calls
 * a no-arg constructor when the class declares one, and falls back to allocating through
 * {@code Unsafe} when it does not -- and an Unsafe-allocated object never runs its field
 * initialisers either. With both present, a key missing from the file keeps its default.
 */
public final class Config extends JsonConfig {
    private static final Config INSTANCE = loadOrCreate(new Config(Common.MOD_ID), Config.class);

    /** Used by Gson on load. See the class comment: without it, defaults are silently lost. */
    public Config() {
        super(Common.MOD_ID);
    }

    public Config(String name) {
        super(name);
    }

    public static Config getInstance() {
        return INSTANCE;
    }

    @BooleanConfigEntry(true)
    public boolean waterRenderingFixForCopperfin = true;

    // Copperfin

    /**
     * Thrust available while the hull is touching water but not submerged, as a fraction of full.
     * Deliberately barely enough to crawl: it exists so a hull that surfaces or is set down in the
     * shallows can get itself back under, not so the Copperfin is usable as a surface boat. Fully
     * out of the water it makes no thrust at all.
     */
    @FloatConfigEntry(0.05f)
    public float copperfinSurfaceSpeedFactor = 0.05f;

    /**
     * Seconds of backtank air consumed per second submerged. Create stores a backtank's capacity in
     * seconds -- 900 by default in this pack -- so at 1.0 a single tank is 15 minutes under and a
     * full set of four is an hour.
     */
    @FloatConfigEntry(1.0f)
    public float copperfinAirPerSecond = 1.0f;

    // Tunnel Digger

    /**
     * Fuel ticks burned per unit of block hardness mined, on top of the engine's draw. At 20 a stone
     * block (hardness 1.5) costs 30 ticks and a 3x3 bore about 472 per block of tunnel, so one
     * boiler slot of 64 coal drives roughly 217 blocks through stone and 108 through deepslate.
     */
    @FloatConfigEntry(20.0f)
    public float tunnelDiggerFuelPerBlock = 20.0f;

    // Bamboo Bee

    /**
     * Ticks between the end of one scan pass and the start of the next. Paces how quickly the bee
     * notices new work; it is not the cost lever, {@link #bambooBeeScanBudget} is.
     */
    @IntegerConfigEntry(60)
    public int bambooBeeIdleScanInterval = 60;

    /**
     * Input slots examined per tick during a scan pass. This is the cost ceiling, and the reason it
     * exists: a pass walks every slot of every marked input, and against a Sophisticated Storage
     * Controller that is the whole linked network -- thousands of slots. Doing that in one tick is a
     * stall whose size grows with the player's storage, and lengthening the interval only makes the
     * same stall rarer. Budgeting it makes the per-tick cost flat and the pass take longer instead.
     */
    @IntegerConfigEntry(50)
    public int bambooBeeScanBudget = 50;

    @BooleanConfigEntry(true)
    public boolean bambooBeeNoCollision = true;

    @BooleanConfigEntry(true)
    public boolean bambooBeeReturnHome = true;

    /** Horizontal range a bee will look for a Bee Dock to adopt as home. Vertical range is half. */
    @IntegerConfigEntry(8)
    public int bambooBeeDockSearchRadius = 8;

    /**
     * Furthest apart two marked containers may be, in blocks, enforced when marking rather than
     * discovered in flight. Comfortably under the pathfinder's hard 128-block ceiling, which leaves
     * the bee room to route around obstacles instead of needing a near-straight line.
     */
    @IntegerConfigEntry(64)
    public int bambooBeeMaxSpan = 64;

    /**
     * Ticks a single task may make no progress before the bee gives up on it. Without this a task
     * it cannot path to is held forever, engine running, with the player's items aboard.
     */
    @IntegerConfigEntry(600)
    public int bambooBeeTaskTimeout = 600;
}
