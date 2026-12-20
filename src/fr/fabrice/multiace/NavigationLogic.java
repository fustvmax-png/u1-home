package fr.fabrice.multiace;

/**
 * Navigation basse (v9.8) : Accueil / Imprimante / Fichiers / MultiACE /
 * Trancher / Plus. Le tranchage (MakerWorld → U1) prend la
 * place de l'ancien onglet Caméra ; la caméra reste sur
 * l'Accueil en WebRTC, plein écran au toucher de la carte
 * (et via le widget), photo sur la carte. Logique pure.
 */
final class NavigationLogic {

    // Indices des écrans (alignés sur MainActivity.TAB_*).
    static final int TAB_HOME = 0;
    static final int TAB_FILES = 1;
    static final int TAB_MULTIACE = 2;
    static final int TAB_CAMERA = 3;
    static final int TAB_WEB = 6;
    static final int TAB_MAKER = 10;
    static final int TAB_PRINTER = 11;

    // Indices de la barre du bas.
    static final int NAV_HOME = 0;
    static final int NAV_PRINTER = 1;
    static final int NAV_FILES = 2;
    static final int NAV_MULTIACE = 3;
    static final int NAV_SLICER = 4;
    static final int NAV_MORE = 5;

    private NavigationLogic() {
    }

    /** Bouton de la barre du bas à allumer pour un écran. */
    static int navIndexForTab(int tab) {
        return navIndexForTab(tab, false);
    }

    /**
     * La WebView MakerWorld appartient à
     * Trancher, même ouverte depuis le menu Plus. La WebView
     * imprimante (page MultiACE, firmware-config) reste dans Plus.
     */
    static int navIndexForTab(int tab, boolean makerWorldMode) {
        if (tab == TAB_WEB && makerWorldMode) {
            return NAV_SLICER;
        }
        switch (tab) {
            case TAB_HOME:
                return NAV_HOME;
            case TAB_PRINTER:
                return NAV_PRINTER;
            case TAB_FILES:
                return NAV_FILES;
            case TAB_MULTIACE:
                return NAV_MULTIACE;
            case TAB_MAKER:
                return NAV_SLICER;
            case TAB_CAMERA:
                // Plein écran ouvert depuis l'Accueil/widget :
                // l'Accueil reste l'onglet de référence.
                return NAV_HOME;
            default:
                return NAV_MORE;
        }
    }
}
