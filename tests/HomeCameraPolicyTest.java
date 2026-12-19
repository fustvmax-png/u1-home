package fr.fabrice.multiace;

/**
 * Tests hors ligne de la politique caméra Accueil (v4.2) : le WebRTC
 * est le comportement normal, le snapshot n'est qu'un repli
 * temporaire avec nouvel essai automatique, et une simple lenteur de
 * démarrage ne fait jamais basculer en snapshot.
 *
 *   javac -encoding UTF-8 -d /tmp/multiace-test \
 *       src/fr/fabrice/multiace/HomeCameraPolicy.java \
 *       tests/HomeCameraPolicyTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.HomeCameraPolicyTest
 */
public final class HomeCameraPolicyTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        showAlwaysLoadsWebRtcFirst();
        transientErrorsRetryPageThenFallbackThenWebRtc();
        fallbackNeverSurvivesNewShow();
        slowStartDoesNotFallback();
        silentFailureFallbacksAfterGraceAndRetries();
        videoLiveDetection();
        retryDelaysAreBounded();
        hideRearmsEverything();
        labels();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void showAlwaysLoadsWebRtcFirst() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        check("arrêt au départ", p.mode() == HomeCameraPolicy.Mode.STOPPED);
        check("affichage charge WebRTC",
                p.onShow(1000, false) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("mode chargement",
                p.mode() == HomeCameraPolicy.Mode.WEBRTC_LOADING);
        check("réaffichage sans force ne recharge pas",
                p.onShow(2000, false) == HomeCameraPolicy.Action.NONE);
        p.onVideoLive();
        check("vidéo en lecture", p.mode() == HomeCameraPolicy.Mode.WEBRTC_LIVE);
        check("déjà en lecture, pas de rechargement",
                p.onShow(3000, false) == HomeCameraPolicy.Action.NONE);
        check("↻ force le rechargement WebRTC",
                p.onShow(4000, true) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("compteur remis à zéro sur ↻", p.consecutiveFailures() == 0);
    }

    private static void transientErrorsRetryPageThenFallbackThenWebRtc() {
        // Cas Fabrice : démarrage avant que Tailscale soit monté,
        // la page échoue tout de suite. Avant la v4.2, l'Accueil
        // restait en snapshot toute la session.
        HomeCameraPolicy p = new HomeCameraPolicy();
        p.onShow(0, false);
        check("1re erreur : nouvel essai de page",
                p.onPageError(500)
                        == HomeCameraPolicy.Action.SCHEDULE_PAGE_RETRY);
        check("toujours en mode WebRTC, pas snapshot", !p.isFallback());
        check("délai 1re erreur 4 s", p.pageRetryDelayMs() == 4000L);
        check("erreur en double ignorée pendant l'attente",
                p.onPageError(600) == HomeCameraPolicy.Action.NONE);
        check("nouvel essai charge WebRTC",
                p.onRetryDue(4500) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("2e erreur : nouvel essai de page",
                p.onPageError(5000)
                        == HomeCameraPolicy.Action.SCHEDULE_PAGE_RETRY);
        check("délai 2e erreur 8 s", p.pageRetryDelayMs() == 8000L);
        p.onRetryDue(13000);
        check("3e erreur : repli snapshot temporaire",
                p.onPageError(13500)
                        == HomeCameraPolicy.Action
                                .SHOW_SNAPSHOT_AND_SCHEDULE_RETRY);
        check("mode snapshot", p.isFallback());
        check("retour WebRTC programmé à 15 s",
                p.fallbackRetryDelayMs() == 15000L);
        check("le nouvel essai recharge le WebRTC",
                p.onRetryDue(28500) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("plus en snapshot", !p.isFallback());
        p.onVideoLive();
        check("vidéo revenue en lecture",
                p.mode() == HomeCameraPolicy.Mode.WEBRTC_LIVE);
        check("compteur remis à zéro", p.consecutiveFailures() == 0);
    }

    private static void fallbackNeverSurvivesNewShow() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        p.onShow(0, false);
        p.onPageError(100);
        p.onRetryDue(4100);
        p.onPageError(4200);
        p.onRetryDue(12200);
        p.onPageError(12300);
        check("en snapshot après 3 échecs", p.isFallback());
        // Retour sur l'Accueil / premier plan : WebRTC d'abord.
        check("nouvel affichage recharge WebRTC immédiatement",
                p.onShow(13000, false) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("plus en snapshot après affichage", !p.isFallback());
        check("compteur réarmé à l'affichage", p.consecutiveFailures() == 0);
    }

    private static void slowStartDoesNotFallback() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        p.onShow(0, false);
        // 5G + Tailscale : 10 s, 20 s, 29 s sans vidéo = lenteur,
        // pas un échec.
        check("10 s : pas de repli",
                p.onVideoStartTimeout(10000) == HomeCameraPolicy.Action.NONE);
        check("20 s : pas de repli",
                p.onVideoStartTimeout(20000) == HomeCameraPolicy.Action.NONE);
        check("29 s : pas de repli",
                p.onVideoStartTimeout(29999) == HomeCameraPolicy.Action.NONE);
        check("toujours en chargement WebRTC",
                p.mode() == HomeCameraPolicy.Mode.WEBRTC_LOADING);
        p.onVideoLive();
        check("vidéo lente mais en lecture",
                p.mode() == HomeCameraPolicy.Mode.WEBRTC_LIVE);
        check("pas de timeout une fois en lecture",
                p.onVideoStartTimeout(120000) == HomeCameraPolicy.Action.NONE);
    }

    private static void silentFailureFallbacksAfterGraceAndRetries() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        p.onShow(0, false);
        check("30 s sans vidéo : repli temporaire",
                p.onVideoStartTimeout(30000)
                        == HomeCameraPolicy.Action
                                .SHOW_SNAPSHOT_AND_SCHEDULE_RETRY);
        check("nouvel essai programmé", p.isRetryPending());
        check("retour WebRTC après délai",
                p.onRetryDue(45000) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        // Échec silencieux répété : délai croissant mais borné.
        p.onVideoStartTimeout(75000);
        check("2e repli : délai 15 s", p.fallbackRetryDelayMs() == 15000L);
        p.onRetryDue(90000);
        p.onVideoStartTimeout(120000);
        check("3e repli : délai 15 s", p.fallbackRetryDelayMs() == 15000L);
        p.onRetryDue(135000);
        p.onVideoStartTimeout(165000);
        check("4e repli : délai 30 s", p.fallbackRetryDelayMs() == 30000L);
        p.onRetryDue(195000);
        p.onVideoStartTimeout(225000);
        check("5e repli : délai plafonné 60 s",
                p.fallbackRetryDelayMs() == 60000L);
        check("toujours un nouvel essai, jamais permanent",
                p.onRetryDue(285000) == HomeCameraPolicy.Action.LOAD_WEBRTC);
    }

    private static void videoLiveDetection() {
        check("lecture confirmée (horloge avance)",
                HomeCameraPolicy.isVideoLive(4, false, 1280, 12.5, 12.0));
        check("premier échantillon déjà engagé",
                HomeCameraPolicy.isVideoLive(3, false, 1280, 1.2, -1));
        check("premier échantillon à zéro : pas encore",
                !HomeCameraPolicy.isVideoLive(3, false, 1280, 0.0, -1));
        check("en pause : pas en lecture",
                !HomeCameraPolicy.isVideoLive(4, true, 1280, 12.5, 12.0));
        check("readyState insuffisant",
                !HomeCameraPolicy.isVideoLive(1, false, 1280, 12.5, 12.0));
        check("pas de dimensions vidéo",
                !HomeCameraPolicy.isVideoLive(4, false, 0, 12.5, 12.0));
        check("horloge figée : player gelé",
                !HomeCameraPolicy.isVideoLive(4, false, 1280, 12.0, 12.0));
    }

    private static void retryDelaysAreBounded() {
        check("page retry 1 échec", HomeCameraPolicy.pageRetryDelayMs(1) == 4000L);
        check("page retry 2 échecs", HomeCameraPolicy.pageRetryDelayMs(2) == 8000L);
        check("snapshot retry 3 échecs",
                HomeCameraPolicy.fallbackRetryDelayMs(3) == 15000L);
        check("snapshot retry 4 échecs",
                HomeCameraPolicy.fallbackRetryDelayMs(4) == 30000L);
        check("snapshot retry 5 échecs",
                HomeCameraPolicy.fallbackRetryDelayMs(5) == 60000L);
        check("snapshot retry plafonné",
                HomeCameraPolicy.fallbackRetryDelayMs(50) == 60000L);
    }

    private static void hideRearmsEverything() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        p.onShow(0, false);
        int generation = p.generation();
        p.onPageError(100);
        p.onHide();
        check("arrêt hors Accueil", p.mode() == HomeCameraPolicy.Mode.STOPPED);
        check("génération incrémentée (callbacks périmés)",
                p.generation() > generation);
        check("erreur après arrêt ignorée",
                p.onPageError(200) == HomeCameraPolicy.Action.NONE);
        check("nouvel essai après arrêt ignoré",
                p.onRetryDue(10000) == HomeCameraPolicy.Action.NONE);
        check("retour Accueil recharge WebRTC",
                p.onShow(11000, false) == HomeCameraPolicy.Action.LOAD_WEBRTC);
        check("compteur réarmé", p.consecutiveFailures() == 0);
    }

    private static void labels() {
        HomeCameraPolicy p = new HomeCameraPolicy();
        check("libellé arrêt", "WebRTC".equals(p.label()));
        p.onShow(0, false);
        check("libellé chargement", "WebRTC…".equals(p.label()));
        p.onPageError(100);
        check("libellé reconnexion",
                "WebRTC · reconnexion…".equals(p.label()));
        p.onRetryDue(4100);
        p.onVideoLive();
        check("libellé en lecture", "● WebRTC".equals(p.label()));
        p.onShow(5000, true);
        p.onVideoStartTimeout(35000);
        check("libellé aperçu",
                "Aperçu · WebRTC bientôt".equals(p.label()));
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
