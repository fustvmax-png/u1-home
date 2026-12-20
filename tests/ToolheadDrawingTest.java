package fr.fabrice.multiace;

/**
 * Tests hors ligne v7.10 : têtes d'outil en dessin sur l'Accueil
 * (recoloration du tube magenta, inconnu/vide neutre, tête active,
 * ligne matériau/état). Le toucher carte -> panneau existant reste
 * câblé dans DashboardView (onToolheadTap inchangé).
 */
public final class ToolheadDrawingTest {

    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        tubeDetection();
        recoloration();
        tubeColorChoice();
        activeHead();
        materialLine();
        cardCache();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void tubeDetection() {
        // Tube magenta de l'asset, reflet et ombre.
        check("tube reflet", ToolheadDrawingLogic.isTubePixel(255, 30, 200));
        check("tube ombre", ToolheadDrawingLogic.isTubePixel(135, 47, 109));
        check("tube frange", ToolheadDrawingLogic.isTubePixel(120, 80, 100));
        // Ventilateur/levier jaunes : jamais recolorés.
        check("jaune ventilateur intact",
                !ToolheadDrawingLogic.isTubePixel(250, 200, 20));
        check("jaune ombre intact",
                !ToolheadDrawingLogic.isTubePixel(200, 150, 30));
        // Corps blanc, fond bleu nuit, noir : intacts.
        check("blanc intact", !ToolheadDrawingLogic.isTubePixel(245, 246, 248));
        check("fond intact", !ToolheadDrawingLogic.isTubePixel(10, 22, 38));
        check("noir intact", !ToolheadDrawingLogic.isTubePixel(25, 27, 32));
        check("gris intact", !ToolheadDrawingLogic.isTubePixel(140, 148, 158));
    }

    private static void recoloration() {
        int magenta = 0xFFFF1EC8;
        int green = ToolheadDrawingLogic.recolorPixel(magenta, 0xFF22C55E);
        check("tube vert vif", green == 0xFF22C55E);
        check("plus de magenta après recoloration",
                !ToolheadDrawingLogic.isTubePixel(
                        (green >> 16) & 0xFF, (green >> 8) & 0xFF, green & 0xFF));
        int shadow = ToolheadDrawingLogic.recolorPixel(0xFF872F6D, 0xFFFFFFFF);
        int sr = (shadow >> 16) & 0xFF;
        check("tube blanc ombré gris clair", sr > 120 && sr < 220
                && sr == ((shadow >> 8) & 0xFF) && sr == (shadow & 0xFF));
        int darkGreen = ToolheadDrawingLogic.recolorPixel(magenta, 0xFF168039);
        check("tube vert foncé exact", darkGreen == 0xFF168039);
        int neutral = ToolheadDrawingLogic.recolorPixel(
                magenta, ToolheadDrawingLogic.NEUTRAL_TUBE);
        check("tube neutre sans magenta",
                !ToolheadDrawingLogic.isTubePixel(
                        (neutral >> 16) & 0xFF, (neutral >> 8) & 0xFF,
                        neutral & 0xFF));
        // Hors tube : pixel strictement inchangé.
        check("ventilateur inchangé", ToolheadDrawingLogic.recolorPixel(
                0xFFFAC814, 0xFF22C55E) == 0xFFFAC814);
        check("corps inchangé", ToolheadDrawingLogic.recolorPixel(
                0xFFF5F6F8, 0xFF000000) == 0xFFF5F6F8);
    }

    private static void tubeColorChoice() {
        check("bobine connue", ToolheadDrawingLogic.tubeColor(
                0xFF22C55E, false) == 0xFF22C55E);
        check("couleur inconnue neutre", ToolheadDrawingLogic.tubeColor(
                0, false) == ToolheadDrawingLogic.NEUTRAL_TUBE);
        check("tête vide neutre même si couleur lue",
                ToolheadDrawingLogic.tubeColor(0xFF22C55E, true)
                        == ToolheadDrawingLogic.NEUTRAL_TUBE);
        check("alpha forcé opaque", ToolheadDrawingLogic.tubeColor(
                0x0022C55E, false) == 0xFF22C55E);
    }

    private static void activeHead() {
        check("active emeraude", ToolheadDrawingLogic.cardStrokeColor(true)
                == ToolheadDrawingLogic.ACTIVE_EMERALD);
        check("inactive discret", ToolheadDrawingLogic.cardStrokeColor(false)
                == ToolheadDrawingLogic.INACTIVE_BORDER);
        check("emeraude tete active", ToolheadDrawingLogic.ACTIVE_EMERALD
                == 0xFF10B981);
    }

    private static void materialLine() {
        check("PLA ACE", "PLA · ACE".equals(
                ToolheadDrawingLogic.materialLine("PLA", "ACE", false)));
        check("PLA chargé", "PLA · Chargé".equals(
                ToolheadDrawingLogic.materialLine("PLA", "Chargé", false)));
        check("vide", "Vide".equals(
                ToolheadDrawingLogic.materialLine("PLA", "Vide", true)));
        check("inconnu honnête", "Couleur ?".equals(
                ToolheadDrawingLogic.materialLine("", "", false)));
        check("inconnu ACE", "Couleur ? · ACE".equals(
                ToolheadDrawingLogic.materialLine(null, "ACE", false)));
        check("matériau seul", "PETG".equals(
                ToolheadDrawingLogic.materialLine("PETG", "", false)));
        check("pas de doublon", "Vide".equals(
                ToolheadDrawingLogic.materialLine("Vide", "Vide", false)));
    }

    // v10.0 anti-clignotement : même affichage = aucun redraw.
    private static void cardCache() {
        String a = ToolheadDrawingLogic.cardSignature(
                "220 \u00b0C", "PLA \u00b7 ACE", 0xFF22C55E, false, true);
        String same = ToolheadDrawingLogic.cardSignature(
                "220 \u00b0C", "PLA \u00b7 ACE", 0xFF22C55E, false, true);
        check("signature stable", a.equals(same));
        check("pas de redraw si identique",
                !ToolheadDrawingLogic.cardNeedsUpdate(a, same));
        check("premier affichage dessine",
                ToolheadDrawingLogic.cardNeedsUpdate(null, a));
        check("temp\u00e9rature change = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(a,
                        ToolheadDrawingLogic.cardSignature(
                                "219 \u00b0C", "PLA \u00b7 ACE",
                                0xFF22C55E, false, true)));
        check("couleur change = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(a,
                        ToolheadDrawingLogic.cardSignature(
                                "220 \u00b0C", "PLA \u00b7 ACE",
                                0xFFFFFFFF, false, true)));
        check("mat\u00e9riau change = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(a,
                        ToolheadDrawingLogic.cardSignature(
                                "220 \u00b0C", "PETG \u00b7 ACE",
                                0xFF22C55E, false, true)));
        check("t\u00eate active change = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(a,
                        ToolheadDrawingLogic.cardSignature(
                                "220 \u00b0C", "PLA \u00b7 ACE",
                                0xFF22C55E, false, false)));
        check("vide change = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(a,
                        ToolheadDrawingLogic.cardSignature(
                                "220 \u00b0C", "Vide",
                                0xFF22C55E, true, true)));
        check("inconnu puis connu = redraw",
                ToolheadDrawingLogic.cardNeedsUpdate(
                        ToolheadDrawingLogic.cardSignature(
                                "\u2014", "Couleur ?", 0, false, false), a));
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
