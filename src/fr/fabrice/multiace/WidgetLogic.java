package fr.fabrice.multiace;

/**
 * Logique pure des widgets d'écran d'accueil (v7.2), testable hors
 * Android : bornes de l'image caméra, reconnaissance d'une vraie
 * image, budget temps d'une récupération et textes d'état.
 */
final class WidgetLogic {

    /** Image widget bornée : 560×315 RGB_565 ≈ 353 Ko, sous la limite Binder. */
    static final int MAX_IMAGE_WIDTH = 560;
    static final int MAX_IMAGE_HEIGHT = 315;

    /** Budget total d'une récupération widget (broadcast ~10 s). */
    static final long FETCH_BUDGET_MS = 9000L;
    static final int CONNECT_TIMEOUT_MS = 3000;
    static final int READ_TIMEOUT_MS = 4000;
    /** Temps minimal restant pour tenter l'URL de repli. */
    static final long FALLBACK_MIN_REMAINING_MS = 1500L;

    // ---- Actualisation automatique (v7.2) ----
    // Cadence par défaut 60 s : l'image et l'heure avancent toutes
    // seules, sans toucher ↻. Choix économe 5 min dans les Réglages.
    static final long CADENCE_FAST_MS = 60_000L;
    static final long CADENCE_SLOW_MS = 300_000L;
    static final long[] CADENCE_CHOICES_MS = {CADENCE_FAST_MS, CADENCE_SLOW_MS};
    /** Backoff maximal après échecs répétés : reprise toujours automatique. */
    static final long MAX_BACKOFF_MS = 300_000L;

    static final int ALARM_ALLOW_WHILE_IDLE = 1;
    static final int ALARM_EXACT = 2;

    // ---- Mise en page widget caméra (v7.3) ----
    // ---- Temps réel écran allumé (v7.3) ----
    // Images renouvelées toutes les quelques secondes écran
    // allumé (pas de vidéo possible dans un widget Android).
    static final long REALTIME_DEFAULT_MS = 4_000L;
    static final long[] REALTIME_CHOICES_MS = {3_000L, 4_000L, 5_000L, 60_000L};
    static final long REALTIME_MAX_BACKOFF_MS = 60_000L;

    static final int LAYOUT_COMPACT = 1;
    static final int LAYOUT_LARGE = 2;
    /** Hauteur (dp) à partir de laquelle le grand layout s'applique. */
    static final int LARGE_MIN_HEIGHT_DP = 210;

    private WidgetLogic() {
    }

    /** Cadence valide la plus proche du choix enregistré. */
    static long normalizeCadence(long cadenceMs) {
        return cadenceMs >= (CADENCE_FAST_MS + CADENCE_SLOW_MS) / 2
                ? CADENCE_SLOW_MS : CADENCE_FAST_MS;
    }

    static String cadenceLabel(long cadenceMs) {
        return normalizeCadence(cadenceMs) == CADENCE_FAST_MS
                ? "1 minute" : "5 minutes";
    }

    /**
     * Intervalle minimal entre deux récupérations automatiques :
     * anti-rafale quand plusieurs déclencheurs arrivent ensemble
     * (alarme + écran allumé + réseau + service).
     */
    static long minAutoIntervalMs(long cadenceMs) {
        return Math.max(30_000L, normalizeCadence(cadenceMs) - 15_000L);
    }

    /**
     * Faut-il récupérer maintenant ? Manuel/forcé : toujours.
     * Automatique : seulement si la dernière tentative date d'au
     * moins l'intervalle minimal (ou s'il n'y en a jamais eu).
     */
    static boolean shouldAutoFetch(long nowMs, long lastAttemptMs,
                                   long cadenceMs, boolean force) {
        if (force || lastAttemptMs <= 0) {
            return true;
        }
        return nowMs - lastAttemptMs >= minAutoIntervalMs(cadenceMs);
    }

