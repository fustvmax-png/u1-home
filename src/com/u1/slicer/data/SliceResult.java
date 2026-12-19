package com.u1.slicer.data;

/* Interface native du moteur Snapmaker Orca Android (AGPL-3.0). */
public class SliceResult {
    public final boolean success;
    public final boolean cancelled;
    public final String errorMessage;
    public final String gcodePath;
    public final int totalLayers;
    public final float estimatedTimeSeconds;
    public final float estimatedFilamentMm;
    public final float estimatedFilamentGrams;

    public SliceResult(boolean success, boolean cancelled,
            String errorMessage, String gcodePath, int totalLayers,
            float estimatedTimeSeconds, float estimatedFilamentMm,
            float estimatedFilamentGrams) {
        this.success = success;
        this.cancelled = cancelled;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.gcodePath = gcodePath == null ? "" : gcodePath;
        this.totalLayers = totalLayers;
        this.estimatedTimeSeconds = estimatedTimeSeconds;
        this.estimatedFilamentMm = estimatedFilamentMm;
        this.estimatedFilamentGrams = estimatedFilamentGrams;
    }
}
