# Immersive Machinery: Au Naturel

Three rideable or programmable machines for Forge 1.20.1: a submarine, a tunnel digger and a cargo drone. This is a fork of [Immersive Machinery](https://www.curseforge.com/minecraft/mc-mods/immersive-machinery) by **Luke100000**, rebalanced around Create and maintained for the Au Naturel modpack.

**This replaces the original mod. Do not install both.** They share the same mod ID, so existing worlds keep their machines, except the Redstone Sheep, which this fork removes.

## Requirements

* Minecraft 1.20.1, Forge 47 or newer
* **Immersive Aircraft** 1.4.1 or newer (required)
* **Create** (needed to craft every machine)
* **Simple Radio** (needed to craft the Bamboo Bee)

The mod loads without Create or Simple Radio, but the recipes that use them are disabled.

## Copperfin

A small one-seat submarine that burns furnace fuel.

* **Air comes from Create backtanks.** Fit up to four copper or netherite backtanks. They drain only while you are piloting underwater, and you don't need a diving helmet.
* **Without air, you can drown.** A warning appears if you submerge with no usable tank. If Create is not installed, air is unlimited.
* Press **H** for sonar, which briefly highlights nearby creatures.
* Can be placed directly in water.

## Tunnel Digger

A large, slow machine that bores through the ground.

* Press **H** to switch the drill on or off. Use Space and Shift to go up and down.
* Fuel use depends on what you dig: harder blocks burn more.
* Add amethyst shards to drill faster.

## Bamboo Bee

A drone that carries items between containers.

1. Holding the Bee, **sneak-right-click a container** to mark it as an input. Click it again to make it an output, and a third time to remove it.
2. Mark at least one input and one output. All marked containers must be within 64 blocks of each other.
3. Place the Bee, and it starts work.

Sneak-right-click any other block to clear the route. Open the Bee's inventory to set an item filter, as a whitelist or blacklist, and to choose how it picks containers.

It works with vanilla containers and with modded storage such as Create item vaults and Sophisticated Storage.

**Bee Dock:** place one near the Bee or a container on its route, and the Bee will land there when it has no work. Keep the space above the dock clear.

## What this fork changes

* Copperfin air supply from backtanks, and placement in water fixed
* Smoother Bamboo Bee flight, with no more stalling at every waypoint
* Bamboo Bee support for modded storage, much cheaper container scanning, and the new Bee Dock
* Tunnel Digger fuel use based on block hardness
* Recipes and textures reworked to fit Create
* Redstone Sheep removed
* Forge 1.20.1 only

The full list is in [FORK.md](https://github.com/ACowAdonis/ImmersiveMachinery-Au-Naturel/blob/1.20.1/FORK.md). Most limits and fuel rates can be changed in the config file.

## Problems and credits

Report problems with this version [on this fork's issue tracker](https://github.com/ACowAdonis/ImmersiveMachinery-Au-Naturel/issues), not to the original author.

Original mod, models and sounds by [Luke100000](https://github.com/Luke100000/ImmersiveMachinery) and the sound artists listed in [licences.txt](https://github.com/ACowAdonis/ImmersiveMachinery-Au-Naturel/blob/1.20.1/licences.txt). Fork by ACowAdonis. Licensed under GPL-3.0; [source code](https://github.com/ACowAdonis/ImmersiveMachinery-Au-Naturel).