    /** Délai avant la prochaine échéance automatique. */
    static long delayUntilNextMs(long nowMs, long lastAttemptMs, long cadenceMs) {
        long cadence = normalizeCadence(cadenceMs);
        if (lastAttemptMs <= 0) {
            return 1_000L;
        }
        long delay = lastAttemptMs + cadence - nowMs;
        if (delay < 1_000L) {
            return 1_000L;
        }
        return Math.min(delay, cadence);
    }

    /**
     * Délai avant la prochaine alarme après une récupération :
     * cadence normale en cas de succès ; backoff borné après échecs
     * (60 s, 120 s, 240 s, puis 300 s max à cadence rapide),
     * jamais d'abandon définitif.
     */
    static long nextDelayMs(boolean success, int consecutiveFailures, long cadenceMs) {
        long cadence = normalizeCadence(cadenceMs);
        if (success || consecutiveFailures <= 1) {
            return cadence;
        }
        long delay = cadence;
        for (int i = 1; i < consecutiveFailures && delay < MAX_BACKOFF_MS; i++) {
            delay *= 2;
        }
        return Math.min(delay, MAX_BACKOFF_MS);
    }

    /**
     * Mode d'alarme : exacte si le système l'autorise (avant
     * Android 12, pas de permission ; ensuite, autorisation
     * « Alarmes et rappels » accordée par l'utilisateur), sinon
     * alarme unique allowWhileIdle, reprogrammée à chaque passage
     * — jamais la répétition inexacte que MIUI étire (v7.1).
     */
    static int alarmMode(int sdkInt, boolean canScheduleExact) {
        if (sdkInt < 31 || canScheduleExact) {
            return ALARM_EXACT;
        }
        return ALARM_ALLOW_WHILE_IDLE;
    }

