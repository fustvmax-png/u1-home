package fr.fabrice.multiace;

/**
 * Tests hors ligne de la conversion tactile -> coordonnées 480×320.
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/ScreenMirrorMapper.java \
 *       tests/ScreenMirrorMapperTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.ScreenMirrorMapperTest
 */
public final class ScreenMirrorMapperTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        // Vue exactement 480×320 : identité.
        expect(480, 320, 240, 160, 240, 160);
        expect(480, 320, 0, 0, 0, 0);
        expect(480, 320, 479, 319, 479, 319);
        expect(480, 320, 480, 320, 479, 319); // bord exact borné
        expectNull(480, 320, -1, 160);
        expectNull(480, 320, 481, 160);
        expectNull(480, 320, 240, -1);
        expectNull(480, 320, 240, 321);

        // Portrait téléphone 1080×1600 : image 1080×720, marges haut/bas 440.
        expect(1080, 1600, 540, 800, 240, 160);   // centre
        expect(1080, 1600, 0, 440, 0, 0);         // coin haut-gauche image
        expect(1080, 1600, 1079, 1159, 479, 319); // coin bas-droit
        expectNull(1080, 1600, 540, 439);         // marge haute
        expectNull(1080, 1600, 540, 1161);        // marge basse
        expect(1080, 1600, 540, 1160, 240, 319);  // bord bas exact

        // Paysage 1600×900 : image 1350×900, marges gauche/droite 125.
        expect(1600, 900, 800, 450, 240, 160);
        expect(1600, 900, 125, 0, 0, 0);
        expect(1600, 900, 1475, 900, 479, 319);
        expectNull(1600, 900, 124, 450);
        expectNull(1600, 900, 1476, 450);

        // Petite vue intégrée au tableau de bord, ex. 720×550 :
        // image 720×480, marges haut/bas 35.
        expect(720, 550, 360, 275, 240, 160);
        expect(720, 550, 0, 35, 0, 0);
        expectNull(720, 550, 360, 34);
        expectNull(720, 550, 360, 516);

        // Vue réduite 240×160 (échelle 0,5).
        expect(240, 160, 120, 80, 240, 160);
        expect(240, 160, 239, 159, 478, 318);

        // Tailles invalides.
        expectNull(0, 320, 0, 0);
        expectNull(480, 0, 0, 0);
        expectNull(480, 320, Float.NaN, 10);

        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void expect(float viewW, float viewH, float x, float y,
                               int expectedX, int expectedY) {
        checks++;
        int[] point = ScreenMirrorMapper.map(viewW, viewH, x, y);
        if (point == null || point[0] != expectedX || point[1] != expectedY) {
            failures++;
            System.out.println("ÉCHEC map(" + viewW + "x" + viewH + ", " + x + ", " + y
                    + ") = " + (point == null ? "null" : point[0] + "," + point[1])
                    + ", attendu " + expectedX + "," + expectedY);
        }
    }

    private static void expectNull(float viewW, float viewH, float x, float y) {
        checks++;
        int[] point = ScreenMirrorMapper.map(viewW, viewH, x, y);
        if (point != null) {
            failures++;
            System.out.println("ÉCHEC map(" + viewW + "x" + viewH + ", " + x + ", " + y
                    + ") = " + point[0] + "," + point[1] + ", attendu null");
        }
    }
}
