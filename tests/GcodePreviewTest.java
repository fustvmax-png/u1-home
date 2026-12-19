package fr.fabrice.multiace;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** Tests hors ligne aperçu G-code (v9.2). */
public final class GcodePreviewTest {

    private static int checks;
    private static int failures;

    public static void main(String[] args) throws Exception {
        testMono();
        testFourColors();
        testRelativeAndAbsoluteE();
        testSamplingCap();
        testEmpty();
        testTowerLayers();
        testCamera();
        testMultiObjectToolsSampling();
        testVisibleDark();
        testMacroAndUsedTools();
        testMetadataOnly();
        System.out.println("GcodePreviewTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static GcodePreviewLogic.Preview parse(String gcode)
            throws Exception {
        return GcodePreviewLogic.parse(new ByteArrayInputStream(
                gcode.getBytes(StandardCharsets.UTF_8)));
    }

    private static void testMono() throws Exception {
        String g = "; filament_colour = #FF0000\n"
                + "M83\nG90\n"
                + ";LAYER_CHANGE\n;Z:0.2\n"
                + "G1 X10 Y10 F3000\n"
                + "G1 X110 Y10 E5\n"
                + "G1 X110 Y60 E2.5\n"
                + "G1 X10 Y60 E5\n"
                + ";LAYER_CHANGE\n;Z:0.4\n"
                + "G1 Z0.4\nG1 X10 Y10\nG1 X110 Y10 E5\n";
        GcodePreviewLogic.Preview p = parse(g);
        check(p.ok, "mono ok");
        check(p.layerCount() == 2, "mono 2 couches: " + p.layerCount());
        check(Math.abs(p.widthMm() - 100) < 0.01, "largeur 100");
        check(Math.abs(p.depthMm() - 50) < 0.01, "profondeur 50");
        check(Math.abs(p.maxZ - 0.4) < 0.01, "hauteur 0.4");
        check(p.toolsUsed[0] && !p.toolsUsed[1], "outil T0 seul");
        check(p.filamentColors.size() == 1
                && "#FF0000".equals(p.filamentColors.get(0)),
                "couleur filament lue");
        check(p.dimensionsText().contains("2 couches"),
                "texte dimensions");
    }

    private static void testFourColors() throws Exception {
        StringBuilder g = new StringBuilder();
        g.append("; filament_colour = #FF0000;#00FF00;#0000FF;#FFFF00\n");
        g.append("M83\n;LAYER_CHANGE\n");
        for (int t = 0; t < 4; t++) {
            g.append("T").append(t).append('\n');
            g.append("G1 X").append(10 + t * 20).append(" Y10\n");
            g.append("G1 X").append(25 + t * 20).append(" Y10 E1\n");
        }
        GcodePreviewLogic.Preview p = parse(g.toString());
        check(p.ok, "4 couleurs ok");
        check(p.filamentColors.size() == 4, "4 couleurs lues");
        for (int t = 0; t < 4; t++) {
            check(p.toolsUsed[t], "outil T" + t + " utilise");
        }
        check(p.layers.get(0).count == 4, "4 segments couche 1");
        check(p.layers.get(0).tools[3] == 3, "segment T3 marque");
    }

    private static void testRelativeAndAbsoluteE() throws Exception {
        // M82 absolu + G92, rétraction ignorée, voyage ignoré.
        String g = "M82\nG90\n;LAYER_CHANGE\n"
                + "G1 X0 Y0 Z0.2\nG92 E0\n"
                + "G1 X50 Y0 E2\n"
                + "G1 E1.2\n"
                + "G1 X100 Y0\n"
                + "G1 X100 Y50 E4\n";
        GcodePreviewLogic.Preview p = parse(g);
        check(p.ok && p.totalSegments == 2,
                "absolu: 2 extrusions, vu " + p.totalSegments);
        // Z-hop sans LAYER_CHANGE ne crée pas de couche fantôme.
        String hop = "M83\n;LAYER_CHANGE\nG1 X0 Y0 Z0.2\nG1 X50 Y0 E1\n"
                + "G1 Z0.6\nG1 X50 Y50\nG1 Z0.2\nG1 X0 Y50 E1\n";
        GcodePreviewLogic.Preview h = parse(hop);
        check(h.layerCount() == 1, "z-hop: 1 couche, vu "
                + h.layerCount());
    }

    private static void testSamplingCap() throws Exception {
        StringBuilder g = new StringBuilder("M83\n;LAYER_CHANGE\n");
        g.append("G1 X0 Y0 Z0.2\n");
        for (int i = 0; i < 20000; i++) {
            g.append("G1 X").append(i % 200).append(" Y")
                    .append((i / 200) % 200).append(" E0.1\n");
        }
        GcodePreviewLogic.Preview p = GcodePreviewLogic.parse(
                new ByteArrayInputStream(
                        g.toString().getBytes(StandardCharsets.UTF_8)),
                1000);
        check(p.totalSegments >= 19999, "total segments exact");
        check(p.keptSegments <= 2000,
                "echantillonnage borne: " + p.keptSegments);
    }

    private static void testEmpty() throws Exception {
        GcodePreviewLogic.Preview p = parse("; rien\nM104 S200\n");
        check(!p.ok, "vide: apercu non ok");
    }


    private static void testTowerLayers() throws Exception {
        // Cas réel loup 9.3 : tour de purge « ; layer #N » dans la
        // même couche + purge de début à Z égal + total annoncé.
        // Avant 9.4 : couches fantômes (1319 au lieu de 750).
        String g = "; total layer number: 2\n"
                + "M83\nG90\n"
                + "G1 X10 Y10 Z0.2\nG1 X60 Y10 E2\n"
                + ";LAYER_CHANGE\n;Z:0.2\n;HEIGHT:0.2\n"
                + "G1 X20 Y20\nG1 X120 Y20 E5\n"
                + "; CP EMPTY GRID START\n; layer #1\n"
                + "G1 X230 Y110\nG1 X230 Y115 E1\n"
                + ";LAYER_CHANGE\n;Z:0.4\n;HEIGHT:0.2\n"
                + "G1 Z0.4\nG1 X20 Y20\nG1 X120 Y20 E5\n"
                + "; layer #2\nG1 X230 Y110\nG1 X230 Y115 E1\n"
                + "; layer_height = 0.2\n";
        GcodePreviewLogic.Preview p = parse(g);
        check(p.declaredLayers == 2, "total annonce lu: "
                + p.declaredLayers);
        check(p.layerCount() == 2,
                "tour purge sans couche fantome: " + p.layerCount());
        check(p.dimensionsText().contains("2 couches"),
                "libelle couches aligne slicer");
        check(Math.abs(p.layers.get(1).z - 0.4) < 0.001,
                "Z couche 2");
    }

    private static void testCamera() {
        GcodePreviewLogic.Camera cam =
                new GcodePreviewLogic.Camera();
        double[] out = new double[3];
        // Dessus : avant du plateau (Y=0) en bas de l'écran,
        // hauteur invisible.
        cam.viewTop();
        cam.project(135, 0, 0, out);
        check(out[1] > 100, "dessus: avant en bas " + out[1]);
        double yTop0 = out[1];
        cam.project(135, 0, 150, out);
        check(Math.abs(out[1] - yTop0) < 30,
                "dessus: hauteur quasi invisible");
        // Face : le haut de la pièce monte à l'écran.
        cam.viewFront();
        cam.project(135, 135, 0, out);
        double yBase = out[1];
        cam.project(135, 135, 150, out);
        check(out[1] < yBase - 100, "face: hauteur visible "
                + yBase + " -> " + out[1]);
        // 3D par défaut : ni dessus ni face, pièce en relief.
        cam.reset3d();
        cam.project(135, 135, 0, out);
        double y3dBase = out[1];
        cam.project(135, 135, 150, out);
        check(out[1] < y3dBase - 20, "3D: relief visible");
        // Glisser : azimut tourne et boucle, élévation bornée.
        cam.viewTop();
        cam.drag(1000, 0);
        check(cam.azimuthDeg > -180 && cam.azimuthDeg <= 180,
                "azimut boucle: " + cam.azimuthDeg);
        cam.drag(0, 10000);
        check(cam.elevationDeg == 90.0,
                "elevation max dessus: " + cam.elevationDeg);
        cam.drag(0, -10000);
        check(cam.elevationDeg == 5.0,
                "elevation min face: " + cam.elevationDeg);
        // Pincement borné.
        cam.reset3d();
        cam.pinch(100);
        check(cam.zoom == 4.0, "zoom max: " + cam.zoom);
        cam.pinch(0.0001);
        check(cam.zoom == 0.6, "zoom min: " + cam.zoom);
        cam.pinch(-2);
        check(cam.zoom == 0.6, "zoom facteur invalide ignore");
        // Profondeur : en vue face, Y lointain dessiné d'abord.
        cam.viewFront();
        cam.project(135, 270, 0, out);
        double far = out[2];
        cam.project(135, 0, 0, out);
        check(far > out[2], "profondeur triable");
    }

    private static void testMultiObjectToolsSampling()
            throws Exception {
        // Iron Man plateau 4 : objets T0 et T3 alternés, tour à
        // l'écart. L'échantillonnage ne doit perdre aucun outil.
        StringBuilder g = new StringBuilder();
        g.append("; filament_colour = #FFFFFF\n");
        g.append("; filament_colour = #FFFFFF;#FFFFFF;#FFFFFF;#FFF100\n");
        g.append("M83\n;LAYER_CHANGE\n");
        for (int i = 0; i < 400; i++) {
            int tool = i % 2 == 0 ? 0 : 3;
            int x = tool == 0 ? 30 + (i % 40) : 150 + (i % 40);
            g.append("T").append(tool).append("\n");
            g.append("G1 X").append(x).append(" Y60\n");
            g.append("G1 X").append(x + 5).append(" Y65 E0.2\n");
        }
        g.append("T3\nG1 X235 Y220\nG1 X245 Y230 E0.5\n");
        GcodePreviewLogic.Preview p = GcodePreviewLogic.parse(
                new ByteArrayInputStream(g.toString().getBytes(
                        StandardCharsets.UTF_8)), 40);
        int t0 = 0;
        int t3 = 0;
        for (GcodePreviewLogic.Layer layer : p.layers) {
            for (int i = 0; i < layer.count; i++) {
                if (layer.tools[i] == 0) t0++;
                if (layer.tools[i] == 3) t3++;
            }
        }
        check(p.filamentColors.size() == 4,
                "palette complete finale: " + p.filamentColors);
        check(t0 > 5 && t3 > 5,
                "T0 et T3 conserves apres echantillonnage: "
                        + t0 + "/" + t3);
        check(p.minX <= 30 && p.maxX >= 245 && p.maxY >= 230,
                "bornes objets + tour: " + p.minX + ".." + p.maxX);
    }

    private static void testVisibleDark() {
        int black = GcodePreviewLogic.visibleRgb(0x1A1A1A);
        check(((black >> 16) & 0xFF) > 70,
                "noir rendu visible: " + Integer.toHexString(black));
        check(GcodePreviewLogic.visibleRgb(0xD3B7A7) == 0xD3B7A7,
                "beige inchange");
        check(GcodePreviewLogic.visibleRgb(0xFF0000) == 0xFF0000,
                "rouge inchange");
    }


    private static void testMacroAndUsedTools() throws Exception {
        // G-code importé quelconque : outil en macro EXTRUDER= et
        // quantités filament used, aucune couleur masquée.
        String g = "; filament_colour = #FF0000;#FFFFFF;#FFF100\n"
                + "; filament used [g] = 10.0, 2.0, 5.0\n"
                + "M83\n;LAYER_CHANGE\n"
                + "SM_PRINT_AUTO_FEED EXTRUDER=2\n"
                + "G1 X10 Y10\nG1 X20 Y20 E0.2\n";
        GcodePreviewLogic.Preview p = GcodePreviewLogic.parse(
                new ByteArrayInputStream(g.getBytes(
                        StandardCharsets.UTF_8)), 100);
        check(p.toolsUsed[0] && p.toolsUsed[1] && p.toolsUsed[2],
                "outils macro + filament used tous vus");
        check(!p.layers.isEmpty()
                && p.layers.get(0).tools[0] == 2,
                "extrusion attribuee a EXTRUDER=2");
    }

    private static void testMetadataOnly() {
        String meta = "; total layer number: 750\n"
                + "; filament_colour = #FF0000;#FFFFFF\n"
                + "; filament_type = PLA;PETG\n"
                + "; filament used [g] = 10.0, 2.0\n";
        GcodePreviewLogic.Preview p =
                GcodePreviewLogic.parseMetadata(meta);
        check(p.layers.isEmpty() && p.declaredLayers == 750
                && p.filamentColors.size() == 2
                && p.filamentTypes.size() == 2
                && p.toolsUsed[0] && p.toolsUsed[1],
                "metadonnees sans segments");
        check(GcodePreviewLogic.MAX_SEGMENTS <= 40000,
                "apercu paresseux echantillonne borne");
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
