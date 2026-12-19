package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Parsing pur (sans Android, testable hors ligne) de l'historique
 * Moonraker : GET /server/history/list?limit=50&order=desc.
 *
 * Tolérant aux variantes de forme (result.jobs, result tableau, jobs
 * direct, champs filename/file, status/state, filament dans le job ou
 * ses métadonnées), mais une réponse illisible ou de forme inattendue
 * lève IllegalArgumentException : la vue distingue « erreur » de
 * « historique vide ». L'ordre reçu est conservé (desc côté serveur).
 */
final class HistoryParser {

    /** Une impression passée (ou en cours) de l'historique. */
    static final class Job {
        String jobId = "";             // job_id Moonraker (uid suppression)
        String filename = "";
        String status = "";            // brut Moonraker : completed, ...
        double startTimeSeconds = -1;  // epoch (s)
        double endTimeSeconds = -1;    // epoch (s), -1 si en cours/inconnu
        double printDurationSeconds = -1;
        double totalDurationSeconds = -1;
        double filamentUsedMm = -1;

        /** Nom seul, sans sous-dossier ni préfixe hash MultiACE. */
        String displayName() {
            return HistoryParser.cleanDisplayName(filename);
        }

        /** Job encore actif (en cours ou en pause) : protégé. */
        boolean isActive() {
            String n = status == null ? ""
                    : status.trim().toLowerCase(java.util.Locale.ROOT);
            return "in_progress".equals(n) || "printing".equals(n)
                    || "paused".equals(n);
        }

        /**
         * Supprimable un par un : uid connu, job terminé/annulé/
         * échoué/interrompu. En cours, statut inconnu ou uid absent
         * = protégé (jamais de suppression en masse).
         */
        boolean canDelete() {
            if (jobId == null || jobId.trim().isEmpty() || isActive()) {
                return false;
            }
            String n = status == null ? ""
                    : status.trim().toLowerCase(java.util.Locale.ROOT);
            return "completed".equals(n) || "complete".equals(n)
                    || "cancelled".equals(n) || "canceled".equals(n)
                    || "error".equals(n) || "interrupted".equals(n)
                    || n.startsWith("klippy") || "server_exit".equals(n);
        }

        /**
         * Durée à afficher : impression effective d'abord, sinon durée
         * totale du job, sinon fin - début. -1 si rien d'exploitable.
         */
        double durationSeconds() {
            return durationSeconds(-1);
        }

        /**
         * Durée à afficher à l'instant nowSeconds (epoch) : pour un
         * job en cours, temps écoulé depuis le début (jamais « 0 s »
         * alors que l'impression tourne depuis des heures).
         */
        double durationSeconds(double nowSeconds) {
            if (isActive() && startTimeSeconds > 0
                    && nowSeconds > startTimeSeconds) {
                double elapsed = nowSeconds - startTimeSeconds;
                return Math.max(elapsed, Math.max(printDurationSeconds,
                        totalDurationSeconds));
            }
            if (printDurationSeconds > 0) {
                return printDurationSeconds;
            }
            if (totalDurationSeconds > 0) {
                return totalDurationSeconds;
            }
            if (startTimeSeconds > 0 && endTimeSeconds > startTimeSeconds) {
                return endTimeSeconds - startTimeSeconds;
            }
            return -1;
        }

        /** Statut traduit en français, brut conservé si inconnu. */
        String statusLabel() {
            return HistoryParser.statusLabel(status);
        }
    }

    private HistoryParser() {
    }

