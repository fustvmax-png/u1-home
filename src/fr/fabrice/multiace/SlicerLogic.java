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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Preparation du fichier a trancher par le moteur Snapmaker Orca
 * embarque (v9.0), pur Java testable hors ligne.
 *
 * Le moteur natif n'applique le profil embarque dans le 3MF que si le
 * fichier porte le marqueur snapmaker_authored_profile (ou un
 * machine_start_gcode Klipper PRINT_START). On prepare donc, juste
 * avant le tranchage, une copie « embed » du fichier converti :
 * reglages auteur/process gardes, profil imprimante U1 superpose
 * (assets/orca_profiles, projet Your One Slicer, AGPL-3.0), valeurs
 * de refroidissement/debit sures U1, reglages choisis dans l'ecran
 * Trancher, marqueur et nombre d'extrudeurs. Le fichier de la
 * bibliotheque n'est jamais modifie.
 */
final class SlicerLogic {

    private SlicerLogic() {
    }

    // Tranchage gros modeles (v10.1) : l'ancienne limite de
    // 2 millions de triangles refusait des modeles MakerWorld
    // legitimes (3,9 M chez Fabrice). Le moteur natif arm64
    // encaisse plus, mais lentement et avec beaucoup de RAM :
    // on accepte jusqu'a 6 M, avec avertissement au-dela de 2 M
    // et controle de la memoire libre avant de lancer. Aucune
    // simplification du maillage : elle degraderait la peinture
    // multicolore, on tranche le modele tel quel.
    static final int HEAVY_TRIANGLES = 2000000;
    static final int MAX_TRIANGLES = 6000000;
    static final long MIN_FREE_BYTES_HEAVY = 600L * 1024 * 1024;

    /** "" si on peut trancher, sinon message francais clair. */
    static String triangleRefusal(int triangles, long freeBytes) {
        if (triangles > MAX_TRIANGLES) {
            return I18n.t("Modèle trop lourd pour le téléphone (") + triangles
                    + " triangles, limite " + MAX_TRIANGLES + "). "
                    + I18n.t("Essaie le slicer externe, un ordinateur, ou ")
                    + I18n.t("une version allégée du modèle.");
        }
        if (triangles > HEAVY_TRIANGLES && freeBytes > 0
                && freeBytes < MIN_FREE_BYTES_HEAVY) {
            return I18n.t("Modèle lourd (") + triangles + I18n.t(" triangles) et ")
                    + I18n.t("mémoire du téléphone presque pleine. Ferme ")
                    + I18n.t("les autres applications, puis réessaie.");
        }
        return "";
    }

    static boolean isHeavy(int triangles) {
        return triangles > HEAVY_TRIANGLES;
    }

    static String heavyWarning(int triangles) {
        return I18n.t("Modèle lourd (") + triangles + " triangles) : "
                + "tranchage long, garde l'application ouverte. "
                + I18n.t("Tu peux annuler avec le bouton ci-dessous.");
    }

    /** Reglages choisis dans l'ecran Trancher ; -1/0 = garder l'auteur. */
    static final class Overrides {
        float layerHeight;      // 0 = auteur
        int infillPercent = -1; // -1 = auteur
        int wallLoops = -1;     // -1 = auteur
        int supports = -1;      // -1 = auteur, 0 = non, 1 = oui
        boolean fast;           // mode rapide choisi par l'utilisateur
    }

    static final class EmbedResult {
        boolean ok;
        String error = "";
        byte[] data;
        Map<String, Object> config = new LinkedHashMap<>();
        int extruderCount = 1;
        int fastObjectSupportChanges = 0;
        boolean fastObjectSettingsSkipped = false;
    }

    /** Cles de refroidissement/debit forcees aux valeurs sures U1. */
    private static final String[] FILAMENT_SAFETY_KEYS = {
            "filament_flow_ratio", "filament_max_volumetric_speed",
            "fan_min_speed", "fan_max_speed", "overhang_fan_speed",
            "additional_cooling_fan_speed", "fan_cooling_layer_time",
            "reduce_fan_stop_start_freq", "close_fan_the_first_x_layers",
            "full_fan_speed_layer", "slow_down_layer_time",
            "slow_down_min_speed", "enable_pressure_advance",
            "pressure_advance"
    };

