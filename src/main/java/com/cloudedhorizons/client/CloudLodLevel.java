package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.Config;

/**
 * One LOD level of the clouds: a grid of voxels of one size, made of chunks ({@link CloudChunk}), with its textures.
 * The chunks share the textures, so faces are culled across chunk borders. Compute shaders write noise snapshots and
 * interpolate the voxels between them (see {@link #update}); {@link CloudMesh} turns the voxels into faces. The
 * programs, the morph time and the GPU timers are shared ({@link CloudRenderer}).
 */
final class CloudLodLevel {

    /**
     * Voxel size in blocks at level 0, which all sizes are measured in. Level L has voxels of VOXEL_SIZE * 2^L
     * blocks.
     */
    static final int VOXEL_SIZE = 8;
    /**
     * Field heights are rounded to 32 level-0 voxels so even level 3 has whole generator workgroups of four layers.
     */
    static final int HEIGHT_STEP = 32;
    /** Maximum field height in level-0 voxels: the face encoding has eight bits for Y. */
    static final int MAX_HEIGHT_UNITS = 256;
    /** Fixed depth unit for lighting, independent of the allocated field height. */
    static final float DEPTH_UNITS = 256.0F;
    /**
     * Noise subtracted at the render distance (see interpolate.comp): over {@link Config#distanceFade} the clouds get
     * holes that grow outwards until only scattered bits are left.
     */
    static final float DISTANCE_THINNING = 1.5F;
    /** Share of {@link Config#distanceFade}, at its outer end, over which the opacity also fades out (see mesh.comp). */
    static final double DISTANCE_OPACITY_SHARE = 0.25D;
    /** Chunk size in voxels along X and Z; must match mesh.comp. Each chunk has its own lists and draw commands. */
    static final int CHUNK_SIZE = 32;

    /** Range of the seed's offset in noise units; both noises repeat every 289 units, so larger adds nothing. */
    private static final double SEED_RANGE = 289.0D;

    /** The level: its voxels are 2^level level-0 voxels. */
    final int level;
    /**
     * Level size in voxels along X and Z, the same at every level: {@link Config#lodSize} chunks. A multiple of 8
     * (generator workgroup), and at most 1024: the mesher's workgroup is one row (SIZE in mesh.comp).
     */
    final int size;
    /** Chunks of the level: (size / {@link #CHUNK_SIZE})^2. */
    final int chunkCount;
    /** Voxel size in level-0 voxels and in blocks. */
    final int voxelUnits;
    final int voxelSize;
    /** Field height in level-0 voxels, shared by all levels. */
    final int heightUnits;
    /** Voxel layers: {@link #heightUnits} / voxel size. */
    final int layers;
    /**
     * World position of the level's minimum corner in blocks. The level follows the camera: its centre snaps to whole
     * pairs of its own chunks (see {@link #follow}).
     */
    int originX;
    int originZ;

