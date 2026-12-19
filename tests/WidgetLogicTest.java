package fr.fabrice.multiace;

/** Tests hors ligne de la logique des widgets (v7.3). */
public final class WidgetLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        dimensions();
        sampling();
        magic();
        budget();
        status();
        cache();
        autoRefresh();
        trackingAndButtons();
        redesign73();
        realtime73();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void dimensions() {
        check("petite image inchangée",
                dims(320, 240, 320, 240));
        check("1080p borné 560x315", dims(1920, 1080, 560, 315));
        check("portrait borné", dims(720, 1280, 177, 315));
        check("invalide", dims(0, 100, 0, 0));
        check("poids RGB565 sous 400 Ko",
                WidgetLogic.MAX_IMAGE_WIDTH * WidgetLogic.MAX_IMAGE_HEIGHT * 2 < 400_000);
    }

    private static boolean dims(int w, int h, int ew, int eh) {
        int[] d = WidgetLogic.scaledDimensions(w, h);
        return d[0] == ew && d[1] == eh;
    }

    private static void sampling() {
        check("sample 640x360 = 1", WidgetLogic.sampleSize(640, 360) == 1);
        check("sample 1920x1080 = 2", WidgetLogic.sampleSize(1920, 1080) == 2);
        check("sample 3840x2160 = 4", WidgetLogic.sampleSize(3840, 2160) == 4);
    }

    private static void magic() {
        check("jpeg", WidgetLogic.looksLikeImage(
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}));
        check("png", WidgetLogic.looksLikeImage(
                new byte[]{(byte) 0x89, 'P', 'N', 'G'}));
        check("html refusé", !WidgetLogic.looksLikeImage(
                "<html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        check("null refusé", !WidgetLogic.looksLikeImage(null));
        check("court refusé", !WidgetLogic.looksLikeImage(new byte[]{1, 2}));
    }

    private static void budget() {
        check("timeout nominal", WidgetLogic.boundedTimeout(3000, 9000) == 3000);
        check("timeout borné", WidgetLogic.boundedTimeout(4000, 1200) == 1200);
        check("timeout plancher", WidgetLogic.boundedTimeout(4000, 100) == 250);
        check("timeout épuisé", WidgetLogic.boundedTimeout(4000, 0) == 0);
        check("repli si temps", WidgetLogic.shouldTryFallback(2000));
        check("pas de repli si trop tard", !WidgetLogic.shouldTryFallback(1000));
        check("budget sous limite broadcast", WidgetLogic.FETCH_BUDGET_MS < 10_000);
    }

    private static void status() {
        check("en ligne daté",
                "Mis à jour à 18:42".equals(WidgetLogic.cameraStatus(true, "18:42", true)));
        check("en ligne sans heure",
                "Image à jour".equals(WidgetLogic.cameraStatus(true, null, true)));
        check("hors ligne avec image datée",
                WidgetLogic.cameraStatus(false, "18:42", true)
                        .contains("dernière image de 18:42"));
        check("hors ligne sans image",
                WidgetLogic.cameraStatus(false, null, false).startsWith("Caméra hors ligne"));
        check("hors ligne image sans heure",
                WidgetLogic.cameraStatus(false, null, true).contains("Tailscale"));
    }

    private static void cache() {
        check("même imprimante", WidgetLogic.cacheBelongsTo("http://a", "http://a"));
        check("autre imprimante refusée",
                !WidgetLogic.cacheBelongsTo("http://a", "http://b"));
        check("ancien cache accepté", WidgetLogic.cacheBelongsTo(null, "http://b"));
    }

    private static void autoRefresh() {
        // Cadence : défaut rapide, normalisation.
        check("cadence défaut 60 s", WidgetLogic.CADENCE_FAST_MS == 60_000L);
        check("cadence inconnue -> rapide",
                WidgetLogic.normalizeCadence(0) == WidgetLogic.CADENCE_FAST_MS);
        check("cadence 5 min conservée",
                WidgetLogic.normalizeCadence(300_000L) == WidgetLogic.CADENCE_SLOW_MS);
        check("libellé 1 minute", "1 minute".equals(WidgetLogic.cadenceLabel(60_000L)));
        check("libellé 5 minutes", "5 minutes".equals(WidgetLogic.cadenceLabel(300_000L)));
        // Anti-rafale : déclencheurs rapprochés ignorés, forcé toujours.
        long t0 = 1_000_000L;
        check("jamais tenté -> récupérer",
                WidgetLogic.shouldAutoFetch(t0, 0, 60_000L, false));
        check("10 s après -> anti-rafale",
                !WidgetLogic.shouldAutoFetch(t0 + 10_000L, t0, 60_000L, false));
        check("44 s après -> encore anti-rafale",
                !WidgetLogic.shouldAutoFetch(t0 + 44_000L, t0, 60_000L, false));
        check("45 s après -> récupérer",
                WidgetLogic.shouldAutoFetch(t0 + 45_000L, t0, 60_000L, false));
        check("60 s après -> récupérer",
                WidgetLogic.shouldAutoFetch(t0 + 60_000L, t0, 60_000L, false));
        check("forcé malgré anti-rafale",
                WidgetLogic.shouldAutoFetch(t0 + 1_000L, t0, 60_000L, true));
        check("cadence 5 min anti-rafale 2 min",
                !WidgetLogic.shouldAutoFetch(t0 + 120_000L, t0, 300_000L, false));
        check("cadence 5 min à échéance",
                WidgetLogic.shouldAutoFetch(t0 + 300_000L, t0, 300_000L, false));
        // Délai jusqu'à la prochaine échéance, sans repoussage.
        check("délai jamais tenté ~1 s",
                WidgetLogic.delayUntilNextMs(t0, 0, 60_000L) == 1_000L);
        check("délai à mi-cadence 30 s",
                WidgetLogic.delayUntilNextMs(t0 + 30_000L, t0, 60_000L) == 30_000L);
        check("délai en retard -> 1 s",
                WidgetLogic.delayUntilNextMs(t0 + 600_000L, t0, 60_000L) == 1_000L);
        // Backoff borné, reprise toujours automatique.
        check("succès -> cadence", WidgetLogic.nextDelayMs(true, 0, 60_000L) == 60_000L);
        check("1er échec -> cadence", WidgetLogic.nextDelayMs(false, 1, 60_000L) == 60_000L);
        check("2e échec -> 120 s", WidgetLogic.nextDelayMs(false, 2, 60_000L) == 120_000L);
        check("3e échec -> 240 s", WidgetLogic.nextDelayMs(false, 3, 60_000L) == 240_000L);
        check("échecs répétés -> plafond 300 s",
                WidgetLogic.nextDelayMs(false, 9, 60_000L) == 300_000L);
        check("cadence lente échec -> 300 s",
                WidgetLogic.nextDelayMs(false, 4, 300_000L) == 300_000L);
        // Choix du mode d'alarme exact / allowWhileIdle.
        check("avant Android 12 exacte sans permission",
                WidgetLogic.alarmMode(30, false) == WidgetLogic.ALARM_EXACT);
        check("Android 12+ autorisée exacte",
                WidgetLogic.alarmMode(35, true) == WidgetLogic.ALARM_EXACT);
        check("Android 12+ non autorisée repli allowWhileIdle",
                WidgetLogic.alarmMode(35, false) == WidgetLogic.ALARM_ALLOW_WHILE_IDLE);
    }

    private static void trackingAndButtons() {
        // Textes de suivi.
        check("suivi impression complet",
                "En impression · 26 % · reste 1 h 54 · couche 66/145".equals(
                        WidgetLogic.trackingText("printing", 26, "1 h 54", 66, 145)));
        check("suivi pause sans couche totale",
                "En pause · 26 % · reste 1 h 54 · couche 66".equals(
                        WidgetLogic.trackingText("paused", 26, "1 h 54", 66, -1)));
        check("suivi prêt sans chiffres",
                "Prêt".equals(WidgetLogic.trackingText("standby", -1, null, -1, -1)));
        check("suivi hors ligne",
                "Hors ligne".equals(WidgetLogic.trackingText("offline", -1, null, -1, -1)));
        check("suivi restant inconnu omis",
                "En impression · 10 %".equals(
                        WidgetLogic.trackingText("printing", 10, "—", -1, -1)));
        // Bouton Pause/Reprendre selon l'état réel.
        check("printing -> pause", "pause".equals(WidgetLogic.commandForState("printing")));
        check("paused -> resume", "resume".equals(WidgetLogic.commandForState("paused")));
        check("standby -> aucune commande", WidgetLogic.commandForState("standby") == null);
        check("offline -> aucune commande", WidgetLogic.commandForState("offline") == null);
        check("libellé Pause", "⏸  Pause".equals(WidgetLogic.pauseButtonLabel("printing", null)));
        check("libellé Reprendre",
                "▶  Reprendre".equals(WidgetLogic.pauseButtonLabel("paused", null)));
        check("libellé Pause…", "⏸  Pause…".equals(
                WidgetLogic.pauseButtonLabel("printing", "pause")));
        check("libellé Reprise…", "▶  Reprise…".equals(
                WidgetLogic.pauseButtonLabel("paused", "resume")));
        check("bouton actif en impression", WidgetLogic.pauseButtonEnabled("printing", false));
        check("bouton actif en pause", WidgetLogic.pauseButtonEnabled("paused", false));
        check("bouton inactif prêt", !WidgetLogic.pauseButtonEnabled("standby", false));
        check("bouton inactif pendant commande",
                !WidgetLogic.pauseButtonEnabled("printing", true));
        // Anti-double-tap.
        check("premier tap accepté", WidgetLogic.shouldAcceptTap(100_000L, 0, 3_000L));
        check("double tap refusé", !WidgetLogic.shouldAcceptTap(101_000L, 100_000L, 3_000L));
        check("tap après fenêtre accepté",
                WidgetLogic.shouldAcceptTap(103_000L, 100_000L, 3_000L));
        // Retours Capture et commande.
        check("capture succès", WidgetLogic.captureFeedback(true, false)
                .contains("Photo enregistrée"));
        check("capture permission", WidgetLogic.captureFeedback(false, true)
                .contains("autorise le stockage"));
        check("capture échec réseau", WidgetLogic.captureFeedback(false, false)
                .contains("Photo impossible"));
        check("pause confirmée", "En pause".equals(
                WidgetLogic.commandFeedback("pause", true, "paused")));
        check("reprise confirmée", "Impression reprise".equals(
                WidgetLogic.commandFeedback("resume", true, "printing")));
        check("pause échec", WidgetLogic.commandFeedback("pause", false, null)
                .contains("Pause impossible"));
        check("reprise échec", WidgetLogic.commandFeedback("resume", false, null)
                .contains("Reprise impossible"));
    }


    private static void redesign73() {
        // Nettoyage du nom de fichier.
        check("hash + suffixe retirés", "DoomFaceSmall".equals(
                WidgetLogic.cleanFileName("dcae300e6b9b_DoomFaceSmall_U1.gcode")));
        check("chemin + extension retirés", "Piece test".equals(
                WidgetLogic.cleanFileName("dossier/Piece test.gcode")));
        check("nom simple inchangé", "Benchy".equals(
                WidgetLogic.cleanFileName("Benchy.gcode")));
        check("hash court conservé", "abc123_Piece".equals(
                WidgetLogic.cleanFileName("abc123_Piece.gcode")));
        check("suffixe SnapmakerU1 retiré", "Support".equals(
                WidgetLogic.cleanFileName("Support-SnapmakerU1.3mf")));
        check("null -> vide", WidgetLogic.cleanFileName(null).isEmpty());
        check("vide -> vide", WidgetLogic.cleanFileName("  ").isEmpty());
        // Choix du layout selon la hauteur.
        check("4x2 compact", WidgetLogic.layoutVariant(110, 170)
                == WidgetLogic.LAYOUT_COMPACT);
        check("4x3 grand", WidgetLogic.layoutVariant(170, 250)
                == WidgetLogic.LAYOUT_LARGE);
        check("seuil exact grand", WidgetLogic.layoutVariant(90, 210)
                == WidgetLogic.LAYOUT_LARGE);
        check("options absentes compact", WidgetLogic.layoutVariant(0, 0)
                == WidgetLogic.LAYOUT_COMPACT);
        // Première image MJPEG.
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3,
                (byte) 0xFF, (byte) 0xD9};
        byte[] multipart = ("--frame\r\nContent-Type: image/jpeg\r\n\r\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] stream = new byte[multipart.length + jpeg.length + 4];
        System.arraycopy(multipart, 0, stream, 0, multipart.length);
        System.arraycopy(jpeg, 0, stream, multipart.length, jpeg.length);
        byte[] extracted = WidgetLogic.extractFirstJpeg(stream);
        check("mjpeg première image extraite",
                extracted != null && extracted.length == jpeg.length
                        && extracted[2] == 1);
        check("mjpeg incomplet refusé", WidgetLogic.extractFirstJpeg(
                new byte[]{(byte) 0xFF, (byte) 0xD8, 1}) == null);
        check("mjpeg sans image refusé", WidgetLogic.extractFirstJpeg(
                "pas une image".getBytes(
                        java.nio.charset.StandardCharsets.UTF_8)) == null);
        // Orientation EXIF.
        check("exif absent -> 1", WidgetLogic.jpegExifOrientation(jpeg) == 1);
        check("exif 6 lu", WidgetLogic.jpegExifOrientation(
                jpegWithExifOrientation(6)) == 6);
        check("exif 3 lu", WidgetLogic.jpegExifOrientation(
                jpegWithExifOrientation(3)) == 3);
        check("exif invalide -> 1", WidgetLogic.jpegExifOrientation(
                new byte[]{1, 2, 3, 4}) == 1);
        // Taille plausible caméra.
        check("640x360 plausible", WidgetLogic.plausibleCameraSize(640, 360));
        check("placeholder refusé", !WidgetLogic.plausibleCameraSize(64, 64));
        // Texte hors ligne explicite.
        check("caméra hors ligne datée",
                "Caméra hors ligne · dernière image de 19:13".equals(
                        WidgetLogic.cameraStatus(false, "19:13", true)));
    }

    /** JPEG minimal avec APP1 EXIF little-endian, orientation donnée. */
    private static byte[] jpegWithExifOrientation(int orientation) {
        // SOI, APP1(len=34) "Exif\0\0" TIFF II, IFD0 à 8, 1 entrée
        // tag 0x0112 type SHORT count 1 valeur orientation, EOI.
        byte[] data = new byte[2 + 2 + 2 + 6 + 8 + 2 + 12 + 4 + 2];
        int i = 0;
        data[i++] = (byte) 0xFF; data[i++] = (byte) 0xD8;
        data[i++] = (byte) 0xFF; data[i++] = (byte) 0xE1;
        data[i++] = 0; data[i++] = 34;
        data[i++] = 'E'; data[i++] = 'x'; data[i++] = 'i'; data[i++] = 'f';
        data[i++] = 0; data[i++] = 0;
        data[i++] = 'I'; data[i++] = 'I'; data[i++] = 42; data[i++] = 0;
        data[i++] = 8; data[i++] = 0; data[i++] = 0; data[i++] = 0;
        data[i++] = 1; data[i++] = 0;
        data[i++] = 0x12; data[i++] = 0x01;
        data[i++] = 3; data[i++] = 0;
        data[i++] = 1; data[i++] = 0; data[i++] = 0; data[i++] = 0;
        data[i++] = (byte) orientation; data[i++] = 0; data[i++] = 0; data[i++] = 0;
        data[i++] = 0; data[i++] = 0; data[i++] = 0; data[i++] = 0;
        data[i++] = (byte) 0xFF; data[i++] = (byte) 0xD9;
        return data;
    }


    private static void realtime73() {
        // Cadence temps réel : défaut 4 s, choix 3/4/5/60.
        check("temps réel défaut 4 s",
                WidgetLogic.REALTIME_DEFAULT_MS == 4_000L);
        check("temps réel inconnu -> défaut",
                WidgetLogic.normalizeRealtimeCadence(0) == 4_000L);
        check("temps réel 3 s", WidgetLogic.normalizeRealtimeCadence(3_000L) == 3_000L);
        check("temps réel 5 s", WidgetLogic.normalizeRealtimeCadence(5_000L) == 5_000L);
        check("temps réel 1 min",
                WidgetLogic.normalizeRealtimeCadence(60_000L) == 60_000L);
        check("libellé 4 secondes",
                "4 secondes".equals(WidgetLogic.realtimeCadenceLabel(4_000L)));
        check("libellé 1 minute",
                "1 minute".equals(WidgetLogic.realtimeCadenceLabel(60_000L)));
        // Démarrage/arrêt service : réglage + widget posé.
        check("service si activé et widget posé",
                WidgetLogic.shouldRunRealtime(true, 1));
        check("pas de service sans widget",
                !WidgetLogic.shouldRunRealtime(true, 0));
        check("pas de service si désactivé",
                !WidgetLogic.shouldRunRealtime(false, 1));
        // Écran allumé/éteint.
        check("requêtes écran allumé",
                WidgetLogic.realtimeActive(true, 1, true));
        check("aucune requête écran éteint",
                !WidgetLogic.realtimeActive(true, 1, false));
        // Délai : cadence moins temps de récupération, plancher.
        check("délai nominal 4 s - 1 s",
                WidgetLogic.realtimeDelayMs(true, 0, 4_000L, 1_000L) == 3_000L);
        check("délai plancher si récupération lente",
                WidgetLogic.realtimeDelayMs(true, 0, 3_000L, 9_000L) == 500L);
        check("délai cadence 1 min",
                WidgetLogic.realtimeDelayMs(true, 0, 60_000L, 2_000L) == 58_000L);
        // Backoff échecs, plafond 60 s, reprise auto.
        check("backoff 1er échec 8 s",
                WidgetLogic.realtimeDelayMs(false, 1, 4_000L, 500L) == 8_000L);
        check("backoff 2e échec 16 s",
                WidgetLogic.realtimeDelayMs(false, 2, 4_000L, 500L) == 16_000L);
        check("backoff plafonné 60 s",
                WidgetLogic.realtimeDelayMs(false, 9, 4_000L, 500L) == 60_000L);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC: " + name);
        }
    }
}