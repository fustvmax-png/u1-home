package fr.fabrice.multiace;

/** Tests navigation basse v9.8 : Trancher remplace Caméra. */
public final class NavigationLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        check("Accueil -> 0", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_HOME) == 0);
        check("Fichiers -> 1", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_FILES) == 1);
        check("MultiACE -> 2", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_MULTIACE) == 2);
        check("Trancher (MakerWorld) -> 3, place de l'ex-Caméra",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_MAKER) == 3);
        check("Caméra plein écran -> Accueil allumé",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_CAMERA) == 0);
        check("écrans Plus -> 4",
                NavigationLogic.navIndexForTab(4) == 4
                        && NavigationLogic.navIndexForTab(5) == 4
                        && NavigationLogic.navIndexForTab(9) == 4);
        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
