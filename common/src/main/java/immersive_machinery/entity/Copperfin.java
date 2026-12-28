package immersive_machinery.entity;

import immersive_aircraft.cobalt.network.NetworkHandler;
import immersive_aircraft.item.upgrade.VehicleStat;
import immersive_machinery.Common;
import immersive_machinery.Items;
import immersive_machinery.entity.inventory.Backtanks;
import immersive_machinery.Sounds;
import immersive_machinery.client.KeyBindings;
import immersive_machinery.config.Config;
import immersive_machinery.network.c2s.SonarMessage;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.NotNull;
import org.joml.Vector3f;
import org.joml.Vector4f;

public class Copperfin extends MachineEntity {
    /** Ticks between sonar pings, enforced on the server as well as requested by the client. */
    private static final int SONAR_COOLDOWN = 60;

    /**
     * Whether the hull is currently supplying breathable air, synced because both sides need it.
     *
     * <p>{@code EntityMixin} suppresses {@code isEyeInFluid} for a Copperfin's passengers, which is
     * what stops the pilot drowning inside a sealed hull -- and also what stops the water overlay
     * being drawn. That runs on the client too, so the client has to know whether the tanks are
     * still supplying. Computed on the server from the fitted backtanks and mirrored here.
     */
    private static final EntityDataAccessor<Boolean> HAS_AIR =
            SynchedEntityData.defineId(Copperfin.class, EntityDataSerializers.BOOLEAN);

    public float waterSurface = 62.875f;
    public float dripping = 0.0f;
    public float bubbling = 0.0f;
    public int ambientSoundTime = 0;
    private int sonarCooldown = 0;

    /**
     * Server-side sonar rate limit. The client throttles itself, but nothing stopped a crafted
     * client sending SonarMessage every tick, and each one is a 96-block entity query.
     */
    private int serverSonarCooldown = 0;

    /** Minimum ticks between no-air warnings, so bobbing at the surface does not repeat them. */
    private static final int AIR_WARNING_COOLDOWN = 100;
    private int airWarningCooldown = 0;

    public Copperfin(EntityType<? extends MachineEntity> entityType, Level world) {
        super(entityType, world, true);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        // True by default so a hull with no Create installed, or one not yet ticked, breathes.
        entityData.define(HAS_AIR, true);
    }

    /** Whether the hull can currently keep its pilot in air. */
    public boolean hasBreathableAir() {
        return entityData.get(HAS_AIR);
    }

    @Override
    public Item asItem() {
        return Items.COPPERFIN.get();
    }

    @Override
    protected void updateController() {
        super.updateController();

        // Sonar
        sonarCooldown--;
        if (level().isClientSide() && KeyBindings.HORN.consumeClick() && sonarCooldown < 0) {
            requestSonar();
        }

        // up and down
        setDeltaMovement(getDeltaMovement().add(0.0f, getSpeed() * getProperties().get(VehicleStat.VERTICAL_SPEED) * pressingInterpolatedY.getSmooth(), 0.0f));

        // get pointing direction
        Vector3f direction = getForwardDirection();

        // accelerate
        float thrust = getSpeed() * pressingInterpolatedZ.getSmooth();
        Vector3f f = direction.mul(thrust);
        setDeltaMovement(getDeltaMovement().add(f.x, f.y, f.z));
    }

    @Override
    protected float getSpeed() {
        if (isUnderWater()) {
            return super.getSpeed();
        }
        // Awash but not submerged: barely any bite. Enough to crawl back under from the shallows,
        // not enough to be a boat. Out of the water entirely it makes no thrust at all.
        if (isInWater()) {
            return super.getSpeed() * Config.getInstance().copperfinSurfaceSpeedFactor;
        }
        return 0.0f;
    }

    @Override
    public boolean worksUnderWater() {
        return true;
    }

    @Override
    protected SoundEvent getEngineStartSound() {
        return super.getEngineStartSound();
    }

    @Override
    protected SoundEvent getEngineSound() {
        return Sounds.SUBMARINE_ENGINE.get();
    }

    @Override
    protected float getGravity() {
        return isUnderWater() ? 0.0f : super.getGravity();
    }

