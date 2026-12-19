package fr.fabrice.multiace;

/**
 * Tests remap palette image du projet -> bobines choisies.
 * Inclut le cas des captures du 2026-12-19 : projet 4 couleurs
 * bleu/rouge/blanc/beige (codes RRGGBBAA), bobines verte, vert
 * foncé, blanche inchangée et noire. Les zones blanches
 * ombrées ne doivent pas partir sur une autre couleur, le
 * rouge éclairci ne doit pas devenir beige, et les pastilles
 * source doivent montrer les vraies couleurs.
 */
public final class ProjectImageLogicTest {

    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        int[] source = {0xFF0000, 0x00FF00};
        int[] target = {0x0000FF, 0x00FF00};
        check(ProjectImageLogic.recolorPixel(
                0xFFFF0000, source, target) == 0xFF0000FF,
                "rouge modele -> bleu bobine");
        check(ProjectImageLogic.recolorPixel(
                0xFF00FF00, source, target) == 0xFF00FF00,
                "couleur inchangee conservee");
        int shaded = ProjectImageLogic.recolorPixel(
                0xFF800000, source, target);
        check(((shaded >> 16) & 0xFF) == 0
                && (shaded & 0xFF) > 0 && (shaded & 0xFF) < 255,
                "ombrage preserve: " + Integer.toHexString(shaded));
        check(ProjectImageLogic.recolorPixel(
                0xFF20242A, source, target) == 0xFF20242A,
                "fond plateau inchange");
        check(ProjectImageLogic.recolorPixel(
                0x00FF0000, source, target) == 0x00FF0000,
                "alpha zero inchange");
        check(ProjectImageLogic.parseRgb("#FF0000FF") == 0xFF0000,
                "RGBA parse");
        check(ProjectImageLogic.parseRgb("") == -1, "vide invalide");
        check(ProjectImageLogic.paletteChanged(source, target),
                "palette changee detectee");
        check(!ProjectImageLogic.paletteChanged(source, source),
                "palette identique");
        int[] pixels = {0xFFFF0000, 0xFF00FF00};
        ProjectImageLogic.recolorPixels(pixels, source, target);
        check(pixels[0] == 0xFF0000FF && pixels[1] == 0xFF00FF00,
                "recolor tableau");

        // --- Alpha RRGGBBAA : jamais lu comme AARRGGBB.
        check(ProjectImageLogic.parseRgb("#A42C24FF") == 0xA42C24,
                "rouge A42C24FF reste rouge, pas bleu 2C24FF");
        check(ProjectImageLogic.parseRgb("#424379FF") == 0x424379,
                "bleu-violet 424379FF exact");
        check(ProjectImageLogic.parseRgb("#BB3D43FF") == 0xBB3D43,
                "rouge BB3D43FF exact");
        check("#A42C24".equals(
                ProjectImageLogic.displayHex("#A42C24FF")),
                "affichage sans alpha");
        check("#0056B8".equals(
                ProjectImageLogic.displayHex("#0056B8")),
                "affichage RRGGBB inchange");

        // --- Projet 4 couleurs des captures, ombrages synthétiques.
        // Source : bleu, rouge, blanc, beige.
        // Bobines : vert, vert fonce, blanc inchange, noir.
        int[] src4 = ProjectImageLogic.parsePalette(
                java.util.Arrays.asList("#0056B8", "#A42C24FF",
                        "#FFFFFF", "#D3B7A7"));
        int[] tgt4 = {0x43A047, 0x0E4320, 0xFFFFFF, 0x1A1A1A};
        // Classification de chaque ombrage sur son filament.
        checkClassify(0x00, 0x56, 0xB8, src4, 0, "bleu exact");
        checkClassify(0x00, 0x30, 0x70, src4, 0, "bleu ombre");
        checkClassify(0x00, 0x1A, 0x33, src4, 0, "bleu tres sombre");
        checkClassify(0x6F, 0xA8, 0xDC, src4, 0, "bleu eclaire");
        checkClassify(0x5A, 0x6B, 0x7D, src4, 0, "bleu desature");
        checkClassify(0xA4, 0x2C, 0x24, src4, 1, "rouge exact");
        checkClassify(0x70, 0x18, 0x12, src4, 1, "rouge ombre");
        checkClassify(0x40, 0x0D, 0x0A, src4, 1, "rouge tres sombre");
        checkClassify(0xD9, 0x8A, 0x7A, src4, 1,
                "rouge eclaire rose, pas beige");
        checkClassify(0xFF, 0xFF, 0xFF, src4, 2, "blanc exact");
        checkClassify(0xB8, 0xB8, 0xB8, src4, 2,
                "blanc ombre gris reste blanc");
        checkClassify(0x78, 0x78, 0x78, src4, 2,
                "blanc tres ombre reste blanc");
        checkClassify(0xD3, 0xB7, 0xA7, src4, 3, "beige exact");
        checkClassify(0xA9, 0x8A, 0x72, src4, 3, "beige ombre");
        checkClassify(0xE8, 0xD2, 0xBE, src4, 3, "beige eclaire");
        checkClassify(0x69, 0x56, 0x46, src4, 3, "beige sombre");
        checkClassify(0x20, 0x24, 0x2A, src4, -1, "fond sombre");
        checkClassify(0x2A, 0x2E, 0x33, src4, -1, "plateau sombre");
        checkClassify(0x1A, 0x1A, 0x1A, src4, -1,
                "contour noir sans filament noir");

