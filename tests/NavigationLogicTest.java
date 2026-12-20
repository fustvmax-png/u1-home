package fr.fabrice.multiace;

/** Tests navigation basse v9.8 : Trancher remplace Caméra. */
public final class NavigationLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        check("Accueil -> 0", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_HOME) == 0);
        check("Imprimante -> 1", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_PRINTER) == 1);
        check("Fichiers -> 2", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_FILES) == 2);
        check("MultiACE -> 3", NavigationLogic.navIndexForTab(
                NavigationLogic.TAB_MULTIACE) == 3);
        check("Trancher (MakerWorld) -> 4, place de l'ex-Caméra",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_MAKER) == 4);
        check("Caméra plein écran -> Accueil allumé",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_CAMERA) == 0);
        check("WebView modèle -> Trancher, même depuis Plus",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_WEB, true) == 4);
        check("WebView imprimante -> Plus",
                NavigationLogic.navIndexForTab(
                        NavigationLogic.TAB_WEB, false) == 5);
        check("écrans Plus -> 5",
                NavigationLogic.navIndexForTab(4) == 5
                        && NavigationLogic.navIndexForTab(5) == 5
                        && NavigationLogic.navIndexForTab(9) == 5);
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