    @Override
    protected float getEyeHeight(@NotNull Pose pose, EntityDimensions dimensions) {
        return dimensions.height * 0.25f;
    }

    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);

        this.playSound(Sounds.HATCH_CLOSE.get());
    }

    @Override
    protected void removePassenger(Entity passenger) {
        super.removePassenger(passenger);

        this.playSound(Sounds.HATCH_OPEN.get());
    }

    public float getUnderwaterFraction() {
        return (float) Math.min(1.0f, Math.max(0.0f, (waterSurface - getY()) / getBbHeight()));
    }

    @Override
    public void tick() {
        super.tick();

        // Scan for surface
        if (level().getGameTime() % 13 == 0) {
            boolean air = false;
            for (int y = (int) (getY() + getBbHeight()); y >= getBlockY(); y--) {
                FluidState fluidState = level().getFluidState(new BlockPos(getBlockX(), y, getBlockZ()));
                if (fluidState.isEmpty()) {
                    air = true;
                } else if (air) {
                    float ownHeight = fluidState.getOwnHeight();
                    waterSurface = y + ownHeight;
                    break;
                }
            }
        }

        // Keep passengers topped up, but only while the tanks are actually supplying.
        if (hasBreathableAir()) {
            getPassengers().forEach(passenger -> {
                if (passenger instanceof LivingEntity livingEntity) {
                    livingEntity.setAirSupply(livingEntity.getMaxAirSupply());
                }
            });
        }

        if (level().isClientSide) {
            tickClient();
        } else {
            tickServer();
        }
    }

    public void tickClient() {
        float underwaterFraction = getUnderwaterFraction();

        // Wet particles
        if (underwaterFraction >= dripping) {
            dripping = underwaterFraction;
        } else if (underwaterFraction < 0.6) {
            dripping = Math.max(0.0f, dripping - 0.005f);
            float r = random.nextFloat();
            spawnParticlesAround(ParticleTypes.FALLING_WATER, 10.0f * dripping, 1.625f * r + 1.625f * underwaterFraction * (1.0f - r));
        }

        // Submerge particles
        if (underwaterFraction <= bubbling) {
            bubbling = underwaterFraction;
        } else if (underwaterFraction > 0.8) {
            bubbling = Math.min(1.0f, bubbling + 0.01f);
            spawnParticlesAround(ParticleTypes.BUBBLE, 10.0f, random.nextFloat() * underwaterFraction);
        }

        // Bubbles
        float rawSpeed = (float) getCurrentSpeed();
        double speed = rawSpeed * 3.0 + 0.5;
        if (underwaterFraction > 0.6 && level().isClientSide() && pressingInterpolatedZ.getSmooth() > -0.01f && isUnderWater()) {
            for (int i = 0; i < (int) (speed * 2.5f + random.nextFloat()); i++) {
                Vector4f pos = transformPosition(getVehicleTransform(), (random.nextFloat() - 0.5f) * 0.5f, (random.nextFloat() - 0.5f) * 0.5f + getBbHeight() * 0.5f + 0.1f, -1.0f);
                Vector3f vec = transformVector(getVehicleNormalTransform(), 0.0f, 0.0f, -1.0f * (pressingInterpolatedZ.getSmooth() + 0.25f));
                level().addParticle(ParticleTypes.BUBBLE, pos.x, pos.y, pos.z, vec.x, 0.0, vec.z);
            }
        }

        // Yaw and roll
        setXRot((float) (pressingInterpolatedY.getSmooth() * -15.0f * speed));
        setZRot((float) (pressingInterpolatedX.getSmooth() * -20.0f * speed));

        // Speed particles
        if (underwaterFraction > 0.0 && underwaterFraction < 1.0 && rawSpeed > 0) {
            for (int i = 0; i < rawSpeed * 8.0; i++) {
                Vector3f pos = getParticlePosition(0.0f);
                level().addParticle(ParticleTypes.SPLASH, pos.x, waterSurface, pos.z, 0.0, 1.0, 0.0);
            }

            if (this.random.nextInt(10) == 0) {
                this.playSound(SoundEvents.GENERIC_SPLASH, 1.0f, 0.8f + 0.4f * this.random.nextFloat());
            }
        }
    }

    public void tickServer() {
        if (serverSonarCooldown > 0) {
            serverSonarCooldown--;
        }

        tickAir();

        // Ambient sounds
        if (isVehicle()) {
            ambientSoundTime -= (getY() < lastY - 0.00001 ? 1 : 3);
            if (ambientSoundTime <= 0) {
                ambientSoundTime = 100 + random.nextInt(250);
                this.playSound(Sounds.SUBMARINE_AMBIENCE.get());
            }
        }
    }

    /**
     * Draws down the fitted backtanks while submerged, and publishes whether any air is left.
     *
     * <p>Only consumed while actually under, so a hull sitting on the surface costs nothing. When
     * the tanks run dry the flag drops, the mixin stops suppressing {@code isEyeInFluid}, and the
     * pilot drowns on vanilla rules -- roughly fifteen seconds of held breath to surface or bail.
     */
    private void tickAir() {
        boolean supplying;
        if (!isUnderWater() || !isVehicle() || !Backtanks.available()) {
            // Not under, nobody aboard, or no Create: nothing to spend and nothing to withhold.
            supplying = true;
        } else {
            supplying = drawAir(Config.getInstance().copperfinAirPerSecond / 20.0f);
        }

        if (airWarningCooldown > 0) {
            airWarningCooldown--;
        }

        if (entityData.get(HAS_AIR) != supplying) {
            entityData.set(HAS_AIR, supplying);

            // Create warns as a fitted tank runs down, but says nothing if none was ever fitted.
            if (!supplying && airWarningCooldown == 0 && getControllingPassenger() instanceof Player player) {
                airWarningCooldown = AIR_WARNING_COOLDOWN;
                player.displayClientMessage(Component.translatable("gui.immersive_machinery.copperfin.no_air")
                        .withStyle(ChatFormatting.RED), true);
            }
        }
    }

    /** Spends {@code amount} from the first fitted tank with anything in it. */
    private boolean drawAir(float amount) {
        Backtanks.Provider provider = Backtanks.PROVIDER;
        LivingEntity pilot = getControllingPassenger();
        if (provider == null || pilot == null) {
            return true;
        }
        for (ItemStack stack : getSlots(Common.SLOT_BACKTANK)) {
            if (!stack.isEmpty() && provider.getAir(stack) > 0.0f) {
                provider.consumeAir(pilot, stack, amount);
                return true;
            }
        }
        return false;
    }

    public Vector3f getParticlePosition(float y) {
        boolean front = random.nextBoolean();
        float x, z;
        float w = 0.875f;
        float l = 1.0f;
        if (front) {
            x = (random.nextFloat() - 0.5f) * w;
            float mz = pressingInterpolatedZ.getSmooth();
            if (Math.abs(mz) < 0.01f) {
                z = random.nextBoolean() ? -l : l;
            } else {
                z = mz > 0.0f ? -l : l;
            }
        } else {
            x = random.nextBoolean() ? -w : w;
            z = (random.nextFloat() - 0.5f) * l;
        }
        Vector4f vector4f = transformPosition(getVehicleTransform(), x, y, z);
        return new Vector3f(vector4f.x, vector4f.y, vector4f.z);
    }

    protected void spawnParticlesAround(ParticleOptions type, float amount, float height) {
        for (int i = 0; i < amount + random.nextFloat(); i++) {
            Vector3f pos = getParticlePosition(height);
            level().addParticle(type, pos.x, pos.y, pos.z, 0.0, 1.0, 0.0);
        }
    }

    public void requestSonar() {
        NetworkHandler.sendToServer(new SonarMessage());
        sonarCooldown = 60;
    }

    public void sonar() {
        if (serverSonarCooldown > 0) {
            return;
        }
        serverSonarCooldown = SONAR_COOLDOWN;

        level().getEntities(this, new AABB(getOnPos(), getOnPos()).inflate(48)).forEach(e -> {
            if (e instanceof LivingEntity le && !e.isPassengerOfSameVehicle(this)) {
                le.addEffect(new MobEffectInstance(MobEffects.GLOWING, 30));
            }
        });
        this.playSound(Sounds.SONAR.get());
    }

    protected double getCurrentSpeed() {
        double dx = getX() - xOld;
        double dz = getZ() - zOld;
        return Math.sqrt(dx * dx + dz * dz);
    }

    @Override
    protected boolean canAddPassenger(@NotNull Entity passenger) {
        return this.getPassengers().size() < this.getPassengerSpace();
    }

    @Override
    public Vector3f getForwardDirection() {
        return new Vector3f(
                Mth.sin(-getYRot() * ((float) Math.PI / 180)),
                0.0f,
                Mth.cos(getYRot() * ((float) Math.PI / 180))
        ).normalize();
    }

    @Override
    public Vector3f getRightDirection() {
        return new Vector3f(
                Mth.cos(-getYRot() * ((float) Math.PI / 180)),
                0.0f,
                Mth.sin(getYRot() * ((float) Math.PI / 180))
        ).normalize();
    }

    public Float modifyWaterVision(float waterVision) {
        return waterVision * 0.25f + 0.75f;
    }
}