    /** Dimensions après réduction proportionnelle dans les bornes. */
    static int[] scaledDimensions(int width, int height) {
        if (width <= 0 || height <= 0) {
            return new int[]{0, 0};
        }
        if (width <= MAX_IMAGE_WIDTH && height <= MAX_IMAGE_HEIGHT) {
            return new int[]{width, height};
        }
        float scale = Math.min((float) MAX_IMAGE_WIDTH / width,
                (float) MAX_IMAGE_HEIGHT / height);
        return new int[]{
                Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale))};
    }

    /** Échantillonnage BitmapFactory (puissance de 2) vers les bornes. */
    static int sampleSize(int width, int height) {
        int sample = 1;
        while (width / (sample * 2) >= MAX_IMAGE_WIDTH
                && height / (sample * 2) >= MAX_IMAGE_HEIGHT) {
            sample *= 2;
        }
        return sample;
    }

    /** Vrai si les octets commencent comme un JPEG ou un PNG. */
    static boolean looksLikeImage(byte[] data) {
        if (data == null || data.length < 4) {
            return false;
        }
        boolean jpeg = (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8;
        boolean png = (data[0] & 0xFF) == 0x89 && data[1] == 'P'
                && data[2] == 'N' && data[3] == 'G';
        return jpeg || png;
    }

    /** Timeout effectif borné par le temps restant du budget. */
    static int boundedTimeout(int wantedMs, long remainingMs) {
        if (remainingMs <= 0) {
            return 0;
        }
        return (int) Math.min(wantedMs, Math.max(250L, remainingMs));
    }

    /** Faut-il tenter l'URL de repli avec le temps restant ? */
    static boolean shouldTryFallback(long remainingMs) {
        return remainingMs >= FALLBACK_MIN_REMAINING_MS;
    }

    /**
     * Texte d'état du widget caméra. {@code time} = heure HH:mm de la
     * dernière image réussie, ou null si aucune.
     */
    static String cameraStatus(boolean online, String time, boolean hasImage) {
        if (online) {
            return time == null ? I18n.t("Image à jour") : I18n.t("Mis à jour à ") + time;
        }
        if (hasImage && time != null) {
            return I18n.t("Caméra hors ligne · dernière image de ") + time;
        }
        return I18n.t("Caméra hors ligne · même Wi-Fi ou Tailscale, imprimante allumée");
    }

    // ---- Suivi d'impression + boutons du widget caméra (v7.2) ----

    /** Libellé d'état court pour le bandeau suivi. */
    static String trackingStateLabel(String state) {
        if ("printing".equals(state)) {
            return I18n.t("En impression");
        }
        if ("paused".equals(state)) {
            return I18n.t("En pause");
        }
        if ("standby".equals(state)) {
            return I18n.t("Prêt");
        }
        if ("complete".equals(state)) {
            return I18n.t("Terminée");
        }
        if ("cancelled".equals(state)) {
            return I18n.t("Annulée");
        }
        if ("error".equals(state)) {
            return I18n.t("Erreur");
        }
        if ("offline".equals(state)) {
            return "Hors ligne";
        }
        return I18n.t("État inconnu");
    }

    /**
     * Ligne de suivi : « En impression · 26 % · restant 1 h 54 ·
     * couche 66/145 ». Chaque morceau absent est simplement omis.
     */
    static String trackingText(String state, int percent, String remainingLabel,
                               int currentLayer, int totalLayer) {
        StringBuilder text = new StringBuilder(trackingStateLabel(state));
        boolean active = "printing".equals(state) || "paused".equals(state);
        if (active && percent >= 0) {
            text.append(" · ").append(percent).append(" %");
        }
        if (active && remainingLabel != null && !remainingLabel.isEmpty()
                && !"—".equals(remainingLabel)) {
            text.append(" · reste ").append(remainingLabel);
        }
        if (active && currentLayer >= 0) {
            text.append(I18n.t(" · couche ")).append(currentLayer);
            if (totalLayer > 0) {
                text.append("/").append(totalLayer);
            }
        }
        return text.toString();
    }

    /** Commande du bouton selon l'état réel, ou null si inactive. */
    static String commandForState(String state) {
        if ("printing".equals(state)) {
            return "pause";
        }
        if ("paused".equals(state)) {
            return "resume";
        }
        return null;
    }

    /** Libellé du bouton Pause/Reprendre, retour d'action compris. */
    static String pauseButtonLabel(String state, String pendingAction) {
        if ("pause".equals(pendingAction)) {
            return "⏸  Pause…";
        }
        if ("resume".equals(pendingAction)) {
            return "▶  Reprise…";
        }
        return "paused".equals(state) ? I18n.t("▶  Reprendre") : "⏸  Pause";
    }

    /** Bouton actif seulement en impression/pause et hors commande. */
    static boolean pauseButtonEnabled(String state, boolean commandInFlight) {
        return !commandInFlight && commandForState(state) != null;
    }

    /** Anti-double-tap : un tap accepté par fenêtre minimale. */
    static boolean shouldAcceptTap(long nowMs, long lastTapMs, long minIntervalMs) {
        return lastTapMs <= 0 || nowMs - lastTapMs >= minIntervalMs;
    }

    /** Retour visible du bouton Capture. */
    static String captureFeedback(boolean success, boolean permissionMissing) {
        if (success) {
            return I18n.t("Photo enregistrée dans la galerie");
        }
        if (permissionMissing) {
            return I18n.t("Photo : autorise le stockage via le bouton Photo de l'app");
        }
        return I18n.t("Photo impossible · imprimante injoignable ?");
    }

    /** Retour visible après Pause/Reprendre. */
    static String commandFeedback(String action, boolean success, String stateAfter) {
        if (!success) {
            return "pause".equals(action)
                    ? I18n.t("Pause impossible · réessaie")
                    : I18n.t("Reprise impossible · réessaie");
        }
        if ("paused".equals(stateAfter)) {
            return I18n.t("En pause");
        }
        if ("printing".equals(stateAfter)) {
            return I18n.t("Impression reprise");
        }
        return "pause".equals(action) ? I18n.t("Pause envoyée") : I18n.t("Reprise envoyée");
    }

    /** La dernière image en cache appartient-elle à l'imprimante active ? */
    static boolean cacheBelongsTo(String cacheOwnerUrl, String activeUrl) {
        // Cache d'avant la v7.1 (sans propriétaire) : accepté une fois,
        // il sera réécrit avec propriétaire au prochain succès.
        return cacheOwnerUrl == null || cacheOwnerUrl.isEmpty()
                || cacheOwnerUrl.equals(activeUrl);
    }

    // ---- Nettoyage, layout, repli image (v7.3) ----

    /**
     * Nom de fichier lisible pour le widget : basename, extension
     * retirée, préfixe hash hexadécimal (8 à 32 caractères suivi de
     * _ ou -) retiré, suffixes techniques (_U1, _SnapmakerU1,
     * _Snapmaker, paramètres slicer après le nom) retirés.
     * « dcae300e6b9b_DoomFaceSmall_U1.gcode » -> « DoomFaceSmall ».
     */
    static String cleanFileName(String filename) {
        if (filename == null) {
            return "";
        }
        String name = filename.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        String[] extensions = {".gcode", ".gco", ".bgcode", ".3mf", ".stl"};
        for (String ext : extensions) {
            if (lower.endsWith(ext)) {
                name = name.substring(0, name.length() - ext.length());
                break;
            }
        }
        // Préfixe hash : 8-32 hexadécimaux puis _ ou -.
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
        // Suffixes techniques connus, répétés si besoin.
        String[] suffixes = {"_SnapmakerU1", "-SnapmakerU1", "_Snapmaker",
                "-Snapmaker", "_U1", "-U1", "_u1", "-u1"};
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String suffix : suffixes) {
                if (name.endsWith(suffix) && name.length() > suffix.length()) {
                    name = name.substring(0, name.length() - suffix.length());
                    stripped = true;
                }
            }
        }
        return name.trim();
    }

    /**
     * Choix du layout selon la hauteur du widget (dp). Les options
     * Android donnent minHeight (paysage) et maxHeight (portrait) :
     * le grand layout dès qu'une des deux atteint le seuil.
     */
    static int layoutVariant(int minHeightDp, int maxHeightDp) {
        return Math.max(minHeightDp, maxHeightDp) >= LARGE_MIN_HEIGHT_DP
                ? LAYOUT_LARGE : LAYOUT_COMPACT;
    }

    /**
     * Extrait la première image JPEG complète d'un flux MJPEG
     * (multipart ou brut) : du marqueur SOI (FF D8) au premier
     * marqueur EOI (FF D9) inclus. Null si incomplète.
     */
    static byte[] extractFirstJpeg(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        int start = -1;
        for (int i = 0; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD8) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return null;
        }
        for (int i = start + 2; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD9) {
                int end = i + 2;
                byte[] jpeg = new byte[end - start];
                System.arraycopy(data, start, jpeg, 0, jpeg.length);
                return jpeg;
            }
        }
        return null;
    }

    /**
     * Orientation EXIF (1-8) d'un JPEG, 1 si absente/illisible.
     * BitmapFactory ignore l'EXIF : sans ça, une image tournée
     * resterait tournée dans le widget.
     */
    static int jpegExifOrientation(byte[] data) {
        try {
            if (data == null || data.length < 4
                    || (data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) {
                return 1;
            }
            int pos = 2;
            while (pos + 4 <= data.length) {
                if ((data[pos] & 0xFF) != 0xFF) {
                    return 1;
                }
                int marker = data[pos + 1] & 0xFF;
                if (marker == 0xDA || marker == 0xD9) {
                    return 1;
                }
                int length = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
                if (length < 2 || pos + 2 + length > data.length) {
                    return 1;
                }
                if (marker == 0xE1 && length >= 8
                        && data[pos + 4] == 'E' && data[pos + 5] == 'x'
                        && data[pos + 6] == 'i' && data[pos + 7] == 'f') {
                    return exifOrientationFromTiff(data, pos + 4 + 6,
                            pos + 2 + length);
                }
                pos += 2 + length;
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static int exifOrientationFromTiff(byte[] data, int tiff, int end) {
        if (tiff + 8 > end) {
            return 1;
        }
        boolean little;
        if (data[tiff] == 'I' && data[tiff + 1] == 'I') {
            little = true;
        } else if (data[tiff] == 'M' && data[tiff + 1] == 'M') {
            little = false;
        } else {
            return 1;
        }
        int ifd = tiff + (int) read32(data, tiff + 4, little);
        if (ifd + 2 > end) {
            return 1;
        }
        int entries = read16(data, ifd, little);
        for (int i = 0; i < entries; i++) {
            int entry = ifd + 2 + i * 12;
            if (entry + 12 > end) {
                return 1;
            }
            if (read16(data, entry, little) == 0x0112) {
                int value = read16(data, entry + 8, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int read16(byte[] data, int pos, boolean little) {
        int a = data[pos] & 0xFF;
        int b = data[pos + 1] & 0xFF;
        return little ? a | (b << 8) : (a << 8) | b;
    }

    private static long read32(byte[] data, int pos, boolean little) {
        long a = data[pos] & 0xFFL;
        long b = data[pos + 1] & 0xFFL;
        long c = data[pos + 2] & 0xFFL;
        long d = data[pos + 3] & 0xFFL;
        return little ? a | (b << 8) | (c << 16) | (d << 24)
                : (a << 24) | (b << 16) | (c << 8) | d;
    }

    /** Image trop petite pour être la caméra (placeholder/erreur). */
    static boolean plausibleCameraSize(int width, int height) {
        return width >= 160 && height >= 90;
    }

    /** Cadence temps réel valide la plus proche du choix. */
    static long normalizeRealtimeCadence(long cadenceMs) {
        if (cadenceMs <= 0) {
            return REALTIME_DEFAULT_MS;
        }
        if (cadenceMs < 3_500L) {
            return 3_000L;
        }
        if (cadenceMs < 4_500L) {
            return 4_000L;
        }
        if (cadenceMs <= 30_000L) {
            return 5_000L;
        }
        return 60_000L;
    }

    static String realtimeCadenceLabel(long cadenceMs) {
        long cadence = normalizeRealtimeCadence(cadenceMs);
        if (cadence == 60_000L) {
            return "1 minute";
        }
        return (cadence / 1000L) + I18n.t(" secondes");
    }

    /**
     * Le service temps réel doit-il tourner ? Seulement si le
     * réglage est activé ET un widget caméra est posé. L'écran
     * éteint ne l'arrête pas (reprise immédiate au déverrouillage)
     * mais suspend ses requêtes : voir realtimeActive.
     */
    static boolean shouldRunRealtime(boolean enabled, int widgetCount) {
        return enabled && widgetCount > 0;
    }

    /** Requêtes temps réel autorisées maintenant ? */
    static boolean realtimeActive(boolean enabled, int widgetCount,
                                  boolean screenOn) {
        return shouldRunRealtime(enabled, widgetCount) && screenOn;
    }

    /**
     * Délai avant la prochaine image temps réel : cadence moins
     * le temps déjà passé à récupérer (plancher 500 ms, jamais
     * d'empilement) ; backoff doublé après échecs, plafonné à
     * 60 s, reprise automatique dès que le réseau revient.
     */
    static long realtimeDelayMs(boolean success, int consecutiveFailures,
                                long cadenceMs, long elapsedMs) {
        long cadence = normalizeRealtimeCadence(cadenceMs);
        if (!success && consecutiveFailures > 0) {
            long delay = cadence;
            for (int i = 0; i < consecutiveFailures
                    && delay < REALTIME_MAX_BACKOFF_MS; i++) {
                delay *= 2;
            }
            return Math.min(delay, REALTIME_MAX_BACKOFF_MS);
        }
        return Math.max(500L, cadence - Math.max(0L, elapsedMs));
    }
}
