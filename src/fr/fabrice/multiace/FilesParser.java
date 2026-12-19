package fr.fabrice.multiace;

import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Parsing pur (sans Android, testable hors ligne) des réponses Moonraker
 * de l'onglet Fichiers : liste des G-codes
 * (GET /server/files/list?root=gcodes) et métadonnées d'un fichier
 * (GET /server/files/metadata?filename=...).
 *
 * Tolérant aux variantes de forme (result tableau ou objet, champs
 * path/filename, nombres en chaîne), mais une réponse illisible ou de
 * forme inattendue lève IllegalArgumentException : la vue distingue
 * ainsi « erreur » de « liste vide », et n'affiche jamais de faux
 * chiffre (valeurs absentes = -1 / chaîne vide, affichées « — »).
 */
final class FilesParser {

    /** Un fichier G-code de la liste Moonraker. */
    static final class GcodeFile {
        String path = "";          // chemin relatif à la racine gcodes
        double modifiedSeconds = -1; // epoch (s), -1 si inconnu
        long sizeBytes = -1;       // -1 si inconnu

        /** Nom seul, sans le sous-dossier éventuel. */
        String displayName() {
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        }

        /**
         * Titre de carte toujours visible (v6.0, bug Fabrice :
         * cartes vides) : jamais vide, même si le chemin finit
         * par un slash ou est absent.
         */
        String cardTitle() {
            String name = displayName().trim();
            if (!name.isEmpty()) {
                return name;
            }
            String clean = path == null ? "" : path.trim();
            while (clean.endsWith("/")) {
                clean = clean.substring(0, clean.length() - 1);
            }
            int slash = clean.lastIndexOf('/');
            String base = slash >= 0
                    ? clean.substring(slash + 1) : clean;
            return base.isEmpty() ? I18n.t("Fichier G-code") : base;
        }

        /** Sous-dossier (sans slash final), ou "" à la racine. */
        String folder() {
            int slash = path.lastIndexOf('/');
            return slash > 0 ? path.substring(0, slash) : "";
        }

        /** Clé de cache métadonnées/vignette : invalide si le fichier change. */
        String cacheKey() {
            return path + "@" + (long) modifiedSeconds + ":" + sizeBytes;
        }
    }

    /** Métadonnées utiles d'un fichier (estimation slicer, vignette). */
    static final class Metadata {
        double estimatedTimeSeconds = -1;
        double filamentTotalMm = -1;
        double filamentWeightGrams = -1;
        int layerCount = -1;
        double objectHeightMm = -1;
        double firstLayerExtruderTemp = -1;
        double firstLayerBedTemp = -1;
        /** Chemin de vignette prêt pour /server/files/gcodes/<...>, ou "". */
        String thumbnailPath = "";
        int thumbnailWidth = -1;
        int thumbnailHeight = -1;

        boolean hasEstimates() {
            return estimatedTimeSeconds > 0 || filamentTotalMm > 0;
        }
    }

    /** Largeur de vignette visée : la plus grande sans dépasser ce seuil. */
    private static final int THUMBNAIL_MAX_WIDTH = 300;

    private FilesParser() {
    }

