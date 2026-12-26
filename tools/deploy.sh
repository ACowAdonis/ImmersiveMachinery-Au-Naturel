#!/usr/bin/env bash
# Copies the built jar into the Au Naturel instance, refusing while the game holds it open.
#
# Overwriting a jar that a running JVM has mapped corrupts that JVM's view of the archive:
# already-loaded classes keep working, but anything read lazily afterwards dies with
# "ZipException: invalid LOC header". It surfaces much later, as a missing texture or resource,
# and looks exactly like a bug in the mod. It is not; it is this.
#
# The test is fuser/lsof on the jar itself. Matching a process name does not work -- Forge launches
# through cpw.mods.bootstraplauncher.BootstrapLauncher, so the obvious pattern never matches.
set -euo pipefail

JAR="forge/build/libs/immersive_machinery-1.20.1-SNAPSHOT.jar"
DEST="/home/acow/Documents/curseforge/minecraft/Instances/aunaturel/mods/immersive_machinery-aunaturel-1.20.1.jar"

[ -f "$JAR" ] || { echo "no build at $JAR - run ./gradlew :forge:build"; exit 1; }

holder=""
if [ -f "$DEST" ]; then
    holder=$(fuser "$DEST" 2>/dev/null | tr -d ' ' || true)
    [ -z "$holder" ] && command -v lsof >/dev/null && \
        holder=$(lsof -t "$DEST" 2>/dev/null | tr '\n' ' ' || true)
fi

if [ -n "$holder" ]; then
    echo "REFUSING: the game holds this jar open (pid $holder)."
    echo "Close Minecraft first, or the running instance will start failing to read resources."
    exit 1
fi

cp "$JAR" "$DEST"
if [ "$(md5sum < "$JAR")" = "$(md5sum < "$DEST")" ]; then
    echo "deployed $(date '+%H:%M:%S')  $(stat -c %s "$DEST") bytes  (verified)"
else
    echo "MISMATCH after copy"; exit 1
fi
