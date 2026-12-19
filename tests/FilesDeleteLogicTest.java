package fr.fabrice.multiace;

/**
 * Tests hors ligne v7.11 : suppression de fichiers pendant une
 * impression (demande Fabrice 19/12, capture onglet Fichiers).
 * Autorisée en impression et en pause, sauf le fichier en cours
 * (chemin exact print_stats.filename), refus si état inconnu.
 */
public final class FilesDeleteLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        duringPrintAndPause();
        currentFileProtected();
        unknownState();
        normalization();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void duringPrintAndPause() {
        check("impression, autre fichier : autorisé",
                FilesDeleteLogic.decide("printing",
                        "multiace_queue/abc123_Piece.gcode",
                        "608Z_PLA_13m17s.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("pause, autre fichier : autorisé",
                FilesDeleteLogic.decide("paused",
                        "multiace_queue/abc123_Piece.gcode",
                        "vieux/projet.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("standby : autorisé",
                FilesDeleteLogic.decide("standby", "piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("terminé : autorisé même même nom",
                FilesDeleteLogic.decide("complete", "piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("annulé : autorisé",
                FilesDeleteLogic.decide("cancelled", "piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
    }

    private static void currentFileProtected() {
        check("fichier en cours racine : refusé",
                FilesDeleteLogic.decide("printing", "piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("fichier en cours multiace_queue hash : refusé",
                FilesDeleteLogic.decide("printing",
                        "multiace_queue/dcae300e6b9b_DoomFaceSmall.gcode",
                        "multiace_queue/dcae300e6b9b_DoomFaceSmall.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("fichier en cours en pause : refusé",
                FilesDeleteLogic.decide("paused",
                        "dossier/piece.gcode", "dossier/piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("même nom autre dossier : autorisé",
                FilesDeleteLogic.decide("printing",
                        "multiace_queue/abc_Piece.gcode", "Piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("hash différent même nom : autorisé",
                FilesDeleteLogic.decide("printing",
                        "multiace_queue/abc_Piece.gcode",
                        "multiace_queue/def_Piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
        check("casse différente : autorisé (chemins distincts)",
                FilesDeleteLogic.decide("printing", "Piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.ALLOW);
    }

    private static void unknownState() {
        check("état null : refus prudence",
                FilesDeleteLogic.decide(null, "a.gcode", "b.gcode")
                        == FilesDeleteLogic.Decision.UNKNOWN_STATE);
        check("état vide : refus prudence",
                FilesDeleteLogic.decide("", "a.gcode", "b.gcode")
                        == FilesDeleteLogic.Decision.UNKNOWN_STATE);
        check("état blanc : refus prudence",
                FilesDeleteLogic.decide("  ", "a.gcode", "b.gcode")
                        == FilesDeleteLogic.Decision.UNKNOWN_STATE);
        check("impression sans filename lisible : refus prudence",
                FilesDeleteLogic.decide("printing", "", "b.gcode")
                        == FilesDeleteLogic.Decision.UNKNOWN_STATE);
        check("pause filename null : refus prudence",
                FilesDeleteLogic.decide("paused", null, "b.gcode")
                        == FilesDeleteLogic.Decision.UNKNOWN_STATE);
    }

    private static void normalization() {
        check("préfixe gcodes/ du filename : protégé",
                FilesDeleteLogic.decide("printing",
                        "gcodes/multiace_queue/abc_Piece.gcode",
                        "multiace_queue/abc_Piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("slash initial : protégé",
                FilesDeleteLogic.decide("printing", "/piece.gcode",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("./ et slashs multiples : protégé",
                FilesDeleteLogic.decide("printing",
                        "./dossier//piece.gcode", "dossier/piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("antislashs : protégé",
                FilesDeleteLogic.decide("printing",
                        "dossier\\piece.gcode", "dossier/piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("espaces autour : protégé",
                FilesDeleteLogic.decide("printing", " piece.gcode ",
                        "piece.gcode")
                        == FilesDeleteLogic.Decision.CURRENT_FILE);
        check("normalize null = vide",
                FilesDeleteLogic.normalize(null).isEmpty());
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
