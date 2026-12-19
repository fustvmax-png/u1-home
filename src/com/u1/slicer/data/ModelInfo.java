package com.u1.slicer.data;

/* Interface native du moteur Snapmaker Orca Android (AGPL-3.0). */
public class ModelInfo {
    public final String filename;
    public final String format;
    public final float sizeX;
    public final float sizeY;
    public final float sizeZ;
    public final int triangleCount;
    public final int volumeCount;
    public final boolean isManifold;

    public ModelInfo(String filename, String format, float sizeX,
            float sizeY, float sizeZ, int triangleCount, int volumeCount,
            boolean isManifold) {
        this.filename = filename == null ? "" : filename;
        this.format = format == null ? "" : format;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.triangleCount = triangleCount;
        this.volumeCount = volumeCount;
        this.isManifold = isManifold;
    }
}
