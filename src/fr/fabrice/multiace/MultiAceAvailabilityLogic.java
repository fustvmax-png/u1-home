package fr.fabrice.multiace;

/**
 * Détection MultiACE (v12.0) : seul un 404 franc sur
 * /multiace/api/state masque MultiACE. Une erreur réseau ou un
 * état illisible laisse l'onglet MultiACE visible (inconnu),
 * pour ne jamais cacher l'ACE d'un utilisateur à cause d'un
 * hoquet Tailscale.
 */
final class MultiAceAvailabilityLogic {

    static final int UNKNOWN = 0;
    static final int PRESENT = 1;
    static final int ABSENT = 2;

    private MultiAceAvailabilityLogic() {
    }

    static int fromHttpCode(int code) {
        return code == 404 ? ABSENT : UNKNOWN;
    }

    static int fromErrorMessage(String message) {
        return message != null && message.contains("HTTP 404")
                ? ABSENT : UNKNOWN;
    }

    static int fromState(boolean parseOk, boolean hasData) {
        return parseOk && hasData ? PRESENT : UNKNOWN;
    }

    /** Onglet bas : Têtes/Bobines seulement si absence prouvée. */
    static boolean showNormalHeads(int availability) {
        return availability == ABSENT;
    }
}
