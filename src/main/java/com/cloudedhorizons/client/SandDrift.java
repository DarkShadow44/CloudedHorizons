package com.cloudedhorizons.client;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraftforge.client.event.TextureStitchEvent;

import com.cloudedhorizons.Config;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * Blowing sand, looking like Pretty Rain's (the NeoForge port of Particle Rain; see README): above wind
 * {@link #MIN_WIND}, dusty ground around the camera (sand, red sand, hardened and stained clay, sandstone, coarse
 * dirt) gives
 * <ul>
 * <li>{@link Kind#DUST}: a 4-block billboard of Pretty Rain's dust.png, a sheet of single-pixel specks, floating
 * about 1.5 blocks up and bobbing, so the air looks full of sand,</li>
 * <li>{@link Kind#MOTE}: single specks skipping over the ground, hopping whenever they land.</li>
 * </ul>
 * Both take the ground's map colour and fade in and out. Unlike Pretty Rain's fixed diagonal drift they follow our
 * wind, and the number and speed grow with it. Only under the cloud (the storm) and only in columns without rain or
 * snow ({@link Precipitation} NONE or SAND: deserts, mesas, savannas).
 */
public final class SandDrift {

    public static final SandDrift INSTANCE = new SandDrift();

    /** No blowing sand at or below this wind (Config.windSpeed, 0..1 storm force). */
    private static final float MIN_WIND = 0.4F;
    /** Spawn attempts per tick at wind 1 for each kind; linear from 0 at MIN_WIND, and further above 1. */
    private static final int DUST_ATTEMPTS = 12;
    private static final int MOTE_ATTEMPTS = 16;
    /** Columns are picked within this many blocks of the camera (Pretty Rain's particleRadius). */
    private static final int RADIUS = 25;
    /** Ticks to fade in, and to fade out before the end of the life. */
    private static final int FADE = 20;
    /** Ticks to fade out once a wall stops a particle (Pretty Rain removes obstructed particles). */
    private static final int BLOCKED_FADE = 5;

    private static final Random RANDOM = new Random();

    /** Pretty Rain's dust.png, stitched into the block atlas so the particle can use it on layer 1. */
    private static IIcon dustIcon;

    private enum Kind {

        /** Pretty Rain: size 2 (a 4-block quad), gravity 0.1, drawn 1.5 blocks up with a sin(age / 20) bob. */
        DUST(0.1F, 0.85F, 20.0F, 60, 40),
        /** Pretty Rain: size 0.1, gravity 0.2, kicked up 0.1 whenever it lands. */
        MOTE(0.2F, 0.9F, 1.25F, 40, 20);

        final float gravity;
        /** Share of the wind speed the particle is pulled towards. */
        final float wind;
        /** EntityFX particleScale; the quad is 0.2 x scale blocks. */
        final float scale;
        final int minAge;
        final int ageSpread;

        Kind(float gravity, float wind, float scale, int minAge, int ageSpread) {
            this.gravity = gravity;
            this.wind = wind;
            this.scale = scale;
            this.minAge = minAge;
            this.ageSpread = ageSpread;
        }
    }

    private SandDrift() {}

    @SubscribeEvent
    public void onTextureStitch(TextureStitchEvent.Pre event) {
        if (event.map.getTextureType() == 0) {
            dustIcon = event.map.registerIcon("cloudedhorizons:dust");
        }
    }

    /** Called every client tick while {@link RainRenderer} renders the weather. */
    public static void tick(Minecraft mc) {
        float strength = ((float) Config.windSpeed - MIN_WIND) / (1.0F - MIN_WIND);
        WorldClient world = mc.theWorld;
        EntityLivingBase view = mc.renderViewEntity;
        if (!Config.enabled || strength <= 0.0F || world == null || view == null || dustIcon == null) {
            return;
        }
        spawn(mc, world, view, Kind.DUST, attempts(DUST_ATTEMPTS * strength), strength);
        spawn(mc, world, view, Kind.MOTE, attempts(MOTE_ATTEMPTS * strength), strength);
    }

    /** A whole number of attempts with the fraction as a chance of one more. */
    private static int attempts(float expected) {
        return (int) expected + (RANDOM.nextFloat() < expected - (int) expected ? 1 : 0);
    }

    private static void spawn(
            Minecraft mc, World world, EntityLivingBase view, Kind kind, int attempts, float strength) {
        int camX = MathHelper.floor_double(view.posX);
        int camZ = MathHelper.floor_double(view.posZ);
        for (int i = 0; i < attempts; i++) {
            int x = camX + RANDOM.nextInt(2 * RADIUS + 1) - RADIUS;
            int z = camZ + RANDOM.nextInt(2 * RADIUS + 1) - RADIUS;
            int top = world.getPrecipitationHeight(x, z);
            Block block = world.getBlock(x, top - 1, z);
            int meta = world.getBlockMetadata(x, top - 1, z);
            if (!isDusty(block, meta) || !dryStorm(world, x, top, z)) {
                continue;
            }
            int colour = block.getMapColor(meta).colorValue;
            double spawnX = x + RANDOM.nextDouble();
            double spawnZ = z + RANDOM.nextDouble();
            mc.effectRenderer.addEffect(new Dust(world, spawnX, top + 0.05D, spawnZ, kind, colour, strength));
        }
    }

    /** Dusty ground in 1.7.10: sand, red sand, hardened and stained clay, sandstone, coarse dirt. */
    private static boolean isDusty(Block block, int meta) {
        return block == Blocks.sand || block == Blocks.hardened_clay || block == Blocks.stained_hardened_clay
                || block == Blocks.sandstone || (block == Blocks.dirt && meta == 1);
    }

    /** Under the cloud, below its base, in a column where neither rain nor snow falls. */
    private static boolean dryStorm(World world, int x, int y, int z) {
        if (y >= RainCloud.minY() || x < RainCloud.minX() || x >= RainCloud.maxX() || z < RainCloud.minZ()
                || z >= RainCloud.maxZ()) {
            return false;
        }
        Precipitation type = Precipitation.at(world, x, z);
        return type != Precipitation.RAIN && type != Precipitation.SNOW;
    }

    /** One blown dust sheet or mote. */
    private static final class Dust extends EntityFX {

        private final Kind kind;
        private final float strength;
        /** Ticks left once a wall stopped this particle, -1 while it flies freely. */
        private int blocked = -1;

        Dust(World world, double x, double y, double z, Kind kind, int colour, float strength) {
            super(world, x, y, z);
            this.kind = kind;
            this.strength = strength;
            if (kind == Kind.DUST) {
                setParticleIcon(dustIcon);
            } else {
                // Vanilla's smallest generic puff: a dot of about one block pixel at this scale.
                setParticleTextureIndex(0);
            }
            particleRed = ((colour >> 16) & 255) / 255.0F;
            particleGreen = ((colour >> 8) & 255) / 255.0F;
            particleBlue = (colour & 255) / 255.0F;
            particleGravity = kind.gravity;
            particleScale = kind.scale * (0.85F + 0.3F * rand.nextFloat());
            particleMaxAge = kind.minAge + rand.nextInt(kind.ageSpread);
            particleAlpha = 0.0F;
            float share = kind.wind * (0.6F + 0.4F * rand.nextFloat());
            motionX = Wind.dirX * Wind.speed * share / 20.0F;
            motionZ = Wind.dirZ * Wind.speed * share / 20.0F;
            motionY = 0.1D * Math.min(strength, 2.0F);
            // Blown over single-block steps instead of stopping at them.
            stepHeight = 1.0F;
        }

        /** Dust sheets on the block atlas (layer 1, like block-break particles), motes on vanilla's particles.png. */
        @Override
        public int getFXLayer() {
            return kind == Kind.DUST ? 1 : 0;
        }

        @Override
        public void onUpdate() {
            prevPosX = posX;
            prevPosY = posY;
            prevPosZ = posZ;
            if (particleAge++ >= particleMaxAge) {
                setDead();
            }
            motionY -= 0.04D * particleGravity;
            moveEntity(motionX, motionY, motionZ);
            // Vanilla's collision zeroes the motion against a wall: such particles would pile up there as standing
            // clouds and hopping fountains, so they fade out quickly instead.
            if (isCollidedHorizontally && blocked < 0) {
                blocked = BLOCKED_FADE;
            }
            // The wind keeps pushing, blocks per tick.
            motionX += (Wind.dirX * Wind.speed * kind.wind / 20.0D - motionX) * 0.15D;
            motionZ += (Wind.dirZ * Wind.speed * kind.wind / 20.0D - motionZ) * 0.15D;
            motionY *= 0.98D;
            if (onGround) {
                // Motes skip along the ground; dust sheets settle and keep floating (their height is drawn).
                motionY = kind == Kind.MOTE ? 0.1D * Math.min(strength, 2.0F) : 0.01D;
            }
            float fadeIn = Math.min(1.0F, particleAge / (float) FADE);
            float fadeOut = Math.min(1.0F, (particleMaxAge - particleAge) / (float) FADE);
            particleAlpha = Math.max(0.0F, Math.min(fadeIn, fadeOut));
            if (blocked >= 0) {
                particleAlpha *= blocked / (float) BLOCKED_FADE;
                if (blocked-- == 0) {
                    setDead();
                }
            }
        }

        /** Dust sheets float about 1.5 blocks up, bobbing with sin(age / 20) like Pretty Rain's. */
        @Override
        public void renderParticle(
                Tessellator tessellator, float partialTicks, float rotX, float rotXZ, float rotZ, float rotYZ,
                float rotXY) {
            if (kind != Kind.DUST) {
                super.renderParticle(tessellator, partialTicks, rotX, rotXZ, rotZ, rotYZ, rotXY);
                return;
            }
            double lift = MathHelper.sin((particleAge - 1 + partialTicks) / 20.0F) + 1.5D;
            prevPosY += lift;
            posY += lift;
            super.renderParticle(tessellator, partialTicks, rotX, rotXZ, rotZ, rotYZ, rotXY);
            prevPosY -= lift;
            posY -= lift;
        }
    }
}
