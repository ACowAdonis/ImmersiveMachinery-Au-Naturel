# Au Naturel fork

Divergences from upstream `Luke100000/ImmersiveMachinery`, branch `1.20.1`, forked at `0e66eb1`.
Keep this current: it is the rebase checklist.

## Build

| Change | Why |
|---|---|
| `fabric/` deleted, `settings.gradle` and `enabled_platforms` reduced to `forge` | The pack is Forge. |
| `common/build.gradle` drops `fabric-loader` and `modmenu` | Nothing in `common` used `@Environment`, and Mod Menu is Fabric-only, so `ModMenuIntegration` could never run here. Deleted with it. |
| `immersive_aircraft_version` pinned `1.20.1-SNAPSHOT` -> `1.4.1+1.20.1` | The snapshot was a moving target resolved from `maven.conczin.net`; the pack ships IA 1.4.1 and the fork must compile against what it runs against. |
| `forge_version` `47.0.3` -> `47.4.20` | Matches the pack's loader. |
| Two malformed repository URLs in `build.gradle` | Upstream had `"<https://maven.shedaniel.me/>"` and `"<https://maven.architectury.dev/>"`, angle brackets included. |

## Removed: Redstone Sheep

Dropped whole. Entity, renderer, recipe, aircraft stats, model, both textures, sound and `.ogg`,
item-tag entry, advancement reward, and the translation keys from all 121 lang files. Its three
config fields (`redstoneSheepMinHorizontalScanRange`, `fuelTicksPerHarvest`, `validCrops`) went with
it — `validCrops` only ever listed `minecraft:grass`, so the machine did essentially nothing in a
pack this size.

`PathDebugRenderer` was deleted at the same time. It was a debug-only overlay driven from
server-side navigator code through a static singleton, so it drew one global path shared by every
machine, worked only in singleplayer, and risked loading a client-only class on a dedicated server.

## Fixed: Copperfin could not be placed in water

**Confirmed in game (2026-09-07): placement works, and the retuned speed feels right.**

`immersive_aircraft.item.VehicleItem` raycasts with `ClipContext.Fluid.ANY`. Correct for a boat,
wrong for a submarine — the ray stops at the first water face:

- aiming into water from the shore resolved to the top of the water column, so the hull was placed
  in the air above the surface, where `Copperfin.getSpeed` returned zero;
- aiming while already submerged resolved to the entry face of the adjacent water block, roughly at
  the player's own position, so the bounding box overlapped terrain and placement was refused with
  "not enough space" — water presenting itself as a blocking hit.

`item/SubmersibleItem.java` clips with `Fluid.NONE` so the ray reaches real terrain, then places the
hull clear of the surface it hit (backed off a wall, hung under a ceiling, feet on a floor) or three
blocks ahead of the eyes when aiming at open water, nudging upward until the box fits.

`Copperfin.getSpeed` also no longer returns a flat zero on the surface: awash but not submerged now
gives `copperfinSurfaceSpeedFactor` (0.05) of full thrust, so a hull that surfaces or is set down in
the shallows can crawl back under instead of being stranded. Deliberately not enough to use as a
surface boat. Fully out of the water it still makes no thrust at all.

## Fixed: Bamboo Bee movement was jerky