    /** Set when a setting of the field changes; the snapshots are generated again before the field is drawn next. */
    private boolean dirty = true;
    /** Set when the level moved; the next {@link #update} interpolates and reports changed voxels. */
    private boolean moved;
    /**
     * The camera (world blocks) and {@link Config#distanceFade} the voxels were thinned for at the last interpolation
     * (see interpolate.comp); they are interpolated again when the camera moves a voxel of this level away from it.
     */
    private double thinnedCameraX;
    private double thinnedCameraZ;
    private double thinnedFade = -1.0D;
    /**
     * The blend bands with the neighbouring levels, in blocks, by the larger of the X and Z distances to the camera
     * (set by {@link CloudRenderer} every frame, see mesh.comp). The level fades out over {@code blendOutWidth} up to
     * {@code blendOutEnd}, and fades in over {@code blendInWidth} from {@code blendInStart}. The coarsest level never
     * fades out, the finest never in.
     */
    double blendOutEnd;
    double blendOutWidth;
    double blendInStart;
    double blendInWidth;
    /**
     * The hole: the voxels (x0, z0, x1, z1) entirely inside {@link #blendInStart} around the camera, rounded inwards to
     * multiples of 8 like the generator's workgroups; empty for level 0. The finer level draws them alone, so they are
     * never read (see mesh.comp), and neither generated nor interpolated. It moves with the camera.
     */
    private final int[] hole = new int[4];
    /**
     * What the snapshots hold: the generated area minus the hole, both in world voxels (x0, z0, x1, z1), as of the last
     * generation. {@link #generateMissing} generates what the current area minus the current hole adds to it.
     */
    private final int[] validArea = new int[4];
    private final int[] validHole = new int[4];
    /** The regions of the last {@link #update}; null before the first. */
    private List<CloudRegion> regions;
    /**
     * The voxels of the level inside the regions' bounding rectangle at the first and the third snapshot's ticks
     * ({@link CloudRenderer#regionBounds}), so the regions are inside it at all three, in voxels (x0, z0) to (x1, z1)
     * exclusive: those whose centre is inside it. Only these are meshed; the others count as empty (see mesh.comp).
     * Empty without regions.
     */
    private int regionX0;
    private int regionZ0;
    private int regionX1;
    private int regionZ1;
    /**
     * The same area rounded out to whole generator workgroups (8 x 8 columns): only these voxels are generated and
     * interpolated; the rest of the textures is never written.
     */
    private int activeX0;
    private int activeZ0;
    private int activeX1;
    private int activeZ1;
    /** The client's ticks at the last {@link #update} (see {@link CloudRenderer#snapshotStep}). */
    private double ticks;
    /** Voxel field, R8, layout (x, z, y). */
    private int voxelTexture;
    /**
     * Per voxel the summed opacity above it, in units of {@link #DEPTH_UNITS} level-0 voxels, R8, layout (x, z, y); for
     * the light. Apart from the voxels, so the mesher's neighbour tests read only the small opacity texels.
     */
    private int aboveTexture;
    /**
     * Per column the cloud region it belongs to and its weight, R32UI, layout (x, z); written by resolve.comp right
     * before generate.comp reads it, for the same columns.
     */
    private int regionMapTexture;
    /**
     * The same for the current tick, R32UI, layout (x, z); written by resolve.comp right before interpolate.comp reads
     * it, which takes each column's region from it to find where that region's field lies in the snapshots.
     */
    private int regionNowTexture;
    /**
     * The regions of the last interpolation in the order of {@link #regionNowTexture}'s indices (and so of the faces'
     * regions), and the tick it was at: where their fields lie is their offset then, snapped to this level's voxels.
     */
    private List<CloudRegion> nowRegions = new ArrayList<>();
    private double nowTick;
    /**
     * Three noise snapshots, R16F, layout (x, z, y): the summed noise at the ticks {@link #fromTick} and
     * {@link #toTick}, both complete, which the voxels are interpolated between (see interpolate.comp), and the one
     * after them at {@link #nextTick}, generated a few rows per tick while the clouds morph ({@link #nextRows} done).
     * When the clock reaches the second, they move on by one: the third must be complete by then.
     */
    private int noiseFromTexture;
    private int noiseToTexture;
    private int noiseNextTexture;
    private double fromTick;
    private double toTick;
    private double nextTick;
    private int nextRows;
    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    private CloudChunk[] chunks;

    /** Creates the level's textures and chunks; needs a current GL 4.3 context (see {@link CloudRenderer}). */
    CloudLodLevel(int level, int size, int heightUnits) {
        this.level = level;
        this.size = size;
        this.heightUnits = heightUnits;
        chunkCount = (size / CHUNK_SIZE) * (size / CHUNK_SIZE);
        voxelUnits = 1 << level;
        voxelSize = VOXEL_SIZE * voxelUnits;
        layers = heightUnits / voxelUnits;
        if (heightUnits < HEIGHT_STEP || heightUnits > MAX_HEIGHT_UNITS || heightUnits % HEIGHT_STEP != 0
                || layers % 4 != 0) {
            throw new IllegalArgumentException(
                    "Invalid field height " + heightUnits + " for LOD level " + level
                            + ": needs 32..256 voxels in steps of 32 and whole workgroups of four layers");
        }
        originX = -size * voxelSize / 2;
        originZ = -size * voxelSize / 2;
        voxelTexture = createVoxelTexture(GL30.GL_R8);
        aboveTexture = createVoxelTexture(GL30.GL_R8);
        regionMapTexture = createRegionMapTexture();
        regionNowTexture = createRegionMapTexture();
        noiseFromTexture = createVoxelTexture(GL30.GL_R16F);
        noiseToTexture = createVoxelTexture(GL30.GL_R16F);
        noiseNextTexture = createVoxelTexture(GL30.GL_R16F);
        chunks = createChunks();
    }

