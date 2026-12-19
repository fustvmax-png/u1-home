package fr.fabrice.multiace;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;
import java.util.Enumeration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Convertisseur maison Bambu/Orca 3MF -> Snapmaker U1, pur Java
 * (aucun import Android, aucun code tiers) pour rester testable
 * hors ligne. Un 3MF est un ZIP : la géométrie, les plaques, la
 * peinture et les réglages process/par pièce de l'auteur sont
 * recopiés tels quels ; seuls l'imprimante, le plateau, les profils
 * filament et le G-code machine/embarqué Bambu sont adaptés.
 *
 * Limites connues : les bornes sont approximatives (sommets bruts +
 * translations des items, sans appliquer rotations/échelles), la
 * peinture n'est pas remappée au niveau des triangles (avertissement
 * si les filaments sont remappés), et les limites machine de l'auteur
 * (vitesses/accélérations max) sont conservées telles quelles.
 */
final class ThreeMfConverter {

    private ThreeMfConverter() {
    }

    /** Filament source ; index 1-based (comme extruder="n"). */
    static final class Filament {
        int index; // compacté 1-based après retrait des inutilisés
        int sourceIndex; // 1-based dans le fichier d'origine
        String color = "";
        String type = "";
        String settingsId = "";
        String nozzleTemp = "";
        String bedTemp = "";
    }

    /** Un plateau du projet (multi-plateaux, v10.2). */
    static final class PlateInfo {
        int index; // 0-based, ordre dans le fichier
        int platerId; // id auteur (1-based), ou index+1
        String name = "";
        List<String> objectNames = new ArrayList<>();
        /** Filaments source (1-based) utilisés sur ce plateau. */
        List<Integer> usedSourceFilaments = new ArrayList<>();
    }

    /** Objet placé sur un plateau, bornes locales 270 x 270. */
    static final class ObjectPlacement {
        int itemIndex;
        String objectId = "";
        String name = "";
        int plateIndex;
        double minX;
        double minY;
        double maxX;
        double maxY;
    }

    static final class Summary {
        boolean ok;
        String error = "";
        String sourcePrinter = "";
        String processName = "";
        int plateCount = 1;
        List<PlateInfo> plates = new ArrayList<>();
        List<ObjectPlacement> placements = new ArrayList<>();
        List<Filament> filaments = new ArrayList<>();
        int sourceFilamentCount;
        List<Integer> removedUnusedFilaments = new ArrayList<>();
        String layerHeight = "";
        String wallLoops = "";
        String infill = "";
        String supports = "";
        String speeds = "";
        boolean hasAuthorProfile;
        boolean alreadyU1;
        boolean hasPaint;
        boolean detailedAnalysis = true;
        double boundsWidthMm;
        double boundsDepthMm;
        boolean outOfBed;
        List<String> kept = new ArrayList<>();
        List<String> adapted = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        String summaryText() {
            if (!ok) {
                return I18n.t("Conversion impossible : ")
                        + (error == null || error.isEmpty()
                                ? I18n.t("fichier illisible.") : error);
            }
            StringBuilder sb = new StringBuilder();
            sb.append(I18n.t("Imprimante source : "))
                    .append(sourcePrinter.isEmpty()
                            ? I18n.t("Inconnue") : sourcePrinter);
            if (!processName.isEmpty()) {
                sb.append("\nProfil process : ").append(processName);
            } else if (!hasAuthorProfile) {
                sb.append(I18n.t("\nProfil process : aucun (réglages génériques")
                        + I18n.t(" U1 seront appliqués)"));
            }
            sb.append("\nPlaques : ").append(plateCount);
            sb.append("\nFilaments : ").append(filaments.size());
            for (Filament f : filaments) {
                sb.append("\n  ").append(f.index).append(". ");
                if (!f.color.isEmpty()) {
                    sb.append(f.color).append(' ');
                }
                sb.append(f.type.isEmpty() ? "PLA" : f.type);
                if (!f.nozzleTemp.isEmpty() || !f.bedTemp.isEmpty()) {
                    sb.append(" — buse ").append(
                            f.nozzleTemp.isEmpty() ? "?" : f.nozzleTemp)
                            .append(I18n.t(" °C, plateau ")).append(
                                    f.bedTemp.isEmpty() ? "?" : f.bedTemp)
                            .append(" °C");
                }
            }
            if (!layerHeight.isEmpty()) {
                sb.append(I18n.t("\nCouche : ")).append(layerHeight).append(" mm");
            }
            if (!wallLoops.isEmpty()) {
                sb.append(I18n.t("\nParois : ")).append(wallLoops);
            }
            if (!infill.isEmpty()) {
                sb.append(I18n.t("\nRemplissage : ")).append(infill);
            }
            if (!supports.isEmpty()) {
                sb.append(I18n.t("\nSupports : ")).append(supports);
            }
            if (!speeds.isEmpty()) {
                sb.append("\nVitesses : ").append(speeds);
            }
            if (boundsWidthMm > 0 || boundsDepthMm > 0) {
                sb.append("\nDimensions approx. : ")
                        .append(fmtMm(boundsWidthMm)).append(" x ")
                        .append(fmtMm(boundsDepthMm)).append(" mm");
            }
            appendSection(sb, I18n.t("Gardé"), kept);
            appendSection(sb, I18n.t("Adapté"), adapted);
            appendSection(sb, I18n.t("Avertissements"), warnings);
            return sb.toString();
        }

        private static void appendSection(StringBuilder sb, String title,
                List<String> lines) {
            sb.append("\n\n").append(title).append(" :");
            if (lines == null || lines.isEmpty()) {
                sb.append(I18n.t("\n- Aucun"));
                return;
            }
            for (String line : lines) {
                sb.append("\n- ").append(line);
            }
        }
    }

    static final class Result {
        boolean ok;
        String error = "";
        byte[] data;
        Summary summary;
        List<String> removedKeys = new ArrayList<>();
    }

    interface ProgressListener { void onProgress(int percent); }

    /** Résumé + miniatures plateaux, lus en une seule passe ZIP. */
    static final class Analysis {
        Summary summary;
        final Map<Integer, byte[]> platePngs = new java.util.TreeMap<>();
    }

    // ------------------------------------------------------------------
    // Constantes
    // ------------------------------------------------------------------

    private static final double BED_MM = 270.0;
    private static final long MAX_TOTAL_BYTES = 512L * 1024 * 1024;
    private static final int MAX_CONFIG_BYTES = 8 * 1024 * 1024;
    private static final int MAX_MODEL_SETTINGS_BYTES = 16 * 1024 * 1024;
    private static final int BUFFER_BYTES = 64 * 1024;

    private static final Set<String> REMOVED_GCODE_KEYS = new HashSet<>(
            Arrays.asList(
                    "machine_start_gcode", "machine_end_gcode",
                    "machine_pause_gcode", "before_layer_change_gcode",
                    "layer_change_gcode", "change_filament_gcode",
                    "time_lapse_gcode", "wrapping_detection_gcode",
                    "filament_start_gcode", "filament_end_gcode",
                    "filament_change_gcode"));

    /** Tableaux par filament sans préfixe filament_ (températures...). */
    private static final Set<String> PER_FILAMENT_KEYS = new HashSet<>(
            Arrays.asList(
                    "nozzle_temperature",
                    "nozzle_temperature_initial_layer",
                    "hot_plate_temp", "hot_plate_temp_initial_layer",
                    "textured_plate_temp",
                    "textured_plate_temp_initial_layer",
                    "cool_plate_temp", "cool_plate_temp_initial_layer",
                    "eng_plate_temp", "eng_plate_temp_initial_layer",
                    "chamber_temperature", "extruder_colour"));