`PilotNavigator.followThePath` scaled its step by `s = min(speed / distance, distance)`, giving a
step length of `min(speed, distance^2)` — quadratic in the distance remaining. Inside `sqrt(speed)`
of a node (0.59 blocks at the Bee's 0.35) it decelerated as the square of what was left, and since a
node counted as reached at 0.1 blocks it crawled the final stretch at roughly 0.01 blocks/tick
before snapping to the next node. One stall per waypoint, the length of every path. The clamp should
have been `min(speed / distance, 1)`.

The rewrite additionally:

- separates desired heading from actual velocity, closing 25% of the gap per tick, so heading
  changes are curves rather than steps;
- advances through intermediate nodes at 0.7 blocks and only eases to a stop at the final one;
- aims at a point blended towards the node after next, so corners are turned rather than pivoted on;
- sizes the `PathNavigationRegion` to the job. It was always a 273-block cube, about 320 chunks of
  section snapshot, whether the target was two blocks away or a hundred;
- builds the proxy `Bee` and the `PathFinder` lazily, instead of allocating a full mob with goal
  selectors and an attribute map per machine per side;
- shrinks the path cache from 256 entries / 5 min to 64 / 1 min.

## Fixed: the Bamboo Bee's collision opt-out governed the wrong direction

`canBeCollidedWith` and `isPushable` control whether *other* entities are stopped by, or can shove,
the bee. What stops *the bee* is `Entity.canCollideWith`, which `VehicleEntity` overrides to
`other.canBeCollidedWith() || other.isPushable()`. Every living mob is pushable, so a vehicle hard
collides with every mob it meets and a bee that met a cow simply stopped there. `BambooBee` now
overrides `canCollideWith` too, which is the one that actually matters for a courier.

## Added: Bamboo Bee home perch

The bee records where it was put down and, with nothing to carry, flies back and settles there
rather than idling wherever its last delivery left it. The engine is lit only while actually
returning, so a parked bee costs almost nothing.

Home is stored on the entity, not in the item tag, so picking the bee up and placing it elsewhere
re-homes it. `bambooBeeReturnHome` disables the behaviour. There is no new UX: home is the placement
position, which needs no explaining.

While in there, `readConfiguration` was appending to `containerPositions` without clearing it first,
so any second read duplicated every marked container.

## Added: Bee Dock, and the landing bug it exposed

`immersive_machinery:bee_dock` is a plain block -- the mod's first -- that a bee adopts as home and
lands on. No block entity: the bee remembers its dock, not the reverse, so a block entity would buy
a tick subscription and a save payload for nothing.

A bee adopts a dock within `bambooBeeDockSearchRadius` (8 horizontal, half that vertically) of any
point it has business at: itself, its current home, and **every marked container**. Candidates are
scored by distance to the origin that found them, so a dock built against a chest wins over a distant
one and the bee parks where it works.

The search originally ran from `home` alone, which is set to the placement position on the first
tick and never moves again. A dock next to the chests -- the obvious place for one -- was therefore
invisible unless the bee happened to have been put down beside it.

Cost is bounded three ways: the sweep runs only while the bee has no dock and only every 200 ticks
(revalidating an adopted dock is one block lookup); a visited set makes the heavy overlap between
neighbouring containers free; origins closer together than one radius are dropped outright; and
`DOCK_SEARCH_BUDGET` caps a sweep at 24,000 lookups, about nine full boxes, so a route with dozens
of stops cannot turn a background sweep into a stall. Worst case works out at ~120 lookups per tick
spread over the sweep interval, and only while dockless.

**The bug the dock exposed.** The original perch used a spherical `distToCenterSqr` test, and that
cannot work: arriving home cuts the engine, cutting the engine restores gravity, and the bee falls
straight back out of its own home radius. It then reads as "not home", relights, climbs, cuts out and
falls again. With nothing underneath to land on, the only stable outcome was wherever it happened to
hit the floor -- which is exactly the reported "it just drops and lands wherever it is".

`isAtHome` now measures horizontally, and treats any grounded bee inside the home column as home.
That makes a landing stick whether or not there is a dock under it; the dock just gives it somewhere
deliberate to sit.

## Fixed: the dock servo switched pathfinding off and then flew blind

`settleOnDock` called `navigator.stop()` unconditionally and flew a straight line at the pad, so
within two blocks of a dock the pathfinder was **off**. Build a roof over a dock and the bee pressed
into it indefinitely: the snap test wants `|dy| <= 0.4`, sitting on an obstruction one block up gives
`dy = 1.0`, so `docked` never became true and the servo kept pushing. The task timeout does not cover
this, because going home is not a task.

Routing around obstacles was never the missing capability -- `FlyNodeEvaluator` does it already. What
was missing was knowing when the shortcut was unsafe. Three changes:

- the servo only engages when a single `Level.clip` from the bee's centre to the resting pose is
  clear, and otherwise the pathfinder keeps control the whole way in, approaching horizontally under
  a roof rather than dropping through it;
- `findDock` ignores docks whose landing cell is occupied, so abandoning a roofed dock and re-sweeping
  naturally picks a different one. Home stays on the old dock's column rather than resetting, so with
  no alternative in range the bee returns and settles on top of the obstruction -- still home, a block
  higher;
- the trip home is time-boxed against `bambooBeeTaskTimeout`, so no future variant of this can burn
  the engine forever.

Cost is one blockstate test per idle sweep and one short raycast per tick of final approach, against
pathfinding that was already being paid for.

The pathfinding proxy is now sized to the machine rather than to a vanilla bee. This changes nothing
today -- `NodeEvaluator.prepare` quantises clearance with `Mth.floor(width + 1)`, so 0.7 and 0.8 both
yield a 1x1x1 box -- but a proxy that misreports its size is a trap for whoever next changes a
machine's dimensions across a whole-block boundary.

## The idle container scan, and what it actually costs

Polling is not the problem -- a vanilla hopper polls its neighbours every 8 ticks, the bee every 60.
What was wrong was the cost of a single sweep.

`findTask` re-resolved every output store for every candidate stack, and resolving a store probes up
to seven capability faces. Two chests feeding two chests came to 110 store resolutions per sweep
where four suffice. Separately, a route where nothing can move -- full outputs, or items nothing
accepts -- offered every stack to every output in turn, each offer walking the output's slots until
the stack fit or ran out.

| Sweep | Store resolves | Simulated inserts |
|---|---|---|
| 2 chests -> 2 chests, nothing movable | 110 -> **4** | 2,916 -> **162** |
| 4 chests -> 2 chests, nothing movable | 220 -> **6** | 5,832 -> **270** |
| 2 chests -> 2 Create vaults (~500 slots) | 110 -> **4** | 54,000 -> **3,000** |

Stores are now resolved once per sweep. An item that no output accepts is recorded and not offered
again that sweep, so the cost of a stuck route scales with distinct item types rather than with
occupied slots. The filter list and its emptiness test were also being rebuilt, and streamed, once
per slot of every input; both are hoisted.

## Arrival races

Both of these are ordinary in a working factory rather than faults, and both are now handled without
a message or a stall.

**The input is empty on arrival.** Something else took the stack between the sweep that found it and
the bee getting there. The task is dropped silently and the next sweep looks for other work. It
previously announced "Item mismatches!" to every player within eight blocks, which was inaccurate --
nothing mismatched -- and noisy for something that happens constantly.

**The output is full on arrival.** The bee tries to put the cargo back where it came from, which was
already the behaviour and is the right instinct. Two things were wrong with it. The deposit sound
played whether or not anything actually moved, so a bee at a full output clacked once a tick for as
long as it sat there. And `returnItem` retargeted the source unconditionally, so when the source was
also full it rebuilt an identical task every tick and span on the spot until the 600-tick task
timeout rescued it.

`returnItem` now returns false without changing anything when the source cannot take the cargo --
gone, unloaded, or full -- and every caller stops instead of retrying. The bee keeps hold of the
stack and goes home. From there the idle sweep does the rest: `getTask` offers a carried stack to
every output before looking for new work, so it lands the moment anything has room, at the ordinary
polling cadence.

## Asymmetric acceptance: whole stack to start a job, any part to finish one

`couldMove`, and `ItemStores.accepts` after it, required the **whole** stack to fit. Applied to a bee
that was already carrying, that is a trap: 64 items and three outputs holding 30 each delivers
nothing and strands the bee for good, despite ninety slots of room. And a carrying bee never scans
inputs, so one undeliverable stack disabled it permanently.

The two paths now use different rules, which is a distinction rather than a loosening:

- **choosing new work** keeps `accepts` -- the whole stack must fit. A machine should not commit to a
  trip that ends in carrying most of the load back;
- **already carrying** uses `acceptsAny` -- anywhere that will take even one item. It is committed
  either way, so putting down what it can beats holding everything hostage.

A partial delivery counts as progress: the task is dropped rather than retargeted at its source, and
the next sweep places the remainder somewhere that still has room. A partly filled output cannot be
chosen twice, because its room reaches zero, so there is no ferry loop.

Simulated against 64 items and outputs of 30/20/10: 0 delivered in 0 trips before, 60 delivered in 3
trips now, 4 held pending space.

## The scan is incremental, with a per-tick ceiling

Bounding the *frequency* of the scan was never enough. A pass walks every slot of every marked
input, and against a Sophisticated Storage Controller that is the entire linked network -- the
controller's `getSlots()` is `totalSlots` summed over every storage in it. Doing that in one tick is
a stall whose size grows with the player's storage, and raising `bambooBeeIdleScanInterval` only
makes the identical stall happen less often.

A pass now carries a cursor across ticks and does `bambooBeeScanBudget` (50) slot reads per tick,
resuming where it stopped. Per-tick cost is flat; a big network takes more ticks to cover instead of
one expensive one.

| Input marked | Slots | Reads in one tick, before | Reads/tick now | Ticks per pass |
|---|---|---|---|---|
| 2 vanilla chests | 54 | 54 | 50 | 2 |
| 6 diamond barrels | 648 | 648 | 50 | 13 |
| Controller, 20 barrels | 2,160 | 2,160 | 50 | 44 |
| Controller, 100 storages | 10,800 | 10,800 | 50 | 216 |

Three details that matter:

- **The input list is snapshotted at pass start.** `getPositions` rotates by game time for
  round-robin, so re-reading it each tick would reshuffle containers underneath the cursor, and the
  pass would revisit some inputs and skip others.
- **Placement gets its own, separate ceiling.** A failed placement walks an output's slots until the
  stack fits or they run out, which is far more expensive than a slot read, so at most
  `SCAN_PLACEMENT_ATTEMPTS` (4) happen per tick however many candidates turn up.
- **The rejection memory is capped at 32.** Every slot read tests the candidate against it, so an
  uncapped list makes the scan quadratic: a 216-tick pass would accumulate up to 864 rejections and
  each budgeted read would compare against all of them -- 43,000 comparisons a tick, worse than the
  spike the budget removes.

**Output probing is bounded the same way, with a cursor.** `SCAN_PLACEMENT_ATTEMPTS` caps how many
placement checks happen per tick but not how large each one is, and each walked an output's slots
until the stack fitted -- up to 43,200 insert simulations a tick against a nearly full controller.
`ItemStores` now offers only `insertWindow`, which probes at most `bambooBeeScanBudget` slots from a
given offset; the unbounded `insertAll`/`accepts`/`acceptsAny` are gone rather than left available to
be reintroduced on some future path.

Probing is a fallback, not the primary path. `ItemStore.insertAnywhere` asks the target to place the
stack itself, and the better inventories can: Sophisticated Core declares a slot-less
`insertItem(ItemStack, boolean)` on `IItemHandlerSimpleInserter`, and a Controller's implementation
resolves a destination by hash -- storages already holding that stack key, then memory-slot
assignments, then storages holding the same item -- without scanning at all. Probing such a network
slot by slot does badly what it already does well. It is reached by reflection, cached per handler
class, because the fork has no compile dependency on that mod and should not gain one for a single
optional method; one reflective call replaces up to a windowful of per-slot calls. Verified against
the jars in use: the Controller has the method, Create's vault does not and takes the window.

For handlers that cannot place for themselves, capping a walk without moving its start would make
free space beyond the window invisible forever, so the bee keeps a per-output probe cursor. It advances only when a probe places nothing -- never on success, and never reset to the start -- so a
destination that works keeps being tried exactly where the room was, and one that does not is swept.
That matters for the common case of a large, mostly-full network: once the cursor has reached the
region with space it stays there, rather than re-walking the full prefix on every transfer. Against a
10,800-slot output whose only space is at the far end, that space is found in 201 probes over 51
ticks, and the per-tick ceiling stays flat at roughly 250 slot operations regardless of network size.

Carrying cargo does not start a pass at all. Placing something already held needs a destination, not
an input walk, so it stays a single cheap check.

## Mutating storage during a scan

Nothing here crashes, because the cursor never trusts itself. `store.size()` is re-read every tick
and both bounds are tested before indexing, so a network that shrinks below the cursor simply skips
to the next container, one that grows continues into the larger space, and a container that vanishes
resolves to null and is stepped over. A pass may miss or repeat items when indices shift underneath
it; the next pass corrects that.

The arrival path was the real exposure. `takeMatching` prefers the slot the scan recorded and fell
back to searching the entire handler when it no longer matched -- unbounded, and against a
Sophisticated Storage Controller a single barrel added or removed renumbers every global slot after
it, so a stale index is routine rather than exceptional. That put a full walk of the linked network
back on a per-arrival path, the exact spike the scan budget removes.

The fallback is now bounded by `bambooBeeScanBudget` and starts at the recorded slot rather than at
zero, since a small mutation moves an item only a little. Not finding it falls through to the
existing silent drop, and the next pass picks the item up wherever it ended up.

| Input | Slots | Arrival reads before | After |
|---|---|---|---|
| 6 diamond barrels | 648 | 648 | 50 |
| Controller, 20 barrels | 2,160 | 2,160 | 50 |
| Controller, 100 storages | 10,800 | 10,800 | 50 |

## Range limits and graceful degradation

Three limits govern a Bamboo Bee and they do not coincide, which is what made the failures confusing:
it only ticks inside simulation distance (16 chunks in this pack, 256 blocks); it cannot pathfind
past `FOLLOW_RANGE`, a hard 128 blocks per leg; and marking had no limit at all. The gap between the
second and the first is the dangerous band -- far enough that pathing fails, close enough that the
bee keeps trying.

| Failure | Before | Now |
|---|---|---|
| Route longer than the pathfinder's reach | `findPath` returns null, bee hovers forever holding the cargo, no timeout | Refused at marking time: no pair of marked containers may exceed `bambooBeeMaxSpan` (64) |
| Task cannot be progressed | Held indefinitely, engine running | `bambooBeeTaskTimeout` (600 ticks) drops it; cargo goes back to source if loaded, otherwise the bee keeps it and looks for somewhere to put it down |
| Container in an unloaded chunk | `getBlockEntity` blocking-loads the chunk on the server thread, every scan, then lets it fall out again | `hasChunkAt` guard; an unloaded container is simply unreachable |
| Container destroyed | Stayed marked forever; the list only ever grew | Pruned on the idle sweep, with a message |
| Dock destroyed | `home` kept pointing at the gap above where it stood | Dock cleared and home reset to where the bee is |

Absence is only ever concluded from a loaded chunk. An unloaded one is silence, not evidence --
pruning on it would quietly forget half a base the moment a player walked away.

Worth knowing: `PathNavigationRegion` fetches chunks with `getChunkNow` and yields `Blocks.AIR` for
any that are missing, so a route crossing unloaded terrain looks clear to the pathfinder and the bee
will fly into a hillside it could not see. That is vanilla behaviour and the 64-block marking limit
is what keeps a route inside chunks that are loaded anyway.

## Create integration: inventories via capability, not `Container`

The bee tested `blockEntity instanceof Container` in six places, including the marking check, so a
block that did not implement that interface could not even be marked. `Container` is the
pre-capability interface: vanilla storage implements it, almost nothing modern does. Verified by
walking the hierarchies -- `ItemVaultBlockEntity extends SmartBlockEntity implements
IMultiBlockEntityContainer$Inventory`, and Sophisticated Storage's `StorageBlockEntity extends
BlockEntity implements ... Clearable`. Neither reaches `Container`. On a Create pack that made the
machine close to useless, since it unlocks exactly when storage moves to vaults.

`entity/inventory/ItemStore` is a loader-agnostic view over one block's storage;
`ItemStores.PROVIDER` is installed by the platform bootstrap the way `Common.networkManager` is,
because the common module cannot see Forge. `ForgeItemStores` resolves the item-handler capability
-- null side first, then each face, since machines commonly expose only sided access -- and falls
back to wrapping a `Container`. That fallback means the change can only ever see *more* than the old
test did, never less.

The marking check in `BambooBeeItem` was missed in the first pass and migrated separately. Until
then the entity understood capability inventories but the item did not, and sneak-clicking a Create
vault or a Sophisticated Storage barrel fell through to the "not a container" branch -- which
**clears the entire route**. So the blocks the change was made for could not be marked, and trying
destroyed the existing configuration.

Two things improved for free. `couldMove` and `addToContainer` were hand-rolled approximations of
stack-merging rules; `insertItem`/`extractItem` with simulation enforce the target's real rules
instead. And `getTask` now asks what would actually come out of a slot rather than assuming the whole
stack will, while `takeMatching` falls back to scanning when the recorded slot has changed -- the old
code treated a stack that had moved between the scan and the arrival as a hard error and dropped the
job, which on a vault written to by half a factory is routine rather than exceptional.

## Always drops as an item

`VehicleEntity.drop` is gated on Immersive Aircraft's `dropAircraft`, which is false in this pack.
`BambooBee` overrides it to drop unconditionally: a bee carries its entire route in its item tag, so
letting the item evaporate discards the configuration rather than just the machine, and it is the
only way to recover cargo from a bee that has stranded itself.

## Added: the Copperfin breathes from Create backtanks

Four `im_backtank` slots, accepting `create:copper_backtank` and `create:netherite_backtank` through
an item tag whose entries are both optional, so the mod still loads without Create. While submerged
with a pilot aboard the hull draws `copperfinAirPerSecond` (1.0) from the first tank with anything
in it. Create stores a backtank's capacity in seconds -- `airInBacktank = 900` in this pack -- so one
tank is fifteen minutes under and a full set is an hour. Movement stays on coal; fuel and air are
now separate concerns.

Consumption goes through Create's own `BacktankUtil.consumeAir` rather than editing the `Air` tag, so
enchantments and its accounting are respected. Reached reflectively, like the item-handler bridge,
because Create is a soft dependency and should stay one.

The tag lives in `tags/items/`. 1.20.1 ignores `tags/item/` (the 1.21 name upstream used), which left the
slots refusing every tank until corrected on 2026-12-28.

The pilot gets an action-bar warning when the hull submerges, or runs dry, with no usable air. Create only
warns about a tank that is fitted. **Air supply confirmed in game 2026-12-28.**

**Create's own model does not fit here and is deliberately not used.** Breathing in Create is driven
by `DivingHelmetItem`: backtanks supply air only to someone wearing a diving helmet. Requiring one
inside a sealed submarine makes no sense, so the Copperfin runs its own logic against the same API.

**The mixin had to change or none of this would matter.** `EntityMixin` suppressed `isEyeInFluid` for
any Copperfin passenger, which is what keeps a pilot from drowning inside the hull -- and it did so
unconditionally, so the pilot could never drown whatever the tanks held. Running out would have had
no consequence at all. It is now gated on `hasBreathableAir`, a synced flag, so when the tanks run
dry the pilot is submerged again on vanilla rules: about fifteen seconds of held breath to surface or
bail out. Synced rather than computed per side because the same mixin runs on the client, where it
also governs the water overlay.

Failing open is deliberate throughout: no Create, no provider, unlimited air, exactly as before.
Failing closed would drown people for having removed a mod.

## Reskin

Palettes are shifted in HSV by `tools/retexture.py` rather than hand-repainted, so the reskin can be
re-applied if upstream repaints a texture. Pixels below 0.12 saturation are passed through
untouched, which is what makes it work: the coloured material moves and the structural greys, black
outlines and white highlights keep their exact tones.

| Texture | Dominant colour | Becomes | Reads as |
|---|---|---|---|
| Bamboo Bee | `#C4B055` bamboo | `#D49E3A` | brass, over the untouched grey machinery |
| Tunnel Digger | `#BB6D18` safety orange | `#C8A44C` | brass panelling on an andesite-grey chassis |
| Copperfin | `#E3826C` salmon | `#C16C4B` | Create's copper rather than pink |

Item icons get the same transform as the entity they depict.

Two properties the script has to have, both learned the hard way. It reads its sources from the
fork-point commit rather than from disk, because an HSV shift is not idempotent and reading the file
it is about to overwrite corrupts it a little more every run. And it strips PNG timestamp chunks,
because without that a rerun produced a pixel-identical file with different bytes and showed up as a
spurious diff. The Bamboo Bee textures have since been repainted by hand and are listed in
`HAND_PAINTED`, which the script refuses to touch.

## Balance and recipes

Recipes moved onto `forge:` tags wherever Almost Unified unifies them, so they resolve to the
pack's Create equivalents (`forge:plates/copper` -> `create:copper_sheet`) instead of hardcoding
`minecraft:` items. All modded recipes carry `forge:mod_loaded` conditions.

| Recipe | Now |
|---|---|
| Copperfin | 5 pressed copper, glass, `create:copper_backtank`, IA engine and propeller. **The conduit is gone** — `minecraft:conduit` is on the pack's `removed_items.txt`, so the machine was uncraftable. |
| Tunnel Digger | Cutting head is two `create:crushing_wheel`, over an iron block, IA engine, iron drill and rails. Gates it behind Create kinetics. |
| Bamboo Bee | `simpleradio:antenna` flanked by two pressed gold, two `simpleradio:transceiver`, the IA quadrocopter, two redstone mechanisms and a `create:precision_mechanism`. |
| Bee Dock | Three pressed gold across the top (the contact pad the bee lands on, which is what the texture shows), two pressed copper, a redstone mechanism, three `create:andesite_alloy`. |
| Redstone mechanism, drills | Retagged onto `forge:plates/*`, `forge:storage_blocks/iron`, `forge:gems/diamond`, `forge:ingots/netherite`. |

Copperfin `fuel` doubled 0.5 -> 1.0, so 2 fuel ticks per tick while running: 40 seconds per coal,
about 43 minutes per boiler slot of 64. It was always fuel-burning -- it has a `boiler` slot -- but
the item description claimed it was "powered by a conduit", which was untrue even upstream: the
conduit was only ever a crafting ingredient, and `Copperfin.tick` refills passenger air
unconditionally, with no dependency on one. The description now says what it does, and the stale
line was stripped from the other 120 locales so they fall back to corrected English rather than
asserting the same fiction in translation. Create's copper backtank keeps its separate role as a
personal air supply; it is a crafting ingredient here, not a fitted part.

Copperfin `engineSpeed` reduced 0.075 -> 0.0525, a flat 70%. Terminal speed is linear in the stat
(`v = thrust / (1 - decay)`, decay being 0.9 submerged times the 0.97 `horizontalDecay` default), so
this is a true 70% and not an approximation: 11.8 blocks/s down to 8.3, roughly boat speed rather
than half again faster than a minecart. `verticalSpeed` needed no change because it multiplies
`getSpeed()` and so scales with it -- 4.1 blocks/s down to 2.9.

Tunnel Digger now burns `tunnelDiggerFuelPerBlock` (20) fuel ticks per unit of block hardness on top
of the engine's draw. A 3x3 bore through stone costs 472 fuel per block of tunnel, so one boiler
slot of 64 coal (102,400 fuel) drives roughly **217 blocks** through stone, 108 through deepslate.

Note that the two costs are the same function. The engine draws `FUEL * fuelConsumption` per tick and
a block takes `20 * hardness / drillingSpeed` ticks to cut, so its per-block cost is already linear in
hardness: `15 * hardness` at the current stats, against the drill charge's `20 * hardness`. Setting
`tunnelDiggerFuelPerBlock` to 0 and raising the `fuel` stat to 7.0 gives an identical total from a
purely time-based draw. The only behavioural difference is amethyst shards, which halve cutting time
and would therefore halve fuel per block under a pure time cost, but only reduce the engine share
under the hybrid.

## Trap: never overwrite the jar while the game is running

Replacing a jar a running JVM has mapped corrupts that JVM's view of the archive. Loaded classes
carry on; anything read lazily afterwards fails with `ZipException: invalid LOC header`. It surfaces
long after the copy, as a missing texture or resource, and reads exactly like a bug in the mod. One
such report -- the Bamboo Bee's filter grid rendering as a magenta block -- was entirely this: the
jar on disk verified clean, 283 entries, and a restart fixed it.

Deploy through `tools/deploy.sh`, which refuses while the file is held. The test has to be
`fuser`/`lsof` on the jar itself. Matching a process name does not work: Forge launches through
`cpw.mods.bootstraplauncher.BootstrapLauncher`, so the obvious `net.minecraft.client.main.Main`
pattern never matches and the guard silently passes.

## Trap: mods.toml versionRange is not optional

The first build crashed the pack with *"Mod immersive_machinery only supports create"* and a blank
version. Forge defaults a missing `versionRange` on a dependency to an **empty** range, which matches
no version at all — so omitting it rejects every build of the named mod rather than accepting any.
`versionRange = "[0,)"` is how "any version" has to be spelled. Both soft dependencies now carry it.

This is invisible in the dev environment, where Create and Simple Radio are absent: an optional
dependency that is not installed is skipped without its range ever being evaluated. It only fires
when the mod is actually present.

Related, and checked rather than assumed: Immersive Aircraft declares `1.4.1+1.20.1`, which Maven
parses as a pure qualifier (major/minor/incremental all 0). `[1.4.1,)` does still contain it.

## Trap: JsonConfig loses defaults for fields added after release

Every one of the six config fields this fork added arrived in a live install as the JVM zero. That
turned the Bamboo Bee's return-to-dock off, turned its collision opt-out off, dropped the Tunnel
Digger's per-block fuel charge to nothing, left the Copperfin no surface thrust, and set the idle
container scan to **every tick** -- the exact performance problem the setting exists to avoid.

`JsonConfig.loadOrCreate` only uses the instance passed to it when no config file exists. When one
does, it discards that instance and calls `Gson.fromJson`, which populates only the keys present in
the file. The `@BooleanConfigEntry(true)` style annotations therefore apply on a fresh install and
never again.

Java field initialisers alone do not fix it either, and this is the part that is easy to get wrong.
Gson calls a no-argument constructor when the class declares one, and allocates through `Unsafe`
when it does not -- and an Unsafe-allocated object never runs field initialisers. `Config` declared
only `Config(String)`, so it took the Unsafe path. Verified directly against Gson 2.10:

```
no no-arg ctor  : flag=false num=0 frac=0.0
with no-arg ctor: flag=true  num=8 frac=0.05
```

`Config` now declares both a no-argument constructor and an initialiser on every field. Any field
added from here on will default correctly in an existing install. Existing config files still carry
the zeros and have to be repaired or deleted -- the code fix cannot reach a key that is present.

## Audit: packet validation, threading, C2ME

The pack runs C2ME (via Connector), Radium, ModernFix, FerriteCore and an async world save, so the
question is whether this mod adds anything that misbehaves under them. Checked and clean:

- **Packets run on the main server thread.** Immersive Aircraft's `NetworkHandlerImpl` uses
  `enqueueWork` and `setPacketHandled`, so handlers are not on the netty thread and mutating entity
  state from them is not a race.
- **No blocking chunk loads.** Every world lookup goes through `ItemStores.at` or an explicit
  `hasChunkAt`. This is the C2ME-relevant one: `Level.getBlockEntity` routes through `getChunkAt`,
  which loads synchronously, and doing that from a tick while C2ME has chunk work in flight is
  exactly the sort of thing that stalls a server. (`landingCellFree` reads `pos.above()` after its
  caller has checked `pos`; same column, therefore same chunk.)
- **The pathfinder never forces a load either** -- `PathNavigationRegion` uses `getChunkNow` and
  treats a missing chunk as air.
- **No static mutable state beyond two bootstrap singletons**, `Common.networkManager` and
  `ItemStores.PROVIDER`, both written once before anything ticks.
- **No client classes on server code paths** since `PathDebugRenderer` was removed.

Three real defects came out of the packet handlers, all of them exploitable by a modified client:

| Packet | Defect | Fix |
|---|---|---|
| `TunnelDiggerControlsUpdate` | `drillY` was read unvalidated and becomes a **loop bound** in `TunnelDigger.tick`. A value of a few million is a server freeze. | Clamped to [-1, 1] at decode. The client only ever sends -1, 0, 1. |
| `BambooBeeConfigurationUpdate` | No ownership or proximity check: reconfigured **any** bee in the world by entity id, from any distance. | Sender must be within 8 blocks of the bee. |
| `SonarMessage` | Verified the sender rides a Copperfin, but had no server-side rate limit -- each ping is a 96-block entity query, and the cooldown lived only on the client. | Server-side cooldown on the entity. |

Also reduced allocation churn: the Tunnel Digger's drilling loop built a fresh `LinkedList` and a node
per position every tick while cutting, roughly seventy short-lived objects a tick. It now reuses one
`ArrayList`, which is also cheaper for the remove-by-index the loop actually does.

## Config

`waterRenderingFixForCopperfin` kept. Added `copperfinSurfaceSpeedFactor`,
`tunnelDiggerFuelPerBlock`, `bambooBeeIdleScanInterval`, `bambooBeeNoCollision`,
`bambooBeeReturnHome`, `bambooBeeDockSearchRadius`, `bambooBeeMaxSpan`,
`bambooBeeTaskTimeout`.

Note that `config/immersive_machinery.json` in the instance still carries the three removed Redstone
Sheep keys; they are ignored, but the file is worth regenerating.
