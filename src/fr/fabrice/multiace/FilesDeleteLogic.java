package fr.fabrice.multiace;

/**
 * Décision de suppression d'un fichier G-code (v7.11, demande de
 * Fabrice le 19/12 : « Il faudrait qu'on puisse les supprimer même
 * en impression »).
 *
 * Suppression autorisée pendant une impression ET en pause, sauf
 * pour le fichier en cours d'impression lui-même (chemin exact de
 * print_stats.filename, y compris dans multiace_queue/). État
 * inconnu, ou impression active sans nom de fichier lisible :
 * refus par prudence, on ne peut pas prouver que la cible n'est
 * pas le fichier en cours. Logique pure, testée hors ligne.
 */
final class FilesDeleteLogic {

    enum Decision {
        ALLOW,
        UNKNOWN_STATE,
        CURRENT_FILE
    }

    private FilesDeleteLogic() {
    }

    /**
     * @param state état print_stats ("printing", "paused",
     *              "standby", ...), null/vide si inconnu
     * @param currentFilename print_stats.filename (chemin relatif
     *                        à la racine gcodes), peut être vide
     * @param targetPath chemin du fichier à supprimer, relatif à
     *                   la racine gcodes
     */
    static Decision decide(String state, String currentFilename,
                           String targetPath) {
        if (state == null || state.trim().isEmpty()) {
            return Decision.UNKNOWN_STATE;
        }
        boolean active = "printing".equals(state) || "paused".equals(state);
        if (!active) {
            return Decision.ALLOW;
        }
        String current = normalize(currentFilename);
        if (current.isEmpty()) {
            // Impression active mais fichier en cours illisible :
            // impossible de garantir que la cible n'est pas lui.
            return Decision.UNKNOWN_STATE;
        }
        return current.equals(normalize(targetPath))
                ? Decision.CURRENT_FILE : Decision.ALLOW;
    }

    /**
     * Normalise un chemin relatif gcodes pour comparaison exacte :
     * antislashs, slashs multiples, préfixes "./", "/" et
     * "gcodes/" retirés. La casse est conservée (système de
     * fichiers sensible à la casse, hash MultiACE compris).
     */
    static String normalize(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.startsWith("gcodes/")) {
            normalized = normalized.substring("gcodes/".length());
        }
        return normalized;
    }
}
