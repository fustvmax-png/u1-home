package fr.fabrice.multiace;

/**
 * Cadences adaptatives des rafraîchissements du tableau de bord.
 *
 * Principe : chaque flux est single-flight (une seule requête en vol,
 * jamais d'empilement) et la pause entre deux requêtes s'adapte au
 * temps de réponse mesuré. Sur un lien rapide (Wi-Fi local) on vise
 * la période cible ; sur un lien lent (5G + Tailscale) on espace les
 * requêtes au lieu d'accumuler du retard, pour toujours afficher la
 * donnée la plus fraîche possible plutôt qu'une file de réponses
 * périmées. Sans dépendance Android : testé hors ligne.
 */
final class PollingPolicy {

    private PollingPolicy() {
    }

    /**
     * Pause avant la prochaine requête de données impression.
     * Cible ~1 s entre débuts de requête quand le lien suit ; si la
     * réponse a pris plus longtemps, courte respiration seulement
     * (la donnée affichée est déjà vieille du temps de réponse).
     */
    static long statusDelayMs(long roundTripMs, int consecutiveFailures) {
        if (consecutiveFailures > 0) {
            // Backoff borné : 1 s, 2 s, 4 s, puis 5 s max.
            long backoff = 1000L << Math.min(consecutiveFailures - 1, 3);
            return Math.min(backoff, 5000L);
        }
        long delay = 1000L - roundTripMs;
        if (delay < 150L) {
            delay = 150L;
        }
        return delay;
    }

    /**
     * Pause avant le prochain snapshot caméra de l'aperçu Accueil.
     * La période totale vise environ 1,25× le temps de réponse
     * (on laisse le lien respirer pour les données et le miroir),
     * bornée entre ~2,5 img/s en local et ~0,4 img/s sur lien lent.
     */
    static long cameraDelayMs(long roundTripMs, int consecutiveFailures) {
        if (consecutiveFailures > 0) {
            long backoff = 1000L << Math.min(consecutiveFailures - 1, 3);
            return Math.min(backoff, 5000L);
        }
        long period = Math.max(400L, Math.min(2500L,
                Math.round(roundTripMs * 1.25)));
        long delay = period - roundTripMs;
        return Math.max(80L, delay);
    }

    /** Échantillonnage bitmap : plus grande puissance de 2 tenant la cible. */
    static int sampleSize(int width, int height, int maxWidth, int maxHeight) {
        int sample = 1;
        while (width / (sample * 2) >= maxWidth
                && height / (sample * 2) >= maxHeight) {
            sample *= 2;
        }
        return sample;
    }
}
