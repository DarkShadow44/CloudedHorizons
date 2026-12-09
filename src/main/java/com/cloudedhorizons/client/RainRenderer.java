package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.BlockBreakable;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.client.IRenderHandler;
import net.minecraftforge.client.event.EntityViewRenderEvent;
import net.minecraftforge.event.world.WorldEvent;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

import com.gtnewhorizons.angelica.api.glstate.GLState;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * Shader rain below the {@link RainCloud}, installed as the world provider's weather renderer so it replaces vanilla
 * rain and snow (Angelica hands custom weather renderers back to vanilla, which calls them).
 * <ul>
 * <li>Drops: one instanced quad each, no per-drop CPU work. Every drop has a fixed random position in a box around the
 * camera that wraps in world space, so drops stay put when the camera moves. Each is drawn as a motion-blurred streak,
 * at least {@code MIN_PIXELS} wide with its opacity scaled down to match, so distant drops do not flicker.</li>
 * <li>Layers: fine field rain and a denser foreground volume fade into each other. Short, tapered exposures,
 * shared wind gusts, and occasional softly defocused close drops provide scale and motion.</li>
 * <li>Distant rain and haze ({@code rain_screen}): one fullscreen pass over a copy of the scene depth, drawn
 * before the drops. Streak layers on cylinders at 28..104 blocks give the rain its mass beyond the particles, and
 * a thin storm veil under the cloud (extinction {@link #HAZE_MAX} x intensity^1.5) builds up into visible curtains
 * over the long paths seen from outside.
 * It also runs when the camera is far from the column.</li>
 * <li>Splashes: small broken impact crowns with five ballistic beads, each reappearing at a new spot every cycle.</li>
 * <li>Occlusion: a {@link #MAP_SIZE}^2 texture of precipitation heights around the camera; rain stops at roofs and
 * splashes land on them. Rain is also clipped to the cloud's footprint and base.</li>
 * <li>Shading: a drop shows a wide-angle view of its surroundings, so it takes the fog colour and reads bright
 * against dark ground but fades against the sky. Drops a few pixels wide also refract a mirrored image of the scene
 * behind them, from a copy of the screen made before the rain is drawn. No constant emission at night.</li>
 * </ul>
 */
public final class RainRenderer extends IRenderHandler {

    public static final RainRenderer INSTANCE = new RainRenderer();

    /** Temporary preview switch for isolating the wind spray. */
    private static final boolean GUSTS_ONLY = false;
    /** Preview switch: streaks only from the sandbox's near shells, no particle drops or distant streak layers. */
    private static final boolean SANDBOX_STREAKS = true;

    /** Maximum populations at intensity 1; lighter rain submits proportionately fewer instances. */
    private static final int DROPS = 262144;
    private static final int NEAR_DROPS = 8192;
    private static final float NEAR_SIZE = 24.0F;
    /** Size of the wrapping rain volume around the camera, in blocks. */
    private static final float RAIN_SIZE_XZ = 80.0F;
    private static final float RAIN_SIZE_Y = 64.0F;
    private static final int SPLASHES = 12288;
    /**
     * Snowflakes at intensity 1 in a {@link #SNOW_SIZE_XZ} x {@link #SNOW_SIZE_Y} box around the camera; they only
     * show in snow columns (snow.vsh). The box must divide {@link #DRIFT_PERIOD}. 2 x 32768 / 0.375: the earlier
     * full amount came at intensity 0.5 (user: 1.0 looked right for 0.5), then doubled (user).
     */
    private static final int FLAKES = 174762;
    private static final float SNOW_SIZE_XZ = 48.0F;
    private static final float SNOW_SIZE_Y = 32.0F;
    private static final float SNOW_OPACITY = 0.8F;
    /**
     * Snow is carried by the wind times SNOW_WIND (user: 30 % weaker than the air) times {@link #blizzard}. Accumulated
     * in {@link #snowDriftX}/{@link #snowDriftZ} so intensity changes do not make the flakes jump.
     */
    private static final float SNOW_WIND = 0.7F;
    /** Ground crown plus five airborne beads, six vertices each. */
    private static final int SPLASH_VERTICES = 36;
    /** Must divide {@link #RAIN_SIZE_XZ}: both wrap against the same camera offset. */
    private static final float SPLASH_SIZE = 40.0F;
    /** A common multiple of every tile the wind drift moves through: the drop boxes (24, 80) and haze (1024). */
    private static final double DRIFT_PERIOD = 15360.0D;
    private static final float SPLASH_OPACITY = 0.85F;


    /** Match the two volumes' opacity per unit volume across their complementary distance fades. */
    private static final float NEAR_DENSITY_SCALE = (DROPS / (RAIN_SIZE_XZ * RAIN_SIZE_XZ * RAIN_SIZE_Y))
            / (NEAR_DROPS / (NEAR_SIZE * NEAR_SIZE * NEAR_SIZE));

    /**
     * Storm veil extinction per block at intensity 1, seen from outside: about 60 blocks of visibility, a dark wall
     * over the long paths through the storm. Under a cloud rain_screen.fsh scales it down (VEIL_INSIDE).
     */
    private static final float HAZE_MAX = 0.05F;
    /**
     * Share of the way the fog colour moves to the storm veil's colour under a cloud, scaled by the storm mask at the
     * camera and the rain intensity; at 1 the distance fog matches the veil hanging in front of it.
     */
    private static final float FOG_DARKENING = 1.0F;
    /** The same for the sky colour (sky dome, and the fog's blend towards the sky). */
    private static final float SKY_DARKENING = 1.0F;
    /**
     * Share of the sun brightness (the lightmap's sky light, so blocks and entities) taken away under a cloud, by the
     * storm mask at the camera and the rain intensity. 0.53 = 1 - (11/16)^2, vanilla's rain and thunder at full
     * strength together.
     */
    private static final float LIGHT_DARKENING = 0.53F;
    /**
     * Terrain fog start under a cloud: vanilla's (0.75 of the fog end) x (1 - FOG_PULL x cover), so at most half as
     * far at rain 1, linear in the rain intensity; the end stays. Cover is the share of a {@link #FOG_EDGE} x 2
     * square around the camera under the cloud, so on the cloud's edge it counts half and it falls off linearly
     * across the edge.
     */
    private static final float FOG_PULL = 0.5F;
    private static final double FOG_EDGE = 32.0D;
    private static final float VANILLA_FOG_START = 0.75F;
    /** Tile of the haze density field in blocks; must match HAZE_PERIOD in rain_screen.fsh. */
    private static final double HAZE_PERIOD = 1024.0D;
    private static final float LAYER_OPACITY = 0.9F;

    /**
     * Rain tint after Pretty Rain (MIT, explicit inspiration, see Sources.md): the biome's water colour mixed half and
     * half with the biome's fog colour. 1.7.10 has neither, so the modern defaults stand in, with the water colour
     * multiplied by the biome's water colour multiplier (e.g. greener in swamps).
     */
    private static final int WATER_COLOUR = 0x3F76E4;
    private static final int BIOME_FOG_COLOUR = 0xC0D8FF;
    private static final float TINT_MIX = 0.5F;
    /** Texture unit for the per-column rain tint, which shares the height map's area. */
    private static final int TINT_UNIT = 4;
    /**
     * Texture unit for the per-column {@link Precipitation} weights (R rain, G snow, B sand; 0 or 255), on the height
     * map's area. Linear filtering blends them over one block at biome borders.
     */
    private static final int PRECIPITATION_UNIT = 5;
    /**
     * Storm mask for the storm veil, which reaches far beyond the height map: {@link #STORM_MAP_SIZE}^2 cells of
     * {@link #STORM_CELL} blocks (4096 blocks, so the veil also shows from far outside the storm) with the cloud
     * coverage (the placeholder box's footprint, later the cloud shadow) in alpha, box-blurred twice over
     * {@link #STORM_BLUR} cells each way so the curtains fade out over about 64 blocks. The footprint is first shrunk
     * by {@link #STORM_INSET}, so the fade ends at the cloud's edge and the veil never reaches past it. The veil hangs
     * under every cloud, whatever the precipitation below.
     */
    private static final int STORM_UNIT = 6;
    /**
     * Texture unit for the solid heights, on the height map's area: per column the top of the highest full block (see
     * {@link #isFullBlock}) at most {@link #SOLID_SCAN} blocks below the precipitation height, else that depth. The
     * gust spray is cut out below it.
     */
    private static final int SOLID_UNIT = 7;
    private static final int SOLID_SCAN = 16;
    /**
     * Snow wind shadow (snow.vsh), on the height map's area: per column the lowest height falling snow reaches,
     * coming from upwind along its slanted path (average fall {@link #SNOW_FALL} blocks/s, the current snow wind).
     * Like a sun shadow map: the most of H(p - d x dir) - d x fall / wind over the columns d blocks upwind, at most
     * {@link #SHADOW_REACH}. Flakes below it are hidden, so none pass through blocks or show in the lee of walls.
     */
    private static final int SNOW_SHADOW_UNIT = 9;
    private static final float SNOW_FALL = 1.5F;
    private static final int SHADOW_REACH = 64;
    /**
     * Snow reach (snow.vsh): where the wind shadow says sheltered (under roofs, in the lee), snow may still blow in
     * from the side. A REACH_XZ x REACH_Y x REACH_XZ grid around the camera marks such air blocks that the snow's
     * slanted path reaches from above the wind shadow without crossing a solid block (one that blocks movement),
     * traced back in REACH_STEP steps for at most REACH_STEPS. Stored as REACH_Y slices of REACH_XZ^2 tiled
     * REACH_TILES across a 2D texture (a 3D texture would trip Angelica's per-unit binding cache), on
     * {@link #SNOW_REACH_UNIT}.
     */
    private static final int SNOW_REACH_UNIT = 10;
    private static final int REACH_XZ = 48;
    private static final int REACH_Y = 32;
    private static final int REACH_TILES = 8;
    private static final float REACH_STEP = 0.5F;
    private static final int REACH_STEPS = 96;
    /** The grid is rebuilt when the camera moves this far from its centre. */
    private static final int REACH_REBUILD_DISTANCE = 8;
    private static final int STORM_MAP_SIZE = 256;
    private static final int STORM_CELL = 16;
    private static final int STORM_BLUR = 2;
    /** Reach of the two blurs plus one cell for the linear filtering, in blocks. */
    private static final int STORM_INSET = (2 * STORM_BLUR + 1) * STORM_CELL;
    private static final int STORM_REBUILD_DISTANCE = 512;
    private static final int STORM_REBUILD_TICKS = 100;
    private static final float[] STORM_COVERAGE = new float[STORM_MAP_SIZE * STORM_MAP_SIZE];
    private static final float[] STORM_BLURRED = new float[STORM_MAP_SIZE * STORM_MAP_SIZE];

    /** The height map is centred on the camera and must cover the rain volume while the camera moves. */
    private static final int MAP_SIZE = 128;
    private static final int MAP_REBUILD_DISTANCE = 16;
    private static final int MAP_REBUILD_TICKS = 20;

    private static boolean failed;
    private static int dropProgram;
    private static int splashProgram;
    private static int screenProgram;
    private static int sprayProgram;
    private static int snowProgram;
    private static int vao;
    private static int heightTexture;
    private static int solidTexture;
    private static int snowShadowTexture;
    private static long snowShadowTime = Long.MIN_VALUE;
    private static float snowShadowWindX = Float.NaN;
    private static float snowShadowWindZ = Float.NaN;
    private static int snowReachTexture;
    private static int reachOriginX;
    private static int reachOriginY;
    private static int reachOriginZ;
    private static boolean reachValid;
    private static final boolean[] REACH_SOLID = new boolean[REACH_XZ * REACH_Y * REACH_XZ];
    private static int mapOriginX;
    private static int mapOriginZ;
    private static long mapTime = Long.MIN_VALUE;
    private static World mapWorld;
    private static int tintTexture;
    private static int precipitationTexture;
    private static int stormTexture;
    private static int stormOriginX;
    private static int stormOriginZ;
    private static long stormTime = Long.MIN_VALUE;
    private static World stormWorld;
    /** Fall distance in seconds at the shaders' base speeds; see {@link #advanceMotion}. */
    private static double fallPhase;
    /** Horizontal distance the wind has carried the rain, in blocks, wrapped at {@link #DRIFT_PERIOD}. */
    private static double driftX;
    private static double driftZ;
    /** Horizontal distance the wind has carried the snow, in blocks, wrapped at {@link #DRIFT_PERIOD}. */
    private static double snowDriftX;
    private static double snowDriftZ;
    /** Start of a running /clouds ramp in System.nanoTime, Long.MIN_VALUE when none runs. */
    private static long rampStart = Long.MIN_VALUE;
    private static double rampSeconds;
    private static double lastMotionTime = Double.NaN;

    /** Uploaded as bytes: Angelica's redirected glTexSubImage2D has no FloatBuffer overload. */
    private static final ByteBuffer HEIGHT_BYTES = GLAllocation.createDirectByteBuffer(MAP_SIZE * MAP_SIZE * 4);
    private static final FloatBuffer HEIGHTS = HEIGHT_BYTES.asFloatBuffer();
    private static final ByteBuffer SOLID_BYTES = GLAllocation.createDirectByteBuffer(MAP_SIZE * MAP_SIZE * 4);
    private static final FloatBuffer SOLIDS = SOLID_BYTES.asFloatBuffer();
    private static final ByteBuffer SNOW_SHADOW_BYTES = GLAllocation.createDirectByteBuffer(MAP_SIZE * MAP_SIZE * 4);
    private static final FloatBuffer SNOW_SHADOW = SNOW_SHADOW_BYTES.asFloatBuffer();
    private static final ByteBuffer SNOW_REACH = GLAllocation.createDirectByteBuffer(REACH_XZ * REACH_Y * REACH_XZ);
    private static final ByteBuffer TINTS = GLAllocation.createDirectByteBuffer(MAP_SIZE * MAP_SIZE * 4);
    private static final ByteBuffer PRECIPITATIONS = GLAllocation.createDirectByteBuffer(MAP_SIZE * MAP_SIZE * 4);
    private static final ByteBuffer STORM_BYTES = GLAllocation
            .createDirectByteBuffer(STORM_MAP_SIZE * STORM_MAP_SIZE * 4);
    private static final FloatBuffer VIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);
    private static final IntBuffer VIEWPORT = GLAllocation.createDirectIntBuffer(16);
    private static final FloatBuffer FOG = GLAllocation.createDirectFloatBuffer(4);

    /** Texture unit for the screen copy; unit 1 is Minecraft's lightmap. */
    private static final int SCENE_UNIT = 2;
    private static int sceneTexture;
    private static int sceneWidth;
    private static int sceneHeight;
    /** Texture unit for the depth copy used by the fullscreen pass. */
    private static final int DEPTH_UNIT = 3;
    private static int depthTexture;
    private static int depthWidth;
    private static int depthHeight;

    private static final Random SOUND_RANDOM = new Random();
    private static int rainSoundCounter;

    private RainRenderer() {}

    public static double getIntensity() {
        return Config.rainIntensity;
    }

    public static double getWindSpeed() {
        return Config.windSpeed;
    }

    public static void setWindSpeed(double wind) {
        if (Double.isNaN(wind) || Double.isInfinite(wind)) {
            return;
        }
        rampStart = Long.MIN_VALUE;
        Config.windSpeed = Math.max(0.0D, Math.min(Config.MAX_WEATHER, wind));
        Config.saveRain();
    }

    public static double getWindDirection() {
        return Config.windDirection;
    }

    public static void setWindDirection(double degrees) {
        if (Double.isNaN(degrees) || Double.isInfinite(degrees)) {
            return;
        }
        Config.windDirection = ((degrees % 360.0D) + 360.0D) % 360.0D;
        Config.saveRain();
    }

    public static void setIntensity(double intensity) {
        if (Double.isNaN(intensity) || Double.isInfinite(intensity)) {
            return;
        }
        rampStart = Long.MIN_VALUE;
        Config.rainIntensity = Math.max(0.0D, Math.min(Config.MAX_WEATHER, intensity));
        Config.saveRain();
    }

    /** /clouds ramp: sets rain and wind to 0 and lets both creep up to 1 over the given real-time seconds. */
    public static void startRamp(double seconds) {
        rampSeconds = Math.max(1.0D, seconds);
        rampStart = System.nanoTime();
        Config.rainIntensity = 0.0D;
        Config.windSpeed = 0.0D;
    }

    /** Advances a running ramp; the config is written once at the end, not every frame. */
    private static void advanceRamp() {
        if (rampStart == Long.MIN_VALUE) {
            return;
        }
        double t = Math.min(1.0D, (System.nanoTime() - rampStart) / 1.0e9D / rampSeconds);
        Config.rainIntensity = t;
        Config.windSpeed = t;
        if (t >= 1.0D) {
            rampStart = Long.MIN_VALUE;
            Config.saveRain();
        }
    }

    /**
     * The sound half of vanilla's {@code EntityRenderer.addRainParticles}, which MixinEntityRenderer cancels (its
     * particles are replaced by splash.vsh). Called every client tick. Same sampling and volumes as vanilla, but the
     * world's rain strength is replaced by the rain intensity, and only columns under the cloud count.
     */
    public static void playRainSound(Minecraft mc) {
        float intensity = (float) Config.rainIntensity;
        if (!Config.enabled || intensity <= 0.0F) {
            return;
        }
        EntityLivingBase view = mc.renderViewEntity;
        WorldClient world = mc.theWorld;
        // A gust over the player drives the rain at them: extra, louder, lower rain sound while it passes.
        float gust = Gusts.atCamera;
        if (gust > 0.15F && SOUND_RANDOM.nextFloat() < gust
                && Precipitation.at(world, MathHelper.floor_double(view.posX), MathHelper.floor_double(view.posZ))
                        == Precipitation.RAIN) {
            world.playSound(
                    view.posX,
                    view.posY,
                    view.posZ,
                    "ambient.weather.rain",
                    0.25F + 0.5F * gust,
                    0.7F + 0.2F * SOUND_RANDOM.nextFloat(),
                    false);
        }
        if (GUSTS_ONLY) {
            return;
        }
        int x = MathHelper.floor_double(view.posX);
        int y = MathHelper.floor_double(view.posY);
        int z = MathHelper.floor_double(view.posZ);
        int attempts = (int) (100.0F * intensity * intensity);
        int hits = 0;
        double soundX = 0.0D;
        double soundY = 0.0D;
        double soundZ = 0.0D;
        for (int i = 0; i < attempts; i++) {
            int columnX = x + SOUND_RANDOM.nextInt(10) - SOUND_RANDOM.nextInt(10);
            int columnZ = z + SOUND_RANDOM.nextInt(10) - SOUND_RANDOM.nextInt(10);
            int top = world.getPrecipitationHeight(columnX, columnZ);
            if (top > y + 10 || top < y - 10 || top >= RainCloud.minY()
                    || columnX < RainCloud.minX() || columnX >= RainCloud.maxX()
                    || columnZ < RainCloud.minZ() || columnZ >= RainCloud.maxZ()) {
                continue;
            }
            Block block = world.getBlock(columnX, top - 1, columnZ);
            if (block.getMaterial() == Material.air
                    || Precipitation.at(world, columnX, columnZ) != Precipitation.RAIN) {
                continue;
            }
            hits++;
            if (SOUND_RANDOM.nextInt(hits) == 0) {
                soundX = columnX + SOUND_RANDOM.nextFloat();
                soundY = top + 0.1F - block.getBlockBoundsMinY();
                soundZ = columnZ + SOUND_RANDOM.nextFloat();
            }
        }
        if (hits > 0 && SOUND_RANDOM.nextInt(3) < rainSoundCounter++) {
            rainSoundCounter = 0;
            // Quieter and lower when the sound comes from a roof above the player.
            if (soundY > view.posY + 1.0D && world.getPrecipitationHeight(x, z) > y) {
                world.playSound(soundX, soundY, soundZ, "ambient.weather.rain", 0.1F, 0.5F, false);
            } else {
                world.playSound(soundX, soundY, soundZ, "ambient.weather.rain", 0.2F, 1.0F, false);
            }
        }
    }

    /**
     * Blizzard: the snow's wind drift and eddies at half strength, doubled back to full by the intensity
     * (0.5 + 0.5 x intensity).
     */
    private static float blizzard(float intensity) {
        return 0.5F + 0.5F * intensity;
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        World world = event.world;
        if (Config.enabled && world.isRemote && world.provider.isSurfaceWorld()) {
            world.provider.setWeatherRenderer(this);
        }
    }

    /**
     * Under a cloud the fog takes the storm veil's colour, fading in with the storm mask at the camera; otherwise
     * the distance fog stays bright behind the grey veil. The mask is the one from the last rendered frame.
     */
    @SubscribeEvent
    public void onFogColours(EntityViewRenderEvent.FogColors event) {
        World world = event.entity.worldObj;
        if (!Config.enabled || world != stormWorld || world.provider.getWeatherRenderer() != this) {
            return;
        }
        float partialTicks = (float) event.renderPartialTicks;
        double camX = event.entity.lastTickPosX + (event.entity.posX - event.entity.lastTickPosX) * partialTicks;
        double camZ = event.entity.lastTickPosZ + (event.entity.posZ - event.entity.lastTickPosZ) * partialTicks;
        // Full at rain 1; above that (up to Config.MAX_WEATHER) it stays full.
        float storm = Math.min(1.0F, FOG_DARKENING * stormMaskAt(camX, camZ) * (float) Config.rainIntensity);
        if (storm <= 0.0F) {
            return;
        }
        Vec3 veil = RainCloud.baseColour(world, partialTicks);
        event.red += ((float) veil.xCoord - event.red) * storm;
        event.green += ((float) veil.yCoord - event.green) * storm;
        event.blue += ((float) veil.zCoord - event.blue) * storm;
    }

    /**
     * Vanilla's fog colour (EntityRenderer.updateFogColor) without the parts that depend on the view: no sunrise
     * colour when looking towards the sun, which turned the rain red, and none of our storm darkening (also not the
     * sky's: getSkyColorBody, not getSkyColor). Keeps the sky
     * blend by render distance and the rain and thunder darkening.
     */
    private static Vec3 rainFogColour(World world, Minecraft mc, float partialTicks) {
        float skyShare = 0.25F + 0.75F * mc.gameSettings.renderDistanceChunks / 16.0F;
        skyShare = 1.0F - (float) Math.pow(skyShare, 0.25D);
        Vec3 sky = world.getSkyColorBody(mc.renderViewEntity, partialTicks);
        Vec3 fog = world.getFogColor(partialTicks);
        float r = (float) (fog.xCoord + (sky.xCoord - fog.xCoord) * skyShare);
        float g = (float) (fog.yCoord + (sky.yCoord - fog.yCoord) * skyShare);
        float b = (float) (fog.zCoord + (sky.zCoord - fog.zCoord) * skyShare);
        float rain = world.getRainStrength(partialTicks);
        if (rain > 0.0F) {
            r *= 1.0F - rain * 0.5F;
            g *= 1.0F - rain * 0.5F;
            b *= 1.0F - rain * 0.4F;
        }
        float thunder = world.getWeightedThunderStrength(partialTicks);
        if (thunder > 0.0F) {
            r *= 1.0F - thunder * 0.5F;
            g *= 1.0F - thunder * 0.5F;
            b *= 1.0F - thunder * 0.5F;
        }
        return Vec3.createVectorHelper(r, g, b);
    }

    /**
     * Under a cloud the sky takes the storm veil's colour too, by {@link #SKY_DARKENING} x the storm mask at the
     * camera; called by MixinWorld on client worlds.
     */
    public static Vec3 darkenSky(World world, Entity camera, float partialTicks, Vec3 sky) {
        if (!Config.enabled || camera == null || world != stormWorld
                || world.provider.getWeatherRenderer() != INSTANCE) {
            return sky;
        }
        double camX = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTicks;
        double camZ = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTicks;
        float storm = Math.min(1.0F, SKY_DARKENING * stormMaskAt(camX, camZ) * (float) Config.rainIntensity);
        if (storm <= 0.0F) {
            return sky;
        }
        Vec3 veil = RainCloud.baseColour(world, partialTicks);
        return Vec3.createVectorHelper(
                sky.xCoord + (veil.xCoord - sky.xCoord) * storm,
                sky.yCoord + (veil.yCoord - sky.yCoord) * storm,
                sky.zCoord + (veil.zCoord - sky.zCoord) * storm);
    }

    /**
     * Darker light under a cloud: scales the sun part of World.getSunBrightness (vanilla's f x 0.8 + 0.2) by
     * 1 - {@link #LIGHT_DARKENING} x the storm mask at the view entity; called by MixinWorld on client worlds.
     */
    public static float darkenSunBrightness(World world, float brightness) {
        Entity camera = Minecraft.getMinecraft().renderViewEntity;
        if (!Config.enabled || camera == null || world != stormWorld
                || world.provider.getWeatherRenderer() != INSTANCE) {
            return brightness;
        }
        float storm = Math.min(
                LIGHT_DARKENING,
                LIGHT_DARKENING * stormMaskAt(camera.posX, camera.posZ) * (float) Config.rainIntensity);
        return 0.2F + (brightness - 0.2F) * (1.0F - storm);
    }

    /** Pulls the terrain fog's start in under a cloud; the sky pass (fogMode below 0) keeps vanilla's fog. */
    @SubscribeEvent
    public void onRenderFog(EntityViewRenderEvent.RenderFogEvent event) {
        World world = event.entity.worldObj;
        if (event.fogMode < 0 || !Config.enabled || world.provider.getWeatherRenderer() != this) {
            return;
        }
        float partialTicks = (float) event.renderPartialTicks;
        double camX = event.entity.lastTickPosX + (event.entity.posX - event.entity.lastTickPosX) * partialTicks;
        double camZ = event.entity.lastTickPosZ + (event.entity.posZ - event.entity.lastTickPosZ) * partialTicks;
        float cover = Math.min(1.0F, cloudCoverAround(camX, camZ) * (float) Config.rainIntensity);
        if (cover <= 0.0F) {
            return;
        }
        GL11.glFogf(GL11.GL_FOG_START, event.farPlaneDistance * VANILLA_FOG_START * (1.0F - FOG_PULL * cover));
    }

    /**
     * Share of the {@link #FOG_EDGE} x 2 square around X/Z under the cloud's footprint: 0.5 on a straight edge, linear
     * across it. Uses the placeholder box; with several clouds this becomes the unblurred coverage.
     */
    private static float cloudCoverAround(double x, double z) {
        double size = 2.0D * FOG_EDGE;
        double coverX = Math.min(x + FOG_EDGE, RainCloud.maxX()) - Math.max(x - FOG_EDGE, RainCloud.minX());
        double coverZ = Math.min(z + FOG_EDGE, RainCloud.maxZ()) - Math.max(z - FOG_EDGE, RainCloud.minZ());
        coverX = Math.max(0.0D, coverX) / size;
        coverZ = Math.max(0.0D, coverZ) / size;
        return (float) (coverX * coverZ);
    }

    /** The storm mask at a world X/Z, bilinear like the texture, 0 outside it. */
    private static float stormMaskAt(double x, double z) {
        double fx = (x - stormOriginX) / STORM_CELL - 0.5D;
        double fz = (z - stormOriginZ) / STORM_CELL - 0.5D;
        int ix = MathHelper.floor_double(fx);
        int iz = MathHelper.floor_double(fz);
        if (ix < 0 || iz < 0 || ix + 1 >= STORM_MAP_SIZE || iz + 1 >= STORM_MAP_SIZE) {
            return 0.0F;
        }
        float tx = (float) (fx - ix);
        float tz = (float) (fz - iz);
        int i = iz * STORM_MAP_SIZE + ix;
        float near = STORM_COVERAGE[i] + (STORM_COVERAGE[i + 1] - STORM_COVERAGE[i]) * tx;
        float far = STORM_COVERAGE[i + STORM_MAP_SIZE]
                + (STORM_COVERAGE[i + STORM_MAP_SIZE + 1] - STORM_COVERAGE[i + STORM_MAP_SIZE]) * tx;
        return near + (far - near) * tz;
    }

    @Override
    public void render(float partialTicks, WorldClient world, Minecraft mc) {
        advanceRamp();
        float intensity = (float) Config.rainIntensity;
        if (!Config.enabled) {
            return;
        }
        EntityLivingBase view = mc.renderViewEntity;
        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * partialTicks;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * partialTicks;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partialTicks;
        // The plants sway in the wind also without rain.
        Wind.update(world, partialTicks, camX, camZ, intensity);
        // Gusts move on every frame; new ones only start under the cloud, and not while the camera is under a roof.
        boolean underCloud = camX >= RainCloud.minX() && camX <= RainCloud.maxX() && camZ >= RainCloud.minZ()
                && camZ <= RainCloud.maxZ() && camY < RainCloud.minY();
        boolean sheltered = world.getPrecipitationHeight(MathHelper.floor_double(camX), MathHelper.floor_double(camZ))
                > camY;
        // For now gusts only come with rain.
        boolean cameraRain = Precipitation.at(world, MathHelper.floor_double(camX), MathHelper.floor_double(camZ))
                == Precipitation.RAIN;
        Gusts.update(world, partialTicks, camX, camY, camZ, underCloud && !sheltered && cameraRain);
        if (failed || intensity <= 0.0F) {
            return;
        }
        // 0.1 submits 5.5% of the maximum population, 0.5 (steady rain) 37.5%, 1 (extreme storm) all of it.
        // Stable instance IDs retain their trajectories as the amount changes. The final partial instance fades in.
        float population = intensity * (0.5F + 0.5F * intensity);
        float dropOpacity = 0.7F + 0.3F * intensity;
        float haze = HAZE_MAX * intensity * (float) Math.sqrt(intensity);
        // Drops only where their volume reaches below the cloud; haze and distant layers always (curtains).
        double reach = RAIN_SIZE_XZ / 2.0D;
        boolean nearRain = camX >= RainCloud.minX() - reach && camX <= RainCloud.maxX() + reach
                && camZ >= RainCloud.minZ() - reach && camZ <= RainCloud.maxZ() + reach
                && camY - RAIN_SIZE_Y / 2.0D <= RainCloud.minY();
        if (dropProgram == 0) {
            try {
                initialize();
            } catch (RuntimeException e) {
                failed = true;
                CloudedHorizons.LOG.error("Rain initialisation failed, rain disabled", e);
                return;
            }
        }

        int blockX = MathHelper.floor_double(camX);
        int blockY = MathHelper.floor_double(camY);
        int blockZ = MathHelper.floor_double(camZ);
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, VIEW);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        // Wrapped in ticks so the seconds stay precise in float; the rain jumps once an hour.
        float time = (float) ((world.getTotalWorldTime() % 72000L + partialTicks) / 20.0D);
        // Heavier rain has bigger drops, which fall faster and splash bigger.
        float speedScale = 0.45F + 0.75F * intensity;
        float splashScale = 0.8F * (0.6F + 0.7F * intensity);
        advanceMotion(
                world,
                partialTicks,
                speedScale,
                Wind.dirX * Wind.speed,
                Wind.dirZ * Wind.speed,
                SNOW_WIND * blizzard(intensity));
        float fall = (float) fallPhase;
        // Rain is lit by the sky: darker at night and in bad weather.
        // Undarkened like the rain colour: getSunBrightnessBody skips MixinWorld's storm darkening.
        float light = Math.max(0.15F, Math.min(1.0F, world.getSunBrightnessBody(partialTicks)));
        int cameraTint = tint(world.getBiomeGenForCoords(blockX, blockZ));

        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, 0);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + SCENE_UNIT);
        int previousSceneTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousSceneSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, SCENE_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + DEPTH_UNIT);
        int previousDepthTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousDepthSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, DEPTH_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + TINT_UNIT);
        int previousTintTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousTintSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, TINT_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + PRECIPITATION_UNIT);
        int previousPrecipitationTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousPrecipitationSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, PRECIPITATION_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + STORM_UNIT);
        int previousStormTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousStormSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, STORM_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + SOLID_UNIT);
        int previousSolidTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousSolidSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, SOLID_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_SHADOW_UNIT);
        int previousShadowTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousShadowSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, SNOW_SHADOW_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_REACH_UNIT);
        int previousReachTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousReachSampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, SNOW_REACH_UNIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int blendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int blendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int blendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int blendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int blendEquationRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        int blendEquationAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);

        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + DEPTH_UNIT);
            GL33.glBindSampler(DEPTH_UNIT, 0);
            copyDepth(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL33.glBindSampler(0, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + TINT_UNIT);
            GL33.glBindSampler(TINT_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tintTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + PRECIPITATION_UNIT);
            GL33.glBindSampler(PRECIPITATION_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, precipitationTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + STORM_UNIT);
            GL33.glBindSampler(STORM_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, stormTexture);
            updateStormMask(world, blockX, blockZ);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SOLID_UNIT);
            GL33.glBindSampler(SOLID_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, solidTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, heightTexture);
            updateHeights(world, blockX, blockZ);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_SHADOW_UNIT);
            GL33.glBindSampler(SNOW_SHADOW_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, snowShadowTexture);
            float snowWind = Wind.speed * SNOW_WIND * blizzard(intensity);
            boolean shadowChanged = updateSnowShadow(Wind.dirX * snowWind, Wind.dirZ * snowWind);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_REACH_UNIT);
            GL33.glBindSampler(SNOW_REACH_UNIT, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, snowReachTexture);
            updateSnowReach(world, blockX, blockY, blockZ, Wind.dirX * snowWind, Wind.dirZ * snowWind, shadowChanged);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);

            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
            GL11.glDisable(GL11.GL_CULL_FACE);
            // The fixed-function alpha test would still drop the faint distant drops.
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL30.glBindVertexArray(vao);

            // A drop refracts and reflects light from all around it, which averages out to about the fog colour.
            Vec3 fog = rainFogColour(world, mc, partialTicks);
            float r = (float) fog.xCoord;
            float g = (float) fog.yCoord;
            float b = (float) fog.zCoord;

            // Haze and distant streak layers: premultiplied, tested against the depth copy in the shader.
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL14.glBlendFuncSeparate(
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL20.glUseProgram(screenProgram);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(screenProgram, "uProj"), false, PROJECTION);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(screenProgram, "uView"), false, VIEW);
            GL20.glUniform1i(GL20.glGetUniformLocation(screenProgram, "uDepth"), DEPTH_UNIT);
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(screenProgram, "uViewportOrigin"), VIEWPORT.get(0), VIEWPORT.get(1));
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(screenProgram, "uViewport"), VIEWPORT.get(2), VIEWPORT.get(3));
            GL20.glUniform3f(GL20.glGetUniformLocation(screenProgram, "uColour"), r, g, b);
            // Seen from outside the veil is cloud coloured; under a cloud it takes the (storm-darkened) fog colour,
            // so fogged terrain and the veil behind it match and no lighter silhouettes show.
            Vec3 veil = RainCloud.baseColour(world, partialTicks);
            GLState.getFogColor(FOG);
            float inside = stormMaskAt(camX, camZ);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(screenProgram, "uVeilColour"),
                    (float) veil.xCoord + (FOG.get(0) - (float) veil.xCoord) * inside,
                    (float) veil.yCoord + (FOG.get(1) - (float) veil.yCoord) * inside,
                    (float) veil.zCoord + (FOG.get(2) - (float) veil.zCoord) * inside);
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uFall"), fall);
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uSpeedScale"), speedScale);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(screenProgram, "uRainColour"),
                    light * ((cameraTint >> 16) & 255) / 255.0F,
                    light * ((cameraTint >> 8) & 255) / 255.0F,
                    light * (cameraTint & 255) / 255.0F);
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uIntensity"), intensity);
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uHaze"), GUSTS_ONLY ? 0.0F : haze);
            GL20.glUniform1f(
                    GL20.glGetUniformLocation(screenProgram, "uLayerOpacity"),
                    GUSTS_ONLY || SANDBOX_STREAKS ? 0.0F : LAYER_OPACITY * intensity);
            GL20.glUniform1f(
                    GL20.glGetUniformLocation(screenProgram, "uNearStreaks"), GUSTS_ONLY ? 0.0F : 0.9F * intensity);
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uTime"), Wind.time);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(screenProgram, "uCloudMin"),
                    (float) (RainCloud.minX() - camX),
                    (float) (RainCloud.minY() - camY),
                    (float) (RainCloud.minZ() - camZ));
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(screenProgram, "uCloudMax"),
                    (float) (RainCloud.maxX() - camX),
                    (float) (RainCloud.maxY() - camY),
                    (float) (RainCloud.maxZ() - camZ));
            GL20.glUniform1f(GL20.glGetUniformLocation(screenProgram, "uCamY"), (float) camY);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(screenProgram, "uWorldWrap"),
                    (float) wrap(camX, HAZE_PERIOD),
                    (float) wrap(camZ, HAZE_PERIOD));
            setWindUniforms(screenProgram);
            GL20.glUniform1i(GL20.glGetUniformLocation(screenProgram, "uHeights"), 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(screenProgram, "uPrecipitation"), PRECIPITATION_UNIT);
            GL20.glUniform1i(GL20.glGetUniformLocation(screenProgram, "uStormMask"), STORM_UNIT);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(screenProgram, "uStormOffset"),
                    (float) (camX - stormOriginX),
                    (float) (camZ - stormOriginZ));
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(screenProgram, "uMapOffset"), blockX - mapOriginX, blockZ - mapOriginZ);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(screenProgram, "uCamFrac"),
                    (float) (camX - blockX),
                    (float) (camY - blockY),
                    (float) (camZ - blockZ));
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            // Broken gusts: soft world-space patches, using the same depth and precipitation maps.
            GL20.glUseProgram(sprayProgram);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(sprayProgram, "uProj"), false, PROJECTION);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(sprayProgram, "uView"), false, VIEW);
            GL20.glUniform2f(GL20.glGetUniformLocation(sprayProgram, "uViewport"), VIEWPORT.get(2), VIEWPORT.get(3));
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(sprayProgram, "uViewportOrigin"), VIEWPORT.get(0), VIEWPORT.get(1));
            GL20.glUniform1i(GL20.glGetUniformLocation(sprayProgram, "uDepth"), DEPTH_UNIT);
            GL20.glUniform1i(GL20.glGetUniformLocation(sprayProgram, "uSolidHeights"), SOLID_UNIT);
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(sprayProgram, "uMapOffset"), blockX - mapOriginX, blockZ - mapOriginZ);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(sprayProgram, "uCamFrac"),
                    (float) (camX - blockX), (float) (camY - blockY), (float) (camZ - blockZ));
            GL20.glUniform1f(GL20.glGetUniformLocation(sprayProgram, "uCamY"), (float) camY);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(sprayProgram, "uCloudMin"),
                    (float) (RainCloud.minX() - camX), (float) (RainCloud.minY() - camY),
                    (float) (RainCloud.minZ() - camZ));
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(sprayProgram, "uCloudMax"),
                    (float) (RainCloud.maxX() - camX), (float) (RainCloud.maxY() - camY),
                    (float) (RainCloud.maxZ() - camZ));
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(sprayProgram, "uColour"),
                    light * 181.0F / 255.0F, light * 190.0F / 255.0F, light * 190.0F / 255.0F);
            // The veil starts beyond the particles' reach, so they do not fade with it.
            GL20.glUniform1f(GL20.glGetUniformLocation(sprayProgram, "uHaze"), 0.0F);
            GustSpray.draw(sprayProgram, camX, camY, camZ);

            if (GUSTS_ONLY || !nearRain) {
                return;
            }

            // The drops refract the scene including the haze behind them.
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SCENE_UNIT);
            GL33.glBindSampler(SCENE_UNIT, 0);
            copyScene(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL14.glBlendFuncSeparate(
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);

            for (int program : new int[] { dropProgram, splashProgram, snowProgram }) {
                GL20.glUseProgram(program);
                GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uProj"), false, PROJECTION);
                GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uView"), false, VIEW);
                GL20.glUniform2f(GL20.glGetUniformLocation(program, "uViewport"), VIEWPORT.get(2), VIEWPORT.get(3));
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uTime"), time);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFall"), fall);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSpeedScale"), speedScale);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSplashScale"), splashScale);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uLight"), light);
                GL20.glUniform1i(GL20.glGetUniformLocation(program, "uTints"), TINT_UNIT);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uIntensity"), intensity);
                GL20.glUniform2f(
                        GL20.glGetUniformLocation(program, "uFieldWrap"),
                        (float) wrap(camX, RAIN_SIZE_XZ),
                        (float) wrap(camZ, RAIN_SIZE_XZ));
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(program, "uCamWrap"),
                        (float) wrap(camX, RAIN_SIZE_XZ),
                        (float) wrap(camY, RAIN_SIZE_Y),
                        (float) wrap(camZ, RAIN_SIZE_XZ));
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(program, "uCamFrac"),
                        (float) (camX - blockX),
                        (float) (camY - blockY),
                        (float) (camZ - blockZ));
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uCamY"), (float) camY);
                GL20.glUniform2i(
                        GL20.glGetUniformLocation(program, "uMapOffset"), blockX - mapOriginX, blockZ - mapOriginZ);
                GL20.glUniform1i(GL20.glGetUniformLocation(program, "uHeights"), 0);
                GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPrecipitation"), PRECIPITATION_UNIT);
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(program, "uCloudMin"),
                        (float) (RainCloud.minX() - camX),
                        (float) (RainCloud.minY() - camY),
                        (float) (RainCloud.minZ() - camZ));
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(program, "uCloudMax"),
                        (float) (RainCloud.maxX() - camX),
                        (float) (RainCloud.maxY() - camY),
                        (float) (RainCloud.maxZ() - camZ));
                setWindUniforms(program);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uBox"), RAIN_SIZE_XZ);
                GL20.glUniform3f(GL20.glGetUniformLocation(program, "uColour"), r, g, b);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "uHaze"), 0.0F);
                GL20.glUniform1f(
                        GL20.glGetUniformLocation(program, "uOpacity"),
                        program == dropProgram ? dropOpacity : SPLASH_OPACITY);
            }

            if (!SANDBOX_STREAKS) {
                GL20.glUseProgram(dropProgram);
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(dropProgram, "uSize"), RAIN_SIZE_XZ, RAIN_SIZE_Y, RAIN_SIZE_XZ);
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uStreak"), 0.035F + 0.04F * intensity);
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uWidth"), 0.016F + 0.02F * intensity);
                // Motion blur is relative to the camera, so streaks lean towards a moving player.
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(dropProgram, "uCamVelocity"),
                        (float) ((view.posX - view.lastTickPosX) * 20.0D),
                        (float) ((view.posY - view.lastTickPosY) * 20.0D),
                        (float) ((view.posZ - view.lastTickPosZ) * 20.0D));
                GL20.glUniform1i(GL20.glGetUniformLocation(dropProgram, "uScene"), SCENE_UNIT);
                GL20.glUniform2i(
                        GL20.glGetUniformLocation(dropProgram, "uViewportOrigin"), VIEWPORT.get(0), VIEWPORT.get(1));
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uNearLayer"), 0.0F);
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uPopulation"), DROPS * population);
                GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, (int) Math.ceil(DROPS * population));

                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uNearLayer"), 1.0F);
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uOpacity"), dropOpacity * NEAR_DENSITY_SCALE);
                GL20.glUniform1f(GL20.glGetUniformLocation(dropProgram, "uPopulation"), NEAR_DROPS * population);
                GL20.glUniform3f(GL20.glGetUniformLocation(dropProgram, "uSize"), NEAR_SIZE, NEAR_SIZE, NEAR_SIZE);
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(dropProgram, "uCamWrap"),
                        (float) wrap(camX, NEAR_SIZE),
                        (float) wrap(camY, NEAR_SIZE),
                        (float) wrap(camZ, NEAR_SIZE));
                GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, (int) Math.ceil(NEAR_DROPS * population));
            }

            GL20.glUseProgram(splashProgram);
            GL20.glUniform1f(GL20.glGetUniformLocation(splashProgram, "uSplashSize"), SPLASH_SIZE);
            GL20.glUniform1f(GL20.glGetUniformLocation(splashProgram, "uPopulation"), SPLASHES * population);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, SPLASH_VERTICES, (int) Math.ceil(SPLASHES * population));

            GL20.glUseProgram(snowProgram);
            GL20.glUniform1f(GL20.glGetUniformLocation(snowProgram, "uOpacity"), SNOW_OPACITY);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(snowProgram, "uSize"), SNOW_SIZE_XZ, SNOW_SIZE_Y, SNOW_SIZE_XZ);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(snowProgram, "uCamWrap"),
                    (float) wrap(camX, SNOW_SIZE_XZ),
                    (float) wrap(camY, SNOW_SIZE_Y),
                    (float) wrap(camZ, SNOW_SIZE_XZ));
            GL20.glUniform1f(GL20.glGetUniformLocation(snowProgram, "uPopulation"), FLAKES * population);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(snowProgram, "uSnowDrift"), (float) snowDriftX, (float) snowDriftZ);
            GL20.glUniform1i(GL20.glGetUniformLocation(snowProgram, "uSnowShadow"), SNOW_SHADOW_UNIT);
            GL20.glUniform1i(GL20.glGetUniformLocation(snowProgram, "uSnowReach"), SNOW_REACH_UNIT);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(snowProgram, "uReachOffset"),
                    (float) (camX - reachOriginX),
                    (float) (camY - reachOriginY),
                    (float) (camZ - reachOriginZ));
            GL20.glUniform1f(GL20.glGetUniformLocation(snowProgram, "uReachValid"), reachValid ? 1.0F : 0.0F);
            GL20.glUniform1f(
                    GL20.glGetUniformLocation(snowProgram, "uEddyStrength"),
                    (float) Config.windSpeed * blizzard(intensity));
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, (int) Math.ceil(FLAKES * population));
        } finally {
            GL30.glBindVertexArray(previousVao);
            GL20.glUseProgram(previousProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL33.glBindSampler(0, previousSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SCENE_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousSceneTexture);
            GL33.glBindSampler(SCENE_UNIT, previousSceneSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + DEPTH_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousDepthTexture);
            GL33.glBindSampler(DEPTH_UNIT, previousDepthSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + TINT_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTintTexture);
            GL33.glBindSampler(TINT_UNIT, previousTintSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + PRECIPITATION_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousPrecipitationTexture);
            GL33.glBindSampler(PRECIPITATION_UNIT, previousPrecipitationSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + STORM_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousStormTexture);
            GL33.glBindSampler(STORM_UNIT, previousStormSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SOLID_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousSolidTexture);
            GL33.glBindSampler(SOLID_UNIT, previousSolidSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_SHADOW_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousShadowTexture);
            GL33.glBindSampler(SNOW_SHADOW_UNIT, previousShadowSampler);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + SNOW_REACH_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousReachTexture);
            GL33.glBindSampler(SNOW_REACH_UNIT, previousReachSampler);
            GL13.glActiveTexture(activeTexture);
            GL14.glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
            GL20.glBlendEquationSeparate(blendEquationRgb, blendEquationAlpha);
            RainCloud.setEnabled(GL11.GL_DEPTH_TEST, depth);
            GL11.glDepthMask(depthMask);
            RainCloud.setEnabled(GL11.GL_BLEND, blend);
            RainCloud.setEnabled(GL11.GL_CULL_FACE, cull);
            RainCloud.setEnabled(GL11.GL_ALPHA_TEST, alpha);
        }
    }

    private static void setWindUniforms(int program) {
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uWind"), Wind.dirX * Wind.speed, 0.0F, Wind.dirZ * Wind.speed);
        GL20.glUniform2f(GL20.glGetUniformLocation(program, "uWindDir"), Wind.dirX, Wind.dirZ);
        GL20.glUniform2f(GL20.glGetUniformLocation(program, "uWindDrift"), (float) driftX, (float) driftZ);
        Gusts.upload(program);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVeilAtCamera"), Gusts.veilAtCamera);
    }

    /**
     * Accumulates the fall distance (in seconds at the shaders' base fall speeds) and the wind drift, so changing the
     * intensity or the wind changes the speeds without making every drop jump. Stops while the game is paused;
     * wrapped for float precision.
     */
    private static void advanceMotion(
            World world, float partialTicks, float speedScale, float windX, float windZ, float snowWind) {
        double now = world.getTotalWorldTime() + partialTicks;
        double seconds = (now - lastMotionTime) / 20.0D;
        if (seconds > 0.0D && seconds <= 5.0D) {
            fallPhase = (fallPhase + seconds * speedScale) % 3600.0D;
            driftX = wrap(driftX + seconds * windX, DRIFT_PERIOD);
            driftZ = wrap(driftZ + seconds * windZ, DRIFT_PERIOD);
            snowDriftX = wrap(snowDriftX + seconds * windX * snowWind, DRIFT_PERIOD);
            snowDriftZ = wrap(snowDriftZ + seconds * windZ * snowWind, DRIFT_PERIOD);
        }
        lastMotionTime = now;
    }

    /** The rain tint for a biome as 0xRRGGBB, after Pretty Rain; see {@link #WATER_COLOUR}. */
    private static int tint(BiomeGenBase biome) {
        int multiplier = biome.getWaterColorMultiplier();
        int tint = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            float water = ((WATER_COLOUR >> shift) & 255) * ((multiplier >> shift) & 255) / 255.0F;
            float fog = (BIOME_FOG_COLOUR >> shift) & 255;
            tint |= Math.round(water + (fog - water) * TINT_MIX) << shift;
        }
        return tint;
    }

    /** {@code value} modulo {@code period}, in [0, period), computed in double before it goes to the shader. */
    private static double wrap(double value, double period) {
        double m = value % period;
        return m < 0.0D ? m + period : m;
    }

    /**
     * Copies the current framebuffer's colour into the bound scene texture (on {@link #SCENE_UNIT}), reallocating it
     * when the viewport size changes. Assumes a single-sample framebuffer, like the cloud depth copy.
     */
    private static void copyScene(int x, int y, int width, int height) {
        if (sceneTexture == 0) {
            sceneTexture = GL11.glGenTextures();
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneTexture);
        if (width != sceneWidth || height != sceneHeight) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(
                    GL11.GL_TEXTURE_2D,
                    0,
                    GL11.GL_RGBA8,
                    width,
                    height,
                    0,
                    GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE,
                    (ByteBuffer) null);
            sceneWidth = width;
            sceneHeight = height;
        }
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, x, y, width, height);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        }
    }

    /**
     * Copies the current framebuffer's depth into the bound depth texture (on {@link #DEPTH_UNIT}), reallocating it
     * when the viewport size changes. A texture copy allows format conversion, as in the cloud renderer.
     */
    private static void copyDepth(int x, int y, int width, int height) {
        if (depthTexture == 0) {
            depthTexture = GL11.glGenTextures();
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
        if (width != depthWidth || height != depthHeight) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(
                    GL11.GL_TEXTURE_2D,
                    0,
                    GL30.GL_DEPTH_COMPONENT32F,
                    width,
                    height,
                    0,
                    GL11.GL_DEPTH_COMPONENT,
                    GL11.GL_FLOAT,
                    (ByteBuffer) null);
            depthWidth = width;
            depthHeight = height;
        }
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, x, y, width, height);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        }
    }

    private static void initialize() {
        dropProgram = CloudRenderer.createProgram("rain.vsh", "rain.fsh");
        screenProgram = CloudRenderer.createProgram("rain_screen.vsh", "rain_screen.fsh");
        splashProgram = CloudRenderer.createProgram("splash.vsh", "splash.fsh");
        sprayProgram = CloudRenderer.createProgram("gust_spray.vsh", "gust_spray.fsh");
        snowProgram = CloudRenderer.createProgram("snow.vsh", "snow.fsh");
        vao = GL30.glGenVertexArrays();
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        heightTexture = createHeightTexture();
        solidTexture = createHeightTexture();
        // Linear, so the flakes fade smoothly across the shadow's edges.
        snowShadowTexture = createHeightTexture();
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        snowReachTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, snowReachTexture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL30.GL_R8,
                REACH_XZ * REACH_TILES,
                REACH_XZ * (REACH_Y / REACH_TILES),
                0,
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        // Linear filtering blends the tint across biome borders, like vanilla's averaged water colour.
        tintTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tintTexture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                MAP_SIZE,
                MAP_SIZE,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        stormTexture = createPrecipitationTexture(STORM_MAP_SIZE);
        precipitationTexture = createPrecipitationTexture(MAP_SIZE);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }

    /**
     * Refills the bound height texture when the camera moved {@link #MAP_REBUILD_DISTANCE} blocks from its centre, or
     * every {@link #MAP_REBUILD_TICKS} ticks to pick up block changes. Also refills the tint, precipitation and
     * solid textures, which the caller has bound on {@link #TINT_UNIT}, {@link #PRECIPITATION_UNIT} and
     * {@link #SOLID_UNIT}; the height texture's unit 0 is active again on return.
     */
    private static void updateHeights(World world, int blockX, int blockZ) {
        long now = world.getTotalWorldTime();
        int half = MAP_SIZE / 2;
        if (world == mapWorld
                && Math.abs(blockX - (mapOriginX + half)) < MAP_REBUILD_DISTANCE
                && Math.abs(blockZ - (mapOriginZ + half)) < MAP_REBUILD_DISTANCE
                && now >= mapTime && now - mapTime < MAP_REBUILD_TICKS) {
            return;
        }
        mapWorld = world;
        mapTime = now;
        mapOriginX = blockX - half;
        mapOriginZ = blockZ - half;
        HEIGHTS.clear();
        SOLIDS.clear();
        for (int z = 0; z < MAP_SIZE; z++) {
            for (int x = 0; x < MAP_SIZE; x++) {
                int columnX = mapOriginX + x;
                int columnZ = mapOriginZ + z;
                int top = world.getPrecipitationHeight(columnX, columnZ);
                HEIGHTS.put(top);
                int solid = top;
                while (solid > Math.max(0, top - SOLID_SCAN) && !isFullBlock(world, columnX, solid - 1, columnZ)) {
                    solid--;
                }
                SOLIDS.put(solid);
            }
        }
        HEIGHT_BYTES.clear();
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D, 0, 0, 0, MAP_SIZE, MAP_SIZE, GL11.GL_RED, GL11.GL_FLOAT, HEIGHT_BYTES);
        SOLID_BYTES.clear();
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + SOLID_UNIT);
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D, 0, 0, 0, MAP_SIZE, MAP_SIZE, GL11.GL_RED, GL11.GL_FLOAT, SOLID_BYTES);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        TINTS.clear();
        for (int z = 0; z < MAP_SIZE; z++) {
            for (int x = 0; x < MAP_SIZE; x++) {
                int tint = tint(world.getBiomeGenForCoords(mapOriginX + x, mapOriginZ + z));
                TINTS.put((byte) (tint >> 16)).put((byte) (tint >> 8)).put((byte) tint).put((byte) 255);
            }
        }
        TINTS.flip();
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + TINT_UNIT);
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D, 0, 0, 0, MAP_SIZE, MAP_SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, TINTS);

        PRECIPITATIONS.clear();
        for (int z = 0; z < MAP_SIZE; z++) {
            for (int x = 0; x < MAP_SIZE; x++) {
                Precipitation type = Precipitation.at(world, mapOriginX + x, mapOriginZ + z);
                PRECIPITATIONS.put(type == Precipitation.RAIN ? (byte) 255 : 0)
                        .put(type == Precipitation.SNOW ? (byte) 255 : 0)
                        .put(type == Precipitation.SAND ? (byte) 255 : 0)
                        .put((byte) 255);
            }
        }
        PRECIPITATIONS.flip();
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + PRECIPITATION_UNIT);
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D, 0, 0, 0, MAP_SIZE, MAP_SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, PRECIPITATIONS);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    /**
     * Full blocks cut the gust spray: normal cubes and glass (BlockBreakable: glass, stained glass, ice), not leaves.
     */
    private static boolean isFullBlock(World world, int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        Material material = block.getMaterial();
        return material.blocksMovement() && material != Material.leaves
                && (block.renderAsNormalBlock() || block instanceof BlockBreakable);
    }

    /**
     * Refills the snow wind shadow, bound by the caller on the active unit, when the height map was rebuilt or the
     * snow's wind (blocks/s) changed by more than 0.25 blocks/s.
     */
    private static boolean updateSnowShadow(float windX, float windZ) {
        float change = Math.abs(windX - snowShadowWindX) + Math.abs(windZ - snowShadowWindZ);
        if (snowShadowTime == mapTime && change < 0.25F) {
            return false;
        }
        snowShadowTime = mapTime;
        snowShadowWindX = windX;
        snowShadowWindZ = windZ;
        float wind = (float) Math.sqrt(windX * windX + windZ * windZ);
        float highest = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < MAP_SIZE * MAP_SIZE; i++) {
            highest = Math.max(highest, HEIGHTS.get(i));
        }
        SNOW_SHADOW.clear();
        for (int z = 0; z < MAP_SIZE; z++) {
            for (int x = 0; x < MAP_SIZE; x++) {
                float shadow = HEIGHTS.get(z * MAP_SIZE + x);
                if (wind > 0.05F) {
                    // Going one block upwind, the snow was this much higher.
                    float climb = SNOW_FALL / wind;
                    float dirX = windX / wind;
                    float dirZ = windZ / wind;
                    for (int d = 1; d <= SHADOW_REACH && highest - d * climb > shadow; d++) {
                        int sx = Math.round(x - dirX * d);
                        int sz = Math.round(z - dirZ * d);
                        if (sx < 0 || sz < 0 || sx >= MAP_SIZE || sz >= MAP_SIZE) {
                            break;
                        }
                        shadow = Math.max(shadow, HEIGHTS.get(sz * MAP_SIZE + sx) - d * climb);
                    }
                }
                SNOW_SHADOW.put(shadow);
            }
        }
        SNOW_SHADOW_BYTES.clear();
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D, 0, 0, 0, MAP_SIZE, MAP_SIZE, GL11.GL_RED, GL11.GL_FLOAT, SNOW_SHADOW_BYTES);
        return true;
    }

    /** The wind shadow at a world column, or +infinity outside the map (treated as never reached). */
    private static float shadowAt(int x, int z) {
        int mx = x - mapOriginX;
        int mz = z - mapOriginZ;
        if (mx < 0 || mz < 0 || mx >= MAP_SIZE || mz >= MAP_SIZE) {
            return Float.POSITIVE_INFINITY;
        }
        return SNOW_SHADOW.get(mz * MAP_SIZE + mx);
    }

    /**
     * Refills the snow reach grid, bound by the caller on the active unit, when the wind shadow changed or the camera
     * moved {@link #REACH_REBUILD_DISTANCE} from the grid's centre. Air blocks below the wind shadow are traced back
     * along the snow's slanted path (wind in blocks/s, average fall {@link #SNOW_FALL}): reached if the path rises
     * above the wind shadow before it meets a solid block; outside the grid, everything below a column's top counts as
     * solid.
     */
    private static void updateSnowReach(
            World world, int blockX, int blockY, int blockZ, float windX, float windZ, boolean shadowChanged) {
        if (!shadowChanged && reachValid
                && Math.abs(blockX - (reachOriginX + REACH_XZ / 2)) < REACH_REBUILD_DISTANCE
                && Math.abs(blockY - (reachOriginY + REACH_Y / 2)) < REACH_REBUILD_DISTANCE
                && Math.abs(blockZ - (reachOriginZ + REACH_XZ / 2)) < REACH_REBUILD_DISTANCE) {
            return;
        }
        reachOriginX = blockX - REACH_XZ / 2;
        reachOriginY = blockY - REACH_Y / 2;
        reachOriginZ = blockZ - REACH_XZ / 2;
        for (int y = 0; y < REACH_Y; y++) {
            for (int z = 0; z < REACH_XZ; z++) {
                for (int x = 0; x < REACH_XZ; x++) {
                    Block block = world.getBlock(reachOriginX + x, reachOriginY + y, reachOriginZ + z);
                    REACH_SOLID[(y * REACH_XZ + z) * REACH_XZ + x] = block.getMaterial().blocksMovement();
                }
            }
        }
        // Back along the path: against the wind and up.
        float length = (float) Math.sqrt(windX * windX + SNOW_FALL * SNOW_FALL + windZ * windZ);
        float backX = -windX / length * REACH_STEP;
        float backY = SNOW_FALL / length * REACH_STEP;
        float backZ = -windZ / length * REACH_STEP;
        int atlasWidth = REACH_XZ * REACH_TILES;
        SNOW_REACH.clear();
        for (int i = 0; i < REACH_XZ * REACH_Y * REACH_XZ; i++) {
            SNOW_REACH.put((byte) 0);
        }
        for (int y = 0; y < REACH_Y; y++) {
            int tileX = (y % REACH_TILES) * REACH_XZ;
            int tileZ = (y / REACH_TILES) * REACH_XZ;
            for (int z = 0; z < REACH_XZ; z++) {
                for (int x = 0; x < REACH_XZ; x++) {
                    int worldX = reachOriginX + x;
                    int worldY = reachOriginY + y;
                    int worldZ = reachOriginZ + z;
                    boolean reached;
                    if (REACH_SOLID[(y * REACH_XZ + z) * REACH_XZ + x]) {
                        reached = false;
                    } else if (worldY + 0.5F >= shadowAt(worldX, worldZ)) {
                        reached = true;
                    } else {
                        reached = traceReach(worldX + 0.5F, worldY + 0.5F, worldZ + 0.5F, backX, backY, backZ);
                    }
                    if (reached) {
                        SNOW_REACH.put((tileZ + z) * atlasWidth + tileX + x, (byte) 255);
                    }
                }
            }
        }
        SNOW_REACH.position(0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                0,
                0,
                atlasWidth,
                REACH_XZ * (REACH_Y / REACH_TILES),
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                SNOW_REACH);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        reachValid = true;
    }

    /** Whether the snow's path back from a point rises above the wind shadow before it meets a solid block. */
    private static boolean traceReach(float x, float y, float z, float backX, float backY, float backZ) {
        for (int i = 0; i < REACH_STEPS; i++) {
            x += backX;
            y += backY;
            z += backZ;
            int bx = MathHelper.floor_float(x);
            int by = MathHelper.floor_float(y);
            int bz = MathHelper.floor_float(z);
            if (y >= shadowAt(bx, bz)) {
                return true;
            }
            int gx = bx - reachOriginX;
            int gy = by - reachOriginY;
            int gz = bz - reachOriginZ;
            if (gx >= 0 && gy >= 0 && gz >= 0 && gx < REACH_XZ && gy < REACH_Y && gz < REACH_XZ) {
                if (REACH_SOLID[(gy * REACH_XZ + gz) * REACH_XZ + gx]) {
                    return false;
                }
            } else {
                int mx = Math.max(0, Math.min(MAP_SIZE - 1, bx - mapOriginX));
                int mz = Math.max(0, Math.min(MAP_SIZE - 1, bz - mapOriginZ));
                if (y < HEIGHTS.get(mz * MAP_SIZE + mx)) {
                    return false;
                }
            }
        }
        return false;
    }

    private static int createHeightTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL30.GL_R32F,
                MAP_SIZE,
                MAP_SIZE,
                0,
                GL11.GL_RED,
                GL11.GL_FLOAT,
                (ByteBuffer) null);
        return texture;
    }

    private static int createPrecipitationTexture(int size) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                size,
                size,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        return texture;
    }

    /**
     * Refills the storm mask, bound by the caller on the active unit, when the camera moved
     * {@link #STORM_REBUILD_DISTANCE} blocks from its centre or every {@link #STORM_REBUILD_TICKS} ticks. The origin is
     * aligned to whole cells, so the cells stay put in the world between rebuilds.
     */
    private static void updateStormMask(World world, int blockX, int blockZ) {
        long now = world.getTotalWorldTime();
        int half = STORM_MAP_SIZE * STORM_CELL / 2;
        if (world == stormWorld
                && Math.abs(blockX - (stormOriginX + half)) < STORM_REBUILD_DISTANCE
                && Math.abs(blockZ - (stormOriginZ + half)) < STORM_REBUILD_DISTANCE
                && now >= stormTime && now - stormTime < STORM_REBUILD_TICKS) {
            return;
        }
        stormWorld = world;
        stormTime = now;
        stormOriginX = Math.floorDiv(blockX, STORM_CELL) * STORM_CELL - half;
        stormOriginZ = Math.floorDiv(blockZ, STORM_CELL) * STORM_CELL - half;
        // Coverage: the share of each cell under the cloud's footprint, shrunk by the blur's reach.
        for (int z = 0; z < STORM_MAP_SIZE; z++) {
            double cellZ = stormOriginZ + (double) z * STORM_CELL;
            double coverZ = Math.max(0.0D, Math.min(cellZ + STORM_CELL, RainCloud.maxZ() - STORM_INSET)
                    - Math.max(cellZ, RainCloud.minZ() + STORM_INSET)) / STORM_CELL;
            for (int x = 0; x < STORM_MAP_SIZE; x++) {
                double cellX = stormOriginX + (double) x * STORM_CELL;
                double coverX = Math.max(0.0D, Math.min(cellX + STORM_CELL, RainCloud.maxX() - STORM_INSET)
                        - Math.max(cellX, RainCloud.minX() + STORM_INSET)) / STORM_CELL;
                STORM_COVERAGE[z * STORM_MAP_SIZE + x] = (float) (coverX * coverZ);
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            boxBlur(STORM_COVERAGE, STORM_BLURRED, 1, 0);
            boxBlur(STORM_BLURRED, STORM_COVERAGE, 0, 1);
        }
        STORM_BYTES.clear();
        for (int i = 0; i < STORM_MAP_SIZE * STORM_MAP_SIZE; i++) {
            STORM_BYTES.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) Math.round(255.0F * STORM_COVERAGE[i]));
        }
        STORM_BYTES.flip();
        GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                0,
                0,
                STORM_MAP_SIZE,
                STORM_MAP_SIZE,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                STORM_BYTES);
    }

    /** One box blur pass of {@link #STORM_BLUR} cells along (stepX, stepZ), clamped at the map's edges. */
    private static void boxBlur(float[] from, float[] to, int stepX, int stepZ) {
        for (int z = 0; z < STORM_MAP_SIZE; z++) {
            for (int x = 0; x < STORM_MAP_SIZE; x++) {
                float sum = 0.0F;
                for (int d = -STORM_BLUR; d <= STORM_BLUR; d++) {
                    int sx = Math.max(0, Math.min(STORM_MAP_SIZE - 1, x + d * stepX));
                    int sz = Math.max(0, Math.min(STORM_MAP_SIZE - 1, z + d * stepZ));
                    sum += from[sz * STORM_MAP_SIZE + sx];
                }
                to[z * STORM_MAP_SIZE + x] = sum / (2 * STORM_BLUR + 1);
            }
        }
    }
}
