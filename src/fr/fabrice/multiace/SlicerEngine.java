package fr.fabrice.multiace;

import android.content.Context;
import android.os.Build;

import com.u1.slicer.NativeLibrary;
import com.u1.slicer.data.ModelInfo;
import com.u1.slicer.data.SliceConfig;
import com.u1.slicer.data.SliceResult;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tranchage dans l'application (v9.0) avec le moteur Snapmaker Orca
 * Android embarque (Your One Slicer, AGPL-3.0, voir
 * assets/NOTICE-slicer.txt). Un seul tranchage a la fois, en
 * arriere-plan (thread de l'appelant), progression et annulation.
 * Le G-code produit est copie dans la bibliotheque MakerWorld.
 */
final class SlicerEngine {

    interface Progress {
        void onProgress(int percentage, String stage);
    }

    static final class Outcome {
        boolean ok;
        boolean cancelled;
        String error = "";
        File gcodeFile;
        int totalLayers;
        float estimatedTimeSeconds;
        float estimatedFilamentGrams;
        float estimatedFilamentMm;
        String modelInfo = "";
        String filamentPerHead = "";
        String diagnostic = "";
    }

    private static final long MAX_MODEL_BYTES = 150L * 1024 * 1024;
    private static final Object LOCK = new Object();
    private static NativeLibrary nativeLibrary;
    private static volatile boolean slicing;
    // Préparation embed réutilisée entre plateaux du même modèle
    // et des mêmes réglages : le moteur et le G-code ne changent pas.
    private static String cachedEmbedKey = "";
    private static Map<String, Object> cachedEmbedConfig;
    private static int cachedFastObjectSupportChanges;
    private static boolean cachedFastObjectSettingsSkipped;

    private SlicerEngine() {
    }

    static boolean isAvailable() {
        return NativeLibrary.isLoaded();
    }

    static boolean isSlicing() {
        return slicing;
    }

    static void cancel() {
        NativeLibrary lib = nativeLibrary;
        if (lib != null && slicing) {
            try {
                lib.cancelSlice();
            } catch (Throwable ignored) {
            }
        }
    }

    static String coreVersion() {
        try {
            return library().getCoreVersion();
        } catch (Throwable t) {
            return "inconnue";
        }
    }

    private static NativeLibrary library() {
        synchronized (LOCK) {
            if (nativeLibrary == null) {
                nativeLibrary = new NativeLibrary();
            }
            return nativeLibrary;
        }
    }

    /**
     * Tranche un .3mf (converti -U1.3mf de preference) ou un .stl.
     * summary/mapping servent aux temperatures et au nombre de tetes.
     * Bloquant : appeler hors thread UI.
     */
    static Outcome slice(Context context, File model,
            ThreeMfConverter.Summary summary, int[] filamentToHead,
            SlicerLogic.Overrides overrides, Progress progress) {
        return slice(context, model, summary, filamentToHead,
                overrides, progress, -1, "");
    }

    /**
     * Tranche un plateau précis (plateIndex 0-based, -1 = fichier
     * entier / plateau par défaut du moteur). outputSuffix
     * distingue les G-code quand on tranche tous les plateaux.
     */
    static Outcome slice(Context context, File model,
            ThreeMfConverter.Summary summary, int[] filamentToHead,
            SlicerLogic.Overrides overrides, Progress progress,
            int plateIndex, String outputSuffix) {
        return slice(context, model, summary, filamentToHead,
                overrides, progress, plateIndex, outputSuffix, null);
    }

    /**
     * Tranchage multi-couleurs : plan non null = filaments
     * virtuels du plateau, G-code réécrit vers les têtes
     * physiques avec échanges ACE (MultiColorLogic).
     */
    static Outcome slice(Context context, File model,
            ThreeMfConverter.Summary summary, int[] filamentToHead,
            SlicerLogic.Overrides overrides, Progress progress,
            int plateIndex, String outputSuffix,
            MultiColorLogic.Plan multiColorPlan) {
        Outcome outcome = new Outcome();
        StringBuilder diagnostic = new StringBuilder();
        diagnostic.append("U1 Home 12.5 — diagnostic slicer\n");
        diagnostic.append("Appareil : ").append(Build.MANUFACTURER)
                .append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" · ABI ").append(joinAbis()).append('\n');
        if (!NativeLibrary.isLoaded()) {
            outcome.error = I18n.t("Le moteur de tranchage ne peut pas demarrer ")
                    + I18n.t("sur ce telephone (processeur non arm64 ?). Utilise ")
                    + I18n.t("le repli « slicer externe » ci-dessous.");
            diagnostic.append(I18n.t("Moteur natif : non charge\n"));
            outcome.diagnostic = diagnostic.toString();
            return outcome;
        }
        if (model == null || !model.isFile()) {
            outcome.error = I18n.t("Fichier modele introuvable.");
            outcome.diagnostic = diagnostic.toString();
            return outcome;
        }
        if (model.length() > MAX_MODEL_BYTES) {
            outcome.error = I18n.t("Modele trop gros pour trancher sur le ")
                    + "telephone (" + MakerWorldLogic.formatSize(
                            model.length()) + ").";
            outcome.diagnostic = diagnostic.toString();
            return outcome;
        }
        synchronized (LOCK) {
            if (slicing) {
                outcome.error = I18n.t("Un tranchage est deja en cours.");
                outcome.diagnostic = diagnostic.toString();
                return outcome;
            }
            slicing = true;
        }
        try {
            NativeLibrary lib = library();
            diagnostic.append("Moteur : ").append(safeCoreVersion(lib))
                    .append('\n');
            diagnostic.append(I18n.t("Fichier : ")).append(model.getName())
                    .append(" (").append(MakerWorldLogic.formatSize(
                            model.length())).append(")\n");
            diagnostic.append("Tranchage rapide : ")
                    .append(overrides != null && overrides.fast
                            ? "oui" : "non").append('\n');

            File workDir = new File(context.getCacheDir(), "slicer");
            if (!workDir.exists()) {
                workDir.mkdirs();
            }
            try {
                lib.configureDiagnostics(
                        new File(workDir, "diagnostics.json")
                                .getAbsolutePath());
            } catch (Throwable ignored) {
            }

            String name = model.getName().toLowerCase(Locale.ROOT);
            boolean isStl = name.endsWith(".stl");
            int extruderCount = multiColorPlan != null
                    ? Math.max(1, multiColorPlan.slotCount())
                    : extruderCount(summary, filamentToHead);
            diagnostic.append("Tetes : ").append(extruderCount)
                    .append(multiColorPlan != null
                            && multiColorPlan.needsRewrite()
                            ? " (filaments virtuels MultiACE)" : "")
                    .append('\n');

            File toLoad = model;
            Map<String, Object> embedConfig = null;
            int fastObjectSupportChanges = 0;
            boolean fastObjectSettingsSkipped = false;
            if (!isStl) {
                if (progress != null) {
                    progress.onProgress(2, I18n.t("Preparation du profil U1"));
                }
                toLoad = new File(workDir, "modele-a-trancher.3mf");
                String embedKey = embedKey(model, overrides,
                        extruderCount);
                long prepStart = System.currentTimeMillis();
                if (embedKey.equals(cachedEmbedKey)
                        && cachedEmbedConfig != null
                        && toLoad.isFile() && toLoad.length() > 0) {
                    embedConfig = cachedEmbedConfig;
                    fastObjectSupportChanges =
                            cachedFastObjectSupportChanges;
                    fastObjectSettingsSkipped =
                            cachedFastObjectSettingsSkipped;
                    diagnostic.append("Preparation : cache reutilise\n");
                } else {
                    SlicerLogic.EmbedResult embed =
                            SlicerLogic.embedFile(
                            model, toLoad,
                            readAsset(context,
                                    "orca_profiles/printer/snapmaker_u1.json"),
                            readAsset(context,
                                    "orca_profiles/process/standard_0.20mm.json"),
                            readAsset(context,
                                    "orca_profiles/filament/pla.json"),
                            overrides, extruderCount);
                    if (!embed.ok) {
                        cachedEmbedKey = "";
                        cachedEmbedConfig = null;
                        cachedFastObjectSupportChanges = 0;
                        cachedFastObjectSettingsSkipped = false;
                        outcome.error = embed.error;
                        outcome.diagnostic = diagnostic.toString();
                        return outcome;
                    }
                    embedConfig = embed.config;
                    fastObjectSupportChanges =
                            embed.fastObjectSupportChanges;
                    fastObjectSettingsSkipped =
                            embed.fastObjectSettingsSkipped;
                    cachedEmbedKey = embedKey;
                    cachedEmbedConfig = embedConfig;
                    cachedFastObjectSupportChanges =
                            fastObjectSupportChanges;
                    cachedFastObjectSettingsSkipped =
                            fastObjectSettingsSkipped;
                }
                diagnostic.append("Preparation : ")
                        .append(System.currentTimeMillis() - prepStart)
                        .append(" ms\n");
                diagnostic.append("Profil embarque : ")
                        .append(embedConfig.size()).append(" cles\n");
                if (overrides != null && overrides.fast) {
                    diagnostic.append(
                            "Supports par objet convertis : ")
                            .append(fastObjectSupportChanges)
                            .append('\n');
                    if (fastObjectSettingsSkipped) {
                        diagnostic.append("Supports par objet : ")
                                .append("model_settings trop gros, ")
                                .append("original conserve\n");
                    }
                }
            } else {
                // STL : copie dans le dossier de travail, le G-code
                // sortira a cote (output.gcode).
                toLoad = new File(workDir, "modele-a-trancher.stl");
                copyFile(model, toLoad);
            }
            File output = new File(workDir, "output.gcode");
            if (output.exists()) {
                output.delete();
            }

            if (progress != null) {
                progress.onProgress(5, I18n.t("Chargement du modele"));
            }
            lib.clearModel();
            boolean loaded = plateIndex >= 0 && !isStl
                    ? lib.loadModelForPlate(
                            toLoad.getAbsolutePath(), plateIndex)
                    : lib.loadModel(toLoad.getAbsolutePath());
            diagnostic.append("Plateau : ").append(
                    plateIndex >= 0 ? String.valueOf(plateIndex + 1)
                            : "defaut/tous").append('\n');
            if (!loaded) {
                outcome.error = I18n.t("Le moteur n'a pas pu lire ce fichier. ")
                        + I18n.t("Verifie qu'il s'agit bien du fichier converti ")
                        + I18n.t("« -U1.3mf », ou essaie le slicer externe.");
                diagnostic.append("loadModel : echec\n");
                appendNativeDiagnostics(lib, diagnostic);
                outcome.diagnostic = diagnostic.toString();
                return outcome;
            }
            ModelInfo info = null;
            try {
                info = lib.getModelInfo();
            } catch (Throwable ignored) {
            }
            if (info != null) {
                outcome.modelInfo = String.format(Locale.ROOT,
                        "%.0f x %.0f x %.0f mm · %d triangles",
                        info.sizeX, info.sizeY, info.sizeZ,
                        info.triangleCount);
                diagnostic.append("Modele : ").append(outcome.modelInfo)
                        .append('\n');
                long freeBytes = freeMemoryBytes(context);
                diagnostic.append(I18n.t("Memoire libre : "))
                        .append(freeBytes / (1024 * 1024))
                        .append(" Mo\n");
                String refusal = SlicerLogic.triangleRefusal(
                        info.triangleCount, freeBytes);
                if (!refusal.isEmpty()) {
                    outcome.error = refusal;
                    outcome.diagnostic = diagnostic.toString();
                    return outcome;
                }
                if (SlicerLogic.isHeavy(info.triangleCount)
                        && progress != null) {
                    progress.onProgress(6, SlicerLogic.heavyWarning(
                            info.triangleCount));
                }
            }

            SliceConfig config = buildConfig(context, summary,
                    filamentToHead, overrides, extruderCount, embedConfig,
                    isStl);
            diagnostic.append("Reglages natifs : remplissage=")
                    .append(Math.round(config.fillDensity * 100))
                    .append("% ").append(config.fillPattern)
                    .append(" supports=")
                    .append(config.supportEnabled
                            ? config.supportType : "non")
                    .append(" repassage=").append(config.ironingType)
                    .append('\n');
            if (embedConfig != null) {
                diagnostic.append("Profil rapide : resolution=")
                        .append(stringValue(
                                embedConfig.get("resolution")))
                        .append(" murs=").append(stringValue(
                                embedConfig.get("wall_generator")))
                        .append(" fuzzy=").append(stringValue(
                                embedConfig.get("fuzzy_skin")))
                        .append(" repassage=").append(stringValue(
                                embedConfig.get("ironing_type")))
                        .append('\n');
            }
            lib.progressListener = new NativeLibrary.ProgressListener() {
                @Override public void onProgress(int percentage,
                        String stage) {
                    if (progress != null) {
                        progress.onProgress(Math.max(5,
                                Math.min(99, percentage)), stage);
                    }
                }
            };
            SliceResult result;
            long sliceStart = System.currentTimeMillis();
            try {
                result = lib.slice(config);
            } finally {
                lib.progressListener = null;
            }
            if (result == null) {
                outcome.error = I18n.t("Le moteur de tranchage n'a pas repondu. ")
                        + I18n.t("Essaie le slicer externe, et envoie-moi le ")
                        + I18n.t("diagnostic si ca recommence.");
                appendNativeDiagnostics(lib, diagnostic);
                outcome.diagnostic = diagnostic.toString();
                return outcome;
            }
            diagnostic.append("Tranchage natif : ")
                    .append(System.currentTimeMillis() - sliceStart)
                    .append(" ms\n");
            outcome.cancelled = result.cancelled;
            diagnostic.append("Resultat natif : success=")
                    .append(result.success)
                    .append(" cancelled=").append(result.cancelled)
                    .append(I18n.t(" couches=")).append(result.totalLayers)
                    .append(" temps=").append(result.estimatedTimeSeconds)
                    .append("s filament=")
                    .append(result.estimatedFilamentGrams).append("g\n");
            if (!result.errorMessage.isEmpty()) {
                diagnostic.append(I18n.t("Erreur native : "))
                        .append(result.errorMessage).append('\n');
            }
            if (result.cancelled) {
                outcome.error = "Tranchage annule.";
                outcome.diagnostic = diagnostic.toString();
                return outcome;
            }
            File produced = result.gcodePath.isEmpty()
                    ? output : new File(result.gcodePath);
            if (!result.success || !produced.isFile()
                    || produced.length() == 0) {
                outcome.error = I18n.t("Tranchage en echec")
                        + (result.errorMessage.isEmpty() ? "."
                                : " : " + result.errorMessage)
                        + I18n.t(" Essaie le slicer externe en attendant.");
                appendNativeDiagnostics(lib, diagnostic);
                outcome.diagnostic = diagnostic.toString();
                return outcome;
            }
            if (multiColorPlan != null && multiColorPlan.needsRewrite()) {
                if (progress != null) {
                    progress.onProgress(98,
                            I18n.t("Échanges de bobines MultiACE"));
                }
                File rewritten = new File(workDir,
                        "output-multicolor.gcode");
                int swaps = MultiColorLogic.rewriteGcode(produced,
                        rewritten, multiColorPlan);
                produced = rewritten;
                diagnostic.append("MultiACE virtuel : ")
                        .append(multiColorPlan.slotCount())
                        .append(" filaments, ").append(swaps)
                        .append(" échange(s) de bobine inséré(s)\n");
            }
            String destinationName =
                    SlicerLogic.gcodeName(model.getName());
            if (outputSuffix != null && !outputSuffix.isEmpty()) {
                destinationName = destinationName.replace(
                        ".gcode", outputSuffix + ".gcode");
            }
            File destination = new File(
                    MakerWorldView.libraryDir(context),
                    destinationName);
            copyFile(produced, destination);
            // Miniature image embarquée (v9.3) : visible écran U1,
            // Moonraker et onglet Fichiers. Jamais bloquant.
            if (progress != null) {
                progress.onProgress(99, "Miniature image");
            }
            android.graphics.Bitmap thumb =
                    GcodeThumbnailRenderer.ensureThumbnail(destination,
                            isStl ? null : model, null,
                            plateIndex, plateIndex >= 0);
            diagnostic.append("Miniature : ")
                    .append(thumb != null ? "48x48 + 300x300 PNG"
                            : I18n.t("non generee"))
                    .append('\n');
            outcome.ok = true;
            outcome.gcodeFile = destination;
            outcome.totalLayers = result.totalLayers;
            outcome.estimatedTimeSeconds = result.estimatedTimeSeconds;
            outcome.estimatedFilamentGrams = result.estimatedFilamentGrams;
            outcome.filamentPerHead = readFilamentPerHead(outcome.gcodeFile);
            outcome.estimatedFilamentMm = result.estimatedFilamentMm;
            diagnostic.append("G-code : ").append(destination.getName())
                    .append(" (").append(MakerWorldLogic.formatSize(
                            destination.length())).append(")\n");
            outcome.diagnostic = diagnostic.toString();
            if (progress != null) {
                progress.onProgress(100, "Tranchage termine");
            }
            return outcome;
        } catch (Throwable t) {
            outcome.error = t instanceof OutOfMemoryError
                    ? I18n.t("Mémoire du téléphone pleine pendant le ")
                            + I18n.t("tranchage de ce modèle lourd. Ferme ")
                            + I18n.t("les autres applications et réessaie, ")
                            + I18n.t("ou tranche-le sur un ordinateur.")
                    : "Tranchage impossible : "
                            + (t.getMessage() == null
                                    ? t.getClass().getSimpleName()
                                    : t.getMessage());
            diagnostic.append("Exception : ").append(t).append('\n');
            outcome.diagnostic = diagnostic.toString();
            return outcome;
        } finally {
            synchronized (LOCK) {
                slicing = false;
            }
        }
    }


    private static String embedKey(File model,
            SlicerLogic.Overrides overrides, int extruderCount) {
        return model.getAbsolutePath() + "|" + model.length() + "|"
                + model.lastModified() + "|" + extruderCount + "|"
                + (overrides == null ? "auteur"
                        : overrides.layerHeight + "/"
                                + overrides.infillPercent + "/"
                                + overrides.wallLoops + "/"
                                + overrides.supports + "/"
                                + overrides.fast);
    }

    private static long freeMemoryBytes(Context context) {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) context
                            .getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo info =
                    new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            return info.availMem;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String readFilamentPerHead(File gcode) {
        if (gcode == null) {
            return "";
        }
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(gcode);
            byte[] buffer = new byte[65536];
            int read = in.read(buffer);
            in.close();
            if (read <= 0) {
                return "";
            }
            String head = new String(buffer, 0, read, "UTF-8");
            java.util.List<String> lines = SlicerLogic.filamentPerHead(head);
            StringBuilder out = new StringBuilder();
            for (String line : lines) {
                if (out.length() > 0) {
                    out.append(" · ");
                }
                out.append(line);
            }
            return out.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static int extruderCount(ThreeMfConverter.Summary summary,
            int[] filamentToHead) {
        if (filamentToHead != null && filamentToHead.length > 0) {
            int max = 0;
            for (int head : filamentToHead) {
                max = Math.max(max, head);
            }
            return Math.max(1, Math.min(
                    MultiColorLogic.MAX_VIRTUAL, max + 1));
        }
        if (summary != null && !summary.filaments.isEmpty()) {
            return Math.max(1, Math.min(
                    MultiColorLogic.MAX_VIRTUAL,
                    summary.filaments.size()));
        }
        return 1;
    }

    /**
     * Le moteur applique toujours certaines valeurs SliceConfig par
     * dessus le profil embarque (parois, couches pleines, vitesses,
     * bordure, tour) : on les remplit depuis le profil embarque pour
     * garder les reglages auteur, sauf choix explicite dans l'ecran.
     */
    private static SliceConfig buildConfig(Context context,
            ThreeMfConverter.Summary summary, int[] filamentToHead,
            SlicerLogic.Overrides overrides, int extruderCount,
            Map<String, Object> embed, boolean isStl) throws Exception {
        SliceConfig config = new SliceConfig();
        config.machineTarget = "SNAPMAKER_U1";
        config.extruderCount = extruderCount;
        config.bedSizeX = 270f;
        config.bedSizeY = 270f;
        config.maxPrintHeight = 270f;
        config.nozzleDiameter = 0.4f;

        // Couche : 0 = laisser le profil embarque decider.
        config.layerHeight = overrides != null && overrides.layerHeight > 0
                ? overrides.layerHeight : 0f;
        if (isStl) {
            config.layerHeight = overrides != null
                    && overrides.layerHeight > 0
                    ? overrides.layerHeight : 0.2f;
            config.firstLayerHeight = Math.max(config.layerHeight, 0.2f);
            config.fillDensity = overrides != null
                    && overrides.infillPercent >= 0
                    ? overrides.infillPercent / 100f : 0.15f;
            config.supportEnabled = overrides != null
                    && overrides.supports == 1;
            config.supportType = overrides != null && overrides.fast
                    ? "normal(auto)" : "tree(auto)";
            config.fillPattern = overrides != null && overrides.fast
                    ? "grid" : "gyroid";
            config.ironingType = overrides != null && overrides.fast
                    ? "no ironing" : "";
        } else {
            // Aligner aussi SliceConfig sur le profil embarque :
            // ses valeurs par defaut Java (gyroid, supports non,
            // densite 15 %) ne doivent pas ecraser le fichier
            // auteur si le natif les applique par-dessus.
            config.firstLayerHeight = floatFromEmbed(embed,
                    "initial_layer_print_height", 0.2f);
            config.fillDensity = overrides != null
                    && overrides.infillPercent >= 0
                    ? overrides.infillPercent / 100f
                    : percentFromEmbed(embed,
                            "sparse_infill_density", 0.15f);
            config.fillPattern = stringFromEmbed(embed,
                    "sparse_infill_pattern", "grid");
            config.ironingType = stringFromEmbed(embed,
                    "ironing_type", "no ironing");
            config.supportEnabled = overrides != null
                    && overrides.supports >= 0
                    ? overrides.supports == 1
                    : boolFromEmbed(embed, "enable_support", false);
            config.supportType = stringFromEmbed(embed,
                    "support_type", "normal(auto)");
            config.supportAngle = floatFromEmbed(embed,
                    "support_threshold_angle", 45f);
            config.skirtDistance = floatFromEmbed(embed,
                    "skirt_distance", 6f);
            config.retractLength = floatFromEmbed(embed,
                    "retraction_length", 0.8f);
            config.retractSpeed = floatFromEmbed(embed,
                    "retraction_speed", 45f);
        }
        config.perimeters = overrides != null && overrides.wallLoops > 0
                ? overrides.wallLoops
                : intFromEmbed(embed, "wall_loops", 2);
        config.topSolidLayers = intFromEmbed(embed, "top_shell_layers", 5);
        config.bottomSolidLayers = intFromEmbed(embed,
                "bottom_shell_layers", 4);
        config.printSpeed = floatFromEmbed(embed, "outer_wall_speed", 200f);
        config.travelSpeed = floatFromEmbed(embed, "travel_speed", 500f);
        config.firstLayerSpeed = floatFromEmbed(embed,
                "initial_layer_speed", 50f);
        config.skirtLoops = intFromEmbed(embed, "skirt_loops", 0);
        config.brimWidth = floatFromEmbed(embed, "brim_width", 0f);
        config.wipeTowerEnabled = extruderCount > 1;
        config.wipeTowerX = floatFromEmbed(embed, "wipe_tower_x", 170f);
        config.wipeTowerY = floatFromEmbed(embed, "wipe_tower_y", 140f);
        config.wipeTowerWidth = floatFromEmbed(embed, "prime_tower_width",
                60f);

        // Temperatures et types par tete, depuis le resume auteur.
        List<String> types = new ArrayList<>();
        int[] temps = new int[extruderCount];
        int bedTemp = 60;
        for (int head = 0; head < extruderCount; head++) {
            temps[head] = 220;
            types.add("PLA");
        }
        if (summary != null) {
            for (int i = 0; i < summary.filaments.size(); i++) {
                int head = filamentToHead != null
                        && i < filamentToHead.length
                        ? filamentToHead[i] : i;
                if (head < 0 || head >= extruderCount) {
                    continue;
                }
                ThreeMfConverter.Filament filament =
                        summary.filaments.get(i);
                int nozzle = parseInt(filament.nozzleTemp, 0);
                if (nozzle > 0) {
                    temps[head] = nozzle;
                }
                int bed = parseInt(filament.bedTemp, 0);
                if (bed > 0) {
                    bedTemp = bed;
                }
                if (!filament.type.isEmpty()) {
                    types.set(head, filament.type);
                }
            }
        }
        config.extruderTemps = temps;
        config.nozzleTemp = temps[0];
        config.bedTemp = bedTemp;
        config.filamentTypes = types.toArray(new String[0]);
        config.filamentType = types.get(0);

        if (isStl) {
            // Sans profil embarque, les templates machine U1 viennent
            // du profil imprimante des assets.
            Map<String, Object> printer = parseJsonMap(readAsset(context,
                    "orca_profiles/printer/snapmaker_u1.json"));
            config.machineStartGcode = stringValue(
                    printer.get("machine_start_gcode"));
            config.machineEndGcode = stringValue(
                    printer.get("machine_end_gcode"));
            config.machineChangeFilamentGcode = stringValue(
                    printer.get("change_filament_gcode"));
        }
        return config;
    }


    private static String stringFromEmbed(Map<String, Object> embed,
            String key, String fallback) {
        if (embed == null) {
            return fallback;
        }
        Object value = embed.get(key);
        if (value instanceof List && !((List<?>) value).isEmpty()) {
            value = ((List<?>) value).get(0);
        }
        String text = stringValue(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text)
                ? fallback : text;
    }

    private static boolean boolFromEmbed(Map<String, Object> embed,
            String key, boolean fallback) {
        String text = stringFromEmbed(embed, key, "")
                .toLowerCase(Locale.ROOT);
        if ("1".equals(text) || "true".equals(text)
                || "yes".equals(text)) {
            return true;
        }
        if ("0".equals(text) || "false".equals(text)
                || "no".equals(text)) {
            return false;
        }
        return fallback;
    }

    private static float percentFromEmbed(Map<String, Object> embed,
            String key, float fallback) {
        String text = stringFromEmbed(embed, key, "")
                .replace("%", "").trim();
        try {
            float value = Float.parseFloat(text);
            return value > 1f ? value / 100f : value;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String safeCoreVersion(NativeLibrary lib) {
        try {
            return lib.getCoreVersion();
        } catch (Throwable t) {
            return "inconnue";
        }
    }

    private static void appendNativeDiagnostics(NativeLibrary lib,
            StringBuilder diagnostic) {
        try {
            String state = lib.getDiagnosticsState();
            if (state != null && !state.isEmpty()) {
                diagnostic.append(I18n.t("Diagnostic natif : "))
                        .append(state.length() > 2000
                                ? state.substring(0, 2000) : state)
                        .append('\n');
            }
        } catch (Throwable ignored) {
        }
    }

    private static String joinAbis() {
        StringBuilder sb = new StringBuilder();
        for (String abi : Build.SUPPORTED_ABIS) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(abi);
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJsonMap(String json) {
        Object parsed = MiniJson.parse(json);
        return parsed instanceof Map
                ? (Map<String, Object>) parsed
                : new java.util.LinkedHashMap<String, Object>();
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int intFromEmbed(Map<String, Object> embed, String key,
            int fallback) {
        if (embed == null) {
            return fallback;
        }
        return parseInt(stringValue(embed.get(key)), fallback);
    }

    private static float floatFromEmbed(Map<String, Object> embed,
            String key, float fallback) {
        if (embed == null) {
            return fallback;
        }
        Object value = embed.get(key);
        if (value instanceof List && !((List<?>) value).isEmpty()) {
            value = ((List<?>) value).get(0);
        }
        try {
            return Float.parseFloat(stringValue(value).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int parseInt(String text, int fallback) {
        if (text == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            try {
                return Math.round(Float.parseFloat(text.trim()));
            } catch (Exception ignored) {
                return fallback;
            }
        }
    }

    private static String readAsset(Context context, String path)
            throws Exception {
        InputStream in = context.getAssets().open(path);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void copyFile(File from, File to) throws Exception {
        FileInputStream in = new FileInputStream(from);
        try {
            FileOutputStream out = new FileOutputStream(to);
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }
}