        // Recoloration complète : chaque zone prend sa bobine.
        int blueToGreen = ProjectImageLogic.recolorPixel(
                0xFF0056B8, src4, tgt4);
        check(blueToGreen == 0xFF43A047,
                "bleu exact -> vert exact: "
                        + Integer.toHexString(blueToGreen));
        int redToDarkGreen = ProjectImageLogic.recolorPixel(
                0xFFA42C24, src4, tgt4);
        check(redToDarkGreen == 0xFF0E4320,
                "rouge exact -> vert fonce exact: "
                        + Integer.toHexString(redToDarkGreen));
        check(ProjectImageLogic.recolorPixel(
                0xFFB8B8B8, src4, tgt4) == 0xFFB8B8B8,
                "blanc ombre inchange malgre bobines voisines");
        check(ProjectImageLogic.recolorPixel(
                0xFFFFFFFF, src4, tgt4) == 0xFFFFFFFF,
                "blanc exact inchange");
        int beigeToBlack = ProjectImageLogic.recolorPixel(
                0xFFD3B7A7, src4, tgt4);
        check(beigeToBlack == 0xFF1A1A1A,
                "beige exact -> noir exact: "
                        + Integer.toHexString(beigeToBlack));
        int pink = ProjectImageLogic.recolorPixel(
                0xFFD98A7A, src4, tgt4);
        check(((pink >> 8) & 0xFF) > ((pink >> 16) & 0xFF)
                && ((pink >> 8) & 0xFF) > (pink & 0xFF),
                "rouge eclaire -> vert fonce ombre, pas noir: "
                        + Integer.toHexString(pink));
        int blueShade = ProjectImageLogic.recolorPixel(
                0xFF003070, src4, tgt4);
        check(((blueShade >> 8) & 0xFF) > ((blueShade >> 16) & 0xFF)
                && (blueShade & 0xFF) < ((blueShade >> 8) & 0xFF),
                "bleu ombre -> vert ombre: "
                        + Integer.toHexString(blueShade));
        check(ProjectImageLogic.recolorPixel(
                0xFF20242A, src4, tgt4) == 0xFF20242A,
                "fond inchange palette 4 couleurs");

        // Filament noir source : le contour sombre lui revient,
        // le bleu sombre reste bleu.
        int[] srcBlack = {0x0056B8, 0xA42C24, 0xFFFFFF, 0x1A1A1A};
        checkClassify(0x1A, 0x1A, 0x1A, srcBlack, 3, "noir exact");
        checkClassify(0x0A, 0x0A, 0x0A, srcBlack, 3, "noir ombre");
        checkClassify(0x00, 0x1A, 0x33, srcBlack, 0,
                "bleu sombre pas noir");
        checkClassify(0xB8, 0xB8, 0xB8, srcBlack, 2,
                "gris reste blanc, pas noir");

        // Image synthétique 4 zones ombrées, recolorée en bloc :
        // aucune zone ne doit prendre la couleur d'une autre.
        int[] image = {
                0xFF003070, 0xFF701812, 0xFFB8B8B8, 0xFFA98A72,
                0xFF6FA8DC, 0xFFD98A7A, 0xFFFFFFFF, 0xFFE8D2BE};
        ProjectImageLogic.recolorPixels(image, src4, tgt4);
        check(greenDominant(image[0]) && greenDominant(image[4]),
                "zones bleues devenues vertes");
        check(greenDominant(image[1]) && greenDominant(image[5]),
                "zones rouges devenues vert fonce");
        check(image[2] == 0xFFB8B8B8 && image[6] == 0xFFFFFFFF,
                "zones blanches intactes");
        check(isGreyish(image[3]) && isGreyish(image[7])
                && ((image[3] >> 16) & 0xFF) < 0x40,
                "zones beiges devenues noires ombrees");

        System.out.println("ProjectImageLogicTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static boolean greenDominant(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return g > r && g > b;
    }

    private static boolean isGreyish(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return Math.abs(r - g) <= 2 && Math.abs(g - b) <= 2;
    }

    private static void checkClassify(int r, int g, int b,
                                      int[] source, int expected,
                                      String label) {
        int got = ProjectImageLogic.classify(r, g, b, source);
        check(got == expected, label + " -> filament " + got
                + " attendu " + expected);
    }

    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