    private CloudChunk[] createChunks() {
        int chunksX = size / CHUNK_SIZE;
        CloudChunk[] result = new CloudChunk[chunkCount];
        for (int i = 0; i < chunkCount; i++) {
            int x = originX + i % chunksX * CHUNK_SIZE * voxelSize;
            int z = originZ + i / chunksX * CHUNK_SIZE * voxelSize;
            result[i] = new CloudChunk(x, 0, z, voxelSize);
        }
        return result;
    }

    private int createVoxelTexture(int internalFormat) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                internalFormat,
                size,
                size,
                layers,
                0,
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        return texture;
    }

    private int createRegionMapTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL30.GL_R32UI,
                size,
                size,
                0,
                GL30.GL_RED_INTEGER,
                GL11.GL_UNSIGNED_INT,
                (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return texture;
    }

    /** Call after changing a setting that affects the voxel field: both snapshots are generated again. */
    void markDirty() {
        dirty = true;
    }

    /**
     * Moves the level so its centre is the multiple of two of its chunks nearest to the camera (world blocks). The
     * finer level snaps to single chunks of this one, so its area (this level's hole) is always made of whole voxels of
     * this level and inside it.
     * <p>
     * The textures are addressed by world voxel modulo the level size (see {@link #wrapX}), so the voxels that stay
     * inside the level keep their texels, and the ones that enter take the texels of the ones that left. So a move only
     * needs the entering area (at most a strip along X and one along Z), which the next {@link #update} generates (see
     * {@link #generateMissing}). The third snapshot's row-by-row progress moves with the level. A move by a whole level
     * or more, or one before the level has been generated, starts from scratch on the next update.
     */
    void follow(double cameraX, double cameraZ) {
        int snap = 2 * CHUNK_SIZE * voxelSize;
        int halfWidth = size * voxelSize / 2;
        int x = (int) Math.round(cameraX / snap) * snap - halfWidth;
        int z = (int) Math.round(cameraZ / snap) * snap - halfWidth;
        if (x == originX && z == originZ) {
            return;
        }
        int shiftX = (x - originX) / voxelSize;
        int shiftZ = (z - originZ) / voxelSize;
        originX = x;
        originZ = z;
        chunks = createChunks();
        if (regions == null || dirty || Math.abs(shiftX) >= size || Math.abs(shiftZ) >= size) {
            // update() sets the regions again and generates from scratch.
            regions = null;
            return;
        }
        // Shifts are whole pairs of chunks, so the generated area stays aligned to the generator's workgroups. The
        // progress moves with the level; setRegionRects clamps it to the new area.
        nextRows -= shiftZ;
        setRegionRects();
        moved = true;
    }

    /** Sets the hole (see {@link #hole}) around the camera (world blocks). */
    private void setHole(double cameraX, double cameraZ) {
        if (blendInStart <= 0.0D) {
            setRect(hole, 0, 0, 0, 0);
            return;
        }
        double centreX = (cameraX - originX) / voxelSize;
        double centreZ = (cameraZ - originZ) / voxelSize;
        // Smaller by how far a region moves within a snapshot step, plus a voxel of snapping: interpolate.comp reads
        // the snapshots that far from the column (where the region's field was), which must be generated.
        double motion = regions == null ? 0.0D
                : CloudRenderer.maxRegionMotion(regions, CloudRenderer.snapshotStep()) / voxelUnits + 1.0D;
        double half = blendInStart / voxelSize - Math.ceil(motion);
        int x0 = (int) Math.ceil((centreX - half) / 8.0D) * 8;
        int z0 = (int) Math.ceil((centreZ - half) / 8.0D) * 8;
        int x1 = (int) Math.floor((centreX + half) / 8.0D) * 8;
        int z1 = (int) Math.floor((centreZ + half) / 8.0D) * 8;
        setRect(hole, x0, z0, Math.max(x0, x1), Math.max(z0, z1));
    }

    /**
     * Generates, in all three snapshots, what the generated area minus the hole needs beyond what the snapshots hold
     * ({@link #validArea}): the area that entered it (a move, see {@link #follow}), and the part of the old hole that
     * is no longer in the hole (the camera moved). The third snapshot gets it completely too, even ahead of its
     * row-by-row progress. Returns whether anything was generated.
     */
    private boolean generateMissing() {
        int ox = originX / voxelSize;
        int oz = originZ / voxelSize;
        int[] area = { activeX0, activeZ0, activeX1, activeZ1 };
        int[] oldArea = { validArea[0] - ox, validArea[1] - oz, validArea[2] - ox, validArea[3] - oz };
        int[] oldHole = { validHole[0] - ox, validHole[1] - oz, validHole[2] - ox, validHole[3] - oz };
        List<int[]> missing = new ArrayList<>();
        // Entered the area, outside the hole.
        for (int[] piece : subtract(area, oldArea)) {
            missing.addAll(subtract(piece, hole));
        }
        // Was in the old hole inside the old area, is not in the hole any more.
        int[] uncovered = intersect(intersect(area, oldArea), oldHole);
        missing.addAll(subtract(uncovered, hole));
        markValid();
        if (missing.isEmpty()) {
            return false;
        }
        CloudRenderer.GENERATE_TIMER.begin();
        for (int[] piece : missing) {
            generate(noiseFromTexture, fromTick, piece);
            generate(noiseToTexture, toTick, piece);
            generate(noiseNextTexture, nextTick, piece);
        }
        CloudRenderer.GENERATE_TIMER.end();
        return true;
    }

    /** Remembers the current generated area and hole, in world voxels, as what the snapshots hold. */
    private void markValid() {
        int ox = originX / voxelSize;
        int oz = originZ / voxelSize;
        setRect(validArea, activeX0 + ox, activeZ0 + oz, activeX1 + ox, activeZ1 + oz);
        setRect(validHole, hole[0] + ox, hole[1] + oz, hole[2] + ox, hole[3] + oz);
    }

    private static void setRect(int[] rect, int x0, int z0, int x1, int z1) {
        rect[0] = x0;
        rect[1] = z0;
        rect[2] = x1;
        rect[3] = z1;
    }

    private static boolean isEmpty(int[] rect) {
        return rect[2] <= rect[0] || rect[3] <= rect[1];
    }

    private static int[] intersect(int[] a, int[] b) {
        return new int[] { Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3]) };
    }

    /**
     * Rectangle {@code a} minus rectangle {@code b} (x0, z0, x1, z1), as up to four non-empty rectangles: above and
     * below the overlap the full width, beside it the overlap's rows.
     */
    private static List<int[]> subtract(int[] a, int[] b) {
        List<int[]> pieces = new ArrayList<>(4);
        if (isEmpty(a)) {
            return pieces;
        }
        int[] overlap = intersect(a, b);
        if (isEmpty(overlap)) {
            pieces.add(a);
            return pieces;
        }
        int[][] candidates = { { a[0], a[1], a[2], overlap[1] }, { a[0], overlap[3], a[2], a[3] },
                { a[0], overlap[1], overlap[0], overlap[3] }, { overlap[2], overlap[1], a[2], overlap[3] } };
        for (int[] piece : candidates) {
            if (!isEmpty(piece)) {
                pieces.add(piece);
            }
        }
        return pieces;
    }

    /**
     * Brings the level up to the client's ticks ({@code tick}) before it is drawn: after a setting or the regions
     * changed, generates the snapshots from scratch; otherwise generates what a move of the level or of the hole around
     * the camera (world coordinates) added, and after the clouds changed with the ticks ({@code morphed}), continues
     * the snapshots. The voxels are interpolated when anything changed. Returns whether they changed, so the mesh must
     * be rebuilt.
     */
    boolean update(double tick, boolean morphed, List<CloudRegion> newRegions, double cameraX, double cameraZ) {
        ticks = tick;
        setHole(cameraX, cameraZ);
        if (!newRegions.equals(regions)) {
            setRegions(newRegions);
        } else {
            // The same regions, but their ages may count from a newer state (CloudRenderer.regionAgeAt).
            regions = newRegions;
        }
        boolean thinningMoved = Math.abs(cameraX - thinnedCameraX) >= voxelSize
                || Math.abs(cameraZ - thinnedCameraZ) >= voxelSize
                || thinnedFade != Config.distanceFade;
        boolean voxelsChanged = dirty || morphed || moved || thinningMoved;
        moved = false;
        if (voxelsChanged) {
            thinnedCameraX = cameraX;
            thinnedCameraZ = cameraZ;
            thinnedFade = Config.distanceFade;
        }
        if (dirty) {
            startSnapshots();
        } else {
            if (morphed) {
                advanceSnapshots();
            }
            // The regions move: the generated area follows them to the snapshots' ticks, and what it adds is generated
            // like a move of the level.
            setRegionRects();
            voxelsChanged |= generateMissing();
        }
        dirty = false;
        if (voxelsChanged) {
            CloudRenderer.INTERPOLATE_TIMER.begin();
            interpolate();
            CloudRenderer.INTERPOLATE_TIMER.end();
        }
        return voxelsChanged;
    }

    /** Sets the regions, the voxels inside their bounds and the generated area (see {@link #regionX0}); regenerates. */
    private void setRegions(List<CloudRegion> newRegions) {
        regions = newRegions;
        setRegionRects();
        dirty = true;
    }

    /**
     * Sets the voxels inside the regions' bounds and the generated area for the level's current origin and snapshot
     * ticks.
     */
    private void setRegionRects() {
        // One voxel more on every side: the regions are placed at offsets rounded to whole voxels of this level.
        int[] bounds = CloudRenderer.regionBounds(regions, fromTick, nextTick, voxelUnits);
        if (bounds == null) {
            regionX0 = 0;
            regionZ0 = 0;
            regionX1 = 0;
            regionZ1 = 0;
            activeX0 = 0;
            activeZ0 = 0;
            activeX1 = 0;
            activeZ1 = 0;
            return;
        }
        regionX0 = regionStart(bounds[0], originX);
        regionZ0 = regionStart(bounds[1], originZ);
        regionX1 = Math.max(regionX0, regionStart(bounds[2], originX));
        regionZ1 = Math.max(regionZ0, regionStart(bounds[3], originZ));
        activeX0 = regionX0 / 8 * 8;
        activeZ0 = regionZ0 / 8 * 8;
        activeX1 = (regionX1 + 7) / 8 * 8;
        activeZ1 = (regionZ1 + 7) / 8 * 8;
        nextRows = Math.max(activeZ0, Math.min(activeZ1, nextRows));
    }

    /**
     * The first voxel along an axis whose centre is at or past {@code edgeUnits}, clamped to the level; the level's
     * origin is in blocks. Voxel i's centre is at origin + (i + 0.5) * voxel size.
     */
    private int regionStart(int edgeUnits, int originBlocks) {
        double voxels = (double) (edgeUnits * VOXEL_SIZE - originBlocks) / voxelSize - 0.5D;
        return Math.max(0, Math.min(size, (int) Math.ceil(voxels)));
    }

    /** The voxels inside the regions' bounds in voxels (x0, z0, x1, z1), x1 and z1 exclusive; see mesh.comp. */
    int regionX0() {
        return regionX0;
    }

    int regionZ0() {
        return regionZ0;
    }

    int regionX1() {
        return regionX1;
    }

    int regionZ1() {
        return regionZ1;
    }

    /**
     * The texel of the level's voxel 0 along X and Z: the textures are addressed by world voxel modulo the level size,
     * so voxel i is at texel (i + wrap) mod size (see {@link #follow}).
     */
    int wrapX() {
        return Math.floorMod(originX / voxelSize, size);
    }

    int wrapZ() {
        return Math.floorMod(originZ / voxelSize, size);
    }

    /** The voxel texture, R8, layout (x, z, y), read by the mesher. */
    int voxelTexture() {
        return voxelTexture;
    }

    /** The opacity above each voxel, R8, layout (x, z, y), read by the mesher for the light. */
    int aboveTexture() {
        return aboveTexture;
    }

    /** The region of each column at the last interpolation, R32UI, layout (x, z), read by the mesher. */
    int regionNowTexture() {
        return regionNowTexture;
    }

    /**
     * Writes this level's 256 displacements (x, z) in blocks for mesh.vsh, one per region index of the faces: how far
     * each region is at the frame's tick (with the partial tick) beyond where its field lies in the voxels (its offset
     * at the last interpolation, snapped to this level's voxels). 0 for the unused indices and 255 (none).
     */
    void writeDisplacements(FloatBuffer buffer, double frameTick) {
        for (int i = 0; i < 256; i++) {
            if (i >= nowRegions.size() || i == 255) {
                buffer.put(0.0F).put(0.0F);
                continue;
            }
            CloudRegion region = nowRegions.get(i);
            double age = CloudRenderer.regionAgeAt(region, frameTick);
            double placedAge = CloudRenderer.regionAgeAt(region, nowTick);
            double fieldX = CloudRegionBuffer.snap(region.offsetXAt(placedAge), voxelUnits);
            double fieldZ = CloudRegionBuffer.snap(region.offsetZAt(placedAge), voxelUnits);
            buffer.put((float) ((region.offsetXAt(age) - fieldX) * VOXEL_SIZE));
            buffer.put((float) ((region.offsetZAt(age) - fieldZ) * VOXEL_SIZE));
        }
    }

    /**
     * How far, in this level's voxels, a face can be displaced (see {@link #writeDisplacements}): half a voxel of
     * snapping, plus the motion of two ticks, rounded up. Frustum culling widens the boxes by it.
     */
    int displacementMargin() {
        if (regions == null) {
            return 0;
        }
        return (int) Math.ceil(0.5D + CloudRenderer.maxRegionMotion(regions, 2.0D) / voxelUnits);
    }

    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    CloudChunk[] chunks() {
        return chunks;
    }

    /** GPU memory of the voxel texture and the opacity above (R8 each), in bytes. */
    long voxelBytes() {
        return 2L * size * size * layers;
    }

    /** GPU memory of the two region maps (R32UI), in bytes. */
    long regionMapBytes() {
        return 2L * 4L * size * size;
    }

    /** GPU memory of the three noise snapshots (R16F), in bytes. */
    long noiseBytes() {
        return 3L * 2L * size * size * layers;
    }

    /** Frees the level's textures. */
    void delete() {
        GL11.glDeleteTextures(voxelTexture);
        GL11.glDeleteTextures(aboveTexture);
        GL11.glDeleteTextures(regionMapTexture);
        GL11.glDeleteTextures(regionNowTexture);
        GL11.glDeleteTextures(noiseFromTexture);
        GL11.glDeleteTextures(noiseToTexture);
        GL11.glDeleteTextures(noiseNextTexture);
    }

    private double interpolationFactor() {
        double span = toTick - fromTick;
        return span == 0.0D ? 0.0D : (ticks - fromTick) / span;
    }

    /**
     * Generates the first two snapshots completely, around the current tick, and starts the third; after a
     * setting changed. The snapshots are on a grid of snapshot steps, not where the clock happens to be, so they stay
     * evenly spaced. Each is generated at the morph time of its tick, so clients with other steps see the same clouds,
     * only interpolated between other snapshots.
     */
    private void startSnapshots() {
        double step = CloudRenderer.snapshotStep();
        fromTick = step == 0.0D ? ticks : Math.floor(ticks / step) * step;
        toTick = fromTick + step;
        nextTick = toTick + step;
        setRegionRects();
        CloudRenderer.GENERATE_TIMER.begin();
        generateRows(noiseFromTexture, fromTick, activeZ0, activeZ1);
        generateRows(noiseToTexture, toTick, activeZ0, activeZ1);
        CloudRenderer.GENERATE_TIMER.end();
        nextRows = activeZ0;
        markValid();
    }

    /**
     * After the clouds changed with the clock: generates the third snapshot as far as the interval has progressed, so
     * it is spread evenly over the interval's ticks, and moves on to the next interval when the clock reaches the
     * second.
     */
    private void advanceSnapshots() {
        double factor = interpolationFactor();
        if (factor < 0.0D || factor >= 2.0D) {
            // The clock went backwards past the first snapshot, or jumped ahead by more than a step; start over
            // from here instead of catching up snapshot by snapshot.
            startSnapshots();
            return;
        }
        CloudRenderer.GENERATE_TIMER.begin();
        while (factor >= 1.0D) {
            // Finish the third snapshot and move on by one; the old first one is free for the new third.
            generateRows(noiseNextTexture, nextTick, nextRows, activeZ1);
            int texture = noiseFromTexture;
            noiseFromTexture = noiseToTexture;
            noiseToTexture = noiseNextTexture;
            noiseNextTexture = texture;
            fromTick = toTick;
            toTick = nextTick;
            nextTick = toTick + CloudRenderer.snapshotStep();
            nextRows = activeZ0;
            factor = interpolationFactor();
        }
        // Whole workgroups of rows (8, see generate.comp).
        int rows = Math.min(activeZ1, activeZ0 + (int) Math.ceil(factor * (activeZ1 - activeZ0) / 8.0D) * 8);
        generateRows(noiseNextTexture, nextTick, nextRows, rows);
        nextRows = Math.max(nextRows, rows);
        CloudRenderer.GENERATE_TIMER.end();
    }

    /**
     * Writes the noise snapshot for a tick into a noise texture, for the Z rows from {@code firstRow} up to (not
     * including) {@code endRow}, both multiples of 8 (see generate.comp), across the generated X range, except the
     * hole.
     */
    private void generateRows(int texture, double snapshotTick, int firstRow, int endRow) {
        for (int[] piece : subtract(new int[] { activeX0, firstRow, activeX1, endRow }, hole)) {
            generate(texture, snapshotTick, piece);
        }
    }

    private void generate(int texture, double snapshotTick, int[] rect) {
        generate(texture, snapshotTick, rect[0], rect[1], rect[2], rect[3]);
    }

    /**
     * Writes the noise snapshot for a tick into a noise texture, for the level's voxels (x0, z0) up to (not
     * including) (x1, z1), all multiples of 8 (see generate.comp). The noise is at the morph time of that tick.
     */
    private void generate(int texture, double snapshotTick, int x0, int z0, int x1, int z1) {
        if (x1 <= x0 || z1 <= z0) {
            return;
        }
        // The regions as they are at the snapshot's tick, for resolve.comp and generate.comp.
        CloudRenderer.regionBuffer.uploadAt(regions, CloudRenderer.typeIds, snapshotTick, voxelUnits);
        resolve(regionMapTexture, x0, z0, x1, z1);
        int program = CloudRenderer.generateProgram;
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every layer.
        GL42.glBindImageTexture(0, texture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, regionMapTexture, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        GL20.glUseProgram(program);
        float noiseTime = (float) CloudRenderer.noiseTime(CloudRenderer.morphTimeAt(snapshotTick));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uTime"), noiseTime);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uOffset"), x0, z0);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), wrapX(), wrapZ());
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSize"), size);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uOriginUnits"),
                (float) originX / VOXEL_SIZE,
                (float) originZ / VOXEL_SIZE);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPsrdNoise"), CloudRenderer.state.psrdNoise ? 1 : 0);
        // java.util.Random's sequence is fixed by its specification, so a seed gives the same offset everywhere.
        Random seedRandom = new Random(CloudRenderer.state.seed);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uSeedOffset"),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE));
        CloudRenderer.types.bind();
        CloudRenderer.regionBuffer.bind();
        GL43.glDispatchCompute((x1 - x0) / 8, (z1 - z0) / 8, layers / 4);
        // The noise is read by interpolate.comp through imageLoad.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        CloudRenderer.types.unbind();
        CloudRenderer.regionBuffer.unbind();
    }

    /**
     * Writes a region map (see resolve.comp), with the regions as uploaded, for the level's voxels (x0, z0) up to (not
     * including) (x1, z1), all multiples of 8, for the generation or interpolation of the same columns.
     */
    private void resolve(int texture, int x0, int z0, int x1, int z1) {
        int program = CloudRenderer.resolveProgram;
        GL42.glBindImageTexture(0, texture, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32UI);
        GL20.glUseProgram(program);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uOffset"), x0, z0);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), wrapX(), wrapZ());
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSize"), size);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uOriginUnits"),
                (float) originX / VOXEL_SIZE,
                (float) originZ / VOXEL_SIZE);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uDropOff"), (float) CloudRenderer.state.dropOff);
        CloudRenderer.regionBuffer.bind();
        GL43.glDispatchCompute((x1 - x0) / 8, (z1 - z0) / 8, 1);
        // The region map is read by generate.comp or interpolate.comp through imageLoad.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32UI);
        CloudRenderer.regionBuffer.unbind();
    }

    /**
     * Interpolates the voxels of the generated area, except the hole. Each column takes its region now from the
     * current region map, and reads the snapshots where that region's field lay at their ticks.
     */
    private void interpolate() {
        List<int[]> pieces = subtract(new int[] { activeX0, activeZ0, activeX1, activeZ1 }, hole);
        if (pieces.isEmpty()) {
            return;
        }
        nowRegions = CloudRenderer.regionBuffer
                .uploadNow(regions, CloudRenderer.typeIds, ticks, voxelUnits, fromTick, toTick);
        nowTick = ticks;
        for (int[] piece : pieces) {
            resolve(regionNowTexture, piece[0], piece[1], piece[2], piece[3]);
        }
        int program = CloudRenderer.interpolateProgram;
        GL42.glBindImageTexture(0, noiseFromTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, noiseToTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(3, aboveTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(4, regionNowTexture, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        CloudRenderer.types.bind();
        CloudRenderer.regionBuffer.bind();
        GL20.glUseProgram(program);
        float factor = (float) Math.max(0.0D, Math.min(1.0D, interpolationFactor()));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFactor"), factor);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSoftness"), (float) CloudRenderer.state.softness);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), wrapX(), wrapZ());
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSize"), size);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLayers"), layers);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uDepthStep"), voxelUnits / DEPTH_UNITS);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uFadeCentre"),
                (float) ((thinnedCameraX - originX) / voxelSize),
                (float) ((thinnedCameraZ - originZ) / voxelSize));
        float blocksPerVoxel = (float) voxelSize / VOXEL_SIZE;
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFadeEnd"), Config.renderDistance / blocksPerVoxel);
        GL20.glUniform1f(
                GL20.glGetUniformLocation(program, "uFadeWidth"),
                Math.max(1e-6F, (float) Config.distanceFade / blocksPerVoxel));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uThinning"), DISTANCE_THINNING);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        for (int[] piece : pieces) {
            GL20.glUniform2i(GL20.glGetUniformLocation(program, "uOffset"), piece[0], piece[1]);
            // One invocation per column, which walks its layers.
            GL43.glDispatchCompute((piece[2] - piece[0]) / 8, (piece[3] - piece[1]) / 8, 1);
        }
        // The voxels are read by the mesher through texelFetch.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(3, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(4, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        CloudRenderer.types.unbind();
        CloudRenderer.regionBuffer.unbind();
    }

}
