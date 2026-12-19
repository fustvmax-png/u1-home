package fr.fabrice.multiace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
        int index;
        String color = "";
        String type = "";
        String settingsId = "";
        String nozzleTemp = "";
        String bedTemp = "";
    }

    static final class Summary {
        boolean ok;
        String error = "";
        String sourcePrinter = "";
        String processName = "";
        int plateCount = 1;
        List<Filament> filaments = new ArrayList<>();
        String layerHeight = "";
        String wallLoops = "";
        String infill = "";
        String supports = "";
        String speeds = "";
        boolean hasAuthorProfile;
        boolean alreadyU1;
        boolean hasPaint;
        double boundsWidthMm;
        double boundsDepthMm;
        boolean outOfBed;
        List<String> kept = new ArrayList<>();
        List<String> adapted = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        String summaryText() {
            if (!ok) {
                return "Conversion impossible : "
                        + (error == null || error.isEmpty()
                                ? "fichier illisible." : error);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Imprimante source : ")
                    .append(sourcePrinter.isEmpty()
                            ? "Inconnue" : sourcePrinter);
            if (!processName.isEmpty()) {
                sb.append("\nProfil process : ").append(processName);
            } else if (!hasAuthorProfile) {
                sb.append("\nProfil process : aucun (réglages génériques"
                        + " U1 seront appliqués)");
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
                            .append(" °C, plateau ").append(
                                    f.bedTemp.isEmpty() ? "?" : f.bedTemp)
                            .append(" °C");
                }
            }
            if (!layerHeight.isEmpty()) {
                sb.append("\nCouche : ").append(layerHeight).append(" mm");
            }
            if (!wallLoops.isEmpty()) {
                sb.append("\nParois : ").append(wallLoops);
            }
            if (!infill.isEmpty()) {
                sb.append("\nRemplissage : ").append(infill);
            }
            if (!supports.isEmpty()) {
                sb.append("\nSupports : ").append(supports);
            }
            if (!speeds.isEmpty()) {
                sb.append("\nVitesses : ").append(speeds);
            }
            if (boundsWidthMm > 0 || boundsDepthMm > 0) {
                sb.append("\nDimensions approx. : ")
                        .append(fmtMm(boundsWidthMm)).append(" x ")
                        .append(fmtMm(boundsDepthMm)).append(" mm");
            }
            appendSection(sb, "Gardé", kept);
            appendSection(sb, "Adapté", adapted);
            appendSection(sb, "Avertissements", warnings);
            return sb.toString();
        }

        private static void appendSection(StringBuilder sb, String title,
                List<String> lines) {
            sb.append("\n\n").append(title).append(" :");
            if (lines == null || lines.isEmpty()) {
                sb.append("\n- Aucun");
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

    // ------------------------------------------------------------------
    // Constantes
    // ------------------------------------------------------------------

    private static final double BED_MM = 270.0;
    private static final long MAX_TOTAL_BYTES = 512L * 1024 * 1024;
    private static final int MAX_SCAN_BYTES = 32 * 1024 * 1024;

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

    // ------------------------------------------------------------------
    // API
    // ------------------------------------------------------------------

    static Summary analyze(byte[] data) {
        try {
            Parsed parsed = parse(data);
            if (parsed.error != null) {
                return failedSummary(parsed.error);
            }
            return buildSummary(parsed, null, null);
        } catch (Throwable t) {
            return failedSummary("Fichier 3MF illisible : " + message(t));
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
        Result result = new Result();
        try {
            Parsed parsed = parse(data);
            if (parsed.error != null) {
                result.error = parsed.error;
                result.summary = failedSummary(parsed.error);
                return result;
            }
            int count = parsed.filaments.size();
            String mappingError = validateMapping(filamentToHead, count);
            if (mappingError != null) {
                result.error = mappingError;
                result.summary = buildSummary(parsed, null, null);
                return result;
            }
            SlotPlan plan = plan(filamentToHead, count);
            List<Filament> finalFilaments = finalFilaments(parsed, plan);

            List<String> removedKeys = new ArrayList<>();
            Map<String, Object> settings = transformSettings(parsed, plan,
                    finalFilaments, removedKeys);
            String settingsJson = writeJson(settings);
            String modelSettings = remapModelSettings(
                    parsed.modelSettingsText, plan);

            boolean needContentTypesPatch = parsed.settingsEntryName == null
                    && parsed.contentTypesName != null
                    && !containsIgnoreCase(parsed.contentTypesText,
                            "Extension=\"config\"");

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ZipOutputStream zip = new ZipOutputStream(out);
            boolean settingsWritten = false;
            for (Entry entry : parsed.entries.values()) {
                String norm = normalizePath(entry.name);
                if (isRemovedEntry(norm)) {
                    continue;
                }
                byte[] bytes = entry.bytes;
                if (entry.name.equals(parsed.settingsEntryName)) {
                    bytes = settingsJson.getBytes(StandardCharsets.UTF_8);
                    settingsWritten = true;
                } else if (entry.name.equals(parsed.modelSettingsName)
                        && modelSettings != null) {
                    bytes = modelSettings.getBytes(StandardCharsets.UTF_8);
                } else if (needContentTypesPatch
                        && entry.name.equals(parsed.contentTypesName)) {
                    bytes = patchContentTypes(parsed.contentTypesText)
                            .getBytes(StandardCharsets.UTF_8);
                }
                writeEntry(zip, entry.name, bytes, entry.time);
            }
            if (!settingsWritten) {
                writeEntry(zip, "Metadata/project_settings.config",
                        settingsJson.getBytes(StandardCharsets.UTF_8), 0);
            }
            zip.close();

            result.ok = true;
            result.data = out.toByteArray();
            result.removedKeys = removedKeys;
            result.summary = buildSummary(parsed, filamentToHead,
                    removedKeys);
            return result;
        } catch (Throwable t) {
            result.ok = false;
            result.error = "Conversion impossible : " + message(t);
            result.data = null;
            if (result.summary == null) {
                result.summary = failedSummary(result.error);
            }
            return result;
        }
    }

    // ------------------------------------------------------------------
    // Lecture du 3MF
    // ------------------------------------------------------------------

    private static final class Entry {
        String name;
        byte[] bytes;
        long time;
    }

    private static final class Parsed {
        String error;
        LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
        Map<String, Object> settings; // null si absent/illisible
        String settingsEntryName;
        boolean settingsUnreadable;
        String modelSettingsName;
        String modelSettingsText;
        String sliceInfoText;
        String contentTypesName;
        String contentTypesText;
        List<Filament> filaments = new ArrayList<>();
        boolean hasPaint;
        boolean boundsApprox;
        boolean hasVertices;
        double minX;
        double maxX;
        double minY;
        double maxY;
    }

    private static Parsed parse(byte[] data) {
        Parsed parsed = new Parsed();
        if (data == null || data.length == 0) {
            parsed.error = "Fichier vide.";
            return parsed;
        }
        try {
            ZipInputStream zip = new ZipInputStream(
                    new ByteArrayInputStream(data));
            long total = 0;
            ZipEntry ze;
            byte[] buffer = new byte[65536];
            while ((ze = zip.getNextEntry()) != null) {
                if (ze.isDirectory()) {
                    continue;
                }
                ByteArrayOutputStream entryOut = new ByteArrayOutputStream();
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    total += read;
                    if (total > MAX_TOTAL_BYTES) {
                        parsed.error = "Fichier 3MF trop gros"
                                + " (plus de 512 Mo décompressé).";
                        return parsed;
                    }
                    entryOut.write(buffer, 0, read);
                }
                Entry entry = new Entry();
                entry.name = ze.getName();
                entry.bytes = entryOut.toByteArray();
                entry.time = ze.getTime();
                parsed.entries.put(entry.name, entry);
            }
            zip.close();
        } catch (IOException | RuntimeException e) {
            parsed.error = "Archive 3MF invalide ou corrompue ("
                    + message(e) + ").";
            return parsed;
        }
        if (parsed.entries.isEmpty()) {
            parsed.error = "Archive 3MF invalide ou corrompue"
                    + " (aucun fichier dedans).";
            return parsed;
        }
        boolean hasModel = false;
        for (Entry entry : parsed.entries.values()) {
            String norm = normalizePath(entry.name);
            if (norm.endsWith(".model")) {
                hasModel = true;
            }
            if (norm.equals("metadata/project_settings.config")) {
                parsed.settingsEntryName = entry.name;
                try {
                    Object json = MiniJson.parse(new String(entry.bytes,
                            StandardCharsets.UTF_8));
                    if (json instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> map = (Map<String, Object>) json;
                        parsed.settings = map;
                    } else {
                        parsed.settingsUnreadable = true;
                    }
                } catch (RuntimeException e) {
                    parsed.settingsUnreadable = true;
                }
            } else if (norm.equals("metadata/model_settings.config")) {
                parsed.modelSettingsName = entry.name;
                parsed.modelSettingsText = textOf(entry);
            } else if (norm.equals("metadata/slice_info.config")) {
                parsed.sliceInfoText = textOf(entry);
            } else if (norm.equals("[content_types].xml")) {
                parsed.contentTypesName = entry.name;
                parsed.contentTypesText = textOf(entry);
            }
        }
        if (!hasModel) {
            parsed.error = "Ce fichier ne ressemble pas à un 3MF"
                    + " (aucun modèle 3D trouvé).";
            return parsed;
        }
        parsed.filaments = extractFilaments(parsed.settings);
        scanGeometry(parsed);
        return parsed;
    }

    private static String textOf(Entry entry) {
        int len = Math.min(entry.bytes.length, MAX_SCAN_BYTES);
        return new String(entry.bytes, 0, len, StandardCharsets.UTF_8);
    }

    private static List<Filament> extractFilaments(
            Map<String, Object> settings) {
        List<String> colors = stringList(settings, "filament_colour");
        if (colors.isEmpty()) {
            colors = stringList(settings, "extruder_colour");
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

    /** Bornes approximatives + détection peinture. */
    private static void scanGeometry(Parsed parsed) {
        double rawMinX = Double.POSITIVE_INFINITY;
        double rawMaxX = Double.NEGATIVE_INFINITY;
        double rawMinY = Double.POSITIVE_INFINITY;
        double rawMaxY = Double.NEGATIVE_INFINITY;
        List<double[]> translations = new ArrayList<>();
        boolean complex = false;
        boolean truncated = false;

        for (Entry entry : parsed.entries.values()) {
            String norm = normalizePath(entry.name);
            if (!norm.endsWith(".model")) {
                continue;
            }
            if (containsAsciiIgnoreCase(entry.bytes, "paint_color")
                    || containsAsciiIgnoreCase(entry.bytes,
                            "mmu_segmentation")
                    || containsAsciiIgnoreCase(entry.bytes,
                            "paint_supports")) {
                parsed.hasPaint = true;
            }
            if (entry.bytes.length > MAX_SCAN_BYTES) {
                truncated = true;
            }
            String text = textOf(entry);
            if (norm.startsWith("3d/")) {
                Matcher vm = VERTEX.matcher(text);
                while (vm.find()) {
                    String tag = vm.group();
                    Double x = attrNumber(tag, "x");
                    Double y = attrNumber(tag, "y");
                    if (x == null || y == null) {
                        continue;
                    }
                    rawMinX = Math.min(rawMinX, x);
                    rawMaxX = Math.max(rawMaxX, x);
                    rawMinY = Math.min(rawMinY, y);
                    rawMaxY = Math.max(rawMaxY, y);
                }
            }
            boolean mainModel = norm.equals("3d/3dmodel.model")
                    || (norm.startsWith("3d/")
                            && norm.indexOf('/', 3) < 0);
            if (mainModel) {
                Matcher im = ITEM.matcher(text);
                while (im.find()) {
                    String transform = attr(im.group(), "transform");
                    if (transform == null) {
                        translations.add(new double[] {0, 0});
                        continue;
                    }
                    String[] parts = transform.trim().split("\\s+");
                    if (parts.length != 12) {
                        complex = true;
                        translations.add(new double[] {0, 0});
                        continue;
                    }
                    try {
                        double[] m = new double[12];
                        for (int i = 0; i < 12; i++) {
                            m[i] = Double.parseDouble(parts[i]);
                        }
                        // Rotation/échelle non identité : on applique
                        // quand même la translation, en le signalant.
                        double[] identity = {1, 0, 0, 0, 1, 0, 0, 0, 1};
                        for (int i = 0; i < 9; i++) {
                            if (Math.abs(m[i] - identity[i]) > 1e-4) {
                                complex = true;
                            }
                        }
                        translations.add(new double[] {m[9], m[10]});
                    } catch (NumberFormatException e) {
                        complex = true;
                        translations.add(new double[] {0, 0});
                    }
                }
            }
        }
        if (parsed.modelSettingsText != null
                && (containsIgnoreCase(parsed.modelSettingsText,
                        "paint_color")
                        || containsIgnoreCase(parsed.modelSettingsText,
                                "mmu_segmentation"))) {
            parsed.hasPaint = true;
        }
        if (rawMinX == Double.POSITIVE_INFINITY) {
            return;
        }
        parsed.hasVertices = true;
        if (translations.isEmpty()) {
            translations.add(new double[] {0, 0});
        }
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (double[] t : translations) {
            minX = Math.min(minX, rawMinX + t[0]);
            maxX = Math.max(maxX, rawMaxX + t[0]);
            minY = Math.min(minY, rawMinY + t[1]);
            maxY = Math.max(maxY, rawMaxY + t[1]);
        }
        parsed.minX = minX;
        parsed.maxX = maxX;
        parsed.minY = minY;
        parsed.maxY = maxY;
        parsed.boundsApprox = complex || truncated
                || translations.size() > 1;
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
        Summary summary = new Summary();
        summary.ok = true;
        Map<String, Object> settings = parsed.settings;
        summary.hasAuthorProfile = settings != null;
        summary.filaments = parsed.filaments;
        summary.hasPaint = parsed.hasPaint;

        String printerModel = scalar(settings, "printer_model");
        String printerSettingsId = scalar(settings, "printer_settings_id");
        summary.sourcePrinter = !printerModel.isEmpty() ? printerModel
                : printerSettingsId;
        summary.processName = scalar(settings, "print_settings_id");
        summary.alreadyU1 = containsIgnoreCase(printerModel,
                "Snapmaker U1")
                || (printerModel.isEmpty() && containsIgnoreCase(
                        printerSettingsId, "Snapmaker U1"));
        summary.plateCount = plateCount(parsed);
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
        SlotPlan plan = filamentToHead == null
                ? plan(null, count) : plan(filamentToHead, count);
        boolean remapped = filamentToHead != null
                && (!plan.identityEffective
                        || !isIdentityMapping(filamentToHead));

        // Gardé
        int modelFiles = 0;
        for (Entry entry : parsed.entries.values()) {
            if (normalizePath(entry.name).endsWith(".model")) {
                modelFiles++;
            }
        }
        summary.kept.add("Géométrie et plaques inchangées ("
                + modelFiles + " fichier(s) 3D)");
        if (parsed.hasPaint) {
            summary.kept.add("Peinture multi-couleurs conservée");
        }
        if (summary.hasAuthorProfile) {
            summary.kept.add("Réglages de l'auteur conservés (couche,"
                    + " parois, remplissage, supports, vitesses)");
        }
        if (parsed.modelSettingsText != null) {
            summary.kept.add("Réglages par pièce conservés"
                    + " (model_settings.config)");
        }
        summary.kept.add("Couleurs, types et températures des filaments"
                + " conservés");

        // Adapté
        if (summary.alreadyU1) {
            summary.adapted.add("Imprimante déjà Snapmaker U1 : profil"
                    + " conservé, nettoyage du G-code embarqué");
        } else {
            summary.adapted.add("Imprimante -> Snapmaker U1,"
                    + " plateau 270 x 270 mm");
        }
        if (summary.hasAuthorProfile && !summary.processName.isEmpty()
                && !summary.processName.endsWith("@Snapmaker U1")) {
            summary.adapted.add("Profil process renommé « "
                    + summary.processName + " @Snapmaker U1 »");
        }
        if (!summary.hasAuthorProfile) {
            summary.adapted.add("Profil générique U1 créé (couche"
                    + " 0,20 mm, 2 parois, remplissage 15 %)");
        } else {
            summary.adapted.add("Profils filament -> Generic <type>"
                    + " @Snapmaker U1");
        }
        if (plan.finalCount > 1) {
            summary.adapted.add("Tour de purge (prime tower) activée"
                    + " pour le multi-couleurs");
        }
        for (Entry entry : parsed.entries.values()) {
            String norm = normalizePath(entry.name);
            if (isRemovedEntry(norm)) {
                summary.adapted.add("Retiré : " + entry.name
                        + " (" + removedEntryReason(norm) + ")");
            }
        }
        List<String> removedKeys = actualRemovedKeys != null
                ? actualRemovedKeys : previewRemovedKeys(settings);
        if (!removedKeys.isEmpty()) {
            summary.adapted.add("G-code machine et réglages Bambu/AMS"
                    + " retirés : " + join(removedKeys, ", "));
        }
        if (filamentToHead != null && plan.finalCount != count) {
            summary.adapted.add("Filaments réduits de " + count + " à "
                    + plan.finalCount + " : " + mappingText(plan));
        } else if (remapped) {
            summary.adapted.add("Filaments remappés : "
                    + mappingText(plan));
        }
        if (remapped && parsed.modelSettingsText != null) {
            summary.adapted.add("Extrudeurs des pièces remappés dans"
                    + " model_settings.config");
        }

        // Avertissements
        if (!summary.hasAuthorProfile) {
            summary.warnings.add(parsed.settingsUnreadable
                    ? "Profil auteur illisible dans le fichier :"
                            + " réglages génériques U1 appliqués"
                            + " (couche 0,20 mm), à vérifier dans"
                            + " le slicer."
                    : "Aucun profil auteur dans le fichier : réglages"
                            + " génériques U1 appliqués (couche"
                            + " 0,20 mm), à vérifier dans le slicer.");
        }
        if (summary.alreadyU1) {
            summary.warnings.add("Ce fichier est déjà pour Snapmaker"
                    + " U1 : conversion quand même sûre (retrait du"
                    + " G-code embarqué).");
        }
        if (summary.hasAuthorProfile
                && summary.sourcePrinter.isEmpty()) {
            summary.warnings.add("Imprimante source inconnue dans le"
                    + " profil auteur.");
        }
        if (count > 4) {
            summary.warnings.add("Plus de 4 filaments (" + count
                    + ") : le tranchage sur téléphone est limité à"
                    + " 4 couleurs, choisissez une réduction vers"
                    + " les 4 têtes.");
        }
        if (summary.outOfBed) {
            summary.warnings.add("La pièce dépasse le plateau"
                    + " 270 x 270 mm de la U1 (approx. "
                    + fmtMm(summary.boundsWidthMm) + " x "
                    + fmtMm(summary.boundsDepthMm)
                    + " mm) : la replacer ou la réduire dans le"
                    + " slicer"
                    + (summary.plateCount > 1
                            ? " (plusieurs plaques : décalage normal"
                                    + " possible)" : "")
                    + ".");
        } else if (parsed.boundsApprox && parsed.hasVertices) {
            summary.warnings.add("Dimensions approximatives"
                    + " (transformation complexe ou plusieurs"
                    + " pièces/plaques) : vérifier le placement sur"
                    + " le plateau 270 x 270 mm dans le slicer.");
        }
        if (parsed.hasPaint && remapped) {
            summary.warnings.add("Peinture présente et filaments"
                    + " remappés : vérifier les couleurs peintes"
                    + " dans le slicer.");
        }
        return summary;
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
            return "Non";
        }
        String type = scalar(settings, "support_type");
        return type.isEmpty() ? "Oui" : "Oui (" + type + ")";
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
    }

    private static String validateMapping(int[] mapping, int count) {
        if (mapping == null) {
            return null;
        }
        if (mapping.length != count) {
            return "Mapping invalide : " + mapping.length
                    + " valeur(s) pour " + count + " filament(s).";
        }
        for (int head : mapping) {
            if (head < 0 || head > 3) {
                return "Mapping invalide : tête " + head
                        + " hors de 0..3.";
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

    private static SlotPlan plan(int[] mapping, int count) {
        SlotPlan plan = new SlotPlan();
        plan.slotOf = new int[count];
        if (mapping == null) {
            plan.finalCount = count;
            plan.representative = new int[count];
            for (int i = 0; i < count; i++) {
                plan.slotOf[i] = i;
                plan.representative[i] = i;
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
                // Fusion : slots dans l'ordre de première apparition
                // des têtes cibles, représentant = premier filament.
                int[] slotOfHead = {-1, -1, -1, -1};
                List<Integer> reps = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    int head = mapping[i];
                    if (slotOfHead[head] < 0) {
                        slotOfHead[head] = reps.size();
                        reps.add(i);
                    }
                    plan.slotOf[i] = slotOfHead[head];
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
                    plan.slotOf[i] = mapping[i];
                    plan.representative[mapping[i]] = i;
                }
            }
        }
        plan.identityEffective = plan.finalCount == count;
        if (plan.identityEffective) {
            for (int i = 0; i < count; i++) {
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
            if (rep >= 0) {
                Filament source = parsed.filaments.get(rep);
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

    private static String mappingText(SlotPlan plan) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < plan.slotOf.length; i++) {
            if (plan.slotOf[i] != i) {
                parts.add("filament " + (i + 1) + " -> tête "
                        + (plan.slotOf[i] + 1));
            }
        }
        return parts.isEmpty() ? "ordre conservé" : join(parts, ", ");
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
        int sourceCount = parsed.filaments.size();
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
            return "G-code embarqué pour l'imprimante source";
        }
        if (normPath.endsWith("slice_info.config")) {
            return "résultat de tranchage source";
        }
        if (normPath.endsWith("filament_sequence.json")) {
            return "séquence filament source";
        }
        return "G-code personnalisé par couche source";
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
                mapped = plan.slotOf[extruder - 1] + 1;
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
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        return path.toLowerCase(Locale.ROOT);
    }

    private static boolean containsIgnoreCase(String text,
            String needle) {
        return text != null && needle != null
                && text.toLowerCase(Locale.ROOT)
                        .contains(needle.toLowerCase(Locale.ROOT));
    }

    private static boolean containsAsciiIgnoreCase(byte[] bytes,
            String needle) {
        int n = needle.length();
        if (bytes.length < n) {
            return false;
        }
        for (int i = 0; i <= bytes.length - n; i++) {
            boolean match = true;
            for (int j = 0; j < n; j++) {
                char a = (char) (bytes[i + j] & 0xFF);
                char b = needle.charAt(j);
                if (Character.toLowerCase(a)
                        != Character.toLowerCase(b)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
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
        return String.format(Locale.FRANCE, "%.1f", value);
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
        String m = t.getMessage();
        return m == null || m.isEmpty()
                ? t.getClass().getSimpleName() : m;
    }
}
