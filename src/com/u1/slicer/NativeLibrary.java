package com.u1.slicer;

import com.u1.slicer.data.ModelInfo;
import com.u1.slicer.data.SliceConfig;
import com.u1.slicer.data.SliceResult;
import com.u1.slicer.viewer.NativePreviewMesh;

/**
 * Pont JNI minimal vers libprusaslicer-jni.so, le moteur Snapmaker
 * Orca 2.2.4 du projet « Your One Slicer for Android »
 * (taylormadearmy/u1-slicer-for-android v5.0.15, AGPL-3.0).
 * Seules les methodes utilisees par Snapmaker Home sont declarees ;
 * les noms de package/classe/methodes sont ceux attendus par le
 * moteur natif. Licence : assets/LICENSE-AGPL-3.0.txt, mentions :
 * assets/NOTICE-slicer.txt, sources dans le kit de partage.
 */
public class NativeLibrary {

    public interface ProgressListener {
        void onProgress(int percentage, String stage);
    }

    private static final boolean LOADED = load();

    private static boolean load() {
        try {
            System.loadLibrary("prusaslicer-jni");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isLoaded() {
        return LOADED;
    }

    public volatile ProgressListener progressListener;

    /** Appele par le moteur natif pendant le tranchage. */
    public void onSliceProgress(int percentage, String stage) {
        ProgressListener listener = progressListener;
        if (listener != null) {
            listener.onProgress(percentage, stage == null ? "" : stage);
        }
    }

    public native String getCoreVersion();

    public native void configureDiagnostics(String path);

    public native String getDiagnosticsState();

    public native boolean loadModel(String path);

    public native boolean loadModelForPlate(String path, int plateIdx);

    public native void clearModel();

    public native void cancelSlice();

    public native ModelInfo getModelInfo();

    public native NativePreviewMesh getPreparePreviewMesh(int maxTriangles);

    public native SliceResult slice(SliceConfig config);

    public native String getGcodePreview(int maxLines);

    public native int nativeGetPlateCount();

    public native String nativeGetPlateData(int plateIndex);

    public native String nativeGetProjectConfig();
}