    private static final Pattern VERTEX = Pattern.compile(
            "<vertex\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ITEM = Pattern.compile(
            "<item\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLATE = Pattern.compile(
            "<plate[\\s/>]", Pattern.CASE_INSENSITIVE);
    private static final Pattern OBJECT_TAG = Pattern.compile(
            "<object\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMPONENT_TAG = Pattern.compile(
            "<component\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAINT_ATTR = Pattern.compile(
            "(?:paint_color|slic3rpe:mmu_segmentation)\\s*=\\s*"
                    + "(?:\"([0-9A-Fa-f]+)\"|'([0-9A-Fa-f]+)')",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTRUDER_ATTR = Pattern.compile(
            "extruder\\s*=\\s*(?:\"(\\d+)\"|'([0-9]+)')",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTRUDER_METADATA = Pattern.compile(
            "<metadata\\b(?=[^>]*key\\s*=\\s*(?:\"extruder\"|'extruder'))"
                    + "[^>]*value\\s*=\\s*(?:\"(\\d+)\"|'([0-9]+)')",
            Pattern.CASE_INSENSITIVE);
    // Balises géométrie à traiter dans l'ordre du fichier : l'objet
    // courant doit être celui qui contient réellement la peinture,
    // les composants et les extrudeurs qui suivent.
    private static final Pattern GEOMETRY_TAG = Pattern.compile(
            "<(?:object|component|metadata|triangle|item|vertex"
                    + "|basematerials|base|colorgroup|color)\\b[^>]*>",
            Pattern.CASE_INSENSITIVE);

    // ------------------------------------------------------------------
    // API
    // ------------------------------------------------------------------

    private interface StreamOpener {
        InputStream open() throws IOException;
    }

    static Summary analyze(byte[] data) {
        if (data == null || data.length == 0) {
            return failedSummary(I18n.t("Fichier vide."));
        }
        return analyze(new StreamOpener() {
            @Override public InputStream open() {
                return new ByteArrayInputStream(data);
            }
        });
    }

    /** Analyse en flux : la géométrie n'est jamais chargée entière. */
    static Summary analyze(File file) {
        if (file == null || !file.isFile() || file.length() == 0) {
            return failedSummary(I18n.t("Fichier vide ou introuvable."));
        }
        return analyzeDetailed(file, null).summary;
    }

    /**
     * Une seule passe sur le ZIP : résumé, géométrie et miniatures
     * plateaux ensemble (avant : analyse + 2 relectures complètes
     * pour les miniatures, soit 3 décompressions d'un gros fichier).
     * Progression 0-100 d'après la taille décompressée totale lue
     * dans le répertoire central du ZIP, sans décompresser.
     */
    static Analysis analyzeDetailed(File file, ProgressListener listener) {
        Analysis analysis = new Analysis();
        if (file == null || !file.isFile() || file.length() == 0) {
            analysis.summary = failedSummary(
                    I18n.t("Fichier vide ou introuvable."));
            return analysis;
        }
        final File source = file;
        long total = zipUncompressedTotal(source);
        try {
            Parsed parsed = parse(new StreamOpener() {
                @Override public InputStream open() throws IOException {
                    return new BufferedInputStream(
                            new FileInputStream(source), 256 * 1024);
                }
            }, total, listener);
            analysis.platePngs.putAll(parsed.platePngs);
            analysis.summary = parsed.error != null
                    ? failedSummary(parsed.error)
                    : buildSummary(parsed, null, null);
        } catch (OutOfMemoryError e) {
            analysis.summary = failedSummary(tooBigMessage());
        } catch (Throwable t) {
            analysis.summary = failedSummary(
                    I18n.t("Fichier 3MF illisible : ") + message(t));
        }
        if (listener != null) listener.onProgress(100);
        return analysis;
    }

    private static long zipUncompressedTotal(File file) {
        try {
            ZipFile zip = new ZipFile(file);
            try {
                long total = 0;
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    long size = entries.nextElement().getSize();
                    if (size > 0) total += size;
                }
                return total;
            } finally { zip.close(); }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Summary analyze(StreamOpener opener) {
        try {
            Parsed parsed = parse(opener, 0, null);
            if (parsed.error != null) {
                return failedSummary(parsed.error);
            }
            return buildSummary(parsed, null, null);
        } catch (OutOfMemoryError e) {
            return failedSummary(tooBigMessage());
        } catch (Throwable t) {
            return failedSummary(I18n.t("Fichier 3MF illisible : ") + message(t));
        }
    }

    /**
     * filamentToHead null = identité (filaments conservés tels quels,
     * même si plus de 4). Sinon longueur = nombre de filaments,
     * valeurs 0..3 = tête cible. En cas de doublons ou de plus de
     * 4 filaments, les filaments sont fusionnés vers au plus 4 slots
     * dans l'ordre de première apparition des têtes cibles (le premier
     * filament d'un groupe donne couleur/type/températures du slot) ;
     * sans doublon, chaque filament va dans le slot de sa tête.
     */
    static Result convert(byte[] data, int[] filamentToHead) {
        return convert(data, filamentToHead, null);
    }

    static Result convert(byte[] data, int[] filamentToHead,
            double[][] placementOffsets) {
        return convertInternal(data, filamentToHead,
                placementOffsets, false, null);
    }

    /**
     * Conversion vers des slots virtuels (v10.3) : valeurs
     * 0..15, doublons fusionnés (même bobine ACE seulement,
     * décidé par MultiColorLogic), aucun plafond à 4.
     */
    static Result convertToSlots(byte[] data, int[] filamentToSlot,
            double[][] placementOffsets) {
        return convertToSlots(data, filamentToSlot, placementOffsets, null);
    }

    /** representatives[slot] = filament compact donnant couleur/temp. */
    static Result convertToSlots(byte[] data, int[] filamentToSlot,
            double[][] placementOffsets, int[] representatives) {
        return convertInternal(data, filamentToSlot,
                placementOffsets, true, representatives);
    }

    private static Result convertInternal(byte[] data,
            int[] filamentToHead, double[][] placementOffsets,
            boolean slotMode, int[] representatives) {
        Result result = new Result();
        if (data == null || data.length == 0) {
            result.error = I18n.t("Fichier vide.");
            result.summary = failedSummary(result.error);
            return result;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            convert(new StreamOpener() {
                @Override public InputStream open() {
                    return new ByteArrayInputStream(data);
                }
            }, out, filamentToHead, placementOffsets, result,
                    slotMode, representatives);
            if (result.ok) {
                result.data = out.toByteArray();
            }
        } catch (OutOfMemoryError e) {
            fail(result, tooBigMessage());
        } catch (Throwable t) {
            fail(result, I18n.t("Conversion impossible : ") + message(t));
        }
        return result;
    }

    /**
     * Conversion fichier -> fichier en flux (deux passes ZIP, tampons
     * de 64 Ko) : ni le 3MF source, ni la géométrie, ni le résultat
     * ne sont chargés en mémoire. Source et destination peuvent être
     * le même fichier (reconversion) : écriture temporaire puis
     * remplacement seulement en cas de succès.
     */
    static Result convert(File source, File destination,
            int[] filamentToHead) {
        return convert(source, destination, filamentToHead, null);
    }

    static Result convert(File source, File destination,
            int[] filamentToHead, double[][] placementOffsets) {
        return convertFileInternal(source, destination,
                filamentToHead, placementOffsets, false, null);
    }

    /** Conversion fichier vers slots virtuels, voir convertToSlots. */
    static Result convertFileToSlots(File source, File destination,
            int[] filamentToSlot, double[][] placementOffsets) {
        return convertFileToSlots(source, destination, filamentToSlot,
                placementOffsets, null);
    }

    static Result convertFileToSlots(File source, File destination,
            int[] filamentToSlot, double[][] placementOffsets,
            int[] representatives) {
        return convertFileInternal(source, destination,
                filamentToSlot, placementOffsets, true, representatives);
    }

    private static Result convertFileInternal(File source,
            File destination, int[] filamentToHead,
            double[][] placementOffsets, boolean slotMode,
            int[] representatives) {
        Result result = new Result();
        if (source == null || !source.isFile() || source.length() == 0) {
            result.error = I18n.t("Fichier vide ou introuvable.");
            result.summary = failedSummary(result.error);
            return result;
        }
        File temp = null;
        try {
            File parent = destination.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            temp = File.createTempFile("u1home-convert-", ".3mf", parent);
            final File src = source;
            OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(temp));
            try {
                convert(new StreamOpener() {
                    @Override public InputStream open() throws IOException {
                        return new BufferedInputStream(
                                new FileInputStream(src));
                    }
                }, out, filamentToHead, placementOffsets, result,
                        slotMode, representatives);
            } finally {
                out.close();
            }
            if (!result.ok) {
                temp.delete();
                return result;
            }
            if (destination.exists() && !destination.delete()) {
                throw new IOException(I18n.t("remplacement du fichier impossible"));
            }
            if (!temp.renameTo(destination)) {
                copyFile(temp, destination);
                temp.delete();
            }
            result.data = null;
            return result;
        } catch (OutOfMemoryError e) {
            if (temp != null) {
                temp.delete();
            }
            fail(result, tooBigMessage());
            return result;
        } catch (Throwable t) {
            if (temp != null) {
                temp.delete();
            }
            fail(result, I18n.t("Conversion impossible : ") + message(t));
            return result;
        }
    }

    private static void fail(Result result, String error) {
        result.ok = false;
        result.error = error;
        result.data = null;
        if (result.summary == null || result.summary.ok) {
            result.summary = failedSummary(error);
        }
    }

    private static String tooBigMessage() {
        return I18n.t("Ce modèle est trop gros pour la mémoire du téléphone. ")
                + I18n.t("Essaie une version allégée du modèle, ou convertis-le ")
                + I18n.t("sur un ordinateur.");
    }

    private static void copyFile(File from, File to) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(from));
        try {
            OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(to));
            try {
                byte[] buffer = new byte[BUFFER_BYTES];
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

    private static void convert(StreamOpener opener, OutputStream out,
            int[] filamentToHead, double[][] placementOffsets,
            Result result, boolean slotMode, int[] representatives) throws IOException {
        Parsed parsed = parse(opener, 0, null);
        if (parsed.error != null) {
            result.error = parsed.error;
            result.summary = failedSummary(parsed.error);
            return;
        }
        int count = parsed.filaments.size();
        String mappingError = validateMapping(filamentToHead, count, slotMode);
        if (mappingError != null) {
            result.error = mappingError;
            result.summary = buildSummary(parsed, null, null);
            return;
        }
        SlotPlan plan = plan(parsed, filamentToHead, slotMode, representatives);
        if (!plan.identityEffective && parsed.modelSettingsTooLarge) {
            result.error = I18n.t("Les réglages par pièce de ce modèle sont ")
                    + I18n.t("trop gros pour changer les têtes sur le téléphone. ")
                    + I18n.t("Garde les têtes du fichier ou convertis-le sur ")
                    + I18n.t("un ordinateur.");
            result.summary = buildSummary(parsed, filamentToHead, null, slotMode, representatives);
            return;
        }
        List<Filament> finalFilaments = finalFilaments(parsed, plan);
        List<String> removedKeys = new ArrayList<>();
        Map<String, Object> settings = transformSettings(parsed, plan,
                finalFilaments, removedKeys);
        byte[] settingsBytes = writeJson(settings)
                .getBytes(StandardCharsets.UTF_8);
        String modelSettings = remapModelSettings(
                parsed.modelSettingsText, plan);
        byte[] modelSettingsBytes = modelSettings == null ? null
                : modelSettings.getBytes(StandardCharsets.UTF_8);
        boolean needContentTypesPatch = parsed.settingsEntryName == null
                && parsed.contentTypesName != null
                && !containsIgnoreCase(parsed.contentTypesText,
                        "Extension=\"config\"");
        byte[] contentTypesBytes = needContentTypesPatch
                ? patchContentTypes(parsed.contentTypesText)
                        .getBytes(StandardCharsets.UTF_8) : null;

        // Deuxième passe : copie entrée par entrée en flux. Seules
        // les petites configs sont remplacées ; géométrie, plaques,
        // peinture et images traversent par tampons de 64 Ko.
        ZipOutputStream zip = new ZipOutputStream(out);
        Set<String> written = new HashSet<>();
        boolean settingsWritten = false;
        ZipInputStream zin = new ZipInputStream(opener.open());
        try {
            ZipEntry ze;
            byte[] buffer = new byte[BUFFER_BYTES];
            while ((ze = zin.getNextEntry()) != null) {
                if (ze.isDirectory() || written.contains(ze.getName())) {
                    continue;
                }
                String norm = normalizePath(ze.getName());
                if (isRemovedEntry(norm)) {
                    continue;
                }
                written.add(ze.getName());
                ZipEntry entry = new ZipEntry(ze.getName());
                if (ze.getTime() > 0) {
                    entry.setTime(ze.getTime());
                }
                zip.putNextEntry(entry);
                if (ze.getName().equals(parsed.settingsEntryName)) {
                    zip.write(settingsBytes);
                    settingsWritten = true;
                } else if (ze.getName().equals(parsed.modelSettingsName)
                        && modelSettingsBytes != null) {
                    zip.write(modelSettingsBytes);
                } else if (needContentTypesPatch
                        && ze.getName().equals(parsed.contentTypesName)) {
                    zip.write(contentTypesBytes);
                } else if (norm.endsWith(".model")
                        && (!plan.identityEffective
                                || hasPlacementOffsets(
                                        placementOffsets))) {
                    copyModelTransforming(zin, zip, plan,
                            norm.equals(parsed.mainModelEntry)
                                    ? placementOffsets : null,
                            buffer);
                } else {
                    int read;
                    while ((read = zin.read(buffer)) > 0) {
                        zip.write(buffer, 0, read);
                    }
                }
                zip.closeEntry();
            }
        } finally {
            zin.close();
        }
        if (!settingsWritten) {
            writeEntry(zip, "Metadata/project_settings.config",
                    settingsBytes, 0);
        }
        zip.finish();
        zip.flush();
        result.ok = true;
        result.error = "";
        result.removedKeys = removedKeys;
        result.summary = buildSummary(parsed, filamentToHead, removedKeys, slotMode, representatives);
    }

    // ------------------------------------------------------------------
    // Lecture du 3MF
    // ------------------------------------------------------------------

    /** Métadonnées d'entrée seulement : aucun contenu géométrique. */
    private static final class Entry {
        String name;
        long time;
    }

    private static final class Parsed {
        String error;
        List<Entry> entries = new ArrayList<>();
        Map<String, Object> settings; // null si absent/illisible
        String settingsEntryName;
        boolean settingsUnreadable;
        String modelSettingsName;
        String modelSettingsText;
        boolean modelSettingsTooLarge;
        String sliceInfoText;
        Map<Integer, String> plateJsonByPlate = new java.util.TreeMap<>();
        Map<Integer, byte[]> platePngs = new java.util.TreeMap<>();
        Map<String, List<String>> materialColorsByGroup =
                new LinkedHashMap<>();
        Map<String, Set<String>> materialRefsByObject =
                new LinkedHashMap<>();
        String contentTypesName;
        String contentTypesText;
        List<Filament> allFilaments = new ArrayList<>();
        List<Filament> filaments = new ArrayList<>(); // utilisés
        List<Integer> usedFilamentIndexes = new ArrayList<>();
        List<Integer> removedUnusedFilaments = new ArrayList<>();
        boolean hasPaint;
        boolean hasPaintColor;
        boolean paintDecodeFailed;
        String mainModelEntry = "";
        Map<String, Set<String>> componentChildrenByObject =
                new LinkedHashMap<>();
        Map<String, Set<Integer>> paintStatesByObject =
                new LinkedHashMap<>();
        Map<String, Set<Integer>> geometryExtrudersByObject =
                new LinkedHashMap<>();
        Set<String> referencedObjectKeys = new TreeSet<>();
        boolean boundsApprox;
        boolean hasVertices;
        double minX;
        double maxX;
        double minY;
        double maxY;
        // État du scan géométrie en flux.
        double rawMinX = Double.POSITIVE_INFINITY;
        double rawMaxX = Double.NEGATIVE_INFINITY;
        double rawMinY = Double.POSITIVE_INFINITY;
        double rawMaxY = Double.NEGATIVE_INFINITY;
        List<double[]> translations = new ArrayList<>();
        boolean complexTransform;
        Map<String, double[]> boundsByObject = new LinkedHashMap<>();
        Map<String, List<Object[]>> componentsByObject =
                new LinkedHashMap<>();
        List<Object[]> items = new ArrayList<>();
        boolean detailed = true;
    }

    /**
     * Première passe en flux : on ne garde en mémoire que les petites
     * configs (plafonnées) et les métadonnées d'entrées. La géométrie
     * .model est scannée par morceaux (bornes, peinture, items) puis
     * jetée ; tout le reste est lu et jeté par tampons de 64 Ko.
     */
    private static Parsed parse(StreamOpener opener, long totalBytes,
            ProgressListener listener) {
        Parsed parsed = new Parsed();
        boolean hasModel = false;
        try {
            ZipInputStream zip = new ZipInputStream(opener.open());
            try {
                long total = 0;
                ZipEntry ze;
                byte[] buffer = new byte[256 * 1024];
                int lastPercent = -1;
                while ((ze = zip.getNextEntry()) != null) {
                    if (ze.isDirectory()) {
                        continue;
                    }
                    Entry entry = new Entry();
                    entry.name = ze.getName();
                    entry.time = ze.getTime();
                    parsed.entries.add(entry);
                    String norm = normalizePath(entry.name);
                    boolean isModel = norm.endsWith(".model");
                    if (isModel) {
                        hasModel = true;
                    }
                    int captureCap = captureCap(norm);
                    if (norm.equals("metadata/project_settings.config")) {
                        parsed.settingsEntryName = entry.name;
                    } else if (norm.equals(
                            "metadata/model_settings.config")) {
                        parsed.modelSettingsName = entry.name;
                    }
                    ByteArrayOutputStream captured = captureCap >= 0
                            ? new ByteArrayOutputStream() : null;
                    boolean captureOverflow = false;
                    GeometryScanner scanner = isModel
                            ? new GeometryScanner(parsed, norm) : null;
                    int read;
                    while ((read = zip.read(buffer)) > 0) {
                        total += read;
                        if (total > MAX_TOTAL_BYTES) {
                            parsed.error = I18n.t("Ce modèle est trop gros ")
                                    + I18n.t("pour être converti sur le ")
                                    + I18n.t("téléphone (plus de 512 Mo ")
                                    + I18n.t("décompressé). Essaie une version ")
                                    + I18n.t("allégée ou un ordinateur.");
                            return parsed;
                        }
                        if (listener != null && totalBytes > 0) {
                            int percent = (int) Math.min(99,
                                    total * 100 / totalBytes);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                listener.onProgress(percent);
                            }
                        }
                        if (scanner != null) {
                            scanner.feed(buffer, read);
                        }
                        if (captured != null && !captureOverflow) {
                            if (captured.size() + read > captureCap) {
                                captureOverflow = true;
                                captured = null;
                            } else {
                                captured.write(buffer, 0, read);
                            }
                        }
                    }
                    if (scanner != null) {
                        scanner.finish();
                    }
                    if (captureCap >= 0) {
                        processCaptured(parsed, norm, entry.name,
                                captured, captureOverflow);
                    }
                }
            } finally {
                zip.close();
            }
        } catch (OutOfMemoryError e) {
            parsed.error = tooBigMessage();
            return parsed;
        } catch (IOException | RuntimeException e) {
            parsed.error = I18n.t("Archive 3MF invalide ou corrompue (")
                    + message(e) + ").";
            return parsed;
        }
        if (parsed.entries.isEmpty()) {
            parsed.error = I18n.t("Archive 3MF invalide ou corrompue")
                    + I18n.t(" (aucun fichier dedans).");
            return parsed;
        }
        if (!hasModel) {
            parsed.error = I18n.t("Ce fichier ne ressemble pas à un 3MF")
                    + I18n.t(" (aucun modèle 3D trouvé).");
            return parsed;
        }
        parsed.allFilaments = extractFilaments(parsed.settings);
        applyInferredFilamentColors(parsed);
        detectUsedFilaments(parsed);
        finishGeometry(parsed);
        return parsed;
    }


    private static int captureCap(String norm) {
        if (norm.equals("metadata/project_settings.config")) {
            return MAX_CONFIG_BYTES;
        }
        if (norm.equals("metadata/model_settings.config")) {
            return MAX_MODEL_SETTINGS_BYTES;
        }
        if (norm.equals("metadata/slice_info.config")
                || norm.equals("[content_types].xml")
                || (norm.startsWith("metadata/plate_")
                        && norm.endsWith(".json"))) {
            return 1024 * 1024;
        }
        if (platePngIndex(norm) >= 0) {
            return 8 * 1024 * 1024;
        }
        return -1;
    }

    private static void processCaptured(Parsed parsed, String norm,
            String entryName, ByteArrayOutputStream captured,
            boolean captureOverflow) {
        if (platePngIndex(norm) >= 0) {
            if (captured != null) {
                parsed.platePngs.put(platePngIndex(norm),
                        captured.toByteArray());
            }
            return;
        }
        String text = captured == null ? null
                : new String(captured.toByteArray(),
                        StandardCharsets.UTF_8);
        if (norm.equals("metadata/project_settings.config")) {
            if (text == null) {
                parsed.settings = null;
                parsed.settingsUnreadable = true;
            } else {
                try {
                    Object json = MiniJson.parse(text);
                    if (json instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> map = (Map<String, Object>) json;
                        parsed.settings = map;
                        parsed.settingsUnreadable = false;
                    } else {
                        parsed.settingsUnreadable = true;
                    }
                } catch (RuntimeException e) {
                    parsed.settingsUnreadable = true;
                }
            }
        } else if (norm.equals("metadata/model_settings.config")) {
            parsed.modelSettingsText = text;
            parsed.modelSettingsTooLarge = captureOverflow;
        } else if (norm.equals("metadata/slice_info.config")) {
            parsed.sliceInfoText = text;
        } else if (norm.startsWith("metadata/plate_")
                && norm.endsWith(".json")) {
            if (text != null) {
                String digits = norm.substring(15, norm.length() - 5);
                try {
                    parsed.plateJsonByPlate.put(
                            Integer.parseInt(digits), text);
                } catch (NumberFormatException ignored) {
                }
            }
        } else {
            parsed.contentTypesName = entryName;
            parsed.contentTypesText = text;
        }
    }

    /**
     * Chemin rapide (anciennes versions) : lecture sélective via le
     * répertoire central du ZIP. Seules les configs et miniatures
     * sont décompressées ; la géométrie .model lourde n'est même
     * pas touchée. L'analyse couleurs/plateaux/peinture complète
     * (analyzeDetailed) se fait ensuite, seulement si nécessaire,
     * en arrière-plan et en cache côté écran.
     */
    static Analysis analyzeFast(File file) {
        Analysis analysis = new Analysis();
        if (file == null || !file.isFile() || file.length() == 0) {
            analysis.summary = failedSummary(
                    I18n.t("Fichier vide ou introuvable."));
            return analysis;
        }
        Parsed parsed = new Parsed();
        parsed.detailed = false;
        boolean hasModel = false;
        try {
            ZipFile zip = new ZipFile(file);
            try {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry ze = entries.nextElement();
                    if (ze.isDirectory()) continue;
                    Entry entry = new Entry();
                    entry.name = ze.getName();
                    entry.time = ze.getTime();
                    parsed.entries.add(entry);
                    String norm = normalizePath(entry.name);
                    if (norm.endsWith(".model")) hasModel = true;
                    int cap = captureCap(norm);
                    if (cap < 0) continue;
                    if (norm.equals("metadata/project_settings.config")) {
                        parsed.settingsEntryName = entry.name;
                    } else if (norm.equals(
                            "metadata/model_settings.config")) {
                        parsed.modelSettingsName = entry.name;
                    }
                    ByteArrayOutputStream captured =
                            new ByteArrayOutputStream();
                    boolean overflow = false;
                    InputStream in = new BufferedInputStream(
                            zip.getInputStream(ze), 256 * 1024);
                    try {
                        byte[] buffer = new byte[256 * 1024];
                        int read;
                        while ((read = in.read(buffer)) > 0) {
                            if (!overflow) {
                                if (captured.size() + read > cap) {
                                    overflow = true;
                                    captured = null;
                                } else {
                                    captured.write(buffer, 0, read);
                                }
                            }
                        }
                    } finally { in.close(); }
                    processCaptured(parsed, norm, entry.name,
                            captured, overflow);
                }
            } finally { zip.close(); }
        } catch (OutOfMemoryError e) {
            analysis.summary = failedSummary(tooBigMessage());
            return analysis;
        } catch (Throwable t) {
            analysis.summary = failedSummary(I18n.t(
                    "Archive 3MF invalide ou corrompue (")
                    + message(t) + ").");
            return analysis;
        }
        if (parsed.entries.isEmpty() || !hasModel) {
            analysis.summary = failedSummary(I18n.t(
                    "Ce fichier ne ressemble pas à un 3MF")
                    + I18n.t(" (aucun modèle 3D trouvé)."));
            return analysis;
        }
        parsed.allFilaments = extractFilaments(parsed.settings);
        applyInferredFilamentColors(parsed);
        // Rapide : tous les filaments déclarés, aucune couleur
        // masquée ; le tri des inutilisés attend l'analyse complète.
        parsed.filaments = new ArrayList<>(parsed.allFilaments);
        for (Filament f : parsed.allFilaments) {
            parsed.usedFilamentIndexes.add(f.sourceIndex);
        }
        analysis.platePngs.putAll(parsed.platePngs);
        analysis.summary = buildSummary(parsed, null, null);
        return analysis;
    }

