package com.shotzok.visibility;

import java.util.BitSet;
import java.util.UUID;

/** Published on the main thread. Connection threads read only this immutable value. */
public record AntiEspViewer(UUID worldId, int minimumY, int maximumY, double x, double y, double z,
                            boolean protectedView, int revealDistance) {
    /**
     * Whether anything can be concealed for this viewer. False for bypass, excluded or disabled
     * views and for worlds without blocks below Y=0 (Nether, End), where all work is skipped.
     */
    public boolean masksTerrain() { return protectedView && minimumY < 0; }

    boolean sameBlockAs(AntiEspViewer other) {
        return Math.floor(x) == Math.floor(other.x) && Math.floor(y) == Math.floor(other.y)
                && Math.floor(z) == Math.floor(other.z);
    }

    public boolean hideEntity(double ex, double ey, double ez) {
        if (!protectedView || ey >= 0D) return false;
        double dx = ex - x, dy = ey - y, dz = ez - z;
        return dx * dx + dy * dy + dz * dz > (double) revealDistance * revealDistance;
    }

    public boolean hideSection(int chunkX, int sectionY, int chunkZ) {
        if (!protectedView || sectionY >= 0) return false;
        double dx = distance(x, (double) chunkX * 16D, (double) chunkX * 16D + 16D);
        double dy = distance(y, (double) sectionY * 16D, (double) sectionY * 16D + 16D);
        double dz = distance(z, (double) chunkZ * 16D, (double) chunkZ * 16D + 16D);
        return dx * dx + dy * dy + dz * dz > (double) revealDistance * revealDistance;
    }

    public BitSet hiddenSections(int chunkX, int chunkZ) {
        BitSet mask = new BitSet();
        for (int sy = Math.floorDiv(minimumY, 16); sy < 0 && sy * 16 < maximumY; sy++) {
            if (hideSection(chunkX, sy, chunkZ)) mask.set(sy - Math.floorDiv(minimumY, 16));
        }
        return mask;
    }

    private static double distance(double value, double minimum, double maximum) {
        return Math.max(0D, Math.max(minimum - value, value - maximum));
    }
}