    /**
     * Liste des fichiers, triée du plus récent au plus ancien
     * (à date égale, ordre alphabétique). Les entrées sans chemin
     * sont ignorées ; les dossiers éventuels aussi (pas d'extension
     * G-code et taille absente ne suffisent pas : Moonraker ne liste
     * que des fichiers pour root=gcodes, on garde tout chemin nommé).
     */
    static List<GcodeFile> parseList(String json) {
        Object root = MiniJson.parse(json);
        List<Object> entries = extractEntries(root);
        if (entries == null) {
            throw new IllegalArgumentException(I18n.t("liste de fichiers: forme inattendue"));
        }
        List<GcodeFile> files = new ArrayList<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) entry;
            String path = firstString(map, "path", "filename", "name");
            if (path.isEmpty()) {
                continue;
            }
            GcodeFile file = new GcodeFile();
            file.path = path;
            file.modifiedSeconds = firstNumber(map, -1, "modified", "mtime", "date");
            double size = firstNumber(map, -1, "size", "file_size");
            file.sizeBytes = size < 0 ? -1 : (long) size;
            files.add(file);
        }
        Collections.sort(files, new Comparator<GcodeFile>() {
            @Override public int compare(GcodeFile a, GcodeFile b) {
                int byDate = Double.compare(b.modifiedSeconds, a.modifiedSeconds);
                if (byDate != 0) {
                    return byDate;
                }
                return a.path.compareToIgnoreCase(b.path);
            }
        });
        return files;
    }

    /** Formes tolérées : result=[...], result={files:[...]}, [...] direct. */
    private static List<Object> extractEntries(Object root) {
        if (root instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) root;
            return list;
        }
        if (root instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) root;
            Object result = map.get("result");
            if (result instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) result;
                return list;
            }
            if (result instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> resultMap = (Map<String, Object>) result;
                for (String key : new String[] {"files", "list", "items"}) {
                    Object nested = resultMap.get(key);
                    if (nested instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<Object> list = (List<Object>) nested;
                        return list;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Métadonnées d'un fichier. filename sert à résoudre le chemin de
     * vignette : Moonraker donne thumbnails[].relative_path relatif au
     * dossier du fichier (ex. ".thumbs/x-300x300.png"), l'URL réelle est
     * /server/files/gcodes/<dossier>/<relative_path> ; si relative_path
     * contient déjà le dossier, on ne le double pas. À la racine, c'est
     * exactement /server/files/gcodes/<relative_path>.
     * Vignette choisie : la plus grande de largeur <= 300 px, sinon la
     * plus petite au-dessus (décodage échantillonné côté vue).
     */
    static Metadata parseMetadata(String json, String filename) {
        Object root = MiniJson.parse(json);
        Map<String, Object> map = extractMetadataMap(root);
        if (map == null) {
            throw new IllegalArgumentException(I18n.t("métadonnées: forme inattendue"));
        }
        Metadata metadata = new Metadata();
        metadata.estimatedTimeSeconds =
                firstNumber(map, -1, "estimated_time", "estimatedTime");
        metadata.filamentTotalMm =
                firstNumber(map, -1, "filament_total", "filament_used");
        if (metadata.estimatedTimeSeconds <= 0) {
            metadata.estimatedTimeSeconds = -1;
        }
        if (metadata.filamentTotalMm <= 0) {
            metadata.filamentTotalMm = -1;
        }
        metadata.filamentWeightGrams = firstNumber(map, -1,
                "filament_weight_total", "filament_weight");
        if (metadata.filamentWeightGrams <= 0) {
            metadata.filamentWeightGrams = -1;
        }
        double layers = firstNumber(map, -1, "layer_count", "layers");
        metadata.layerCount = layers > 0 ? (int) Math.round(layers) : -1;
        metadata.objectHeightMm = firstNumber(map, -1, "object_height");
        if (metadata.objectHeightMm <= 0) {
            metadata.objectHeightMm = -1;
        }
        metadata.firstLayerExtruderTemp = firstNumber(map, -1,
                "first_layer_extruder_temp", "extruder_temp");
        metadata.firstLayerBedTemp = firstNumber(map, -1,
                "first_layer_bed_temp", "bed_temp");
        Object thumbnails = map.get("thumbnails");
        if (thumbnails instanceof List) {
            Map<String, Object> best = null;
            int bestWidth = -1;
            for (Object entry : (List<?>) thumbnails) {
                if (!(entry instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> thumb = (Map<String, Object>) entry;
                String relative = firstString(thumb, "relative_path", "path");
                if (relative.isEmpty()) {
                    continue;
                }
                int width = (int) firstNumber(thumb, -1, "width");
                if (best == null || isBetterThumbnail(width, bestWidth)) {
                    best = thumb;
                    bestWidth = width;
                }
            }
            if (best != null) {
                String relative = firstString(best, "relative_path", "path");
                metadata.thumbnailPath = thumbnailPath(filename, relative);
                metadata.thumbnailWidth = bestWidth;
                metadata.thumbnailHeight = (int) firstNumber(best, -1, "height");
            }
        }
        return metadata;
    }

    /** Plus grande <= seuil ; à défaut, la plus petite au-dessus. */
    private static boolean isBetterThumbnail(int candidate, int current) {
        if (candidate < 0) {
            return false;
        }
        if (current < 0) {
            return true;
        }
        boolean candidateFits = candidate <= THUMBNAIL_MAX_WIDTH;
        boolean currentFits = current <= THUMBNAIL_MAX_WIDTH;
        if (candidateFits && currentFits) {
            return candidate > current;
        }
        if (candidateFits != currentFits) {
            return candidateFits;
        }
        return candidate < current;
    }

    /** Chemin vignette sous gcodes/, dossier du fichier préfixé si besoin. */
    static String thumbnailPath(String filename, String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) {
            return "";
        }
        String relative = relativePath.startsWith("/")
                ? relativePath.substring(1) : relativePath;
        if (filename == null) {
            return relative;
        }
        int slash = filename.lastIndexOf('/');
        if (slash <= 0) {
            return relative;
        }
        String folder = filename.substring(0, slash);
        if (relative.equals(folder) || relative.startsWith(folder + "/")) {
            return relative;
        }
        return folder + "/" + relative;
    }

    /** result={...} ou result={metadata:{...}} ou objet direct. */
    private static Map<String, Object> extractMetadataMap(Object root) {
        if (!(root instanceof Map)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        Object result = map.get("result");
        if (result instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> resultMap = (Map<String, Object>) result;
            Object nested = resultMap.get("metadata");
            if (nested instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nestedMap = (Map<String, Object>) nested;
                return nestedMap;
            }
            return resultMap;
        }
        if (map.containsKey("estimated_time") || map.containsKey("thumbnails")) {
            return map;
        }
        return null;
    }

    /** Tri de la page Fichiers (v5.2), choix mémorisé par la vue. */
    enum SortMode {
        RECENT, NAME, SIZE;

        static SortMode fromName(String name) {
            if (name != null) {
                for (SortMode mode : values()) {
                    if (mode.name().equals(name)) {
                        return mode;
                    }
                }
            }
            return RECENT;
        }

        String label() {
            switch (this) {
                case NAME: return I18n.t("Nom");
                case SIZE: return I18n.t("Taille");
                default: return I18n.t("Récents");
            }
        }
    }

    /**
     * Copie triée selon le mode, sans muter la liste d'origine.
     * Récents : date décroissante ; Nom : alphabétique insensible
     * casse/accents sur le nom affiché ; Taille : plus gros d'abord.
     * Égalités départagées par nom puis chemin, ordre stable et
     * déterministe (valeurs inconnues -1 en dernier).
     */
    static List<GcodeFile> sort(List<GcodeFile> files, SortMode mode) {
        List<GcodeFile> out = new ArrayList<>();
        if (files != null) {
            out.addAll(files);
        }
        final SortMode effective = mode == null ? SortMode.RECENT : mode;
        Collections.sort(out, new Comparator<GcodeFile>() {
            @Override public int compare(GcodeFile a, GcodeFile b) {
                int primary;
                switch (effective) {
                    case NAME:
                        primary = normalizeForSearch(a.displayName())
                                .compareTo(normalizeForSearch(b.displayName()));
                        break;
                    case SIZE:
                        primary = Long.compare(b.sizeBytes, a.sizeBytes);
                        break;
                    default:
                        primary = Double.compare(
                                b.modifiedSeconds, a.modifiedSeconds);
                        break;
                }
                if (primary != 0) {
                    return primary;
                }
                int byName = normalizeForSearch(a.displayName())
                        .compareTo(normalizeForSearch(b.displayName()));
                if (byName != 0) {
                    return byName;
                }
                return a.path.compareToIgnoreCase(b.path);
            }
        });
        return out;
    }

    /**
     * Recherche texte simple sur le chemin complet : insensible à la
     * casse et aux accents, requête vide = tout. Ordre conservé.
     */
    static List<GcodeFile> filter(List<GcodeFile> files, String query) {
        List<GcodeFile> out = new ArrayList<>();
        if (files == null) {
            return out;
        }
        String needle = normalizeForSearch(query);
        for (GcodeFile file : files) {
            if (needle.isEmpty()
                    || normalizeForSearch(file.path).contains(needle)) {
                out.add(file);
            }
        }
        return out;
    }

    static String normalizeForSearch(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text.trim(), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{Mn}+", "").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------ Formatage

    /** Taille lisible : « 512 o », « 1,5 Ko », « 12,3 Mo », « 1,2 Go ». */
    static String formatSize(long bytes) {
        if (bytes < 0) {
            return "—";
        }
        if (bytes < 1024) {
            return bytes + " o";
        }
        String[] units = {I18n.t("Ko"), I18n.t("Mo"), I18n.t("Go"), I18n.t("To")};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return formatDecimal(value) + " " + units[unit];
    }

    /** Filament slicer (mm) : « 850 mm », « 12,4 m ». */
    static String formatFilament(double millimeters) {
        if (millimeters <= 0 || Double.isNaN(millimeters)) {
            return "—";
        }
        if (millimeters < 1000) {
            return Math.round(millimeters) + " mm";
        }
        return formatDecimal(millimeters / 1000.0) + " m";
    }

    /** Une décimale, virgule française, sans « ,0 » inutile. */
    static String formatDecimal(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        if (rounded == Math.floor(rounded)) {
            return String.valueOf((long) rounded);
        }
        return String.format(I18n.locale(), "%.1f", rounded);
    }

    /** Date locale « 18/12/2026 14:32 », « — » si inconnue. */
    static String formatDate(double epochSeconds) {
        return formatDate(epochSeconds, TimeZone.getDefault());
    }

    static String formatDate(double epochSeconds, TimeZone timeZone) {
        if (epochSeconds <= 0 || Double.isNaN(epochSeconds)) {
            return "—";
        }
        SimpleDateFormat format =
                new SimpleDateFormat("dd/MM/yyyy HH:mm", I18n.locale());
        format.setTimeZone(timeZone);
        return format.format(new Date((long) (epochSeconds * 1000.0)));
    }

    /** Durée estimée comme le tableau de bord (« 45 min », « 2 h 05 »). */
    static String formatEstimatedTime(double seconds) {
        return PrinterStatus.formatDuration(seconds);
    }

    // ------------------------------------------------------------ Helpers

    static String firstString(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof String && !((String) value).trim().isEmpty()) {
                return ((String) value).trim();
            }
        }
        return "";
    }

    /** Nombre tolérant : Double MiniJson ou chaîne numérique. */
    static double firstNumber(Map<String, Object> map, double fallback,
                              String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof Number) {
                return ((Number) value).doubleValue();
            }
            if (value instanceof String) {
                try {
                    return Double.parseDouble(((String) value).trim());
                } catch (NumberFormatException ignored) {
                    // essayer la clé suivante
                }
            }
        }
        return fallback;
    }
}
