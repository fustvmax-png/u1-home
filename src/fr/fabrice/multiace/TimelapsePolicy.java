package fr.fabrice.multiace;

/**
 * Logique pure du timelapse (v5.0), testable hors Android :
 * quand capturer une image, plafond de stockage, noms de session.
 *
 * La capture elle-même (snapshot HTTP, écriture fichier) est faite
 * par le service de surveillance, en single-flight sur son thread :
 * un échec réseau est ignoré et la prochaine échéance est repoussée
 * d'un intervalle, jamais d'empilement sur un lien lent.
 */
final class TimelapsePolicy {

    /** Intervalles proposés dans les Réglages (secondes). */
    static final int[] INTERVAL_CHOICES_SECONDS = {30, 60, 120};
    static final int DEFAULT_INTERVAL_SECONDS = 30;

    /**
     * Plafond d'images par timelapse : à 30 s, 2000 images ≈ 16 h
     * d'impression. Au-delà on arrête de capturer (la vidéo reste
     * assemblable) pour borner le stockage local.
     */
    static final int MAX_FRAMES = 2000;

    /** En dessous, pas de vidéo : trop court pour un timelapse. */
    static final int MIN_FRAMES_FOR_VIDEO = 2;

    /** Cadence de lecture de la vidéo assemblée. */
    static final int VIDEO_FPS = 10;

    private TimelapsePolicy() {
    }

    /** Intervalle valide le plus proche d'une valeur stockée. */
    static int sanitizeIntervalSeconds(int seconds) {
        int best = DEFAULT_INTERVAL_SECONDS;
        int bestDiff = Integer.MAX_VALUE;
        for (int choice : INTERVAL_CHOICES_SECONDS) {
            int diff = Math.abs(choice - seconds);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = choice;
            }
        }
        return best;
    }

    /**
     * Faut-il capturer maintenant ? Uniquement pendant une impression
     * active (pas en pause : l'image ne bouge pas), échéance atteinte
     * et plafond non atteint. lastCaptureAtMillis &lt;= 0 = jamais
     * capturé, on prend la première image tout de suite.
     */
    static boolean shouldCapture(boolean printing, boolean paused,
                                 long nowMillis, long lastCaptureAtMillis,
                                 int intervalSeconds, int frameCount) {
        if (!printing || paused) {
            return false;
        }
        if (frameCount >= MAX_FRAMES) {
            return false;
        }
        if (lastCaptureAtMillis <= 0) {
            return true;
        }
        long intervalMs = sanitizeIntervalSeconds(intervalSeconds) * 1000L;
        return nowMillis - lastCaptureAtMillis >= intervalMs;
    }

    /** Le plafond est-il atteint (capture arrêtée, vidéo possible) ? */
    static boolean isFrameCapReached(int frameCount) {
        return frameCount >= MAX_FRAMES;
    }

    static boolean canAssemble(int frameCount) {
        return frameCount >= MIN_FRAMES_FOR_VIDEO;
    }

    /** Durée de la vidéo assemblée, en secondes (arrondie). */
    static int videoDurationSeconds(int frameCount) {
        if (frameCount <= 0) {
            return 0;
        }
        return Math.max(1, Math.round(frameCount / (float) VIDEO_FPS));
    }

    /** Nombre d'images estimé pour une impression de N secondes. */
    static int estimatedFrames(double printSeconds, int intervalSeconds) {
        if (printSeconds <= 0 || Double.isNaN(printSeconds)) {
            return 0;
        }
        int interval = sanitizeIntervalSeconds(intervalSeconds);
        long frames = (long) Math.floor(printSeconds / interval) + 1;
        return (int) Math.min(frames, MAX_FRAMES);
    }

    /**
     * Nom de dossier de session sûr : date + fichier nettoyé.
     * Ex. « 20261218-171500-mon-modele ». Jamais de slash ni de
     * caractère spécial, longueur bornée.
     */
    static String sessionName(String dateStamp, String filename) {
        String base = filename == null ? "" : filename;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < base.length() && clean.length() < 40; i++) {
            char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                clean.append(c);
            } else if (clean.length() > 0
                    && clean.charAt(clean.length() - 1) != '-') {
                clean.append('-');
            }
        }
        String name = clean.toString();
        while (name.endsWith("-")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty()) {
            name = "impression";
        }
        String stamp = dateStamp == null ? "" : dateStamp.trim();
        return stamp.isEmpty() ? name : stamp + "-" + name;
    }

    /** Nom d'image dans la session : frame_000001.jpg, triable. */
    static String frameFileName(int index) {
        String number = String.valueOf(Math.max(0, index));
        StringBuilder padded = new StringBuilder();
        for (int i = number.length(); i < 6; i++) {
            padded.append('0');
        }
        return "frame_" + padded + number + ".jpg";
    }

    /** Libellé français de l'intervalle : « 30 s », « 1 min », « 2 min ». */
    static String intervalLabel(int seconds) {
        int interval = sanitizeIntervalSeconds(seconds);
        if (interval < 60) {
            return interval + " s";
        }
        return (interval / 60) + " min";
    }
}