    private static final Set<String> REMOVED_KEYS = new HashSet<>(
            Arrays.asList("inherits", "inherits_group", "time_lapse_gcode",
                    "wrapping_detection_gcode"));

    /** Listes qui ne sont pas par filament : ne pas les rallonger. */
    private static final Set<String> NON_FILAMENT_LISTS = new HashSet<>(
            Arrays.asList("printable_area", "bed_exclude_area",
                    "print_compatible_printers", "compatible_printers",
                    "flush_volumes_matrix", "flush_volumes_vector",
                    "wipe_tower_x", "wipe_tower_y"));

    /** Cles par extrudeur virtuel (profil U1 : listes de 4). */
    private static final Set<String> PER_EXTRUDER_KEYS = new HashSet<>(
            Arrays.asList("deretraction_speed", "extruder_colour",
                    "extruder_offset", "long_retractions_when_cut",
                    "max_layer_height", "min_layer_height",
                    "nozzle_diameter", "retraction_distances_when_cut",
                    "retraction_length", "retraction_minimum_travel",
                    "retraction_speed", "travel_slope", "wipe",
                    "wipe_distance", "z_hop", "z_hop_types",
                    "default_filament_profile"));

    /**
     * Prepare la copie embed. printer/process/filament : JSON des
     * assets orca_profiles. extruderCount 1..16 (virtuel MultiACE).
     */
    private interface StreamOpener {
        InputStream open() throws IOException;
    }

    static EmbedResult embed(final byte[] source, String printerJson,
            String processJson, String filamentJson, Overrides overrides,
            int extruderCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        EmbedResult result = embedInternal(new StreamOpener() {
            @Override public InputStream open() {
                return new ByteArrayInputStream(
                        source == null ? new byte[0] : source);
            }
        }, out, printerJson, processJson, filamentJson, overrides,
                extruderCount);
        if (result.ok) {
            result.data = out.toByteArray();
        }
        return result;
    }