    /** Metadata/plate_N.png -> N-1, sinon -1. */
    private static int platePngIndex(String norm) {
        if (!norm.startsWith("metadata/plate_")
                || !norm.endsWith(".png")) return -1;
        String digits = norm.substring(15, norm.length() - 4);
        if (digits.isEmpty()) return -1;
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) return -1;
        }
        try {
            int n = Integer.parseInt(digits);
            return n > 0 ? n - 1 : -1;
        } catch (NumberFormatException e) { return -1; }
    }

    /**
     * Scan d'un .model par morceaux : le texte est découpé aux '>'
     * pour ne jamais couper une balise vertex/item en deux, et le
     * morceau incomplet (borné) est gardé pour le tampon suivant.
     */
    private static final class GeometryScanner {
        private final Parsed parsed;
        private final boolean vertices;
        private final boolean mainModel;
        private final StringBuilder pending = new StringBuilder();
        private final String entryName;
        private String currentObjectKey = "";
        private String currentMaterialGroup = "";
        private String currentObjectPid = "";
        private String currentObjectPindex = "";

        GeometryScanner(Parsed parsed, String norm) {
            this.parsed = parsed;
            this.entryName = norm;
            this.vertices = norm.startsWith("3d/");
            this.mainModel = norm.equals("3d/3dmodel.model")
                    || (norm.startsWith("3d/")
                            && norm.indexOf('/', 3) < 0);
            if (this.mainModel && parsed.mainModelEntry.isEmpty()) {
                parsed.mainModelEntry = norm;
            }
        }

        void feed(byte[] buffer, int length) {
            // ISO-8859-1 : 1 octet = 1 caractère, les balises ASCII
            // restent lisibles sans charger le fichier entier.
            pending.append(new String(buffer, 0, length,
                    StandardCharsets.ISO_8859_1));
            int cut = pending.lastIndexOf(">");
            if (cut >= 0) {
                scan(pending.substring(0, cut + 1));
                pending.delete(0, cut + 1);
            }
            if (pending.length() > 1024 * 1024) {
                // Texte sans balise énorme : on scanne et on jette,
                // bornes/peinture restent approximatives.
                scan(pending.toString());
                pending.setLength(0);
            }
        }

        void finish() {
            if (pending.length() > 0) {
                scan(pending.toString());
                pending.setLength(0);
            }
        }

        // Scan manuel sans regex ni toLowerCase par balise : sur un
        // gros modèle (millions de vertex/triangle), l'ancien scan
        // regex + allocation par balise bloquait la lecture.
        private void scan(String text) {
            int length = text.length();
            int pos = 0;
            while (pos < length) {
                int lt = text.indexOf('<', pos);
                if (lt < 0) break;
                int gt = text.indexOf('>', lt);
                if (gt < 0) break;
                pos = gt + 1;
                int name = lt + 1;
                if (name < gt && (text.charAt(name) == '/'
                        || text.charAt(name) == '?'
                        || text.charAt(name) == '!')) {
                    continue;
                }
                if (region(text, name, "vertex")) {
                    Double x = attrNumberIn(text, lt, gt, "x");
                    Double y = attrNumberIn(text, lt, gt, "y");
                    if (x != null && y != null) {
                        Double z = attrNumberIn(text, lt, gt, "z");
                        addVertex(x, y, z == null ? 0 : z);
                    }
                } else if (region(text, name, "triangle")) {
                    // Cas courant : ni peinture ni matériau, rien à
                    // retenir, aucun substring alloué.
                    if (!containsIn(text, lt, gt, "paint")
                            && !containsIn(text, lt, gt, "pid")) {
                        continue;
                    }
                    String tag = text.substring(lt, gt + 1);
                    if (containsIgnoreCase(tag, "paint_color")
                            || containsIgnoreCase(tag,
                                    "mmu_segmentation")) {
                        parsed.hasPaint = true;
                        parsed.hasPaintColor = true;
                    }
                    String pid = attr(tag, "pid");
                    if (pid == null) pid = currentObjectPid;
                    addMaterialRef(pid, attr(tag, "p1"));
                    addMaterialRef(pid, attr(tag, "p2"));
                    addMaterialRef(pid, attr(tag, "p3"));
                    Matcher paint = PAINT_ATTR.matcher(tag);
                    while (paint.find()) {
                        String value = paint.group(1) != null
                                ? paint.group(1) : paint.group(2);
                        Set<Integer> states = new TreeSet<>();
                        if (!decodePaintStates(value, states)) {
                            parsed.paintDecodeFailed = true;
                        } else {
                            Set<Integer> all =
                                    parsed.paintStatesByObject.get(
                                            currentObjectKey);
                            if (all == null) {
                                all = new TreeSet<>();
                                parsed.paintStatesByObject.put(
                                        currentObjectKey, all);
                            }
                            all.addAll(states);
                        }
                    }
                } else if (region(text, name, "object")) {
                    String tag = text.substring(lt, gt + 1);
                    if (containsIgnoreCase(tag, "paint_supports")) {
                        parsed.hasPaint = true;
                    }
                    currentObjectPid = attr(tag, "pid");
                    currentObjectPindex = attr(tag, "pindex");
                    String id = attr(tag, "id");
                    if (id != null && !id.isEmpty()) {
                        currentObjectKey = entryName + "#" + id;
                    }
                    Matcher extruder = EXTRUDER_ATTR.matcher(tag);
                    if (extruder.find()) {
                        addGeometryExtruder(extruder.group(1) != null
                                ? extruder.group(1)
                                : extruder.group(2));
                    }
                    addMaterialRef(currentObjectPid,
                            currentObjectPindex);
                } else if (region(text, name, "component")) {
                    String tag = text.substring(lt, gt + 1);
                    String id = attr(tag, "objectid");
                    if (id == null) id = attr(tag, "object_id");
                    if (id != null && !id.isEmpty()) {
                        String path = attr(tag, "p:path");
                        if (path == null) path = attr(tag, "path");
                        String child = (path == null || path.isEmpty()
                                ? entryName : normalizePath(path))
                                + "#" + id;
                        parsed.referencedObjectKeys.add(child);
                        if (!currentObjectKey.isEmpty()) {
                            Set<String> children =
                                    parsed.componentChildrenByObject
                                            .get(currentObjectKey);
                            if (children == null) {
                                children = new TreeSet<>();
                                parsed.componentChildrenByObject.put(
                                        currentObjectKey, children);
                            }
                            children.add(child);
                        }
                        if (!currentObjectKey.isEmpty()) {
                            List<Object[]> comps =
                                    parsed.componentsByObject.get(
                                            currentObjectKey);
                            if (comps == null) {
                                comps = new ArrayList<>();
                                parsed.componentsByObject.put(
                                        currentObjectKey, comps);
                            }
                            comps.add(new Object[] {child,
                                    parseTransform(attr(tag,
                                            "transform"))});
                        }
                    }
                } else if (region(text, name, "metadata")) {
                    String tag = text.substring(lt, gt + 1);
                    if (containsIgnoreCase(tag, "paint_supports")) {
                        parsed.hasPaint = true;
                    }
                    Matcher metadata = EXTRUDER_METADATA.matcher(tag);
                    if (metadata.find()) {
                        addGeometryExtruder(metadata.group(1) != null
                                ? metadata.group(1)
                                : metadata.group(2));
                    }
                } else if (region(text, name, "basematerials")
                        || region(text, name, "colorgroup")) {
                    String tag = text.substring(lt, gt + 1);
                    String id = attr(tag, "id");
                    currentMaterialGroup = id == null ? ""
                            : entryName + "|" + id;
                    if (!currentMaterialGroup.isEmpty()
                            && !parsed.materialColorsByGroup
                                    .containsKey(currentMaterialGroup)) {
                        parsed.materialColorsByGroup.put(
                                currentMaterialGroup,
                                new ArrayList<String>());
                    }
                } else if (region(text, name, "base")
                        || region(text, name, "color")) {
                    String tag = text.substring(lt, gt + 1);
                    String color = attr(tag, "displaycolor");
                    if (color == null) color = attr(tag, "display_color");
                    if (color == null) color = attr(tag, "color");
                    List<String> colors = parsed.materialColorsByGroup
                            .get(currentMaterialGroup);
                    if (colors != null && color != null) {
                        colors.add(normalizeColor(color));
                    }
                } else if (region(text, name, "item") && mainModel) {
                    String tag = text.substring(lt, gt + 1);
                    String objectId = attr(tag, "objectid");
                    if (objectId == null) {
                        objectId = attr(tag, "object_id");
                    }
                    if (objectId != null && !objectId.isEmpty()) {
                        parsed.referencedObjectKeys.add(
                                entryName + "#" + objectId);
                    }
                    double[] matrix = parseTransform(
                            attr(tag, "transform"));
                    parsed.items.add(new Object[] {
                            objectId == null ? "" : objectId,
                            entryName, matrix});
                    parsed.translations.add(
                            new double[] {matrix[9], matrix[10]});
                    for (int i = 0; i < 9; i++) {
                        double identity = i % 4 == 0 ? 1 : 0;
                        if (Math.abs(matrix[i] - identity) > 1e-4) {
                            parsed.complexTransform = true;
                        }
                    }
                }
            }
        }

        private static boolean region(String text, int at, String name) {
            return text.regionMatches(true, at, name, 0, name.length());
        }

        private static boolean containsIn(String text, int from, int to,
                String needle) {
            int max = to - needle.length();
            for (int i = from; i <= max; i++) {
                if (text.regionMatches(true, i, needle, 0,
                        needle.length())) return true;
            }
            return false;
        }

        /** Valeur numérique d'un attribut dans text[from..to], sans regex. */
        private static Double attrNumberIn(String text, int from, int to,
                String name) {
            for (int i = from; i < to; i++) {
                if ((text.charAt(i) == ' ' || text.charAt(i) == '\t')
                        && text.regionMatches(true, i + 1, name, 0,
                                name.length())) {
                    int j = i + 1 + name.length();
                    while (j < to && (text.charAt(j) == ' '
                            || text.charAt(j) == '\t')) j++;
                    if (j >= to || text.charAt(j) != '=') continue;
                    j++;
                    while (j < to && (text.charAt(j) == ' '
                            || text.charAt(j) == '\t')) j++;
                    if (j >= to || (text.charAt(j) != '"'
                            && text.charAt(j) != '\'')) continue;
                    char quote = text.charAt(j++);
                    int start = j;
                    while (j < to && text.charAt(j) != quote) j++;
                    try {
                        return Double.parseDouble(
                                text.substring(start, j));
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
            }
            return null;
        }

        private void addVertex(double x, double y, double z) {
            parsed.rawMinX = Math.min(parsed.rawMinX, x);
            parsed.rawMaxX = Math.max(parsed.rawMaxX, x);
            parsed.rawMinY = Math.min(parsed.rawMinY, y);
            parsed.rawMaxY = Math.max(parsed.rawMaxY, y);
            if (!currentObjectKey.isEmpty()) {
                double[] b = parsed.boundsByObject.get(currentObjectKey);
                if (b == null) {
                    parsed.boundsByObject.put(currentObjectKey,
                            new double[] {x, y, z, x, y, z});
                } else {
                    b[0] = Math.min(b[0], x);
                    b[1] = Math.min(b[1], y);
                    b[2] = Math.min(b[2], z);
                    b[3] = Math.max(b[3], x);
                    b[4] = Math.max(b[4], y);
                    b[5] = Math.max(b[5], z);
                }
            }
        }

        private void addMaterialRef(String pid, String pindex) {
            if (pid == null || pid.isEmpty()
                    || currentObjectKey.isEmpty()) {
                return;
            }
            int index = 0;
            try {
                index = pindex == null ? 0
                        : Integer.parseInt(pindex.trim());
            } catch (NumberFormatException ignored) {
            }
            Set<String> refs = parsed.materialRefsByObject
                    .get(currentObjectKey);
            if (refs == null) {
                refs = new TreeSet<>();
                parsed.materialRefsByObject.put(
                        currentObjectKey, refs);
            }
            refs.add(entryName + "|" + pid + "|" + index);
        }

        private void addGeometryExtruder(String value) {
            try {
                int index = Integer.parseInt(value);
                if (index > 0) {
                    Set<Integer> all =
                            parsed.geometryExtrudersByObject.get(
                                    currentObjectKey);
                    if (all == null) {
                        all = new TreeSet<>();
                        parsed.geometryExtrudersByObject.put(
                                currentObjectKey, all);
                    }
                    all.add(index);
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    /**
     * Filaments réellement utilisés par le modèle (v10.2) : objets
     * placés sur les plaques (model_settings), extrudeurs géométrie
     * et peinture des triangles. Les filaments seulement déclarés
     * dans le profil auteur (ex. 12 déclarés, 4 utilisés) sont
     * retirés de la liste Couleurs et de la conversion, indices
     * remappés. En cas de doute (peinture illisible, réglages par
     * pièce trop gros), on garde tout plutôt que retirer à tort.
     */
    private static void detectUsedFilaments(Parsed parsed) {
        Set<Integer> used = new TreeSet<>();
        // Doute = on garde tout. Ne jamais retirer une couleur
        // réellement utilisée vaut mieux que garder un filament
        // déclaré en trop (règle Fabrice, bug 10.2).
        boolean doubt = parsed.paintDecodeFailed
                || parsed.modelSettingsTooLarge
                || (parsed.hasPaintColor
                        && parsed.paintStatesByObject.isEmpty());
        if (!doubt) {
            doubt = !addModelSettingsUsed(parsed, used);
            addSliceInfoUsed(parsed, used);
            addGeometryUsed(parsed, used);
        }
        if (doubt || used.isEmpty()) {
            for (int i = 1; i <= parsed.allFilaments.size(); i++) {
                used.add(i);
            }
        }
        int maxUsed = 0;
        for (int index : used) {
            maxUsed = Math.max(maxUsed, index);
        }
        while (parsed.allFilaments.size() < maxUsed) {
            Filament extra = new Filament();
            extra.index = parsed.allFilaments.size() + 1;
            extra.sourceIndex = extra.index;
            extra.color = "#FFFFFF";
            extra.type = "PLA";
            parsed.allFilaments.add(extra);
        }
        parsed.usedFilamentIndexes = new ArrayList<>(used);
        parsed.filaments = new ArrayList<>();
        parsed.removedUnusedFilaments = new ArrayList<>();
        for (Filament source : parsed.allFilaments) {
            int sourceIndex = source.sourceIndex > 0
                    ? source.sourceIndex : source.index;
            if (used.contains(sourceIndex)) {
                Filament copy = new Filament();
                copy.index = parsed.filaments.size() + 1;
                copy.sourceIndex = sourceIndex;
                copy.color = source.color;
                copy.type = source.type;
                copy.settingsId = source.settingsId;
                copy.nozzleTemp = source.nozzleTemp;
                copy.bedTemp = source.bedTemp;
                parsed.filaments.add(copy);
            } else {
                parsed.removedUnusedFilaments.add(sourceIndex);
            }
        }
        if (parsed.filaments.isEmpty() && !parsed.allFilaments.isEmpty()) {
            Filament copy = new Filament();
            Filament source = parsed.allFilaments.get(0);
            copy.index = 1;
            copy.sourceIndex = source.sourceIndex > 0
                    ? source.sourceIndex : 1;
            copy.color = source.color;
            copy.type = source.type;
            copy.settingsId = source.settingsId;
            copy.nozzleTemp = source.nozzleTemp;
            copy.bedTemp = source.bedTemp;
            parsed.filaments.add(copy);
            parsed.usedFilamentIndexes.clear();
            parsed.usedFilamentIndexes.add(copy.sourceIndex);
            parsed.removedUnusedFilaments.remove(
                    Integer.valueOf(copy.sourceIndex));
        }
    }

    /** false si la lecture est incomplète (doute : garder tout). */
    private static boolean addModelSettingsUsed(Parsed parsed,
                                                Set<Integer> used) {
        String text = parsed.modelSettingsText;
        if (text == null || text.isEmpty()) {
            return true;
        }
        Set<String> placed = new TreeSet<>();
        Matcher instance = Pattern.compile(
                "<model_instance\\b[^>]*(?:/>|>.*?</model_instance>)",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(text);
        while (instance.find()) {
            String block = instance.group();
            String id = attr(block, "object_id");
            if (id == null) {
                id = attr(block, "objectid");
            }
            if (id == null) {
                Matcher meta = Pattern.compile(
                        "(?=[^>]*key\\s*=\\s*(?:\"object_id\"|'object_id'))"
                                + "[^>]*value\\s*=\\s*"
                                + "(?:\"(\\d+)\"|'([0-9]+)')",
                        Pattern.CASE_INSENSITIVE).matcher(block);
                if (meta.find()) {
                    id = meta.group(1) != null
                            ? meta.group(1) : meta.group(2);
                }
            }
            if (id != null && !id.isEmpty()) {
                placed.add(id);
            }
        }
        Matcher object = Pattern.compile(
                "<object\\b[^>]*>(.*?)</object>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(text);
        boolean foundObject = false;
        Set<String> described = new TreeSet<>();
        while (object.find()) {
            String openTag = object.group().substring(0,
                    object.group().indexOf('>') + 1);
            String id = attr(openTag, "id");
            if (!placed.isEmpty() && (id == null || !placed.contains(id))) {
                continue;
            }
            foundObject = true;
            if (id != null) {
                described.add(id);
            }
            int before = used.size();
            addExtrudersFromText(object.group(), used);
            if (used.size() == before) {
                // Objet placé sans extrudeur écrit : défaut Orca
                // = filament 1. Le garder plutôt que le perdre.
                used.add(1);
            }
        }
        if (!foundObject && placed.isEmpty()) {
            addExtrudersFromText(text, used);
            return true;
        }
        // Un objet placé sans bloc <object> décrit : ses couleurs
        // sont inconnues, lecture incomplète.
        return placed.isEmpty() || described.containsAll(placed);
    }

    private static void addExtrudersFromText(String text,
                                             Set<Integer> used) {
        Matcher metadata = EXTRUDER_METADATA.matcher(text);
        while (metadata.find()) {
            addUsed(used, metadata.group(1) != null
                    ? metadata.group(1) : metadata.group(2));
        }
        Matcher attr = EXTRUDER_ATTR.matcher(text);
        while (attr.find()) {
            addUsed(used, attr.group(1) != null
                    ? attr.group(1) : attr.group(2));
        }
    }

    private static void addSliceInfoUsed(Parsed parsed,
                                         Set<Integer> used) {
        if (parsed.sliceInfoText == null) {
            return;
        }
        Matcher filament = Pattern.compile(
                "<filament\\b[^>]*>", Pattern.CASE_INSENSITIVE)
                .matcher(parsed.sliceInfoText);
        while (filament.find()) {
            String tag = filament.group();
            double usedM = numberAttr(tag, "used_m");
            double usedG = numberAttr(tag, "used_g");
            if (usedM > 0 || usedG > 0) {
                addUsed(used, attr(tag, "id"));
            }
        }
    }

    private static double numberAttr(String tag, String name) {
        String value = attr(tag, name);
        if (value == null) {
            return 0;
        }
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void addGeometryUsed(Parsed parsed,
                                        Set<Integer> used) {
        // Toute la géométrie compte, référencée ou non : les clés
        // d'objets varient selon les slicers (chemins p:path,
        // ids répétés entre fichiers) et filtrer sur les
        // références a déjà fait disparaître des couleurs
        // peintes. Garder un filament en trop est sans danger,
        // en retirer un utilisé casse le projet.
        for (Set<Integer> extruders
                : parsed.geometryExtrudersByObject.values()) {
            used.addAll(extruders);
        }
        for (Set<Integer> states
                : parsed.paintStatesByObject.values()) {
            for (int state : states) {
                if (state > 0) {
                    used.add(state);
                }
            }
        }
    }

    private static void addUsed(Set<Integer> used, String value) {
        if (value == null) {
            return;
        }
        try {
            int index = Integer.parseInt(value.trim());
            if (index > 0) {
                used.add(index);
            }
        } catch (NumberFormatException ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Peinture Bambu/Orca (TriangleSelector) : bitstream hex lu de
    // droite à gauche, un nibble à la fois. Feuille : code & 3 == 0,
    // état = code >> 2 (0 = filament de base, N = filament N) ;
    // état 3 suivi d'un nibble z (état 3+z, ou 17+valeur si z=14).
    // Nœud split : code & 3 = côtés split, code >> 2 = côté spécial,
    // suivi de split+1 enfants.
    // ------------------------------------------------------------------

    private static final class PaintNode {
        int splitSides;
        int specialSide;
        int state;
        List<PaintNode> children = new ArrayList<>();
    }

    private static final class PaintCursor {
        final String text;
        int pos;

        PaintCursor(String text) {
            this.text = text;
            this.pos = text.length() - 1;
        }

        int next() {
            if (pos < 0) {
                return -1;
            }
            int value = Character.digit(text.charAt(pos--), 16);
            return value;
        }
    }

    private static PaintNode decodePaintNode(PaintCursor cursor,
                                             int depth) {
        if (depth > 64) {
            return null;
        }
        int code = cursor.next();
        if (code < 0) {
            return null;
        }
        PaintNode node = new PaintNode();
        node.splitSides = code & 3;
        if (node.splitSides == 0) {
            int state = code >> 2;
            if (state == 3) {
                int z = cursor.next();
                if (z < 0) {
                    return null;
                }
                if (z <= 13) {
                    state = 3 + z;
                } else if (z == 14) {
                    int low = cursor.next();
                    int high = cursor.next();
                    if (low < 0 || high < 0) {
                        return null;
                    }
                    state = 17 + low + 16 * high;
                } else {
                    return null;
                }
            }
            node.state = state;
            return node;
        }
        node.specialSide = code >> 2;
        for (int i = 0; i < node.splitSides + 1; i++) {
            PaintNode child = decodePaintNode(cursor, depth + 1);
            if (child == null) {
                return null;
            }
            node.children.add(child);
        }
        return node;
    }

    private static boolean decodePaintStates(String value,
                                             Set<Integer> states) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        PaintNode root = decodePaintNode(new PaintCursor(value), 0);
        if (root == null) {
            return false;
        }
        collectPaintStates(root, states);
        return true;
    }

    private static void collectPaintStates(PaintNode node,
                                           Set<Integer> states) {
        if (node.splitSides == 0) {
            states.add(node.state);
            return;
        }
        for (PaintNode child : node.children) {
            collectPaintStates(child, states);
        }
    }

    private static void remapPaintNode(PaintNode node, SlotPlan plan) {
        if (node.splitSides == 0) {
            if (node.state > 0) {
                node.state = node.state <= plan.slotOf.length
                        && plan.slotOf[node.state - 1] >= 0
                        ? plan.slotOf[node.state - 1] + 1 : 1;
            }
            return;
        }
        for (PaintNode child : node.children) {
            remapPaintNode(child, plan);
        }
    }

    private static void encodePaintNode(PaintNode node,
                                        List<Integer> nibbles) {
        if (node.splitSides == 0) {
            if (node.state <= 2) {
                nibbles.add(node.state << 2);
            } else if (node.state <= 16) {
                nibbles.add(0xC);
                nibbles.add(node.state - 3);
            } else {
                int value = node.state - 17;
                nibbles.add(0xC);
                nibbles.add(14);
                nibbles.add(value & 15);
                nibbles.add((value >> 4) & 15);
            }
            return;
        }
        nibbles.add((node.specialSide << 2) | node.splitSides);
        for (PaintNode child : node.children) {
            encodePaintNode(child, nibbles);
        }
    }

    /** Remappe une valeur paint_color ; null si illisible. */
    private static String remapPaintValue(String value, SlotPlan plan) {
        PaintNode root = decodePaintNode(new PaintCursor(value), 0);
        if (root == null) {
            return null;
        }
        remapPaintNode(root, plan);
        List<Integer> nibbles = new ArrayList<>();
        encodePaintNode(root, nibbles);
        StringBuilder out = new StringBuilder();
        for (int i = nibbles.size() - 1; i >= 0; i--) {
            out.append(Character.toUpperCase(
                    Character.forDigit(nibbles.get(i), 16)));
        }
        return out.toString();
    }


    private static boolean allWhiteColors(List<String> colors) {
        if (colors == null || colors.isEmpty()) {
            return true;
        }
        for (String color : colors) {
            int rgb = ProjectImageLogic.parseRgb(
                    normalizeColor(color));
            if (rgb >= 0 && rgb != 0xFFFFFF) {
                return false;
            }
        }
        return true;
    }

    /**
     * Vraies couleurs quand filament_colour est blanc/doublon :
     * slice_info, JSON de plateau, matériaux 3MF
     * (basematerials/colorgroup + pid/pindex des objets/peinture)
     * et métadonnées couleur des objets. Les couleurs déclarées
     * distinctes ne sont jamais écrasées.
     */
    private static void applyInferredFilamentColors(Parsed parsed) {
        Map<Integer, String> inferred =
                new LinkedHashMap<>();
        // slice_info : <filament id="1" color="#FF0000" .../>
        if (parsed.sliceInfoText != null) {
            Matcher filament = Pattern.compile(
                    "<filament\\b[^>]*>",
                    Pattern.CASE_INSENSITIVE)
                    .matcher(parsed.sliceInfoText);
            while (filament.find()) {
                String tag = filament.group();
                String color = attr(tag, "color");
                if (color == null) {
                    color = attr(tag, "colour");
                }
                putInferred(inferred, attr(tag, "id"), color);
            }
        }
        // Metadata/plate_N.json : filament_colors / _colour.
        // Méthode unique, sans ambiguïté seulement : liste globale
        // (longueur = filaments du projet) ou liste du plateau
        // (longueur = filaments utilisés sur ce plateau, zippée
        // dans l'ordre des sourceIndex). Sinon ignorée : doute =
        // garder la couleur déclarée, jamais deviner un raccord.
        List<PlateInfo> platesForColors = null;
        for (Map.Entry<Integer, String> entry
                : parsed.plateJsonByPlate.entrySet()) {
            try {
                Object json = MiniJson.parse(entry.getValue());
                if (!(json instanceof Map)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) json;
                for (String key : new String[] {
                        "filament_colors", "filament_colours",
                        "filament_color", "filament_colour"}) {
                    List<String> colors = stringList(map, key);
                    if (colors.isEmpty()) continue;
                    if (colors.size() == parsed.allFilaments.size()) {
                        for (int i = 0; i < colors.size(); i++) {
                            putInferred(inferred,
                                    String.valueOf(parsed.allFilaments
                                            .get(i).sourceIndex),
                                    colors.get(i));
                        }
                        continue;
                    }
                    if (platesForColors == null) {
                        platesForColors = parsePlates(parsed);
                    }
                    for (PlateInfo plate : platesForColors) {
                        if (plate.platerId == entry.getKey()
                                || plate.index + 1 == entry.getKey()) {
                            if (plate.usedSourceFilaments.size()
                                    == colors.size()) {
                                for (int i = 0; i < colors.size(); i++) {
                                    putInferred(inferred, String.valueOf(
                                            plate.usedSourceFilaments.get(i)),
                                            colors.get(i));
                                }
                            }
                            break;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        // Matériaux géométrie -> extrudeur de l'objet.
        for (Map.Entry<String, Set<Integer>> entry
                : parsed.geometryExtrudersByObject.entrySet()) {
            Set<String> refs = parsed.materialRefsByObject
                    .get(entry.getKey());
            if (refs == null) {
                continue;
            }
            if (entry.getValue().size() != 1) continue;
            for (String ref : refs) {
                String color = materialColor(parsed, ref);
                for (int extruder : entry.getValue()) {
                    putInferred(inferred,
                            String.valueOf(extruder), color);
                }
            }
        }
        // Métadonnées couleur dans model_settings (objet/partie).
        if (parsed.modelSettingsText != null) {
            Matcher object = Pattern.compile(
                    "<object\\b[^>]*>(.*?)</object>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(parsed.modelSettingsText);
            while (object.find()) {
                String block = object.group();
                Set<Integer> extruders = new TreeSet<>();
                addExtrudersFromText(block, extruders);
                if (extruders.size() != 1) continue;
                for (String key : new String[] {"color", "colour",
                        "filament_colour", "filament_color",
                        "display_color", "displaycolor"}) {
                    String color = metadataValue(block, key);
                    for (int extruder : extruders) {
                        putInferred(inferred,
                                String.valueOf(extruder), color);
                    }
                }
            }
        }
        if (inferred.isEmpty()) {
            return;
        }
        Map<Integer, Integer> declaredCounts =
                new LinkedHashMap<>();
        for (Filament filament : parsed.allFilaments) {
            int rgb = ProjectImageLogic.parseRgb(filament.color);
            if (rgb >= 0) {
                Integer count = declaredCounts.get(rgb);
                declaredCounts.put(rgb,
                        count == null ? 1 : count + 1);
            }
        }
        for (Filament filament : parsed.allFilaments) {
            int rgb = ProjectImageLogic.parseRgb(filament.color);
            boolean ambiguous = rgb < 0 || rgb == 0xFFFFFF
                    || (declaredCounts.containsKey(rgb)
                            && declaredCounts.get(rgb) > 1);
            String color = inferred.get(filament.sourceIndex);
            if (ambiguous && color != null
                    && ProjectImageLogic.parseRgb(color) >= 0) {
                filament.color = ProjectImageLogic.displayHex(color);
            }
        }
    }

    private static void putInferred(Map<Integer, String> inferred,
                                    String index, String color) {
        if (index == null || color == null) {
            return;
        }
        try {
            int i = Integer.parseInt(index.trim());
            String normalized = normalizeColor(color);
            int rgb = ProjectImageLogic.parseRgb(normalized);
            if (i > 0 && rgb >= 0 && !inferred.containsKey(i)) {
                inferred.put(i, normalized);
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private static String materialColor(Parsed parsed, String ref) {
        int cut = ref.lastIndexOf('|');
        if (cut < 0) {
            return null;
        }
        String group = ref.substring(0, cut);
        int index;
        try {
            index = Integer.parseInt(ref.substring(cut + 1));
        } catch (NumberFormatException e) {
            return null;
        }
        List<String> colors =
                parsed.materialColorsByGroup.get(group);
        if (colors == null) {
            // Groupe défini dans un autre fichier .model.
            String suffix = group.substring(
                    group.lastIndexOf('|'));
            for (Map.Entry<String, List<String>> entry
                    : parsed.materialColorsByGroup.entrySet()) {
                if (entry.getKey().endsWith(suffix)) {
                    colors = entry.getValue();
                    break;
                }
            }
        }
        return colors != null && index >= 0 && index < colors.size()
                ? colors.get(index) : null;
    }

    private static List<Filament> extractFilaments(
            Map<String, Object> settings) {
        List<String> colors = stringList(settings, "filament_colour");
        if (colors.isEmpty() || allWhiteColors(colors)) {
            for (String key : new String[] {"extruder_colour",
                    "filament_color", "filament_colors",
                    "default_filament_colour",
                    "default_filament_color"}) {
                List<String> alternative = stringList(settings, key);
                if (!alternative.isEmpty()
                        && !allWhiteColors(alternative)) {
                    colors = alternative;
                    break;
                }
                if (colors.isEmpty()) {
                    colors = alternative;
                }
            }
        }
        List<String> types = stringList(settings, "filament_type");
        List<String> ids = stringList(settings, "filament_settings_id");
        List<String> nozzle = stringList(settings, "nozzle_temperature");
        List<String> bed = stringList(settings, "hot_plate_temp");
        int count = Math.max(colors.size(),
                Math.max(types.size(),
                        Math.max(ids.size(),
                                Math.max(nozzle.size(), bed.size()))));
        if (count == 0) {
            count = 1;
        }
        List<Filament> filaments = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Filament f = new Filament();
            f.index = i + 1;
            f.sourceIndex = i + 1;
            f.color = normalizeColor(at(colors, i, "#FFFFFF"));
            f.type = at(types, i, "PLA");
            if (f.type.isEmpty()) {
                f.type = "PLA";
            }
            f.settingsId = at(ids, i, "");
            f.nozzleTemp = at(nozzle, i, "");
            f.bedTemp = at(bed, i, "");
            filaments.add(f);
        }
        return filaments;
    }

    /** Bornes approximatives depuis le scan en flux. */
    private static void finishGeometry(Parsed parsed) {
        if (parsed.modelSettingsText != null
                && (containsIgnoreCase(parsed.modelSettingsText,
                        "paint_color")
                        || containsIgnoreCase(parsed.modelSettingsText,
                                "mmu_segmentation"))) {
            parsed.hasPaint = true;
        }
        if (parsed.rawMinX == Double.POSITIVE_INFINITY) {
            return;
        }
        parsed.hasVertices = true;
        if (parsed.translations.isEmpty()) {
            parsed.translations.add(new double[] {0, 0});
        }
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (double[] t : parsed.translations) {
            minX = Math.min(minX, parsed.rawMinX + t[0]);
            maxX = Math.max(maxX, parsed.rawMaxX + t[0]);
            minY = Math.min(minY, parsed.rawMinY + t[1]);
            maxY = Math.max(maxY, parsed.rawMaxY + t[1]);
        }
        parsed.minX = minX;
        parsed.maxX = maxX;
        parsed.minY = minY;
        parsed.maxY = maxY;
        parsed.boundsApprox = parsed.complexTransform
                || parsed.translations.size() > 1;
    }

    // ------------------------------------------------------------------
    // Résumé
    // ------------------------------------------------------------------

    private static Summary failedSummary(String error) {
        Summary summary = new Summary();
        summary.ok = false;
        summary.error = error == null ? "" : error;
        return summary;
    }

    private static Summary buildSummary(Parsed parsed,
            int[] filamentToHead, List<String> actualRemovedKeys) {
        return buildSummary(parsed, filamentToHead,
                actualRemovedKeys, false, null);
    }

    private static Summary buildSummary(Parsed parsed,
            int[] filamentToHead, List<String> actualRemovedKeys,
            boolean slotMode, int[] representatives) {
        Summary summary = new Summary();
        summary.ok = true;
        Map<String, Object> settings = parsed.settings;
        summary.hasAuthorProfile = settings != null;
        summary.filaments = parsed.filaments;
        summary.sourceFilamentCount = parsed.allFilaments.size();
        summary.removedUnusedFilaments =
                new ArrayList<>(parsed.removedUnusedFilaments);
        summary.hasPaint = parsed.hasPaint;
        summary.detailedAnalysis = parsed.detailed;

        String printerModel = scalar(settings, "printer_model");
        String printerSettingsId = scalar(settings, "printer_settings_id");
        summary.sourcePrinter = !printerModel.isEmpty() ? printerModel
                : printerSettingsId;
        summary.processName = scalar(settings, "print_settings_id");
        summary.alreadyU1 = containsIgnoreCase(printerModel,
                "Snapmaker U1")
                || (printerModel.isEmpty() && containsIgnoreCase(
                        printerSettingsId, "Snapmaker U1"));
        summary.plates = parsePlates(parsed);
        summary.placements = buildPlacements(parsed);
        summary.plateCount = summary.plates.isEmpty()
                ? plateCount(parsed) : summary.plates.size();
        summary.layerHeight = scalar(settings, "layer_height");
        summary.wallLoops = scalar(settings, "wall_loops");
        summary.infill = infillText(settings);
        summary.supports = supportsText(settings);
        summary.speeds = speedsText(settings);
        if (parsed.hasVertices) {
            summary.boundsWidthMm = parsed.maxX - parsed.minX;
            summary.boundsDepthMm = parsed.maxY - parsed.minY;
            summary.outOfBed = summary.boundsWidthMm > BED_MM
                    || summary.boundsDepthMm > BED_MM
                    || parsed.maxX > BED_MM || parsed.maxY > BED_MM
                    || parsed.minX < -0.5 || parsed.minY < -0.5;
        }

        int count = parsed.filaments.size();
        SlotPlan plan = plan(parsed, filamentToHead, slotMode, representatives);
        boolean remapped = !plan.identityEffective
                || (filamentToHead != null
                        && !isIdentityMapping(filamentToHead));

        // Gardé
        int modelFiles = 0;
        for (Entry entry : parsed.entries) {
            if (normalizePath(entry.name).endsWith(".model")) {
                modelFiles++;
            }
        }
        summary.kept.add(I18n.t("Géométrie et plaques inchangées (")
                + modelFiles + I18n.t(" fichier(s) 3D)"));
        if (parsed.hasPaint) {
            summary.kept.add(I18n.t("Peinture multi-couleurs conservée"));
        }
        if (summary.hasAuthorProfile) {
            summary.kept.add(I18n.t("Réglages de l'auteur conservés (couche,")
                    + I18n.t(" parois, remplissage, supports, vitesses)"));
        }
        if (parsed.modelSettingsText != null) {
            summary.kept.add(I18n.t("Réglages par pièce conservés")
                    + " (model_settings.config)");
        }
        summary.kept.add(I18n.t("Couleurs, types et températures des filaments")
                + I18n.t(" conservés"));

        // Adapté
        if (summary.alreadyU1) {
            summary.adapted.add(I18n.t("Imprimante déjà Snapmaker U1 : profil")
                    + I18n.t(" conservé, nettoyage du G-code embarqué"));
        } else {
            summary.adapted.add(I18n.t("Imprimante -> Snapmaker U1,")
                    + I18n.t(" plateau 270 x 270 mm"));
        }
        if (summary.hasAuthorProfile && !summary.processName.isEmpty()
                && !summary.processName.endsWith("@Snapmaker U1")) {
            summary.adapted.add(I18n.t("Profil process renommé « ")
                    + summary.processName + " @Snapmaker U1 »");
        }
        if (!summary.hasAuthorProfile) {
            summary.adapted.add(I18n.t("Profil générique U1 créé (couche")
                    + I18n.t(" 0,20 mm, 2 parois, remplissage 15 %)"));
        } else {
            summary.adapted.add("Profils filament -> Generic <type>"
                    + " @Snapmaker U1");
        }
        if (plan.finalCount > 1) {
            summary.adapted.add(I18n.t("Tour de purge (prime tower) activée")
                    + I18n.t(" pour le multi-couleurs"));
        }
        for (Entry entry : parsed.entries) {
            String norm = normalizePath(entry.name);
            if (isRemovedEntry(norm)) {
                summary.adapted.add(I18n.t("Retiré : ") + entry.name
                        + " (" + removedEntryReason(norm) + ")");
            }
        }
        List<String> removedKeys = actualRemovedKeys != null
                ? actualRemovedKeys : previewRemovedKeys(settings);
        if (!removedKeys.isEmpty()) {
            summary.adapted.add(I18n.t("G-code machine et réglages Bambu/AMS")
                    + I18n.t(" retirés : ") + join(removedKeys, ", "));
        }
        if (!parsed.removedUnusedFilaments.isEmpty()) {
            summary.adapted.add(I18n.t("Filaments non utilisés retirés : ")
                    + parsed.allFilaments.size()
                    + I18n.t(" déclarés, ") + count
                    + I18n.t(" utilisés par le modèle (retirés : ")
                    + joinInts(parsed.removedUnusedFilaments) + ")");
        }
        if (filamentToHead != null && plan.finalCount != count) {
            summary.adapted.add(I18n.t("Filaments réduits de ") + count + I18n.t(" à ")
                    + plan.finalCount + " : " + mappingText(plan));
        } else if (remapped) {
            summary.adapted.add(I18n.t("Filaments remappés : ")
                    + mappingText(plan));
        }
        if (remapped && parsed.modelSettingsText != null) {
            summary.adapted.add(I18n.t("Extrudeurs des pièces remappés dans")
                    + " model_settings.config");
        }

        // Avertissements
        if (!summary.hasAuthorProfile) {
            summary.warnings.add(parsed.settingsUnreadable
                    ? I18n.t("Profil auteur illisible dans le fichier :")
                            + I18n.t(" réglages génériques U1 appliqués")
                            + I18n.t(" (couche 0,20 mm), à vérifier dans")
                            + I18n.t(" le slicer.")
                    : I18n.t("Aucun profil auteur dans le fichier : réglages")
                            + I18n.t(" génériques U1 appliqués (couche")
                            + I18n.t(" 0,20 mm), à vérifier dans le slicer."));
        }
        if (summary.alreadyU1) {
            summary.warnings.add(I18n.t("Ce fichier est déjà pour Snapmaker")
                    + I18n.t(" U1 : conversion quand même sûre (retrait du")
                    + I18n.t(" G-code embarqué)."));
        }
        if (summary.hasAuthorProfile
                && summary.sourcePrinter.isEmpty()) {
            summary.warnings.add(I18n.t("Imprimante source inconnue dans le")
                    + " profil auteur.");
        }
        if (count > 4) {
            summary.warnings.add(I18n.t("Couleurs comptées par plateau choisi."));
        }
        if (summary.outOfBed) {
            summary.warnings.add(I18n.t("La pièce dépasse le plateau")
                    + I18n.t(" 270 x 270 mm de la U1 (approx. ")
                    + fmtMm(summary.boundsWidthMm) + " x "
                    + fmtMm(summary.boundsDepthMm)
                    + I18n.t(" mm) : la replacer ou la réduire dans le")
                    + " slicer"
                    + (summary.plateCount > 1
                            ? I18n.t(" (plusieurs plaques : décalage normal")
                                    + " possible)" : "")
                    + ".");
        } else if (parsed.boundsApprox && parsed.hasVertices) {
            summary.warnings.add("Dimensions approximatives"
                    + I18n.t(" (transformation complexe ou plusieurs")
                    + I18n.t(" pièces/plaques) : vérifier le placement sur")
                    + I18n.t(" le plateau 270 x 270 mm dans le slicer."));
        }
        if (parsed.hasPaint && remapped) {
            summary.adapted.add(I18n.t("Peinture remappée vers les ")
                    + I18n.t("nouveaux indices de filaments"));
        }
        return summary;
    }

    private static double[] parseTransform(String transform) {
        double[] m = {1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0};
        if (transform == null) {
            return m;
        }
        String[] parts = transform.trim().split("\\s+");
        if (parts.length != 12) {
            return m;
        }
        try {
            for (int i = 0; i < 12; i++) {
                m[i] = Double.parseDouble(parts[i]);
            }
        } catch (NumberFormatException ignored) {
            return new double[] {1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0};
        }
        return m;
    }

    private static boolean hasPlacementOffsets(double[][] offsets) {
        if (offsets == null) {
            return false;
        }
        for (double[] o : offsets) {
            if (o != null && o.length >= 2
                    && (Math.abs(o[0]) > 0.001
                            || Math.abs(o[1]) > 0.001)) {
                return true;
            }
        }
        return false;
    }

    private static double[] transformBounds(double[] b, double[] m) {
        double[] out = {Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.NEGATIVE_INFINITY};
        for (int mask = 0; mask < 8; mask++) {
            double x = (mask & 1) == 0 ? b[0] : b[3];
            double y = (mask & 2) == 0 ? b[1] : b[4];
            double z = (mask & 4) == 0 ? b[2] : b[5];
            double nx = m[0] * x + m[3] * y + m[6] * z + m[9];
            double ny = m[1] * x + m[4] * y + m[7] * z + m[10];
            double nz = m[2] * x + m[5] * y + m[8] * z + m[11];
            out[0] = Math.min(out[0], nx);
            out[1] = Math.min(out[1], ny);
            out[2] = Math.min(out[2], nz);
            out[3] = Math.max(out[3], nx);
            out[4] = Math.max(out[4], ny);
            out[5] = Math.max(out[5], nz);
        }
        return out;
    }

    private static double[] objectBounds(Parsed parsed, String key,
            Set<String> visiting) {
        if (!visiting.add(key)) {
            return null;
        }
        double[] result = parsed.boundsByObject.get(key);
        if (result == null && key.contains("#")) {
            String suffix = key.substring(key.indexOf('#'));
            for (Map.Entry<String, double[]> entry
                    : parsed.boundsByObject.entrySet()) {
                if (entry.getKey().endsWith(suffix)) {
                    result = entry.getValue();
                    break;
                }
            }
        }
        if (result != null) {
            result = result.clone();
        }
        List<Object[]> comps = parsed.componentsByObject.get(key);
        if (comps != null) {
            for (Object[] comp : comps) {
                double[] child = objectBounds(parsed,
                        (String) comp[0], visiting);
                if (child == null) {
                    continue;
                }
                child = transformBounds(child, (double[]) comp[1]);
                if (result == null) {
                    result = child;
                } else {
                    for (int i = 0; i < 3; i++) {
                        result[i] = Math.min(result[i], child[i]);
                        result[i + 3] = Math.max(result[i + 3],
                                child[i + 3]);
                    }
                }
            }
        }
        visiting.remove(key);
        return result;
    }

    /** Objets placés, bornes locales au plateau de chacun. */
    private static List<ObjectPlacement> buildPlacements(
            Parsed parsed) {
        List<ObjectPlacement> out = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<Integer>> plateQueues =
                new LinkedHashMap<>();
        String text = parsed.modelSettingsText;
        if (text != null) {
            Matcher object = Pattern.compile(
                    "<object\\b[^>]*>(.*?)</object>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(text);
            while (object.find()) {
                String block = object.group();
                String id = attr(block.substring(0,
                        block.indexOf('>') + 1), "id");
                String name = metadataValue(block, "name");
                if (id != null && name != null) {
                    names.put(id, name);
                }
            }
            Matcher plate = Pattern.compile(
                    "<plate\\b[^>]*(?:/>|>(.*?)</plate>)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(text);
            int plateIndex = 0;
            while (plate.find()) {
                String block = plate.group(1) == null
                        ? "" : plate.group(1);
                Matcher instance = Pattern.compile(
                        "<model_instance\\b[^>]*"
                                + "(?:/>|>(.*?)</model_instance>)",
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                        .matcher(block);
                while (instance.find()) {
                    String objectId = metadataValue(
                            instance.group(1), "object_id");
                    if (objectId == null) {
                        continue;
                    }
                    List<Integer> queue = plateQueues.get(objectId);
                    if (queue == null) {
                        queue = new ArrayList<>();
                        plateQueues.put(objectId, queue);
                    }
                    queue.add(plateIndex);
                }
                plateIndex++;
            }
        }
        Map<String, Integer> occurrence = new LinkedHashMap<>();
        for (int i = 0; i < parsed.items.size(); i++) {
            Object[] item = parsed.items.get(i);
            String objectId = (String) item[0];
            String entry = (String) item[1];
            double[] matrix = (double[]) item[2];
            double[] bounds = objectBounds(parsed,
                    entry + "#" + objectId, new HashSet<String>());
            if (bounds == null) {
                continue;
            }
            bounds = transformBounds(bounds, matrix);
            ObjectPlacement placement = new ObjectPlacement();
            placement.itemIndex = i;
            placement.objectId = objectId;
            placement.name = names.containsKey(objectId)
                    ? names.get(objectId)
                    : I18n.t("Objet ") + (i + 1);
            int seen = occurrence.containsKey(objectId)
                    ? occurrence.get(objectId) : 0;
            occurrence.put(objectId, seen + 1);
            List<Integer> queue = plateQueues.get(objectId);
            placement.plateIndex = queue != null && seen < queue.size()
                    ? queue.get(seen) : 0;
            // Coordonnées globales multi-plateaux : ramener au
            // plateau local 270 x 270 pour l'affichage.
            double centerX = (bounds[0] + bounds[3]) / 2.0;
            double centerY = (bounds[1] + bounds[4]) / 2.0;
            double offsetX = Math.round((centerX - 135.0) / 270.0)
                    * 270.0;
            double offsetY = Math.round((centerY - 135.0) / 270.0)
                    * 270.0;
            placement.minX = bounds[0] - offsetX;
            placement.maxX = bounds[3] - offsetX;
            placement.minY = bounds[1] - offsetY;
            placement.maxY = bounds[4] - offsetY;
            out.add(placement);
        }
        return out;
    }

    /**
     * Plateaux du projet : nom, objets placés et filaments
     * utilisés par plateau, depuis model_settings (plate /
     * model_instance / object) complété par slice_info
     * (filaments consommés par plateau). Vide si illisible.
     */
    private static List<PlateInfo> parsePlates(Parsed parsed) {
        List<PlateInfo> plates = new ArrayList<>();
        // Objets : id -> nom + extrudeurs.
        Map<String, String> objectNames =
                new java.util.LinkedHashMap<>();
        Map<String, Set<Integer>> objectExtruders =
                new java.util.LinkedHashMap<>();
        List<List<String>> plateObjectIds = new ArrayList<>();
        String text = parsed.modelSettingsText;
        if (text != null && !text.isEmpty()) {
            Matcher object = Pattern.compile(
                    "<object\\b[^>]*>(.*?)</object>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(text);
            while (object.find()) {
                String block = object.group();
                String openTag = block.substring(
                        0, block.indexOf('>') + 1);
                String id = attr(openTag, "id");
                if (id == null) {
                    continue;
                }
                String name = metadataValue(block, "name");
                if (name != null && !name.isEmpty()) {
                    objectNames.put(id, name);
                }
                Set<Integer> extruders = new TreeSet<>();
                addExtrudersFromText(block, extruders);
                if (extruders.isEmpty()) {
                    extruders.add(1); // défaut Orca
                }
                objectExtruders.put(id, extruders);
            }
            Matcher plate = Pattern.compile(
                    "<plate\\b[^>]*(?:/>|>(.*?)</plate>)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(text);
            while (plate.find()) {
                String block = plate.group(1) == null
                        ? "" : plate.group(1);
                PlateInfo info = new PlateInfo();
                info.index = plates.size();
                info.platerId = info.index + 1;
                String platerId = metadataValue(block, "plater_id");
                if (platerId != null) {
                    try {
                        info.platerId = Integer.parseInt(
                                platerId.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
                String name = metadataValue(block, "plater_name");
                info.name = name == null ? "" : name;
                Set<Integer> used = new TreeSet<>();
                List<String> objectIds = new ArrayList<>();
                Matcher instance = Pattern.compile(
                        "<model_instance\\b[^>]*"
                                + "(?:/>|>(.*?)</model_instance>)",
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                        .matcher(block);
                while (instance.find()) {
                    String objectId = metadataValue(
                            instance.group(1), "object_id");
                    if (objectId == null) {
                        String openTag = instance.group().substring(0,
                                instance.group().indexOf('>') + 1);
                        objectId = attr(openTag, "object_id");
                        if (objectId == null) {
                            objectId = attr(openTag, "objectid");
                        }
                    }
                    if (objectId == null) {
                        continue;
                    }
                    objectIds.add(objectId);
                    String objectName = objectNames.get(objectId);
                    if (objectName != null
                            && !info.objectNames.contains(objectName)) {
                        info.objectNames.add(objectName);
                    }
                    Set<Integer> extruders =
                            objectExtruders.get(objectId);
                    if (extruders != null) {
                        used.addAll(extruders);
                    }
                }
                info.usedSourceFilaments = new ArrayList<>(used);
                plates.add(info);
                plateObjectIds.add(objectIds);
            }
        }
        // slice_info : filaments réellement consommés par plateau.
        if (parsed.sliceInfoText != null) {
            Matcher plate = Pattern.compile(
                    "<plate\\b[^>]*(?:/>|>(.*?)</plate>)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                    .matcher(parsed.sliceInfoText);
            int sliceIndex = 0;
            while (plate.find()) {
                String block = plate.group(1) == null
                        ? "" : plate.group(1);
                Set<Integer> used = new TreeSet<>();
                Matcher filament = Pattern.compile(
                        "<filament\\b[^>]*>",
                        Pattern.CASE_INSENSITIVE).matcher(block);
                while (filament.find()) {
                    String tag = filament.group();
                    if (numberAttr(tag, "used_m") > 0
                            || numberAttr(tag, "used_g") > 0) {
                        addUsed(used, attr(tag, "id"));
                    }
                }
                List<String> names = new ArrayList<>();
                Matcher object = Pattern.compile(
                        "<object\\b[^>]*>",
                        Pattern.CASE_INSENSITIVE).matcher(block);
                while (object.find()) {
                    String name = attr(object.group(), "name");
                    if (name != null && !name.isEmpty()
                            && !names.contains(name)) {
                        names.add(name);
                    }
                }
                // Raccord par numéro de plateau si slice_info le
                // donne (index/plater_id), sinon ordre du fichier.
                int target = sliceIndex;
                String plateNo = metadataValue(block, "index");
                if (plateNo == null) {
                    plateNo = metadataValue(block, "plater_id");
                }
                if (plateNo != null) {
                    try {
                        int wanted = Integer.parseInt(plateNo.trim());
                        for (int i = 0; i < plates.size(); i++) {
                            if (plates.get(i).platerId == wanted
                                    || plates.get(i).index + 1 == wanted) {
                                target = i;
                                break;
                            }
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (target < plates.size()) {
                    PlateInfo info = plates.get(target);
                    Set<Integer> merged = new TreeSet<>(
                            info.usedSourceFilaments);
                    merged.addAll(used);
                    info.usedSourceFilaments =
                            new ArrayList<>(merged);
                    for (String name : names) {
                        if (!info.objectNames.contains(name)) {
                            info.objectNames.add(name);
                        }
                    }
                } else if (!used.isEmpty() || !names.isEmpty()) {
                    PlateInfo info = new PlateInfo();
                    info.index = plates.size();
                    info.platerId = info.index + 1;
                    info.objectNames = names;
                    info.usedSourceFilaments =
                            new ArrayList<>(used);
                    plates.add(info);
                    plateObjectIds.add(new ArrayList<String>());
                }
                sliceIndex++;
            }
        }
        finalizePlateFilaments(parsed, plates, plateObjectIds);
        return plates;
    }

    /**
     * Couleurs par plateau, règle de sécurité (bug 10.2) : ne
     * jamais masquer une couleur utilisée. Un seul plateau =
     * toutes les couleurs du projet. Plusieurs plateaux : on
     * ajoute la peinture géométrie attribuée aux objets du
     * plateau (composants suivis) ; si l'attribution est
     * incertaine, usedSourceFilaments reste vide, ce que
     * l'écran interprète comme « toutes les couleurs ».
     */
    private static void finalizePlateFilaments(Parsed parsed,
            List<PlateInfo> plates,
            List<List<String>> plateObjectIds) {
        if (plates.isEmpty()) {
            return;
        }
        if (plates.size() == 1) {
            Set<Integer> all = new TreeSet<>(
                    plates.get(0).usedSourceFilaments);
            all.addAll(parsed.usedFilamentIndexes);
            plates.get(0).usedSourceFilaments =
                    new ArrayList<>(all);
            return;
        }
        // Compléter model_settings/slice_info par la géométrie
        // (peinture, extrudeurs d'objets et de parties via les
        // composants), même sans peinture : un projet multi-parties
        // jaune + blanc peut n'annoncer que le blanc dans
        // slice_info/model_settings (bug plateau 4, v10.3).
        List<Set<Integer>> attributed = new ArrayList<>();
        boolean geometryEvidence = parsed.hasPaintColor
                || !parsed.geometryExtrudersByObject.isEmpty();
        boolean attributionComplete = true;
        for (int i = 0; i < plates.size(); i++) {
            Set<Integer> used = new TreeSet<>(
                    plates.get(i).usedSourceFilaments);
            List<String> ids = i < plateObjectIds.size()
                    ? plateObjectIds.get(i) : new ArrayList<String>();
            if (geometryEvidence && ids.isEmpty()) {
                attributionComplete = false;
            }
            for (String objectId : ids) {
                if (!collectObjectGeometry(parsed, objectId, used)
                        && geometryEvidence) {
                    attributionComplete = false;
                }
            }
            attributed.add(used);
        }
        Set<Integer> union = new TreeSet<>();
        for (Set<Integer> used : attributed) {
            union.addAll(used);
        }
        // Garde-fou général : si l'attribution par plateau ne
        // couvre pas toutes les couleurs réellement utilisées du
        // projet, elle est incomplète (peinture/parties non
        // attribuables, slice_info périmé...). On ne masque alors
        // aucune couleur : usedSourceFilaments vide = toutes
        // affichées, pastilles comprises. Mieux vaut montrer une
        // couleur d'un autre plateau que perdre le jaune du
        // plateau choisi.
        boolean complete = attributionComplete
                && !parsed.paintDecodeFailed
                && union.containsAll(parsed.usedFilamentIndexes);
        for (int i = 0; i < plates.size(); i++) {
            plates.get(i).usedSourceFilaments = complete
                    ? new ArrayList<>(attributed.get(i))
                    : new ArrayList<Integer>();
        }
    }

    /** Peinture/extrudeurs géométrie d'un objet et de ses
     *  composants ; false si l'objet est introuvable. */
    private static boolean collectObjectGeometry(Parsed parsed,
            String objectId, Set<Integer> used) {
        Set<String> roots = new TreeSet<>();
        String mainKey = parsed.mainModelEntry + "#" + objectId;
        if (parsed.componentChildrenByObject.containsKey(mainKey)
                || parsed.paintStatesByObject.containsKey(mainKey)
                || parsed.geometryExtrudersByObject
                        .containsKey(mainKey)) {
            roots.add(mainKey);
        } else {
            // Repli : toute clé finissant par #id (ids répétés
            // entre fichiers = union prudente).
            for (String key : parsed.paintStatesByObject.keySet()) {
                if (key.endsWith("#" + objectId)) {
                    roots.add(key);
                }
            }
            for (String key
                    : parsed.geometryExtrudersByObject.keySet()) {
                if (key.endsWith("#" + objectId)) {
                    roots.add(key);
                }
            }
            for (String key
                    : parsed.componentChildrenByObject.keySet()) {
                if (key.endsWith("#" + objectId)) {
                    roots.add(key);
                }
            }
        }
        if (roots.isEmpty()) {
            return false;
        }
        Set<String> visited = new TreeSet<>();
        List<String> stack = new ArrayList<>(roots);
        while (!stack.isEmpty()) {
            String key = stack.remove(stack.size() - 1);
            if (!visited.add(key)) {
                continue;
            }
            Set<Integer> extruders =
                    parsed.geometryExtrudersByObject.get(key);
            if (extruders != null) {
                used.addAll(extruders);
            }
            Set<Integer> states = parsed.paintStatesByObject.get(key);
            if (states != null) {
                for (int state : states) {
                    if (state > 0) {
                        used.add(state);
                    }
                }
            }
            Set<String> children =
                    parsed.componentChildrenByObject.get(key);
            if (children != null) {
                stack.addAll(children);
            }
        }
        return true;
    }

    /** Valeur d'un <metadata key="..." value="..."/> dans un bloc. */
    private static String metadataValue(String block, String key) {
        if (block == null) {
            return null;
        }
        Matcher matcher = Pattern.compile(
                "<metadata\\b(?=[^>]*key\\s*=\\s*(?:\""
                        + Pattern.quote(key) + "\"|'"
                        + Pattern.quote(key) + "'))"
                        + "[^>]*value\\s*=\\s*"
                        + "(?:\"([^\"]*)\"|'([^']*)')",
                Pattern.CASE_INSENSITIVE).matcher(block);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1) != null
                ? matcher.group(1) : matcher.group(2);
    }

    private static int plateCount(Parsed parsed) {
        int count = countPlates(parsed.modelSettingsText);
        if (count == 0) {
            count = countPlates(parsed.sliceInfoText);
        }
        return count == 0 ? 1 : count;
    }

    private static int countPlates(String text) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        Matcher m = PLATE.matcher(text);
        while (m.find()) {
            count++;
        }
        return count;
    }

    private static String infillText(Map<String, Object> settings) {
        String density = scalar(settings, "sparse_infill_density");
        if (density.isEmpty()) {
            return "";
        }
        String pattern = scalar(settings, "sparse_infill_pattern");
        return pattern.isEmpty() ? density
                : density + " (" + pattern + ")";
    }

    private static String supportsText(Map<String, Object> settings) {
        if (settings == null || !settings.containsKey("enable_support")) {
            return "";
        }
        Object value = settings.get("enable_support");
        boolean enabled;
        if (value instanceof Boolean) {
            enabled = (Boolean) value;
        } else if (value instanceof Number) {
            enabled = ((Number) value).doubleValue() != 0;
        } else {
            String s = scalar(settings, "enable_support")
                    .toLowerCase(Locale.ROOT);
            enabled = s.equals("1") || s.equals("true") || s.equals("yes");
        }
        if (!enabled) {
            return I18n.t("Non");
        }
        String type = scalar(settings, "support_type");
        return type.isEmpty() ? I18n.t("Oui") : I18n.t("Oui (") + type + ")";
    }

    private static String speedsText(Map<String, Object> settings) {
        String[][] keys = {
                {"outer_wall_speed", "paroi ext."},
                {"inner_wall_speed", "paroi int."},
                {"sparse_infill_speed", "remplissage"},
                {"top_surface_speed", "dessus"},
        };
        List<String> parts = new ArrayList<>();
        for (String[] pair : keys) {
            String value = scalar(settings, pair[0]);
            if (!value.isEmpty() && !value.equals("0")) {
                parts.add(pair[1] + " " + value);
            }
        }
        return parts.isEmpty() ? "" : join(parts, ", ") + " mm/s";
    }

    // ------------------------------------------------------------------
    // Mapping filaments -> slots
    // ------------------------------------------------------------------

    private static final class SlotPlan {
        int[] slotOf; // slot final 0-based par filament source
        int[] representative; // filament source par slot, -1 = générique
        int finalCount;
        boolean identityEffective;
        boolean slotMode;
    }

    private static String validateMapping(int[] mapping, int count,
                                          boolean slotMode) {
        if (mapping == null) {
            return null;
        }
        if (mapping.length != count) {
            return "Mapping invalide : " + mapping.length
                    + I18n.t(" valeur(s) pour ") + count + " filament(s).";
        }
        int max = slotMode ? MultiColorLogic.MAX_VIRTUAL - 1 : 3;
        for (int head : mapping) {
            if (head < 0 || head > max) {
                return I18n.t("Mapping invalide : tête ") + head
                        + I18n.t(" hors de 0..") + max + ".";
            }
        }
        return null;
    }

    private static boolean isIdentityMapping(int[] mapping) {
        for (int i = 0; i < mapping.length; i++) {
            if (mapping[i] != i) {
                return false;
            }
        }
        return true;
    }

    /**
     * Plan source -> slot final. slotOf couvre tous les filaments
     * déclarés (-1 = non utilisé, retiré) ; mapping est aligné sur
     * les seuls filaments utilisés. mapping null = utilisés
     * compactés dans leur ordre d'origine.
     */
    private static SlotPlan plan(Parsed parsed, int[] mapping,
                                 boolean slotMode, int[] representatives) {
        SlotPlan plan = new SlotPlan();
        plan.slotMode = slotMode;
        int sourceCount = parsed.allFilaments.size();
        int count = parsed.filaments.size();
        plan.slotOf = new int[sourceCount];
        Arrays.fill(plan.slotOf, -1);
        if (mapping == null) {
            plan.finalCount = count;
            plan.representative = new int[count];
            for (int i = 0; i < count; i++) {
                int source = parsed.filaments.get(i).sourceIndex - 1;
                plan.slotOf[source] = i;
                plan.representative[i] = source;
            }
        } else if (slotMode) {
            int maxSlot = -1;
            for (int slot : mapping) {
                maxSlot = Math.max(maxSlot, slot);
            }
            plan.finalCount = maxSlot + 1;
            plan.representative = new int[plan.finalCount];
            Arrays.fill(plan.representative, -1);
            for (int i = 0; i < count; i++) {
                int source = parsed.filaments.get(i).sourceIndex - 1;
                plan.slotOf[source] = mapping[i];
                if (plan.representative[mapping[i]] < 0) {
                    plan.representative[mapping[i]] = source;
                }
            }
            if (representatives != null) {
                for (int slot = 0; slot < Math.min(
                        representatives.length, plan.finalCount); slot++) {
                    int rep = representatives[slot];
                    if (rep >= 0 && rep < count) {
                        plan.representative[slot] = parsed.filaments
                                .get(rep).sourceIndex - 1;
                    }
                }
            }
        } else {
            boolean duplicate = false;
            boolean[] seen = new boolean[4];
            for (int head : mapping) {
                if (seen[head]) {
                    duplicate = true;
                }
                seen[head] = true;
            }
            if (duplicate || count > 4) {
                int[] slotOfHead = {-1, -1, -1, -1};
                List<Integer> reps = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    int head = mapping[i];
                    int source = parsed.filaments.get(i).sourceIndex - 1;
                    if (slotOfHead[head] < 0) {
                        slotOfHead[head] = reps.size();
                        reps.add(source);
                    }
                    plan.slotOf[source] = slotOfHead[head];
                }
                plan.finalCount = reps.size();
                plan.representative = new int[plan.finalCount];
                for (int i = 0; i < reps.size(); i++) {
                    plan.representative[i] = reps.get(i);
                }
            } else {
                int maxHead = -1;
                for (int head : mapping) {
                    maxHead = Math.max(maxHead, head);
                }
                plan.finalCount = maxHead + 1;
                plan.representative = new int[plan.finalCount];
                Arrays.fill(plan.representative, -1);
                for (int i = 0; i < count; i++) {
                    int source = parsed.filaments.get(i).sourceIndex - 1;
                    plan.slotOf[source] = mapping[i];
                    plan.representative[mapping[i]] = source;
                }
            }
        }
        plan.identityEffective = plan.finalCount == sourceCount;
        if (plan.identityEffective) {
            for (int i = 0; i < sourceCount; i++) {
                if (plan.slotOf[i] != i) {
                    plan.identityEffective = false;
                    break;
                }
            }
        }
        return plan;
    }

    private static List<Filament> finalFilaments(Parsed parsed,
            SlotPlan plan) {
        List<Filament> out = new ArrayList<>();
        for (int slot = 0; slot < plan.finalCount; slot++) {
            int rep = plan.representative[slot];
            Filament f = new Filament();
            f.index = slot + 1;
            f.sourceIndex = rep >= 0 ? rep + 1 : slot + 1;
            if (rep >= 0) {
                Filament source = parsed.allFilaments.get(rep);
                f.color = source.color;
                f.type = source.type;
                f.nozzleTemp = source.nozzleTemp;
                f.bedTemp = source.bedTemp;
            } else {
                f.color = "#FFFFFF";
                f.type = "PLA";
                f.nozzleTemp = "220";
                f.bedTemp = "60";
            }
            f.settingsId = "Generic " + f.type + " @Snapmaker U1";
            out.add(f);
        }
        return out;
    }

    private static String joinInts(List<Integer> values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(values.get(i));
        }
        return out.toString();
    }

    private static String mappingText(SlotPlan plan) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < plan.slotOf.length; i++) {
            if (plan.slotOf[i] >= 0 && plan.slotOf[i] != i) {
                parts.add("filament " + (i + 1)
                        + I18n.t(plan.slotMode
                                ? " -> filament virtuel "
                                : " -> tête ")
                        + (plan.slotOf[i] + 1));
            }
        }
        return parts.isEmpty() ? I18n.t("ordre conservé") : join(parts, ", ");
    }

    // ------------------------------------------------------------------
    // Transformation project_settings
    // ------------------------------------------------------------------

    private static List<String> previewRemovedKeys(
            Map<String, Object> settings) {
        List<String> removed = new ArrayList<>();
        if (settings == null) {
            return removed;
        }
        for (String key : settings.keySet()) {
            if (isRemovedKey(key)) {
                removed.add(key);
            }
        }
        return removed;
    }

    private static boolean isRemovedKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return REMOVED_GCODE_KEYS.contains(lower)
                || lower.contains("ams") || lower.contains("bambu");
    }

    private static Map<String, Object> transformSettings(Parsed parsed,
            SlotPlan plan, List<Filament> finalFilaments,
            List<String> removedKeys) {
        Map<String, Object> settings;
        if (parsed.settings == null) {
            settings = minimalSettings(finalFilaments);
            return settings;
        }
        settings = new LinkedHashMap<>(parsed.settings);
        for (String key : new ArrayList<>(settings.keySet())) {
            if (isRemovedKey(key)) {
                settings.remove(key);
                removedKeys.add(key);
            }
        }

        // Réduire/réordonner les tableaux par filament.
        int sourceCount = parsed.allFilaments.size();
        if (!plan.identityEffective) {
            for (String key : new ArrayList<>(settings.keySet())) {
                Object value = settings.get(key);
                if (!(value instanceof List)) {
                    continue;
                }
                List<?> list = (List<?>) value;
                String lower = key.toLowerCase(Locale.ROOT);
                if (list.size() != sourceCount
                        || !(lower.startsWith("filament_")
                                || PER_FILAMENT_KEYS.contains(lower))) {
                    continue;
                }
                List<Object> reduced = new ArrayList<>();
                for (int slot = 0; slot < plan.finalCount; slot++) {
                    int rep = plan.representative[slot];
                    reduced.add(rep >= 0 ? list.get(rep)
                            : (list.isEmpty() ? "" : list.get(0)));
                }
                settings.put(key, reduced);
            }
        }

        settings.put("printer_model", "Snapmaker U1");
        settings.put("printer_settings_id", "Snapmaker U1 0.4 nozzle");
        settings.put("printable_area", new ArrayList<Object>(Arrays.asList(
                "0x0", "270x0", "270x270", "0x270")));
        settings.put("printable_height", "270");

        Object process = settings.get("print_settings_id");
        if (process instanceof String
                && !((String) process).trim().isEmpty()
                && !((String) process).trim()
                        .endsWith("@Snapmaker U1")) {
            settings.put("print_settings_id",
                    ((String) process).trim() + " @Snapmaker U1");
        }

        if (plan.finalCount > 1) {
            settings.put("enable_prime_tower", "1");
        } else if (!settings.containsKey("enable_prime_tower")) {
            settings.put("enable_prime_tower", "0");
        }

        clampWipeTower(settings, "wipe_tower_x");
        clampWipeTower(settings, "wipe_tower_y");

        settings.put("filament_colour", filamentValues(finalFilaments,
                0));
        settings.put("filament_type", filamentValues(finalFilaments, 1));
        settings.put("filament_settings_id",
                filamentValues(finalFilaments, 2));
        settings.put("extruder_colour", filamentValues(finalFilaments,
                0));
        if (parsed.settings.containsKey("nozzle_temperature")) {
            settings.put("nozzle_temperature",
                    filamentValues(finalFilaments, 3));
        }
        if (parsed.settings.containsKey("hot_plate_temp")) {
            settings.put("hot_plate_temp",
                    filamentValues(finalFilaments, 4));
        }
        if (settings.containsKey("filament_map")
                && !plan.identityEffective) {
            List<Object> map = new ArrayList<>();
            for (int i = 0; i < plan.finalCount; i++) {
                map.add(String.valueOf(i + 1));
            }
            settings.put("filament_map", map);
        }
        return settings;
    }

    /** which : 0 couleur, 1 type, 2 settings id, 3 buse, 4 plateau. */
    private static List<Object> filamentValues(List<Filament> filaments,
            int which) {
        List<Object> values = new ArrayList<>();
        for (Filament f : filaments) {
            switch (which) {
                case 0:
                    values.add(f.color.isEmpty() ? "#FFFFFF" : f.color);
                    break;
                case 1:
                    values.add(f.type.isEmpty() ? "PLA" : f.type);
                    break;
                case 2:
                    values.add(f.settingsId);
                    break;
                case 3:
                    values.add(f.nozzleTemp.isEmpty()
                            ? "220" : f.nozzleTemp);
                    break;
                default:
                    values.add(f.bedTemp.isEmpty() ? "60" : f.bedTemp);
                    break;
            }
        }
        return values;
    }

    private static Map<String, Object> minimalSettings(
            List<Filament> finalFilaments) {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("print_settings_id",
                "0.20mm Standard @Snapmaker U1");
        settings.put("printer_model", "Snapmaker U1");
        settings.put("printer_settings_id", "Snapmaker U1 0.4 nozzle");
        settings.put("printable_area", new ArrayList<Object>(Arrays.asList(
                "0x0", "270x0", "270x270", "0x270")));
        settings.put("printable_height", "270");
        settings.put("layer_height", "0.2");
        settings.put("initial_layer_print_height", "0.2");
        settings.put("wall_loops", "2");
        settings.put("sparse_infill_density", "15%");
        settings.put("sparse_infill_pattern", "grid");
        settings.put("enable_support", "0");
        settings.put("enable_prime_tower",
                finalFilaments.size() > 1 ? "1" : "0");
        settings.put("filament_colour", filamentValues(finalFilaments,
                0));
        settings.put("filament_type", filamentValues(finalFilaments, 1));
        settings.put("filament_settings_id",
                filamentValues(finalFilaments, 2));
        settings.put("nozzle_temperature",
                filamentValues(finalFilaments, 3));
        settings.put("hot_plate_temp", filamentValues(finalFilaments,
                4));
        settings.put("extruder_colour", filamentValues(finalFilaments,
                0));
        return settings;
    }

    private static void clampWipeTower(Map<String, Object> settings,
            String key) {
        Object value = settings.get(key);
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            List<Object> clamped = new ArrayList<>();
            boolean changed = false;
            for (Object item : list) {
                Object c = clampValue(item);
                changed |= c != item;
                clamped.add(c);
            }
            if (changed) {
                settings.put(key, clamped);
            }
        } else if (value != null) {
            Object clamped = clampValue(value);
            if (clamped != value) {
                settings.put(key, clamped);
            }
        }
    }

    private static Object clampValue(Object value) {
        Double number = null;
        if (value instanceof Number) {
            number = ((Number) value).doubleValue();
        } else if (value instanceof String) {
            try {
                number = Double.valueOf(((String) value).trim());
            } catch (NumberFormatException e) {
                return value;
            }
        }
        if (number == null || number.isNaN()) {
            return value;
        }
        double clamped = Math.max(0, Math.min(240, number));
        if (clamped == number) {
            return value;
        }
        return value instanceof Number
                ? (Object) Double.valueOf(clamped)
                : formatNumber(clamped);
    }

    // ------------------------------------------------------------------
    // Entrées ZIP retirées / model_settings
    // ------------------------------------------------------------------

    private static boolean isRemovedEntry(String normPath) {
        return normPath.endsWith(".gcode")
                || normPath.equals("metadata/slice_info.config")
                || normPath.equals("metadata/filament_sequence.json")
                || normPath.equals("metadata/custom_gcode_per_layer.xml");
    }

    private static String removedEntryReason(String normPath) {
        if (normPath.endsWith(".gcode")) {
            return I18n.t("G-code embarqué pour l'imprimante source");
        }
        if (normPath.endsWith("slice_info.config")) {
            return I18n.t("résultat de tranchage source");
        }
        if (normPath.endsWith("filament_sequence.json")) {
            return I18n.t("séquence filament source");
        }
        return I18n.t("G-code personnalisé par couche source");
    }

    /**
     * Copie un .model en flux en remappant les états de peinture
     * paint_color / mmu_segmentation vers les nouveaux indices.
     * Découpage aux '>' : aucune balise coupée, mémoire bornée.
     */
    private static void copyModelTransforming(InputStream in,
            OutputStream out, SlotPlan plan,
            double[][] placementOffsets, byte[] buffer)
            throws IOException {
        int[] itemCounter = {0};
        StringBuilder pending = new StringBuilder();
        int read;
        while ((read = in.read(buffer)) > 0) {
            pending.append(new String(buffer, 0, read,
                    StandardCharsets.ISO_8859_1));
            int cut = pending.lastIndexOf(">");
            if (cut >= 0) {
                writeModelTransformed(out,
                        pending.substring(0, cut + 1), plan,
                        placementOffsets, itemCounter);
                pending.delete(0, cut + 1);
            }
            if (pending.length() > 1024 * 1024) {
                writeModelTransformed(out, pending.toString(), plan,
                        placementOffsets, itemCounter);
                pending.setLength(0);
            }
        }
        if (pending.length() > 0) {
            writeModelTransformed(out, pending.toString(), plan,
                    placementOffsets, itemCounter);
        }
    }

    private static void writeModelTransformed(OutputStream out,
            String text, SlotPlan plan,
            double[][] placementOffsets, int[] itemCounter)
            throws IOException {
        if (hasPlacementOffsets(placementOffsets)) {
            Matcher items = ITEM.matcher(text);
            StringBuffer itemSb = null;
            while (items.find()) {
                int index = itemCounter[0]++;
                if (index >= placementOffsets.length
                        || placementOffsets[index] == null) {
                    continue;
                }
                double dx = placementOffsets[index][0];
                double dy = placementOffsets[index][1];
                if (Math.abs(dx) < 0.001 && Math.abs(dy) < 0.001) {
                    continue;
                }
                String tag = items.group();
                double[] matrix = parseTransform(attr(tag,
                        "transform"));
                matrix[9] += dx;
                matrix[10] += dy;
                StringBuilder value = new StringBuilder();
                for (int i = 0; i < 12; i++) {
                    if (i > 0) value.append(' ');
                    value.append(String.format(Locale.ROOT,
                            "%.6f", matrix[i]));
                }
                String replaced;
                if (attr(tag, "transform") != null) {
                    replaced = tag.replaceFirst(
                            "transform\\s*=\\s*\"[^\"]*\"",
                            "transform=\"" + value + "\"");
                    if (replaced.equals(tag)) {
                        replaced = tag.replaceFirst(
                                "transform\\s*=\\s*'[^']*'",
                                "transform='" + value + "'");
                    }
                } else {
                    replaced = tag.substring(0, tag.length() - 1)
                            + " transform=\"" + value + "\">";
                    if (tag.endsWith("/>")) {
                        replaced = tag.substring(0, tag.length() - 2)
                                + " transform=\"" + value + "\"/>";
                    }
                }
                if (itemSb == null) {
                    itemSb = new StringBuffer();
                }
                items.appendReplacement(itemSb,
                        Matcher.quoteReplacement(replaced));
            }
            if (itemSb != null) {
                items.appendTail(itemSb);
                text = itemSb.toString();
            }
        }
        Matcher paint = PAINT_ATTR.matcher(text);
        StringBuffer sb = null;
        while (paint.find()) {
            String value = paint.group(1) != null
                    ? paint.group(1) : paint.group(2);
            String remapped = remapPaintValue(value, plan);
            if (remapped == null || remapped.equalsIgnoreCase(value)) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuffer();
            }
            String whole = paint.group();
            int valueStart = whole.indexOf(value);
            String replacement = whole.substring(0, valueStart)
                    + remapped + whole.substring(valueStart + value.length());
            paint.appendReplacement(sb,
                    Matcher.quoteReplacement(replacement));
        }
        String result = text;
        if (sb != null) {
            paint.appendTail(sb);
            result = sb.toString();
        }
        out.write(result.getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * Remappe extruder="n" et key="extruder" value="n" dans
     * model_settings.config. Rend null si rien à changer (copie
     * octet pour octet dans ce cas).
     */
    private static String remapModelSettings(String text, SlotPlan plan) {
        if (text == null || plan.identityEffective) {
            return null;
        }
        String out = replaceExtruder(text, Pattern.compile(
                "(extruder\\s*=\\s*\")(\\d+)(\")",
                Pattern.CASE_INSENSITIVE), plan);
        out = replaceExtruder(out, Pattern.compile(
                "(extruder\\s*=\\s*')(\\d+)(')",
                Pattern.CASE_INSENSITIVE), plan);
        out = replaceExtruder(out, Pattern.compile(
                "(key\\s*=\\s*\"extruder\"\\s+value\\s*=\\s*\")(\\d+)(\")",
                Pattern.CASE_INSENSITIVE), plan);
        out = replaceExtruder(out, Pattern.compile(
                "(key\\s*=\\s*'extruder'\\s+value\\s*=\\s*')(\\d+)(')",
                Pattern.CASE_INSENSITIVE), plan);
        return out.equals(text) ? null : out;
    }

    private static String replaceExtruder(String text, Pattern pattern,
            SlotPlan plan) {
        Matcher m = pattern.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int extruder = Integer.parseInt(m.group(2));
            int mapped = extruder;
            if (extruder >= 1 && extruder <= plan.slotOf.length) {
                mapped = plan.slotOf[extruder - 1] >= 0
                        ? plan.slotOf[extruder - 1] + 1 : 1;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    m.group(1) + mapped + m.group(3)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String patchContentTypes(String text) {
        if (text == null) {
            return text;
        }
        int close = text.toLowerCase(Locale.ROOT).indexOf("</types>");
        if (close < 0) {
            return text;
        }
        return text.substring(0, close)
                + "<Default Extension=\"config\""
                + " ContentType=\"text/plain\"/>"
                + text.substring(close);
    }

    private static void writeEntry(ZipOutputStream zip, String name,
            byte[] bytes, long time) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        if (time > 0) {
            entry.setTime(time);
        }
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    // ------------------------------------------------------------------
    // JSON maison (écriture) + helpers valeurs
    // ------------------------------------------------------------------

    private static String writeJson(Map<String, Object> map) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, map, 0);
        sb.append('\n');
        return sb.toString();
    }

    private static void writeValue(StringBuilder sb, Object value,
            int indent) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append("{\n");
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(",\n");
                }
                first = false;
                indent(sb, indent + 1);
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(": ");
                writeValue(sb, e.getValue(), indent + 1);
            }
            sb.append('\n');
            indent(sb, indent);
            sb.append('}');
        } else if (value instanceof List) {
            List<?> list = (List<?>) value;
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(",\n");
                }
                indent(sb, indent + 1);
                writeValue(sb, list.get(i), indent + 1);
            }
            sb.append('\n');
            indent(sb, indent);
            sb.append(']');
        } else if (value instanceof String) {
            writeString(sb, (String) value);
        } else if (value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Number) {
            sb.append(formatNumber(((Number) value).doubleValue()));
        } else {
            writeString(sb, String.valueOf(value));
        }
    }

    private static void indent(StringBuilder sb, int indent) {
        for (int i = 0; i < indent; i++) {
            sb.append("    ");
        }
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT,
                                "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    private static String formatNumber(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return "0";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
        }
        String s = String.valueOf(value);
        return s;
    }

    private static List<String> stringList(Map<String, Object> settings,
            String key) {
        List<String> out = new ArrayList<>();
        if (settings == null || !settings.containsKey(key)) {
            return out;
        }
        Object value = settings.get(key);
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                out.add(stringValue(item));
            }
        } else if (value != null) {
            out.add(stringValue(value));
        }
        return out;
    }

    private static String scalar(Map<String, Object> settings,
            String key) {
        List<String> values = stringList(settings, key);
        return values.isEmpty() ? "" : values.get(0).trim();
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Number) {
            return formatNumber(((Number) value).doubleValue());
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? "1" : "0";
        }
        return String.valueOf(value).trim();
    }

    private static String at(List<String> list, int index,
            String fallback) {
        if (index < list.size() && !list.get(index).isEmpty()) {
            return list.get(index);
        }
        return fallback;
    }

    private static String normalizeColor(String color) {
        String c = color == null ? "" : color.trim();
        if (c.matches("[0-9a-fA-F]{6}") || c.matches("[0-9a-fA-F]{8}")) {
            return "#" + c;
        }
        return c;
    }

    // ------------------------------------------------------------------
    // Petits helpers texte
    // ------------------------------------------------------------------

    private static String normalizePath(String name) {
        String path = name == null ? "" : name.replace('\\', '/');
        while (path.startsWith("./") || path.startsWith("/")) {
            path = path.substring(path.startsWith("./") ? 2 : 1);
        }
        return path.toLowerCase(Locale.ROOT);
    }

    private static boolean containsIgnoreCase(String text,
            String needle) {
        return text != null && needle != null
                && text.toLowerCase(Locale.ROOT)
                        .contains(needle.toLowerCase(Locale.ROOT));
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\b" + name
                + "\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE)
                .matcher(tag);
        if (m.find()) {
            return m.group(1);
        }
        m = Pattern.compile("\\b" + name + "\\s*=\\s*'([^']*)'",
                Pattern.CASE_INSENSITIVE).matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    private static Double attrNumber(String tag, String name) {
        String value = attr(tag, name);
        if (value == null) {
            return null;
        }
        try {
            return Double.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String fmtMm(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return String.format(I18n.locale(), "%.1f", value);
    }

    private static String join(List<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(separator);
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static String message(Throwable t) {
        if (t instanceof OutOfMemoryError) {
            return tooBigMessage();
        }
        String m = t.getMessage();
        return m == null || m.isEmpty()
                ? t.getClass().getSimpleName() : m;
    }
}
