package fr.fabrice.multiace;

/**
 * Détection MultiACE (v12.0, corrigée v12.1) : un 404 ou un 502
 * isolé ne suffit pas. Après échecs répétés (3 réponses 404/502,
 * ou 5 échecs au total), MultiACE est considéré absent et
 * l'onglet Têtes remplace MultiACE. La lecture continue
 * périodiquement : un état valide réactive MultiACE aussitôt.
 */
final class MultiAceAvailabilityLogic {

    static final int UNKNOWN = 0;
    static final int PRESENT = 1;
    static final int ABSENT = 2;

    static final int STRONG_FAILURE_LIMIT = 3;
    static final int TOTAL_FAILURE_LIMIT = 5;
    static final long RETRY_WHEN_ABSENT_MS = 15000;

    private MultiAceAvailabilityLogic() {
    }

    /** ABSENT ici = échec franc candidat, à confirmer par répétition. */
    static int fromHttpCode(int code) {
        return code == 404 || code == 502 ? ABSENT : UNKNOWN;
    }

    static int fromErrorMessage(String message) {
        return message != null && (message.contains("HTTP 404")
                || message.contains("HTTP 502")) ? ABSENT : UNKNOWN;
    }

    static int fromState(boolean parseOk, boolean hasData) {
        return parseOk && hasData ? PRESENT : UNKNOWN;
    }

    /** Onglet bas : Têtes/Bobines seulement si absence confirmée. */
    static boolean showNormalHeads(int availability) {
        return availability == ABSENT;
    }

    /** Compteur d'échecs consécutifs, partagé Accueil/onglet. */
    static final class Tracker {
        private int strongFailures;
        private int totalFailures;

        synchronized void reset() {
            strongFailures = 0;
            totalFailures = 0;
        }

        synchronized int record(int candidate) {
            if (candidate == PRESENT) {
                reset();
                return PRESENT;
            }
            totalFailures++;
            if (candidate == ABSENT) strongFailures++;
            return strongFailures >= STRONG_FAILURE_LIMIT
                    || totalFailures >= TOTAL_FAILURE_LIMIT
                    ? ABSENT : UNKNOWN;
        }

        synchronized int strongFailures() { return strongFailures; }
        synchronized int totalFailures() { return totalFailures; }
    }
}
