package fr.fabrice.multiace;

/**
 * Logique pure de l'aperçu caméra de l'Accueil (v4.2).
 *
 * Le WebRTC intégré (/webcam/webrtc) est le comportement normal et
 * persistant : chaque affichage de l'Accueil le charge en premier.
 * Le snapshot n'est qu'un repli temporaire, jamais un état permanent :
 * après un échec, le WebRTC est retenté automatiquement (délai
 * croissant borné), et immédiatement au retour sur l'Accueil, au
 * retour au premier plan ou sur ↻.
 *
 * Historique : jusqu'en v4.1, un booléen « WebRTC en échec » se
 * verrouillait au premier échec de la session (erreur transitoire au
 * démarrage avant que Tailscale soit monté, chargement annulé en
 * quittant l'onglet, hoquet 5G...) et l'Accueil restait en snapshot
 * jusqu'au ↻ manuel ou au changement de profil. Cette machine d'état
 * remplace ce verrou.
 *
 * Aucune dépendance Android : testable hors téléphone
 * (voir tests/HomeCameraPolicyTest.java). L'horloge est fournie par
 * l'appelant (millisecondes), ce qui rend les délais testables.
 */
final class HomeCameraPolicy {

    /** État de l'aperçu caméra de l'Accueil. */
    enum Mode {
        /** Hors Accueil / arrière-plan : aucune session. */
        STOPPED,
        /** Page /webcam/webrtc en cours de chargement ou vidéo pas
         *  encore confirmée en lecture (ou nouvel essai programmé). */
        WEBRTC_LOADING,
        /** Vidéo WebRTC confirmée en lecture. */
        WEBRTC_LIVE,
        /** Repli snapshot temporaire, nouvel essai WebRTC programmé. */
        SNAPSHOT_FALLBACK
    }

    /** Action à effectuer par l'activité après une transition. */
    enum Action {
        NONE,
        /** Charger (ou recharger) /webcam/webrtc dans la carte. */
        LOAD_WEBRTC,
        /** Échec de page : recharger le WebRTC après pageRetryDelayMs. */
        SCHEDULE_PAGE_RETRY,
        /** Basculer en snapshot et retenter le WebRTC après
         *  fallbackRetryDelayMs. */
        SHOW_SNAPSHOT_AND_SCHEDULE_RETRY
    }

    /**
     * Délai laissé au flux pour s'établir avant de conclure à un échec
     * silencieux (page chargée mais vidéo jamais en lecture, ou page
     * qui ne finit pas de charger). Long volontairement : en
     * 5G + Tailscale, le démarrage WebRTC peut être lent, et une
     * simple lenteur ne doit jamais faire basculer en snapshot.
     */
    static final long VIDEO_START_GRACE_MS = 30000L;

    /** Nombre d'échecs de page consécutifs avant repli snapshot. */
    static final int MAX_PAGE_ERRORS_BEFORE_FALLBACK = 3;

    private Mode mode = Mode.STOPPED;
    private int consecutiveFailures;
    private long attemptStartedAtMillis;
    private boolean retryPending;
    private int generation;

    Mode mode() {
        return mode;
    }

    boolean isFallback() {
        return mode == Mode.SNAPSHOT_FALLBACK;
    }

    boolean isRetryPending() {
        return retryPending;
    }

    int consecutiveFailures() {
        return consecutiveFailures;
    }

    /** Génération de la tentative courante (callbacks périmés ignorés). */
    int generation() {
        return generation;
    }

    long attemptStartedAtMillis() {
        return attemptStartedAtMillis;
    }

    /**
     * L'Accueil devient visible (ou retour au premier plan, ↻ si
     * force). Depuis l'arrêt ou le repli snapshot, on charge toujours
     * le WebRTC en premier, avec un compteur d'échecs remis à zéro :
     * le repli ne survit jamais à un nouvel affichage. Si le flux est
     * déjà en cours ou en lecture et qu'on ne force pas, on ne touche
     * à rien (pas de rechargement intempestif, pas de double session).
     */
    Action onShow(long nowMillis, boolean force) {
        if (!force && (mode == Mode.WEBRTC_LOADING
                || mode == Mode.WEBRTC_LIVE)) {
            return Action.NONE;
        }
        consecutiveFailures = 0;
        return startAttempt(nowMillis);
    }

    /** Hors Accueil / arrière-plan : session coupée, état réarmé. */
    void onHide() {
        mode = Mode.STOPPED;
        consecutiveFailures = 0;
        retryPending = false;
        generation++;
    }

