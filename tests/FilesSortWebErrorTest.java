package fr.fabrice.multiace;

import java.util.Arrays;
import java.util.List;

/**
 * Tests hors ligne : tri de la page Fichiers (Récents / Nom /
 * Taille) et métadonnées détaillées.
 */
public final class FilesSortWebErrorTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        sortModes();
        sortEdgeCases();
        detailedMetadata();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static FilesParser.GcodeFile file(String path, double modified,
                                              long size) {
        FilesParser.GcodeFile file = new FilesParser.GcodeFile();
        file.path = path;
        file.modifiedSeconds = modified;
        file.sizeBytes = size;
        return file;
    }

    private static String paths(List<FilesParser.GcodeFile> files) {
        StringBuilder out = new StringBuilder();
        for (FilesParser.GcodeFile file : files) {
            if (out.length() > 0) {
                out.append(",");
            }
            out.append(file.path);
        }
        return out.toString();
    }

    private static void sortModes() {
        List<FilesParser.GcodeFile> files = Arrays.asList(
                file("zebra.gcode", 3000, 500),
                file("Éclair.gcode", 1000, 9000),
                file("projets/alpha.gcode", 2000, 500),
                file("milieu.gcode", 2000, 7000));
        check("tri récents", "zebra.gcode,projets/alpha.gcode,milieu.gcode,"
                .concat("Éclair.gcode").equals(paths(
                        FilesParser.sort(files, FilesParser.SortMode.RECENT))));
        check("tri nom insensible casse/accents, nom affiché",
                "projets/alpha.gcode,Éclair.gcode,milieu.gcode,zebra.gcode"
                        .equals(paths(FilesParser.sort(
                                files, FilesParser.SortMode.NAME))));
        check("tri taille décroissant, égalité par nom",
                "Éclair.gcode,milieu.gcode,projets/alpha.gcode,zebra.gcode"
                        .equals(paths(FilesParser.sort(
                                files, FilesParser.SortMode.SIZE))));
        check("liste d'origine non mutée",
                "zebra.gcode".equals(files.get(0).path));
    }

    private static void sortEdgeCases() {
        check("tri null = récents", FilesParser.sort(
                Arrays.asList(file("a.gcode", 1, 1), file("b.gcode", 2, 1)),
                null).get(0).path.equals("b.gcode"));
        check("tri liste null vide", FilesParser.sort(null,
                FilesParser.SortMode.NAME).isEmpty());
        check("inconnus en dernier (taille)", "connu.gcode,inconnu.gcode"
                .equals(paths(FilesParser.sort(Arrays.asList(
                        file("inconnu.gcode", -1, -1),
                        file("connu.gcode", 5, 10)),
                        FilesParser.SortMode.SIZE))));
        check("fromName valide", FilesParser.SortMode.fromName("SIZE")
                == FilesParser.SortMode.SIZE);
        check("fromName invalide = récents",
                FilesParser.SortMode.fromName("nimporte")
                        == FilesParser.SortMode.RECENT
                        && FilesParser.SortMode.fromName(null)
                        == FilesParser.SortMode.RECENT);
        check("libellés", "Récents".equals(FilesParser.SortMode.RECENT.label())
                && "Nom".equals(FilesParser.SortMode.NAME.label())
                && "Taille".equals(FilesParser.SortMode.SIZE.label()));
        // Tri + filtre combinés (usage réel de la vue).
        List<FilesParser.GcodeFile> combined = FilesParser.sort(
                FilesParser.filter(Arrays.asList(
                        file("boite-v2.gcode", 10, 100),
                        file("support.gcode", 30, 100),
                        file("boite-v1.gcode", 20, 100)), "boite"),
                FilesParser.SortMode.NAME);
        check("filtre puis tri nom",
                "boite-v1.gcode,boite-v2.gcode".equals(paths(combined)));
    }

    private static void detailedMetadata() {
        FilesParser.Metadata metadata = FilesParser.parseMetadata(
                "{\"result\":{\"estimated_time\":5400,"
                        + "\"filament_total\":12345,"
                        + "\"filament_weight_total\":37.5,"
                        + "\"layer_count\":212,\"object_height\":42.4,"
                        + "\"first_layer_extruder_temp\":220,"
                        + "\"first_layer_bed_temp\":65}}",
                "piece.gcode");
        check("détails couches", metadata.layerCount == 212);
        check("détails poids", Math.abs(metadata.filamentWeightGrams - 37.5) < 1e-9);
        check("détails hauteur", Math.abs(metadata.objectHeightMm - 42.4) < 1e-9);
        check("détails températures",
                metadata.firstLayerExtruderTemp == 220
                        && metadata.firstLayerBedTemp == 65);
        FilesParser.Metadata empty = FilesParser.parseMetadata(
                "{\"result\":{}}", "x.gcode");
        check("détails absents neutres", empty.layerCount == -1
                && empty.filamentWeightGrams == -1
                && empty.objectHeightMm == -1
                && empty.firstLayerExtruderTemp == -1);
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