    /**
     * Préparation fichier -> fichier en flux : la géométrie traverse
     * par tampons, seule la config (plafonnée) est en mémoire.
     */
    static EmbedResult embedFile(final File source, File destination,
            String printerJson, String processJson, String filamentJson,
            Overrides overrides, int extruderCount) {
        EmbedResult result;
        try {
            OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(destination));
            try {
                result = embedInternal(new StreamOpener() {
                    @Override public InputStream open() throws IOException {
                        return new BufferedInputStream(
                                new FileInputStream(source));
                    }
                }, out, printerJson, processJson, filamentJson, overrides,
                        extruderCount);
            } finally {
                out.close();
            }
        } catch (OutOfMemoryError e) {
            result = new EmbedResult();
            result.error = tooBigMessage();
        } catch (Throwable t) {
            result = new EmbedResult();
            result.error = I18n.t("Préparation du tranchage impossible : ")
                    + message(t);
        }
        if (!result.ok && destination != null) {
            destination.delete();
        }
        result.data = null;
        return result;
    }

    private static String tooBigMessage() {
        return I18n.t("Ce modèle est trop gros pour la mémoire du téléphone. ")
                + I18n.t("Essaie une version allégée du modèle, ou tranche-le ")
                + I18n.t("sur un ordinateur.");
    }

    private static String message(Throwable t) {
        if (t instanceof OutOfMemoryError) {
            return tooBigMessage();
        }
        return t.getMessage() == null
                ? t.getClass().getSimpleName() : t.getMessage();
    }


    private static final int MAX_MODEL_SETTINGS_BYTES =
            16 * 1024 * 1024;
    private static final Pattern FAST_SUPPORT_METADATA =
            Pattern.compile("(?i)(<metadata\\b[^>]*\\bkey\\s*=\\s*"
                    + "([\"'])(support_type|support_style|"
                    + "wall_generator|sparse_infill_pattern|"
                    + "fuzzy_skin|ironing_type|adaptive_layer_height|"
                    + "resolution|enable_arc_fitting|detect_thin_wall|"
                    + "precise_outer_wall|detect_overhang_wall|"
                    + "top_surface_pattern|bottom_surface_pattern|"
                    + "gap_fill_target)\\2[^>]*"
                    + "\\bvalue\\s*=\\s*([\"']))([^\"']*)(\\4)");
    private static final Pattern FAST_SUPPORT_ATTRIBUTE =
            Pattern.compile("(?i)(\\b(support_type|support_style|"
                    + "wall_generator|sparse_infill_pattern|"
                    + "fuzzy_skin|ironing_type|adaptive_layer_height|"
                    + "resolution|enable_arc_fitting|detect_thin_wall|"
                    + "precise_outer_wall|detect_overhang_wall|"
                    + "top_surface_pattern|bottom_surface_pattern|"
                    + "gap_fill_target)"
                    + "\\s*=\\s*([\"']))([^\"']*)(\\3)");

    private static final class FastModelSettings {
        String text;
        int changes;
    }

    /**
     * Mode rapide, copie temporaire seulement : certains fichiers
     * imposent des supports arbre/organiques par objet ou partie
     * dans model_settings.config, ce qui contournait le reglage
     * global et rendait le mode rapide sans effet. On ne touche
     * ni a la geometrie, ni aux noms/extrudeurs/couleurs, ni au
     * fichier source de la bibliotheque.
     */
    static FastModelSettings fastModelSettings(String text) {
        FastModelSettings result = new FastModelSettings();
        result.text = text;
        if (text == null || text.isEmpty()) {
            return result;
        }
        Matcher metadata = FAST_SUPPORT_METADATA.matcher(text);
        StringBuffer out = new StringBuffer();
        while (metadata.find()) {
            String replacement = fastSupportValue(
                    metadata.group(3), metadata.group(5));
            if (replacement != null) {
                result.changes++;
                metadata.appendReplacement(out,
                        Matcher.quoteReplacement(metadata.group(1)
                                + replacement + metadata.group(6)));
            } else {
                metadata.appendReplacement(out,
                        Matcher.quoteReplacement(metadata.group()));
            }
        }
        metadata.appendTail(out);
        String intermediate = out.toString();
        Matcher attribute = FAST_SUPPORT_ATTRIBUTE.matcher(intermediate);
        out = new StringBuffer();
        while (attribute.find()) {
            String replacement = fastSupportValue(
                    attribute.group(2), attribute.group(4));
            if (replacement != null) {
                result.changes++;
                attribute.appendReplacement(out,
                        Matcher.quoteReplacement(attribute.group(1)
                                + replacement + attribute.group(5)));
            } else {
                attribute.appendReplacement(out,
                        Matcher.quoteReplacement(attribute.group()));
            }
        }
        attribute.appendTail(out);
        result.text = out.toString();
        return result;
    }

    private static String fastSupportValue(String key, String value) {
        String normalized = value == null ? ""
                : value.trim().toLowerCase(Locale.ROOT);
        String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if ("support_type".equals(k)
                && normalized.startsWith("tree")) {
            return "normal(auto)";
        }
        if ("support_style".equals(k)
                && (normalized.startsWith("tree")
                        || "organic".equals(normalized))) {
            return "snug";
        }
        if ("wall_generator".equals(k)
                && !"classic".equals(normalized)) {
            return "classic";
        }
        if ("sparse_infill_pattern".equals(k)
                && !("grid".equals(normalized)
                        || "rectilinear".equals(normalized)
                        || "line".equals(normalized)
                        || "lightning".equals(normalized))) {
            return "grid";
        }
        if ("fuzzy_skin".equals(k)
                && !"none".equals(normalized)) {
            return "none";
        }
        if ("ironing_type".equals(k)
                && !"no ironing".equals(normalized)) {
            return "no ironing";
        }
        if (("adaptive_layer_height".equals(k)
                || "enable_arc_fitting".equals(k)
                || "detect_thin_wall".equals(k)
                || "precise_outer_wall".equals(k)
                || "detect_overhang_wall".equals(k))
                && !("0".equals(normalized)
                        || "false".equals(normalized))) {
            return "0";
        }
        if ("resolution".equals(k)) {
            try {
                if (Double.parseDouble(normalized) < 0.05) {
                    return "0.05";
                }
            } catch (Exception ignored) {
                return "0.05";
            }
            return null;
        }
        if (("top_surface_pattern".equals(k)
                || "bottom_surface_pattern".equals(k))
                && !("monotonicline".equals(normalized)
                        || "monotonic".equals(normalized)
                        || "rectilinear".equals(normalized))) {
            return "monotonicline";
        }
        if ("gap_fill_target".equals(k)
                && !"nowhere".equals(normalized)) {
            return "nowhere";
        }
        return null;
    }

    static boolean fastInfillPattern(String pattern) {
        String normalized = pattern == null ? ""
                : pattern.trim().toLowerCase(Locale.ROOT);
        return "grid".equals(normalized)
                || "rectilinear".equals(normalized)
                || "line".equals(normalized)
                || "lightning".equals(normalized);
    }

    private static EmbedResult embedInternal(StreamOpener opener,
            OutputStream outStream, String printerJson,
            String processJson, String filamentJson, Overrides overrides,
            int extruderCount) {
        EmbedResult result = new EmbedResult();
        try {
            int count = Math.max(1, Math.min(
                    MultiColorLogic.MAX_VIRTUAL, extruderCount));
            result.extruderCount = count;
            Map<String, Object> printer = jsonMap(printerJson);
            Map<String, Object> process = jsonMap(processJson);
            Map<String, Object> filament = jsonMap(filamentJson);

            // Première passe en flux : seule la config auteur
            // (plafonnée à 8 Mo) est gardée, la géométrie est lue
            // et jetée par tampons.
            String settingsName = null;
            byte[] settingsBytes = null;
            int entryCount = 0;
            ZipInputStream zip = new ZipInputStream(opener.open());
            try {
                ZipEntry entry;
                byte[] buffer = new byte[256 * 1024];
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    entryCount++;
                    String name = entry.getName();
                    String norm = name.replace('\\', '/')
                            .toLowerCase(Locale.ROOT);
                    boolean isSettings = norm.endsWith(
                            "project_settings.config");
                    ByteArrayOutputStream captured = isSettings
                            ? new ByteArrayOutputStream() : null;
                    boolean overflow = false;
                    int read;
                    while ((read = zip.read(buffer)) > 0) {
                        if (captured != null && !overflow) {
                            if (captured.size() + read
                                    > 8 * 1024 * 1024) {
                                overflow = true;
                                captured = null;
                            } else {
                                captured.write(buffer, 0, read);
                            }
                        }
                    }
                    if (isSettings) {
                        settingsName = name;
                        settingsBytes = captured == null ? null
                                : captured.toByteArray();
                    }
                }
            } finally {
                zip.close();
            }
            if (entryCount == 0) {
                result.error = I18n.t("Fichier 3MF illisible (archive vide).");
                return result;
            }

            Map<String, Object> sourceSettings = null;
            if (settingsBytes != null) {
                try {
                    sourceSettings = jsonMap(new String(settingsBytes,
                            StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                    sourceSettings = null;
                }
            }

            Map<String, Object> config = new LinkedHashMap<>();
            if (sourceSettings != null && !sourceSettings.isEmpty()) {
                // Profil auteur : garder process/filaments, superposer la
                // machine U1 et les valeurs sures de refroidissement.
                config.putAll(deepCopy(sourceSettings));
                config.putAll(deepCopy(printer));
                for (String key : FILAMENT_SAFETY_KEYS) {
                    if (filament.containsKey(key)) {
                        config.put(key, deepCopyValue(filament.get(key)));
                    }
                }
                // Les couleurs/types/temperatures auteur reviennent apres
                // l'overlay machine (le profil imprimante ne les porte pas,
                // mais on reste explicite).
                for (String key : new String[] {"filament_colour",
                        "filament_type", "filament_settings_id",
                        "nozzle_temperature",
                        "nozzle_temperature_initial_layer",
                        "hot_plate_temp", "hot_plate_temp_initial_layer",
                        "textured_plate_temp", "cool_plate_temp"}) {
                    if (sourceSettings.containsKey(key)) {
                        config.put(key,
                                deepCopyValue(sourceSettings.get(key)));
                    }
                }
            } else {
                config.putAll(deepCopy(printer));
                config.putAll(deepCopy(process));
                config.putAll(deepCopy(filament));
            }

            if (overrides != null) {
                if (overrides.layerHeight > 0) {
                    config.put("layer_height",
                            formatNumber(overrides.layerHeight));
                    config.put("initial_layer_print_height",
                            formatNumber(Math.max(overrides.layerHeight,
                                    0.2f)));
                }
                if (overrides.infillPercent >= 0) {
                    config.put("sparse_infill_density",
                            overrides.infillPercent + "%");
                }
                if (overrides.wallLoops > 0) {
                    config.put("wall_loops",
                            String.valueOf(overrides.wallLoops));
                }
                if (overrides.supports >= 0) {
                    config.put("enable_support",
                            overrides.supports == 1 ? "1" : "0");
                    if (overrides.supports == 1
                            && !config.containsKey("support_type")) {
                        config.put("support_type", "tree(auto)");
                    }
                }
            }

            // Preuve desktop 19/12 : sans curr_bed_type, repli Cool
            // Plate (plateau 35 degres) malgre hot_plate_temp=60.
            if (!config.containsKey("curr_bed_type")) {
                config.put("curr_bed_type", "Textured PEI Plate");
            }
            // Couleurs auteur aussi sur les extrudeurs (sinon jaune
            // par defaut du profil imprimante).
            if (config.get("filament_colour") instanceof List) {
                config.put("extruder_colour",
                        deepCopyValue(config.get("filament_colour")));
            }

            for (String key : REMOVED_KEYS) {
                config.remove(key);
            }
            // G-code Bambu residuel : jamais dans le fichier a trancher.
            for (String key : new ArrayList<>(config.keySet())) {
                String lower = key.toLowerCase(Locale.ROOT);
                if (lower.contains("ams") || lower.contains("bambu")) {
                    config.remove(key);
                }
            }
            Object filamentStart = config.get("filament_start_gcode");
            if (filamentStart instanceof List) {
                for (Object item : (List<?>) filamentStart) {
                    String text = String.valueOf(item);
                    if (text.contains("M142")
                            || text.contains("air_filtration")) {
                        config.remove("filament_start_gcode");
                        break;
                    }
                }
            }

            config.put("layer_gcode", "G92 E0");
            if (overrides != null && overrides.fast) {
                // Mode rapide explicite : mêmes couches, parois,
                // remplissage et couleurs. On simplifie seulement
                // les contours très fins, on évite le calcul des
                // arcs et les supports arbre/organiques coûteux.
                config.put("enable_arc_fitting", "0");
                config.put("resolution", "0.05");
                // Point fort general (retour 800088 triangles,
                // preparation 1,1 s mais natif 340 s) : les
                // reglages auteur couteux pour le moteur sont
                // simplifies dans la copie temporaire seulement.
                // Couches, parois, densite de remplissage,
                // couleurs et geometrie restent inchanges.
                config.put("wall_generator", "classic");
                config.put("detect_thin_wall", "0");
                config.put("gap_fill_target", "nowhere");
                config.put("precise_outer_wall", "0");
                config.put("detect_overhang_wall", "0");
                config.put("fuzzy_skin", "none");
                config.put("ironing_type", "no ironing");
                config.put("adaptive_layer_height", "0");
                if (!fastInfillPattern(String.valueOf(
                        config.get("sparse_infill_pattern")))) {
                    config.put("sparse_infill_pattern", "grid");
                }
                for (String surfaceKey : new String[] {
                        "top_surface_pattern",
                        "bottom_surface_pattern"}) {
                    String surface = String.valueOf(
                            config.get(surfaceKey))
                            .trim().toLowerCase(Locale.ROOT);
                    if (!("monotonicline".equals(surface)
                            || "monotonic".equals(surface)
                            || "rectilinear".equals(surface))) {
                        config.put(surfaceKey, "monotonicline");
                    }
                }
                Object enabled = config.get("enable_support");
                if ("1".equals(String.valueOf(enabled).trim())
                        || "true".equalsIgnoreCase(
                                String.valueOf(enabled).trim())) {
                    config.put("support_type", "normal(auto)");
                    config.put("support_style", "snug");
                    config.put("support_interface_pattern",
                            "rectilinear");
                }
            } else {
                config.put("enable_arc_fitting", "1");
            }
            config.put("printer_settings_id",
                    "Snapmaker U1 (0.4 nozzle) - multiplate");
            config.put("print_compatible_printers",
                    new ArrayList<Object>(Arrays.asList(
                            "Snapmaker U1 (0.4 nozzle) - multiplate")));
            if (!config.containsKey("print_settings_id")
                    || String.valueOf(config.get("print_settings_id"))
                            .trim().isEmpty()) {
                config.put("print_settings_id",
                        "0.20mm Standard @Snapmaker U1");
            }
            // Tetes independantes U1, pas un systeme SEMM/AMS.
            config.put("single_extruder_multi_material", "0");
            config.remove("single_extruder_multi_material_priming");
            config.remove("manual_filament_change");
            if (count > 1) {
                config.put("enable_prime_tower", "1");
            }
            clampWipeTower(config, "wipe_tower_x");
            clampWipeTower(config, "wipe_tower_y");
            normalizeFilamentArrays(config, count);
            config.put("extruder_count", String.valueOf(count));
            config.put("snapmaker_authored_profile", "1");

            String settingsJson = writeJson(config);
            // Deuxième passe : copie entrée par entrée en flux,
            // seule la config est remplacée.
            ZipOutputStream zout = new ZipOutputStream(outStream);
            // Fichier temporaire relu aussitôt par le moteur :
            // compression rapide, contenu strictement identique.
            zout.setLevel(1);
            boolean written = false;
            java.util.Set<String> seen = new HashSet<>();
            ZipInputStream zin = new ZipInputStream(opener.open());
            try {
                ZipEntry entry;
                byte[] buffer = new byte[256 * 1024];
                while ((entry = zin.getNextEntry()) != null) {
                    if (entry.isDirectory()
                            || seen.contains(entry.getName())) {
                        continue;
                    }
                    String norm = entry.getName().replace('\\', '/')
                            .toLowerCase(Locale.ROOT);
                    if (norm.endsWith(".gcode")) {
                        continue; // G-code embarque etranger
                    }
                    seen.add(entry.getName());
                    zout.putNextEntry(new ZipEntry(entry.getName()));
                    if (entry.getName().equals(settingsName)) {
                        zout.write(settingsJson.getBytes(
                                StandardCharsets.UTF_8));
                        written = true;
                    } else if (overrides != null && overrides.fast
                            && norm.endsWith(
                                    "metadata/model_settings.config")) {
                        ByteArrayOutputStream captured =
                                new ByteArrayOutputStream();
                        boolean overflow = false;
                        int read;
                        while ((read = zin.read(buffer)) > 0) {
                            if (!overflow) {
                                if (captured.size() + read
                                        > MAX_MODEL_SETTINGS_BYTES) {
                                    overflow = true;
                                    // Ne jamais tronquer/corrompre :
                                    // recopier l'original en entier.
                                    zout.write(captured.toByteArray());
                                    captured = null;
                                    zout.write(buffer, 0, read);
                                } else {
                                    captured.write(buffer, 0, read);
                                }
                            } else {
                                zout.write(buffer, 0, read);
                            }
                        }
                        if (overflow) {
                            result.fastObjectSettingsSkipped = true;
                        } else {
                            FastModelSettings fast = fastModelSettings(
                                    new String(captured.toByteArray(),
                                            StandardCharsets.UTF_8));
                            result.fastObjectSupportChanges +=
                                    fast.changes;
                            zout.write(fast.text.getBytes(
                                    StandardCharsets.UTF_8));
                        }
                    } else {
                        int read;
                        while ((read = zin.read(buffer)) > 0) {
                            zout.write(buffer, 0, read);
                        }
                    }
                    zout.closeEntry();
                }
            } finally {
                zin.close();
            }
            if (!written) {
                zout.putNextEntry(new ZipEntry(
                        "Metadata/project_settings.config"));
                zout.write(settingsJson.getBytes(StandardCharsets.UTF_8));
                zout.closeEntry();
            }
            zout.finish();
            zout.flush();
            result.ok = true;
            result.config = config;
            return result;
        } catch (Throwable t) {
            result.ok = false;
            result.error = t instanceof OutOfMemoryError
                    ? tooBigMessage()
                    : I18n.t("Préparation du tranchage impossible : ")
                            + message(t);
            return result;
        }
    }

    /** Valeurs par defaut de l'ecran Trancher, depuis le resume auteur. */
    static Overrides defaultsFromSummary(ThreeMfConverter.Summary summary) {
        Overrides overrides = new Overrides();
        if (summary == null) {
            return overrides;
        }
        overrides.layerHeight = parseFloat(summary.layerHeight, 0f);
        overrides.wallLoops = parseInt(summary.wallLoops, -1);
        String infill = summary.infill == null ? "" : summary.infill;
        int percent = infill.indexOf('%');
        if (percent > 0) {
            overrides.infillPercent = parseInt(
                    infill.substring(0, percent).trim(), -1);
        }
        String supports = summary.supports == null
                ? "" : summary.supports.toLowerCase(Locale.ROOT);
        if (supports.contains("oui") || supports.contains("activ")
                || supports.contains("tree") || supports.contains("normal")) {
            overrides.supports = 1;
        } else if (supports.contains("non")
                || supports.contains("aucun")) {
            overrides.supports = 0;
        }
        return overrides;
    }

    /** Filament par tete lu dans l'en-tete du G-code tranche. */
    static List<String> filamentPerHead(String gcodeHead) {
        List<String> lines = new ArrayList<>();
        if (gcodeHead == null) {
            return lines;
        }
        for (String raw : gcodeHead.split("\n")) {
            String line = raw.trim();
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("filament used [g]") && line.contains("=")) {
                lines.add(line.replaceFirst("^;\\s*", ""));
            }
        }
        return lines;
    }

    static String gcodeName(String modelName) {
        String base = modelName == null ? "modele" : modelName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        if (base.toLowerCase(Locale.ROOT).endsWith("-u1")) {
            base = base.substring(0, base.length() - 3);
        }
        return base + ".gcode";
    }

    static String formatDuration(float seconds) {
        if (seconds <= 0 || Float.isNaN(seconds)) {
            return "";
        }
        int totalMinutes = Math.round(seconds / 60f);
        int hours = totalMinutes / 60;
        int minutes = totalMinutes % 60;
        return hours > 0 ? hours + " h " + String.format(Locale.ROOT,
                "%02d", minutes) : minutes + " min";
    }

    // ------------------------------------------------------------ interne

    private static void normalizeFilamentArrays(Map<String, Object> config,
            int count) {
        for (Map.Entry<String, Object> e
                : new ArrayList<>(config.entrySet())) {
            String key = e.getKey().toLowerCase(Locale.ROOT);
            if (NON_FILAMENT_LISTS.contains(key)
                    || !(e.getValue() instanceof List)) {
                continue;
            }
            List<Object> list = new ArrayList<>((List<?>) e.getValue());
            if (list.isEmpty()) {
                continue;
            }
            // Rallonger seulement (jamais tronquer la liste auteur) pour
            // les cles par filament reconnaissables.
            if (list.size() < count && (PER_EXTRUDER_KEYS.contains(key)
                    || key.startsWith("filament_")
                    || key.contains("temperature") || key.contains("temp")
                    || key.startsWith("fan_") || key.contains("pressure")
                    || key.contains("retract") || key.contains("cooling")
                    || key.contains("slow_down") || key.contains("close_fan")
                    || key.contains("full_fan") || key.contains("overhang")
                    || key.contains("additional_cooling"))) {
                Object pad = list.get(list.size() - 1);
                while (list.size() < count) {
                    list.add(pad);
                }
                config.put(e.getKey(), list);
            }
            // Valeurs "nil" : remplacer par la premiere valeur reelle.
            boolean hasNil = false;
            Object fallback = null;
            for (Object item : list) {
                if ("nil".equals(String.valueOf(item))) {
                    hasNil = true;
                } else if (fallback == null) {
                    fallback = item;
                }
            }
            if (hasNil) {
                if (fallback == null) {
                    config.remove(e.getKey());
                } else {
                    for (int i = 0; i < list.size(); i++) {
                        if ("nil".equals(String.valueOf(list.get(i)))) {
                            list.set(i, fallback);
                        }
                    }
                    config.put(e.getKey(), list);
                }
            }
        }
        if (count > 1 && !config.containsKey("flush_volumes_matrix")) {
            List<Object> matrix = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                for (int j = 0; j < count; j++) {
                    matrix.add(i == j ? "0" : "140");
                }
            }
            config.put("flush_volumes_matrix", matrix);
            List<Object> vector = new ArrayList<>();
            for (int i = 0; i < count * 2; i++) vector.add("140");
            config.put("flush_volumes_vector", vector);
        }
        normalizeMatrix(config, "flush_volumes_matrix", count * count);
        normalizeMatrix(config, "flush_volumes_vector", count * 2);
    }

    private static void normalizeMatrix(Map<String, Object> config,
            String key, int target) {
        Object value = config.get(key);
        if (!(value instanceof List)) {
            return;
        }
        List<Object> list = new ArrayList<>((List<?>) value);
        Object pad = list.isEmpty() ? "0" : list.get(list.size() - 1);
        while (list.size() < target) {
            list.add(pad);
        }
        while (list.size() > target) {
            list.remove(list.size() - 1);
        }
        config.put(key, list);
    }

    private static void clampWipeTower(Map<String, Object> config,
            String key) {
        Object value = config.get(key);
        if (value instanceof List) {
            List<Object> list = new ArrayList<>();
            for (Object item : (List<?>) value) {
                list.add(clampTowerValue(item));
            }
            config.put(key, list);
        } else if (value != null) {
            config.put(key, clampTowerValue(value));
        }
    }

    private static Object clampTowerValue(Object value) {
        float number = parseFloat(String.valueOf(value), Float.NaN);
        if (Float.isNaN(number)) {
            return value;
        }
        float clamped = Math.max(20f, Math.min(250f, number));
        return clamped == number ? value : formatNumber(clamped);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonMap(String json) {
        Object parsed = MiniJson.parse(json == null ? "{}" : json);
        if (parsed instanceof Map) {
            return new LinkedHashMap<>((Map<String, Object>) parsed);
        }
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> deepCopy(Map<String, Object> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : map.entrySet()) {
            copy.put(e.getKey(), deepCopyValue(e.getValue()));
        }
        return copy;
    }

    private static Object deepCopyValue(Object value) {
        if (value instanceof List) {
            return new ArrayList<>((List<?>) value);
        }
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            return deepCopy(map);
        }
        return value;
    }

    static String writeJson(Map<String, Object> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(quote(e.getKey())).append(':');
            writeValue(sb, e.getValue());
        }
        return sb.append('}').toString();
    }

    private static void writeValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                // Orca attend des chaines dans project_settings.config.
                sb.append(quote(String.valueOf(item)));
            }
            sb.append(']');
        } else if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            sb.append(writeJson(map));
        } else {
            sb.append(quote(String.valueOf(value)));
        }
    }

    private static String quote(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT,
                                "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    private static String formatNumber(float value) {
        if (value == Math.round(value)) {
            return String.valueOf(Math.round(value));
        }
        String text = String.format(Locale.ROOT, "%.3f", value);
        while (text.endsWith("0")) {
            text = text.substring(0, text.length() - 1);
        }
        return text.endsWith(".") ? text + "0" : text;
    }

    private static float parseFloat(String text, float fallback) {
        if (text == null) {
            return fallback;
        }
        try {
            return Float.parseFloat(text.trim().replace(',', '.'));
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
                return Math.round(Float.parseFloat(
                        text.trim().replace(',', '.')));
            } catch (Exception ignored) {
                return fallback;
            }
        }
    }
}