    /**
     * Échec de chargement de la page WebRTC (frame principale,
     * tentative courante, Accueil visible : le filtrage des erreurs
     * périmées/annulées est fait par l'appelant). Les premiers échecs
     * retentent la page après un court délai — le cas typique est le
     * démarrage avant que le VPN Tailscale soit monté — puis le
     * snapshot prend le relais temporairement.
     */
    Action onPageError(long nowMillis) {
        if (mode != Mode.WEBRTC_LOADING && mode != Mode.WEBRTC_LIVE) {
            return Action.NONE;
        }
        if (retryPending) {
            return Action.NONE;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= MAX_PAGE_ERRORS_BEFORE_FALLBACK) {
            return enterFallback();
        }
        retryPending = true;
        return Action.SCHEDULE_PAGE_RETRY;
    }

    /**
     * Échec silencieux : le délai de grâce est écoulé sans vidéo en
     * lecture. Repli snapshot temporaire, nouvel essai programmé.
     */
    Action onVideoStartTimeout(long nowMillis) {
        if (mode != Mode.WEBRTC_LOADING || retryPending) {
            return Action.NONE;
        }
        if (nowMillis - attemptStartedAtMillis < VIDEO_START_GRACE_MS) {
            return Action.NONE;
        }
        consecutiveFailures++;
        return enterFallback();
    }

    /** Vidéo confirmée en lecture : état normal, compteurs remis à zéro. */
    void onVideoLive() {
        if (mode == Mode.WEBRTC_LOADING || mode == Mode.WEBRTC_LIVE) {
            mode = Mode.WEBRTC_LIVE;
            consecutiveFailures = 0;
            retryPending = false;
        }
    }

    /**
     * Le délai avant nouvel essai est écoulé (rechargement de page
     * après erreur, ou retour du snapshot vers le WebRTC). Le
     * compteur d'échecs est conservé pour faire croître le délai si
     * ça échoue encore ; il repart à zéro dès que la vidéo joue ou
     * au prochain affichage de l'Accueil.
     */
    Action onRetryDue(long nowMillis) {
        if (mode == Mode.SNAPSHOT_FALLBACK) {
            return startAttempt(nowMillis);
        }
        if (mode == Mode.WEBRTC_LOADING && retryPending) {
            return startAttempt(nowMillis);
        }
        return Action.NONE;
    }

    private Action startAttempt(long nowMillis) {
        mode = Mode.WEBRTC_LOADING;
        retryPending = false;
        attemptStartedAtMillis = nowMillis;
        generation++;
        return Action.LOAD_WEBRTC;
    }

    private Action enterFallback() {
        mode = Mode.SNAPSHOT_FALLBACK;
        retryPending = true;
        generation++;
        return Action.SHOW_SNAPSHOT_AND_SCHEDULE_RETRY;
    }

    /** Délai avant de recharger la page après une erreur (4 s, 8 s). */
    long pageRetryDelayMs() {
        return pageRetryDelayMs(consecutiveFailures);
    }

    static long pageRetryDelayMs(int failures) {
        if (failures <= 1) {
            return 4000L;
        }
        return 8000L;
    }

    /**
     * Délai en snapshot avant de retenter le WebRTC : 15 s, puis
     * 30 s, puis 60 s maximum. Jamais infini : le repli est toujours
     * temporaire.
     */
    long fallbackRetryDelayMs() {
        return fallbackRetryDelayMs(consecutiveFailures);
    }

    static long fallbackRetryDelayMs(int failures) {
        if (failures <= MAX_PAGE_ERRORS_BEFORE_FALLBACK) {
            return 15000L;
        }
        if (failures == MAX_PAGE_ERRORS_BEFORE_FALLBACK + 1) {
            return 30000L;
        }
        return 60000L;
    }

    /**
     * La vidéo est-elle réellement en lecture ? readyState >= 2
     * (données pour l'image courante), pas en pause, dimensions
     * connues, et horloge vidéo qui avance (ou déjà bien engagée au
     * premier échantillon). Une page chargée avec un player figé ou
     * noir ne compte pas comme WebRTC en lecture.
     */
    static boolean isVideoLive(int readyState, boolean paused,
                               int videoWidth, double currentTimeSeconds,
                               double previousTimeSeconds) {
        if (readyState < 2 || paused || videoWidth <= 0) {
            return false;
        }
        if (previousTimeSeconds < 0) {
            return currentTimeSeconds > 0.2;
        }
        return currentTimeSeconds > previousTimeSeconds + 0.05;
    }

    /** Libellé discret affiché sur la carte caméra. */
    String label() {
        switch (mode) {
            case WEBRTC_LIVE:
                return "● WebRTC";
            case SNAPSHOT_FALLBACK:
                return I18n.t("Aperçu · WebRTC bientôt");
            case WEBRTC_LOADING:
                return retryPending ? "WebRTC · reconnexion…" : "WebRTC…";
            case STOPPED:
            default:
                return "WebRTC";
        }
    }
}
