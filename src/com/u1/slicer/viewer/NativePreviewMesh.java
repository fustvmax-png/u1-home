package com.u1.slicer.viewer;

/* Interface native du moteur Snapmaker Orca Android (AGPL-3.0). */
public class NativePreviewMesh {
    public final float[] trianglePositions;
    public final byte[] extruderIndices;

    public NativePreviewMesh(float[] trianglePositions,
            byte[] extruderIndices) {
        this.trianglePositions = trianglePositions;
        this.extruderIndices = extruderIndices;
    }
}