    static List<Job> parse(String json) {
        Object root = MiniJson.parse(json);
        List<Object> entries = extractJobs(root);
        if (entries == null) {
            throw new IllegalArgumentException(I18n.t("historique: forme inattendue"));
        }
        List<Job> jobs = new ArrayList<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) entry;
            Job job = new Job();
            job.jobId = parseJobId(map);
            job.filename = FilesParser.firstString(map, "filename", "file", "path");
            job.status = FilesParser.firstString(map, "status", "state");
            job.startTimeSeconds =
                    FilesParser.firstNumber(map, -1, "start_time", "startTime");
            job.endTimeSeconds =
                    FilesParser.firstNumber(map, -1, "end_time", "endTime");
            job.printDurationSeconds =
                    FilesParser.firstNumber(map, -1, "print_duration");
            job.totalDurationSeconds =
                    FilesParser.firstNumber(map, -1, "total_duration", "duration");
            job.filamentUsedMm = FilesParser.firstNumber(map, -1,
                    "filament_used", "filament_total");
            if (job.filamentUsedMm <= 0) {
                Object metadata = map.get("metadata");
                if (metadata instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> metadataMap = (Map<String, Object>) metadata;
                    job.filamentUsedMm = FilesParser.firstNumber(metadataMap, -1,
                            "filament_used", "filament_total");
                }
            }
            if (job.startTimeSeconds <= 0) {
                job.startTimeSeconds = -1;
            }
            if (job.endTimeSeconds <= 0) {
                job.endTimeSeconds = -1;
            }
            if (job.filamentUsedMm <= 0) {
                job.filamentUsedMm = -1;
            }
            // Entrée totalement vide : bruit, on l'ignore.
            if (job.filename.isEmpty() && job.status.isEmpty()
                    && job.startTimeSeconds < 0) {
                continue;
            }
            jobs.add(job);
        }
        return jobs;
    }

    /** Formes tolérées : result.jobs, result=[...], jobs=[...], [...] direct. */
    private static List<Object> extractJobs(Object root) {
        if (root instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) root;
            return list;
        }
        if (!(root instanceof Map)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        Object jobs = map.get("jobs");
        if (jobs instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) jobs;
            return list;
        }
        Object result = map.get("result");
        if (result instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) result;
            return list;
        }
        if (result instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> resultMap = (Map<String, Object>) result;
            for (String key : new String[] {"jobs", "history", "list", "items"}) {
                Object nested = resultMap.get(key);
                if (nested instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) nested;
                    return list;
                }
            }
        }
        return null;
    }

    /** job_id : chaîne (« 000001 » conservé) ou nombre toléré. */
    private static String parseJobId(Map<String, Object> map) {
        for (String key : new String[] {"job_id", "uid", "id"}) {
            Object value = map.get(key);
            if (value instanceof String
                    && !((String) value).trim().isEmpty()) {
                return ((String) value).trim();
            }
            if (value instanceof Number) {
                double d = ((Number) value).doubleValue();
                if (d == Math.floor(d) && !Double.isInfinite(d)) {
                    return String.valueOf((long) d);
                }
                return String.valueOf(d);
            }
        }
        return "";
    }

    /**
     * Nom lisible : basename, préfixe hash hexadécimal MultiACE
     * (8 à 32 caractères suivi de _ ou -) retiré, comme le widget.
     * « 3b9da2bc5ac4_DoomFaceSmall_….gcode » -> « DoomFaceSmall_….gcode ».
     */
    static String cleanDisplayName(String filename) {
        if (filename == null) {
            return "";
        }
        String name = filename.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int sep = -1;
        for (int i = 0; i < name.length() && i <= 32; i++) {
            char c = name.charAt(i);
            if (c == '_' || c == '-') {
                sep = i;
                break;
            }
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!hex) {
                break;
            }
        }
        if (sep >= 8 && sep < name.length() - 1) {
            name = name.substring(sep + 1);
        }
        return name.trim();
    }

    /**
     * Contrat Moonraker vérifié (doc officielle history) :
     * DELETE /server/history/job?uid=<job_id>, un seul job.
     * Jamais all=true : il effacerait aussi le job en cours.
     */
    static String deletePath(Job job) {
        String uid = job == null || job.jobId == null ? "" : job.jobId.trim();
        try {
            return "/server/history/job?uid=" + java.net.URLEncoder
                    .encode(uid, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            return "/server/history/job?uid=" + uid;
        }
    }

    /** Statuts Moonraker traduits ; inconnu = brut, vide = « Inconnu ». */
    static String statusLabel(String status) {
        if (status == null || status.trim().isEmpty()) {
            return I18n.t("Inconnu");
        }
        String normalized = status.trim().toLowerCase(java.util.Locale.ROOT);
        if ("completed".equals(normalized) || "complete".equals(normalized)) {
            return I18n.t("Terminée");
        }
        if ("cancelled".equals(normalized) || "canceled".equals(normalized)) {
            return I18n.t("Annulée");
        }
        if ("error".equals(normalized)) {
            return I18n.t("Erreur");
        }
        if ("in_progress".equals(normalized) || "printing".equals(normalized)) {
            return I18n.t("En cours");
        }
        if ("paused".equals(normalized)) {
            return I18n.t("En pause");
        }
        if ("standby".equals(normalized)) {
            return I18n.t("En attente");
        }
        if ("klippy_shutdown".equals(normalized)) {
            return I18n.t("Interrompue (arrêt Klippy)");
        }
        if ("klippy_disconnect".equals(normalized)) {
            return I18n.t("Interrompue (déconnexion)");
        }
        if ("server_exit".equals(normalized)) {
            return I18n.t("Interrompue (serveur arrêté)");
        }
        return status.trim();
    }

    /**
     * Durée d'historique avec secondes quand c'est court :
     * « 45 s », « 12 min 30 s », « 45 min », « 2 h 05 », « — ».
     */
    static String formatDuration(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) {
            return "—";
        }
        long total = Math.round(seconds);
        if (total < 60) {
            return total + " s";
        }
        long minutes = total / 60;
        long secs = total % 60;
        if (minutes < 60) {
            return secs == 0 ? minutes + " min"
                    : minutes + " min " + pad2(secs) + " s";
        }
        long hours = minutes / 60;
        return hours + " h " + pad2(minutes % 60);
    }

    private static String pad2(long value) {
        return value < 10 ? "0" + value : String.valueOf(value);
    }
}
