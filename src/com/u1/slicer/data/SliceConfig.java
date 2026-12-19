package com.u1.slicer.data;

/*
 * Pont JNI vers le moteur Snapmaker Orca Android
 * (taylormadearmy/u1-slicer-for-android v5.0.15, AGPL-3.0).
 * Champs et valeurs par defaut identiques a l'interface native
 * attendue par libprusaslicer-jni.so. Voir assets/NOTICE-slicer.txt
 * et assets/LICENSE-AGPL-3.0.txt ; sources fournies dans le kit.
 */
public class SliceConfig {
    public float layerHeight = 0.2f;
    public float firstLayerHeight = 0.3f;
    public int perimeters = 2;
    public int topSolidLayers = 5;
    public int bottomSolidLayers = 4;
    public float fillDensity = 0.15f;
    public String fillPattern = "gyroid";
    public String ironingType = "";
    public float printSpeed = 200f;
    public float travelSpeed = 500f;
    public float firstLayerSpeed = 50f;
    public int nozzleTemp = 210;
    public int bedTemp = 60;
    public float retractLength = 0.8f;
    public float retractSpeed = 45f;
    public boolean supportEnabled = false;
    public String supportType = "normal(auto)";
    public float supportAngle = 45f;
    public int supportFilament = 0;
    public int supportInterfaceFilament = 0;
    public int skirtLoops = 0;
    public float skirtDistance = 6f;
    public float brimWidth = 0f;
    public float bedSizeX = 270f;
    public float bedSizeY = 270f;
    public float maxPrintHeight = 270f;
    public float nozzleDiameter = 0.4f;
    public float filamentDiameter = 1.75f;
    public String filamentType = "PLA";
    public String[] filamentTypes = new String[0];
    public int extruderCount = 1;
    public int[] extruderTemps = new int[0];
    public float[] extruderRetractLength = new float[0];
    public float[] extruderRetractSpeed = new float[0];
    public boolean wipeTowerEnabled = false;
    public float wipeTowerX = 170f;
    public float wipeTowerY = 140f;
    public float wipeTowerWidth = 60f;
    public String machineStartGcode = "";
    public String machineEndGcode = "";
    public String machineChangeFilamentGcode = "";
    public String machineTarget = "SNAPMAKER_U1";
    public String bambuExplicitOverrides = "";
    public float[] filamentFlowRatios = new float[0];
    public float[] filamentMaxVolumetricSpeeds = new float[0];
    public int[] filamentFanMinSpeeds = new int[0];
    public int[] filamentFanMaxSpeeds = new int[0];
    public int[] filamentOverhangFanSpeeds = new int[0];
    public int[] filamentAdditionalCoolingFanSpeeds = new int[0];
    public float[] filamentSlowDownLayerTimes = new float[0];
    public float[] filamentSlowDownMinSpeeds = new float[0];
    public int[] filamentCloseFanFirstLayers = new int[0];
    public int[] filamentFullFanSpeedLayers = new int[0];
    public int[] filamentEnablePressureAdvance = new int[0];
    public float[] filamentPressureAdvances = new float[0];
    public float[] filamentMinimalPurgeOnWipeTower = new float[0];
    public int[] filamentNozzleTempInitialLayers = new int[0];
    public int[] filamentBedTempInitialLayers = new int[0];
    public float[] filamentCosts = new float[0];
    public String mixedFilamentDefinitions = "";
}
