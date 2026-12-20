package fr.fabrice.multiace;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Tests hors ligne convertisseur MakerWorld/Bambu 3MF -> Snapmaker U1
 * et logique associée, sur fixtures 3MF synthétiques en mémoire.
 */
public final class MakerWorldConverterTest {

    private static int checks = 0;
    private static int failures = 0;

    private static final String CONTENT_TYPES =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<Types xmlns=\"http://schemas.openxmlformats.org"
            + "/package/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application"
            + "/vnd.openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"model\" ContentType=\"application"
            + "/vnd.ms-package.3dmanufacturing-3dmodel+xml\"/>"
            + "<Default Extension=\"config\" ContentType=\"text/plain\"/>"
            + "</Types>";

    private static final String MAIN_MODEL =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<model unit=\"millimeter\"><resources>"
            + "<object id=\"2\" type=\"model\"><components>"
            + "<component objectid=\"1\"/></components></object>"
            + "</resources><build>"
            + "<item objectid=\"2\" transform=\"1 0 0 0 1 0 0 0 1"
            + " 10 20 0\"/>"
            + "</build></model>";

    private static final String OBJECT_MODEL =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<model unit=\"millimeter\"><resources>"
            + "<object id=\"1\" type=\"model\"><mesh><vertices>"
            + "<vertex x=\"0\" y=\"0\" z=\"0\"/>"
            + "<vertex x=\"100\" y=\"0\" z=\"0\"/>"
            + "<vertex x=\"100\" y=\"80\" z=\"10\"/>"
            + "<vertex x=\"0\" y=\"80\" z=\"10\"/>"
            + "</vertices><triangles>"
            + "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>"
            + "</triangles></mesh></object>"
            + "</resources><build/></model>";

    private static final String PAINTED_MODEL =
            OBJECT_MODEL.replace("<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                    "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                            + " paint_color=\"8\"/>");

    public static void main(String[] args) throws Exception {
        testBambuMono();
        testMultiPaint();
        testSixColorsReduction();
        testAlreadyU1();
        testNoProfile();
        testOutOfBed();
        testCorrupt();
        testUrls();
        testFileNames();
        testGcode();
        testGuardAndSpoolAndFormats();
        testLargeStreaming();
        testTwelveDeclaredFourUsed();
        testSinglePlatePaintedFour();
        testSeparateObjectsTwoPlates();
        testMultiPlatePaintedAttributed();
        testMultiPlatePaintedUnknown();
        testIncompleteKeepsAll();
        testPlateColorsIncompleteAndParts();
        testPlacement();
        testWhiteFilamentsTrueColors();
        testLargeAnalyzeTiming();

        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }


    private static void testWhiteFilamentsTrueColors()
            throws Exception {
        // filament_colour 2 x blanc, vraies couleurs dans
        // slice_info + materiaux 3MF + JSON plateau.
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model",
                OBJECT_MODEL.replace("<object id=\"1\"",
                        "<basematerials id=\"7\">"
                                + "<base name=\"Rouge\" "
                                + "displaycolor=\"#E02020\"/>"
                                + "<base name=\"Blanc\" "
                                + "displaycolor=\"#FFFFFF\"/>"
                                + "</basematerials>"
                                + "<object id=\"1\" pid=\"7\" "
                                + "pindex=\"0\" extruder=\"1\""));
        entries.put("Metadata/project_settings.config",
                "{\"printer_model\":\"Bambu Lab P1S\","
                        + "\"filament_colour\":[\"#FFFFFF\","
                        + "\"#FFFFFF\"],"
                        + "\"filament_type\":[\"PLA\",\"PLA\"]}");
        entries.put("Metadata/model_settings.config",
                "<config><plate><metadata key=\"plater_id\" "
                        + "value=\"1\"/><model_instance>"
                        + "<metadata key=\"object_id\" value=\"2\"/>"
                        + "</model_instance></plate>"
                        + "<object id=\"2\" extruder=\"1\"/>"
                        + "<object id=\"3\" extruder=\"2\"/>"
                        + "</config>");
        entries.put("Metadata/slice_info.config",
                "<config><plate>"
                        + "<filament id=\"1\" color=\"#E02020\" "
                        + "used_m=\"1\"/>"
                        + "<filament id=\"2\" color=\"#FFFFFF\" "
                        + "used_m=\"1\"/>"
                        + "</plate></config>");
        entries.put("Metadata/plate_1.json",
                "{\"filament_colors\":[\"#E02020\","
                        + "\"#FFFFFF\"]}");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("blanc/blanc analyse ok", summary.ok
                && summary.filaments.size() == 2);
        check("vraie couleur rouge depuis slice_info/materiaux",
                "#E02020".equals(summary.filaments.get(0).color)
                        && "#FFFFFF".equals(
                                summary.filaments.get(1).color));
        ThreeMfConverter.Result converted =
                ThreeMfConverter.convert(zip(entries), null);
        check("conversion couleurs vraies dans settings",
                converted.ok && "#E02020".equals(
                        listOf(settingsOf(converted.data),
                                "filament_colour").get(0)));
    }

    private static void testPlacement() throws Exception {
        byte[] data = bambuMono();
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(data);
        check("placement objet detecte",
                summary.placements.size() == 1);
        if (!summary.placements.isEmpty()) {
            ThreeMfConverter.ObjectPlacement object =
                    summary.placements.get(0);
            check("bornes objet place",
                    object.minX == 10 && object.minY == 20
                            && object.maxX == 110
                            && object.maxY == 100);
        }
        ThreeMfConverter.Result moved = ThreeMfConverter.convert(
                data, null, new double[][] {{30, -10}});
        check("conversion placement ok", moved.ok);
        String main = new String(unzip(moved.data)
                .get("3D/3dmodel.model"), StandardCharsets.UTF_8);
        check("transform item deplace", main.contains("40.000000 10.000000"));
        ThreeMfConverter.Summary movedSummary =
                ThreeMfConverter.analyze(moved.data);
        check("bornes apres deplacement",
                !movedSummary.placements.isEmpty()
                        && movedSummary.placements.get(0).minX == 40
                        && movedSummary.placements.get(0).minY == 10);
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------

    private static byte[] zip(Map<String, String> entries)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(out);
        for (Map.Entry<String, String> e : entries.entrySet()) {
            zip.putNextEntry(new ZipEntry(e.getKey()));
            zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        zip.close();
        return out.toByteArray();
    }

    private static Map<String, byte[]> unzip(byte[] data)
            throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(data));
        ZipEntry entry;
        byte[] buffer = new byte[8192];
        while ((entry = zip.getNextEntry()) != null) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int read;
            while ((read = zip.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            entries.put(entry.getName(), out.toByteArray());
        }
        return entries;
    }

    private static Map<String, Object> settingsOf(byte[] data)
            throws Exception {
        byte[] json = unzip(data).get("Metadata/project_settings.config");
        check("project_settings présent", json != null);
        Object parsed = MiniJson.parse(
                new String(json, StandardCharsets.UTF_8));
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) parsed;
        return map;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listOf(Map<String, Object> map,
            String key) {
        Object value = map.get(key);
        return value instanceof List ? (List<Object>) value : null;
    }

    private static boolean anyContains(List<String> lines, String needle) {
        for (String line : lines) {
            if (line.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String bambuSettings() {
        return "{"
                + "\"printer_model\":\"Bambu Lab X1 Carbon\","
                + "\"printer_settings_id\":\"Bambu Lab X1 Carbon 0.4"
                + " nozzle\","
                + "\"print_settings_id\":\"0.20mm Standard @BBL X1C\","
                + "\"printable_area\":[\"0x0\",\"256x0\",\"256x256\","
                + "\"0x256\"],"
                + "\"printable_height\":\"256\","
                + "\"layer_height\":\"0.2\","
                + "\"wall_loops\":\"3\","
                + "\"sparse_infill_density\":\"15%\","
                + "\"sparse_infill_pattern\":\"grid\","
                + "\"enable_support\":\"1\","
                + "\"support_type\":\"tree(auto)\","
                + "\"outer_wall_speed\":\"60\","
                + "\"inner_wall_speed\":\"80\","
                + "\"sparse_infill_speed\":\"120\","
                + "\"enable_prime_tower\":\"0\","
                + "\"wipe_tower_x\":\"300\","
                + "\"wipe_tower_y\":[\"-5\"],"
                + "\"filament_colour\":[\"#FF0000\"],"
                + "\"filament_type\":[\"PLA\"],"
                + "\"filament_settings_id\":[\"Bambu PLA Basic @BBL"
                + " X1C\"],"
                + "\"nozzle_temperature\":[\"220\"],"
                + "\"hot_plate_temp\":[\"55\"],"
                + "\"machine_start_gcode\":\"G28 ; depart bambu\","
                + "\"machine_end_gcode\":\"M84\","
                + "\"change_filament_gcode\":\"M600\","
                + "\"filament_start_gcode\":\"G1\","
                + "\"ams_filament_backup\":\"1\","
                + "\"bambu_studio_version\":\"1.9\","
                + "\"mon_reglage_auteur\":\"garde-moi \\\"oui\\\""
                + " \\\\ é\","
                + "\"nombre_auteur\":42,"
                + "\"bool_auteur\":true"
                + "}";
    }

    private static byte[] bambuMono() throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        entries.put("Metadata/project_settings.config", bambuSettings());
        entries.put("Metadata/model_settings.config",
                "<config><plate><metadata key=\"plater_id\""
                        + " value=\"1\"/></plate>"
                        + "<object id=\"2\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object></config>");
        entries.put("Metadata/plate_1.gcode",
                "; G-code Bambu\nG1 X10 Y10\n");
        entries.put("Metadata/slice_info.config",
                "<config><plate/></config>");
        entries.put("Metadata/filament_sequence.json", "{}");
        entries.put("Metadata/custom_gcode_per_layer.xml", "<x/>");
        return zip(entries);
    }

    private static String multiSettings(int filaments) {
        String[] colors = {"#FF0000", "#00FF00", "#0000FF", "#FFFF00",
                "#FF00FF", "#00FFFF"};
        String[] types = {"PLA", "PETG", "PLA", "ABS", "PLA", "TPU"};
        StringBuilder sb = new StringBuilder();
        sb.append("{\"printer_model\":\"Bambu Lab P1S\",")
                .append("\"print_settings_id\":\"0.16mm Optimal\",")
                .append("\"layer_height\":\"0.16\",")
                .append("\"wall_loops\":\"2\",")
                .append("\"sparse_infill_density\":\"20%\",")
                .append("\"enable_support\":\"0\",");
        appendArray(sb, "filament_colour", colors, filaments);
        appendArray(sb, "filament_type", types, filaments);
        sb.append("\"filament_settings_id\":[");
        for (int i = 0; i < filaments; i++) {
            sb.append(i == 0 ? "" : ",").append("\"Bambu ")
                    .append(types[i]).append(" @BBL P1S\"");
        }
        sb.append("],\"nozzle_temperature\":[");
        for (int i = 0; i < filaments; i++) {
            sb.append(i == 0 ? "" : ",").append("\"")
                    .append(210 + i * 5).append("\"");
        }
        sb.append("],\"hot_plate_temp\":[");
        for (int i = 0; i < filaments; i++) {
            sb.append(i == 0 ? "" : ",").append("\"60\"");
        }
        sb.append("],\"machine_start_gcode\":\"G28\"}");
        return sb.toString();
    }

    private static void appendArray(StringBuilder sb, String key,
            String[] values, int count) {
        sb.append('"').append(key).append("\":[");
        for (int i = 0; i < count; i++) {
            sb.append(i == 0 ? "" : ",").append('"')
                    .append(values[i]).append('"');
        }
        sb.append("],");
    }

    private static byte[] multi(int filaments, boolean paint)
            throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model",
                paint ? PAINTED_MODEL : OBJECT_MODEL);
        entries.put("Metadata/project_settings.config",
                multiSettings(filaments));
        StringBuilder modelSettings = new StringBuilder("<config>");
        int half = (filaments + 1) / 2;
        for (int plate = 1; plate <= 2; plate++) {
            modelSettings.append("<plate>")
                    .append("<metadata key=\"plater_id\" value=\"")
                    .append(plate).append("\"/>")
                    .append("<metadata key=\"plater_name\" value=\"")
                    .append(plate == 1 ? "Corps" : "Accessoires")
                    .append("\"/>");
            int from = plate == 1 ? 1 : half + 1;
            int to = plate == 1 ? half : filaments;
            for (int i = from; i <= to; i++) {
                modelSettings.append("<model_instance>")
                        .append("<metadata key=\"object_id\" value=\"")
                        .append(i).append("\"/></model_instance>");
            }
            modelSettings.append("</plate>");
        }
        for (int i = 1; i <= filaments; i++) {
            modelSettings.append("<object id=\"").append(i)
                    .append("\" extruder=\"").append(i).append("\">")
                    .append("<metadata key=\"name\" value=\"Piece")
                    .append(i).append("\"/></object>");
        }
        modelSettings.append("</config>");
        entries.put("Metadata/model_settings.config",
                modelSettings.toString());
        entries.put("Metadata/plate_1.gcode", "G1 X1\n");
        return zip(entries);
    }

    // ------------------------------------------------------------------
    // Cas
    // ------------------------------------------------------------------

    private static void testBambuMono() throws Exception {
        byte[] data = bambuMono();
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("mono analyse ok", summary.ok);
        check("mono imprimante source",
                "Bambu Lab X1 Carbon".equals(summary.sourcePrinter));
        check("mono process auteur",
                summary.processName.contains("0.20mm Standard"));
        check("mono 1 plaque", summary.plateCount == 1);
        check("mono 1 filament", summary.filaments.size() == 1);
        check("mono filament index 1",
                summary.filaments.get(0).index == 1);
        check("mono filament couleur/type/temp",
                "#FF0000".equals(summary.filaments.get(0).color)
                        && "PLA".equals(summary.filaments.get(0).type)
                        && "220".equals(
                                summary.filaments.get(0).nozzleTemp)
                        && "55".equals(summary.filaments.get(0).bedTemp));
        check("mono couche/parois/remplissage",
                "0.2".equals(summary.layerHeight)
                        && "3".equals(summary.wallLoops)
                        && summary.infill.contains("15%"));
        check("mono supports", summary.supports.startsWith("Oui"));
        check("mono vitesses", summary.speeds.contains("60")
                && summary.speeds.contains("mm/s"));
        check("mono profil auteur", summary.hasAuthorProfile);
        check("mono pas déjà U1", !summary.alreadyU1);
        check("mono pas peinture", !summary.hasPaint);
        check("mono bornes 100x80",
                Math.abs(summary.boundsWidthMm - 100) < 0.01
                        && Math.abs(summary.boundsDepthMm - 80) < 0.01);
        check("mono dans plateau", !summary.outOfBed);
        String text = summary.summaryText();
        check("mono summaryText sections",
                text.contains("Imprimante source : Bambu")
                        && text.contains("Gardé :")
                        && text.contains("Adapté :")
                        && text.contains("Avertissements :"));

        ThreeMfConverter.Result result =
                ThreeMfConverter.convert(data, null);
        check("mono conversion ok", result.ok && result.data != null);
        Map<String, byte[]> out = unzip(result.data);
        check("mono géométrie inchangée octet pour octet",
                Arrays.equals(out.get("3D/Objects/object_1.model"),
                        OBJECT_MODEL.getBytes(StandardCharsets.UTF_8))
                        && Arrays.equals(out.get("3D/3dmodel.model"),
                                MAIN_MODEL.getBytes(
                                        StandardCharsets.UTF_8)));
        check("mono G-code Bambu retiré",
                !out.containsKey("Metadata/plate_1.gcode"));
        check("mono slice_info/sequence/custom retirés",
                !out.containsKey("Metadata/slice_info.config")
                        && !out.containsKey(
                                "Metadata/filament_sequence.json")
                        && !out.containsKey(
                                "Metadata/custom_gcode_per_layer.xml"));
        check("mono adapted liste le G-code retiré",
                anyContains(result.summary.adapted, "plate_1.gcode"));
        check("mono removedKeys machine_start_gcode",
                result.removedKeys.contains("machine_start_gcode"));
        check("mono removedKeys ams/bambu",
                result.removedKeys.contains("ams_filament_backup")
                        && result.removedKeys.contains(
                                "bambu_studio_version"));

        Map<String, Object> settings = settingsOf(result.data);
        check("mono machine U1",
                "Snapmaker U1".equals(settings.get("printer_model"))
                        && "Snapmaker U1 0.4 nozzle".equals(
                                settings.get("printer_settings_id")));
        check("mono plateau 270",
                listOf(settings, "printable_area") != null
                        && listOf(settings, "printable_area")
                                .contains("270x270")
                        && "270".equals(settings.get("printable_height")));
        check("mono process renommé U1",
                String.valueOf(settings.get("print_settings_id"))
                        .contains("0.20mm Standard")
                        && String.valueOf(settings.get("print_settings_id"))
                                .endsWith("@Snapmaker U1"));
        check("mono réglages auteur gardés",
                "0.2".equals(settings.get("layer_height"))
                        && "3".equals(settings.get("wall_loops"))
                        && "15%".equals(
                                settings.get("sparse_infill_density")));
        check("mono valeur auteur échappée gardée",
                "garde-moi \"oui\" \\ é".equals(
                        settings.get("mon_reglage_auteur")));
        check("mono nombre/booléen gardés",
                settings.get("nombre_auteur") instanceof Number
                        && ((Number) settings.get("nombre_auteur"))
                                .doubleValue() == 42
                        && Boolean.TRUE.equals(
                                settings.get("bool_auteur")));
        check("mono G-code machine absent",
                !settings.containsKey("machine_start_gcode")
                        && !settings.containsKey("machine_end_gcode")
                        && !settings.containsKey("change_filament_gcode")
                        && !settings.containsKey("filament_start_gcode"));
        check("mono filament générique U1 couleur gardée",
                listOf(settings, "filament_settings_id") != null
                        && "Generic PLA @Snapmaker U1".equals(
                                listOf(settings, "filament_settings_id")
                                        .get(0))
                        && "#FF0000".equals(
                                listOf(settings, "filament_colour").get(0))
                        && "#FF0000".equals(
                                listOf(settings, "extruder_colour").get(0))
                        && "220".equals(
                                listOf(settings, "nozzle_temperature")
                                        .get(0)));
        check("mono prime tower gardée à 0",
                "0".equals(settings.get("enable_prime_tower")));
        check("mono wipe tower clampée",
                "240".equals(settings.get("wipe_tower_x"))
                        && "0".equals(
                                listOf(settings, "wipe_tower_y").get(0)));
    }

    private static void testMultiPaint() throws Exception {
        byte[] data = multi(4, true);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("multi analyse ok", summary.ok);
        check("multi 4 filaments", summary.filaments.size() == 4);
        check("multi 2 plaques", summary.plateCount == 2);
        // Peinture non attribuable aux plateaux dans cette
        // fixture : aucune couleur masquee (vide = toutes).
        check("multi plateaux nommes/objets/couleurs",
                summary.plates.size() == 2
                        && "Corps".equals(summary.plates.get(0).name)
                        && summary.plates.get(0).objectNames
                                .contains("Piece1")
                        && summary.plates.get(0)
                                .usedSourceFilaments.isEmpty()
                        && "Accessoires".equals(
                                summary.plates.get(1).name)
                        && summary.plates.get(1)
                                .usedSourceFilaments.isEmpty());
        check("multi peinture détectée", summary.hasPaint);
        check("multi supports non", "Non".equals(summary.supports));

        ThreeMfConverter.Result identity =
                ThreeMfConverter.convert(data, null);
        check("multi conversion identité ok", identity.ok);
        Map<String, Object> settings = settingsOf(identity.data);
        check("multi prime tower activée",
                "1".equals(settings.get("enable_prime_tower")));
        check("multi couleurs gardées",
                listOf(settings, "filament_colour").size() == 4
                        && "#0000FF".equals(
                                listOf(settings, "filament_colour")
                                        .get(2)));
        check("multi profils génériques par type",
                "Generic PETG @Snapmaker U1".equals(
                        listOf(settings, "filament_settings_id").get(1)));
        check("multi peinture inchangée",
                Arrays.equals(
                        unzip(identity.data)
                                .get("3D/Objects/object_1.model"),
                        PAINTED_MODEL.getBytes(StandardCharsets.UTF_8)));
        check("multi pas avertissement peinture en identité",
                !anyContains(identity.summary.warnings, "Peinture"));

        ThreeMfConverter.Result swapped = ThreeMfConverter.convert(data,
                new int[] {1, 0, 2, 3});
        check("multi swap ok", swapped.ok);
        Map<String, Object> swappedSettings = settingsOf(swapped.data);
        check("multi swap couleurs réordonnées",
                "#00FF00".equals(
                        listOf(swappedSettings, "filament_colour").get(0))
                        && "#FF0000".equals(
                                listOf(swappedSettings, "filament_colour")
                                        .get(1)));
        String modelSettings = new String(
                unzip(swapped.data).get("Metadata/model_settings.config"),
                StandardCharsets.UTF_8);
        check("multi swap extrudeurs remappés",
                modelSettings.contains("id=\"1\" extruder=\"2\"")
                        && modelSettings.contains(
                                "id=\"2\" extruder=\"1\"")
                        && modelSettings.contains(
                                "id=\"3\" extruder=\"3\""));
        check("multi peinture remappee si remap",
                anyContains(swapped.summary.adapted, "Peinture remappée"));
        check("multi peinture etat2 remappe vers etat1",
                new String(unzip(swapped.data)
                        .get("3D/Objects/object_1.model"),
                        StandardCharsets.UTF_8)
                        .contains("paint_color=\"4\""));
    }

    private static void testSixColorsReduction() throws Exception {
        byte[] data = multi(6, false);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("6 couleurs analyse ok", summary.ok
                && summary.filaments.size() == 6);
        check("6 couleurs comptage par plateau",
                anyContains(summary.warnings, "par plateau"));

        ThreeMfConverter.Result result = ThreeMfConverter.convert(data,
                new int[] {0, 1, 2, 3, 0, 1});
        check("6 couleurs réduction ok", result.ok);
        Map<String, Object> settings = settingsOf(result.data);
        check("6 couleurs réduites à 4",
                listOf(settings, "filament_colour").size() == 4
                        && listOf(settings, "filament_type").size() == 4
                        && listOf(settings, "nozzle_temperature")
                                .size() == 4
                        && listOf(settings, "extruder_colour").size() == 4);
        check("6 couleurs représentants gardés",
                "#FF0000".equals(
                        listOf(settings, "filament_colour").get(0))
                        && "#FFFF00".equals(
                                listOf(settings, "filament_colour")
                                        .get(3)));
        String modelSettings = new String(
                unzip(result.data).get("Metadata/model_settings.config"),
                StandardCharsets.UTF_8);
        check("6 couleurs extrudeurs fusionnés",
                modelSettings.contains("id=\"5\" extruder=\"1\"")
                        && modelSettings.contains(
                                "id=\"6\" extruder=\"2\""));
        check("6 couleurs adapted réduction",
                anyContains(result.summary.adapted, "réduits de 6 à 4"));

        ThreeMfConverter.Result badLength =
                ThreeMfConverter.convert(data, new int[] {0, 1});
        check("mapping mauvaise longueur refusé sans exception",
                !badLength.ok && !badLength.error.isEmpty());
        ThreeMfConverter.Result badHead = ThreeMfConverter.convert(data,
                new int[] {0, 1, 2, 3, 0, 4});
        check("mapping tête hors limites refusé", !badHead.ok);
    }

    private static void testAlreadyU1() throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        entries.put("Metadata/project_settings.config",
                "{\"printer_model\":\"Snapmaker U1\","
                        + "\"print_settings_id\":\"0.20mm Standard"
                        + " @Snapmaker U1\","
                        + "\"layer_height\":\"0.2\","
                        + "\"filament_colour\":[\"#FFFFFF\"],"
                        + "\"filament_type\":[\"PLA\"]}");
        entries.put("Metadata/plate_1.gcode", "G1 X1\n");
        byte[] data = zip(entries);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("déjà U1 détecté", summary.ok && summary.alreadyU1);
        check("déjà U1 avertissement",
                anyContains(summary.warnings, "déjà pour Snapmaker U1"));
        ThreeMfConverter.Result result =
                ThreeMfConverter.convert(data, null);
        check("déjà U1 conversion sûre", result.ok
                && !unzip(result.data)
                        .containsKey("Metadata/plate_1.gcode"));
        check("déjà U1 process non doublé",
                "0.20mm Standard @Snapmaker U1".equals(
                        settingsOf(result.data).get("print_settings_id")));
    }

    private static void testNoProfile() throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        byte[] data = zip(entries);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("sans profil analyse ok", summary.ok
                && !summary.hasAuthorProfile);
        check("sans profil filament PLA par défaut",
                summary.filaments.size() == 1
                        && "PLA".equals(summary.filaments.get(0).type));
        check("sans profil avertissement explicite",
                anyContains(summary.warnings, "Aucun profil auteur"));
        ThreeMfConverter.Result result =
                ThreeMfConverter.convert(data, null);
        check("sans profil conversion ok", result.ok);
        Map<String, Object> settings = settingsOf(result.data);
        check("sans profil minimal U1 créé",
                "Snapmaker U1".equals(settings.get("printer_model"))
                        && "0.2".equals(settings.get("layer_height"))
                        && "2".equals(settings.get("wall_loops"))
                        && "15%".equals(
                                settings.get("sparse_infill_density"))
                        && "0".equals(settings.get("enable_support"))
                        && "Generic PLA @Snapmaker U1".equals(
                                listOf(settings, "filament_settings_id")
                                        .get(0)));
        check("sans profil géométrie gardée",
                Arrays.equals(
                        unzip(result.data)
                                .get("3D/Objects/object_1.model"),
                        OBJECT_MODEL.getBytes(StandardCharsets.UTF_8)));
    }

    private static void testOutOfBed() throws Exception {
        String bigModel = OBJECT_MODEL.replace("x=\"100\"", "x=\"320\"");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", bigModel);
        entries.put("Metadata/project_settings.config", bambuSettings());
        byte[] data = zip(entries);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("hors plateau détecté", summary.ok && summary.outOfBed
                && summary.boundsWidthMm > 270);
        check("hors plateau avertissement 270",
                anyContains(summary.warnings, "270 x 270"));
    }

    private static void testCorrupt() throws Exception {
        byte[] garbage = "pas un zip du tout".getBytes(
                StandardCharsets.UTF_8);
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(garbage);
        check("ZIP corrompu analyse refusée", !summary.ok
                && !summary.error.isEmpty());
        check("ZIP corrompu summaryText erreur",
                summary.summaryText().contains("impossible"));
        ThreeMfConverter.Result result =
                ThreeMfConverter.convert(garbage, null);
        check("ZIP corrompu conversion refusée", !result.ok
                && result.data == null && !result.error.isEmpty());
        check("vide refusé", !ThreeMfConverter.analyze(new byte[0]).ok
                && !ThreeMfConverter.convert(null, null).ok);
        byte[] valid = bambuMono();
        byte[] truncated = Arrays.copyOf(valid, valid.length / 2);
        ThreeMfConverter.Summary truncatedSummary =
                ThreeMfConverter.analyze(truncated);
        check("ZIP tronqué sans exception, erreur claire si refusé",
                truncatedSummary.ok
                        || !truncatedSummary.error.isEmpty());
        // Un ZIP valide sans modèle 3D n'est pas un 3MF.
        Map<String, String> notModel = new LinkedHashMap<>();
        notModel.put("bonjour.txt", "salut");
        check("ZIP sans modèle refusé",
                !ThreeMfConverter.analyze(zip(notModel)).ok);
    }


    /**
     * Régression v9.9 (capture Fabrice, STITCH NO AMS 66,4 Mo, OOM
     * allocation 94 Mo) : fixture > 70 Mo (stockée),
     * analysée et convertie fichier -> fichier en flux. À lancer
     * aussi sous -Xmx128m : aucun chargement complet ne doit passer.
     */
    private static void testLargeStreaming() throws Exception {
        File source = File.createTempFile("u1home-gros-", ".3mf");
        File output = File.createTempFile("u1home-gros-u1-", ".3mf");
        try {
            long geometryBytes;
            ZipOutputStream zip = new ZipOutputStream(
                    new BufferedOutputStream(new FileOutputStream(source)));
            zip.setLevel(0); // fixture stockée : fichier > 70 Mo réel
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write(CONTENT_TYPES.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("3D/3dmodel.model"));
            zip.write(MAIN_MODEL.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("3D/Objects/object_1.model"));
            String head = "<?xml version=\"1.0\"?><model><resources>"
                    + "<object id=\"1\"><mesh><vertices>";
            zip.write(head.getBytes(StandardCharsets.UTF_8));
            geometryBytes = head.length();
            // Coordonnées pseudo-aléatoires : texte quasi
            // incompressible, comme une vraie géométrie dense.
            long state = 0x2545F4914F6CDD1DL;
            StringBuilder chunk = new StringBuilder(1 << 16);
            int vertices = 0;
            while (geometryBytes < 78L * 1024 * 1024) {
                chunk.setLength(0);
                for (int i = 0; i < 2048; i++) {
                    state = state * 6364136223846793005L
                            + 1442695040888963407L;
                    long a = (state >>> 16) % 100000;
                    state = state * 6364136223846793005L
                            + 1442695040888963407L;
                    long b = (state >>> 16) % 100000;
                    chunk.append("<vertex x=\"").append(a / 1000)
                            .append('.').append(a % 1000)
                            .append("\" y=\"").append(b / 1000)
                            .append('.').append(b % 1000)
                            .append("\" z=\"1.234\"/>");
                    vertices++;
                }
                byte[] bytes = chunk.toString()
                        .getBytes(StandardCharsets.UTF_8);
                zip.write(bytes);
                geometryBytes += bytes.length;
            }
            String tail = "</vertices><triangles>"
                    + "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                    + " paint_color=\"8\"/></triangles></mesh>"
                    + "</object></resources><build/></model>";
            zip.write(tail.getBytes(StandardCharsets.UTF_8));
            geometryBytes += tail.length();
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(
                    "Metadata/project_settings.config"));
            zip.write(bambuSettings().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Metadata/plate_1.gcode"));
            zip.write("G1 X0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.close();

            check("gros fixture > 70 Mo (" + source.length() + ")",
                    source.length() > 70L * 1024 * 1024);
            ThreeMfConverter.Summary summary =
                    ThreeMfConverter.analyze(source);
            check("gros 3MF analysé en flux", summary.ok
                    && summary.hasPaint && summary.boundsWidthMm > 0);
            ThreeMfConverter.Result result = ThreeMfConverter.convert(
                    source, output, null);
            check("gros 3MF converti en flux", result.ok
                    && result.data == null && output.length() > 0);
            // Vérification en flux : géométrie intacte (taille),
            // config U1, G-code embarqué retiré.
            long outGeometry = -1;
            boolean settingsU1 = false;
            boolean gcodeGone = true;
            ZipInputStream zin = new ZipInputStream(
                    new java.io.BufferedInputStream(
                            new FileInputStream(output)));
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zin.getNextEntry()) != null) {
                long size = 0;
                ByteArrayOutputStream small = entry.getName().endsWith(
                        "project_settings.config")
                        ? new ByteArrayOutputStream() : null;
                int read;
                while ((read = zin.read(buffer)) > 0) {
                    size += read;
                    if (small != null) {
                        small.write(buffer, 0, read);
                    }
                }
                if (entry.getName().equals("3D/Objects/object_1.model")) {
                    outGeometry = size;
                }
                if (small != null) {
                    settingsU1 = small.toString("UTF-8")
                            .contains("Snapmaker U1");
                }
                if (entry.getName().endsWith(".gcode")) {
                    gcodeGone = false;
                }
            }
            zin.close();
            check("gros géométrie octet pour octet (taille)",
                    outGeometry == geometryBytes);
            check("gros config U1 + gcode retiré",
                    settingsU1 && gcodeGone);
            // Reconversion sur place (même fichier) en flux.
            ThreeMfConverter.Result again = ThreeMfConverter.convert(
                    output, output, null);
            check("gros reconversion sur place", again.ok
                    && output.length() > 0);
        } finally {
            source.delete();
            output.delete();
        }
    }

    private static void testUrls() {
        check("URL MakerWorld valide",
                MakerWorldLogic.isMakerWorldUrl(
                        "https://makerworld.com/fr/models/123-piece"));
        check("URL sous-domaine valide",
                MakerWorldLogic.isMakerWorldUrl(
                        "https://www.makerworld.com/en/models/1"));
        check("URL http invalide",
                !MakerWorldLogic.isMakerWorldUrl(
                        "http://makerworld.com/fr/models/1"));
        check("URL autre hôte invalide",
                !MakerWorldLogic.isMakerWorldUrl(
                        "https://makerworld.com.evil.com/models/1")
                        && !MakerWorldLogic.isMakerWorldUrl(
                                "https://evil-makerworld.com/models/1")
                        && !MakerWorldLogic.isMakerWorldUrl(
                                "https://example.com/models/1"));
        check("URL piège userinfo invalide",
                !MakerWorldLogic.isMakerWorldUrl(
                        "https://makerworld.com@evil.com/models/1"));
        check("normalize sans schéma",
                "https://makerworld.com/fr/models/1".equals(
                        MakerWorldLogic.normalizeMakerWorldUrl(
                                " makerworld.com/fr/models/1 ")));
        check("normalize www sans schéma",
                "https://www.makerworld.com/fr/models/1".equals(
                        MakerWorldLogic.normalizeMakerWorldUrl(
                                "www.makerworld.com/fr/models/1")));
        check("normalize http remonté https",
                "https://makerworld.com/fr/models/1".equals(
                        MakerWorldLogic.normalizeMakerWorldUrl(
                                "http://makerworld.com/fr/models/1")));
        check("téléchargement extension 3mf nom",
                ".3mf".equals(MakerWorldLogic.modelDownloadExtension(
                        "piece.3MF", "application/octet-stream",
                        "https://makerworld.com/dl/1")));
        check("téléchargement extension stl nom",
                ".stl".equals(MakerWorldLogic.modelDownloadExtension(
                        "piece.stl", "application/octet-stream",
                        "https://makerworld.com/dl/1")));
        check("téléchargement extension stl MIME",
                ".stl".equals(MakerWorldLogic.modelDownloadExtension(
                        "piece", "model/stl",
                        "https://makerworld.com/dl/1")));
        check("téléchargement extension 3mf URL",
                ".3mf".equals(MakerWorldLogic.modelDownloadExtension(
                        "piece", "application/octet-stream",
                        "https://makerworld.com/dl/piece.3mf?x=1")));
        String chromeUa = MakerWorldLogic.chromeAndroidUserAgent(
                "Mozilla/5.0 (Linux; Android 14; SM-X710 Build/UP1A; wv) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Version/4.0 Chrome/131.0.6778.39 Mobile "
                        + "Safari/537.36");
        check("UA Chrome Android sans marqueurs WebView",
                chromeUa.contains("Chrome/131.0.6778.39")
                        && chromeUa.contains("SM-X710")
                        && !chromeUa.contains("; wv")
                        && !chromeUa.contains("Version/4.0")
                        && MakerWorldLogic.chromeAndroidUserAgent(null)
                                .contains("Chrome/"));
        check("réessai 503/504 borné",
                MakerWorldLogic.makerWorldRetryDelayMs(503, 0) == 1500
                        && MakerWorldLogic.makerWorldRetryDelayMs(504, 1) == 3000
                        && MakerWorldLogic.makerWorldRetryDelayMs(503, 2) == 6000
                        && MakerWorldLogic.makerWorldRetryDelayMs(503, 3) == -1
                        && MakerWorldLogic.makerWorldRetryDelayMs(404, 0) == -1);
        check("JSON passerelle brut détecté",
                MakerWorldLogic.isTransientMakerWorldBody(
                        "{\"code\":500,\"msg\":\"504 GATEWAY_TIMEOUT "
                                + "\\\"Response took longer than timeout: "
                                + "PT10S\\\"\",\"data\":null}")
                        && !MakerWorldLogic.isTransientMakerWorldBody(
                                "Search Models Featured Models")
                        && !MakerWorldLogic.isTransientMakerWorldBody(
                                "{\"name\":\"piece\"}"));
        check("dernier téléchargement modèle détecté",
                MakerWorldLogic.newestDownloadedModelIndex(
                        new String[]{"vieux.3mf", "piece.stl",
                                "photo.jpg", "nouveau.3MF"},
                        new long[]{1000L, 19000L, 19500L, 18000L},
                        new long[]{10L, 20L, 30L, 40L}, 15000L) == 1
                        && MakerWorldLogic.newestDownloadedModelIndex(
                                new String[]{"vieux.3mf"},
                                new long[]{1000L}, new long[]{10L},
                                15000L) == -1
                        && MakerWorldLogic.newestDownloadedModelIndex(
                                new String[]{"vide.3mf"},
                                new long[]{19000L}, new long[]{0L},
                                15000L) == -1);
        check("téléchargement zip refusé",
                MakerWorldLogic.modelDownloadExtension(
                        "piece.zip", "application/zip",
                        "https://makerworld.com/dl/piece.zip") == null);
        check("normalize autre hôte null",
                MakerWorldLogic.normalizeMakerWorldUrl(
                        "https://example.com/models/1") == null
                        && MakerWorldLogic.normalizeMakerWorldUrl(
                                "example.com/models/1") == null
                        && MakerWorldLogic.normalizeMakerWorldUrl(
                                "javascript:alert(1)") == null
                        && MakerWorldLogic.normalizeMakerWorldUrl(
                                "") == null
                        && MakerWorldLogic.normalizeMakerWorldUrl(
                                null) == null);
    }

    private static void testFileNames() {
        check("nom chemin retiré",
                "piece.3mf".equals(MakerWorldLogic.safeFileName(
                        "../../dossier/piece.3mf", "3mf")));
        check("nom caractères dangereux",
                "ma piece-1.3mf".equals(MakerWorldLogic.safeFileName(
                        "ma piece:1?.3mf", "3mf")));
        check("nom extension ajoutée",
                "piece.3mf".equals(
                        MakerWorldLogic.safeFileName("piece", "3mf"))
                        && "piece.3mf".equals(
                                MakerWorldLogic.safeFileName("piece",
                                        ".3mf")));
        check("nom extension conservée",
                "piece.gcode".equals(
                        MakerWorldLogic.safeFileName("piece.gcode",
                                "3mf")));
        check("nom vide repli",
                "fichier.3mf".equals(
                        MakerWorldLogic.safeFileName("", "3mf"))
                        && "fichier.3mf".equals(
                                MakerWorldLogic.safeFileName(".3mf",
                                        "3mf"))
                        && "fichier.3mf".equals(
                                MakerWorldLogic.safeFileName(null,
                                        "3mf")));
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longName.append('a');
        }
        String bounded = MakerWorldLogic.safeFileName(
                longName + ".3mf", "3mf");
        check("nom longueur bornée", bounded.length() <= 100
                && bounded.endsWith(".3mf"));
        check("convertedName simple",
                "piece-U1.3mf".equals(
                        MakerWorldLogic.convertedName("piece.3mf")));
        check("convertedName sans doubler",
                "piece-U1.3mf".equals(
                        MakerWorldLogic.convertedName("piece-U1.3mf")));
        check("convertedName sans extension/chemin",
                "piece-U1.3mf".equals(
                        MakerWorldLogic.convertedName("dossier/piece")));
    }

    private static void testGcode() {
        String orca = "; generated by OrcaSlicer\n"
                + "; estimated printing time (normal mode) = 1h 23m 45s\n"
                + "; filament used [mm] = 1234.5, 765.5\n"
                + "; filament used [g] = 3.7, 2.3\n"
                + "; filament_colour = #FF0000;#00FF00\n"
                + "G28\nT0\nG1 X10\nT1\n";
        MakerWorldLogic.GcodeSummary summary =
                MakerWorldLogic.analyzeGcode(orca);
        check("gcode Orca ok", summary.ok);
        check("gcode Orca temps",
                Math.abs(summary.estimatedSeconds - 5025) < 0.01);
        check("gcode Orca filament mm/g sommés",
                Math.abs(summary.filamentMm - 2000) < 0.01
                        && Math.abs(summary.filamentGrams - 6.0) < 0.01);
        check("gcode Orca 2 filaments", summary.filamentCount == 2);
        check("gcode summaryText",
                summary.summaryText().contains("1 h 24 min")
                        && summary.summaryText().contains("2 m")
                        && summary.summaryText().contains("6 g"));

        String bambu = "; model printing time: 58m 10s;"
                + " total estimated time: 1h 5m 2s\n"
                + "; total filament length [mm] : 4321.0\n"
                + "; total filament weight [g] : 12.9\n"
                + "; filament_type = PLA;PETG;PLA\n";
        MakerWorldLogic.GcodeSummary bambuSummary =
                MakerWorldLogic.analyzeGcode(bambu);
        check("gcode Bambu total prioritaire",
                bambuSummary.ok
                        && Math.abs(bambuSummary.estimatedSeconds
                                - 3902) < 0.01
                        && Math.abs(bambuSummary.filamentMm
                                - 4321) < 0.01
                        && Math.abs(bambuSummary.filamentGrams
                                - 12.9) < 0.01
                        && bambuSummary.filamentCount == 3);

        check("gcode vide refusé",
                !MakerWorldLogic.analyzeGcode("").ok
                        && !MakerWorldLogic.analyzeGcode(null).ok);
        check("gcode sans estimation refusé",
                !MakerWorldLogic.analyzeGcode("G28\nG1 X10\n").ok);
    }

    private static void testGuardAndSpoolAndFormats() {
        check("garde impression",
                "ok".equals(MakerWorldLogic.printGuardDecision(
                        Boolean.FALSE))
                        && "busy".equals(
                                MakerWorldLogic.printGuardDecision(
                                        Boolean.TRUE))
                        && "unknown".equals(
                                MakerWorldLogic.printGuardDecision(null)));

        List<String> colors = Arrays.asList("#FE0000", "#FF0000",
                "#0000FF");
        List<String> materials = Arrays.asList("PETG", "PLA", "PLA");
        check("bobine même matériau prioritaire",
                MakerWorldLogic.nearestSpoolIndex("#FF0000", "PLA",
                        colors, materials) == 1);
        check("bobine plus proche sans matériau",
                MakerWorldLogic.nearestSpoolIndex("#FE0000", null,
                        colors, materials) == 0);
        check("bobine aucun candidat",
                MakerWorldLogic.nearestSpoolIndex("rouge", "PLA",
                        colors, materials) == -1
                        && MakerWorldLogic.nearestSpoolIndex("#FF0000",
                                "PLA", Arrays.asList("x", null),
                                materials) == -1
                        && MakerWorldLogic.nearestSpoolIndex("#FF0000",
                                "PLA", null, null) == -1);

        check("formatSize",
                "512 o".equals(MakerWorldLogic.formatSize(512))
                        && "1 Ko".equals(
                                MakerWorldLogic.formatSize(1024))
                        && "1,5 Mo".equals(MakerWorldLogic.formatSize(
                                1536 * 1024)));
        check("formatDuration",
                "45 s".equals(MakerWorldLogic.formatDuration(45))
                        && "12 min".equals(
                                MakerWorldLogic.formatDuration(720))
                        && "1 h 05 min".equals(
                                MakerWorldLogic.formatDuration(3900))
                        && "1 j 2 h".equals(
                                MakerWorldLogic.formatDuration(93600)));
    }

    /**
     * Capture Fabrice : 12 filaments déclarés, 4 réellement utilisés
     * (objets placés extrudeurs 2, 5, 9 + peinture état 12). Les 8
     * inutilisés doivent disparaître, sans avertissement > 4.
     */
    private static void testTwelveDeclaredFourUsed() throws Exception {
        StringBuilder settings = new StringBuilder(
                "{\"printer_model\":\"Bambu Lab P1S\","
                        + "\"print_settings_id\":\"0.20mm\","
                        + "\"layer_height\":\"0.2\",");
        String[] keys = {"filament_colour", "filament_type",
                "filament_settings_id", "nozzle_temperature",
                "hot_plate_temp", "filament_flow_ratio"};
        for (String key : keys) {
            settings.append('"').append(key).append("\":[");
            for (int i = 1; i <= 12; i++) {
                settings.append(i == 1 ? "" : ",").append('"');
                if (key.equals("filament_colour")) {
                    settings.append(String.format("#%02X0000", i));
                } else if (key.equals("filament_type")) {
                    settings.append(i % 2 == 0 ? "PETG" : "PLA");
                } else if (key.equals("nozzle_temperature")) {
                    settings.append(200 + i);
                } else if (key.equals("hot_plate_temp")) {
                    settings.append(50 + i);
                } else if (key.equals("filament_flow_ratio")) {
                    settings.append("0.9").append(i % 10);
                } else {
                    settings.append("Filament ").append(i);
                }
                settings.append('"');
            }
            settings.append("],");
        }
        settings.append("\"machine_start_gcode\":\"G28\"}");
        String painted = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"9C\"/>"
                        + "<triangle v1=\"0\" v2=\"2\" v3=\"3\""
                        + " paint_color=\"9C81\"/>");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", painted);
        entries.put("Metadata/project_settings.config",
                settings.toString());
        entries.put("Metadata/model_settings.config",
                "<config><plate>"
                        + "<model_instance><metadata key=\"object_id\" value=\"10\"/></model_instance>"
                        + "<model_instance object_id=\"11\"/>"
                        + "<model_instance object_id=\"12\"/>"
                        + "</plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"2\"/></object>"
                        + "<object id=\"11\"><metadata key=\"extruder\""
                        + " value=\"5\"/></object>"
                        + "<object id=\"12\"><metadata key=\"extruder\""
                        + " value=\"9\"/></object>"
                        + "<object id=\"13\"><metadata key=\"extruder\""
                        + " value=\"3\"/></object>"
                        + "</config>");
        byte[] data = zip(entries);
        ThreeMfConverter.Summary summary = ThreeMfConverter.analyze(data);
        check("12 declares analyse ok", summary.ok);
        check("12 declares 4 utilises seulement",
                summary.filaments.size() == 4
                        && summary.sourceFilamentCount == 12
                        && summary.removedUnusedFilaments.size() == 8);
        check("12 utilises indices source 2,5,9,12",
                summary.filaments.get(0).sourceIndex == 2
                        && summary.filaments.get(1).sourceIndex == 5
                        && summary.filaments.get(2).sourceIndex == 9
                        && summary.filaments.get(3).sourceIndex == 12);
        check("12 pas avertissement plus de 4",
                !anyContains(summary.warnings, "Plus de 4 filaments"));
        check("12 adapted inutilises retires",
                anyContains(summary.adapted,
                        "Filaments non utilisés retirés"));
        ThreeMfConverter.Result result =
                ThreeMfConverter.convert(data, null);
        check("12 conversion ok", result.ok);
        Map<String, Object> out = settingsOf(result.data);
        check("12 couleurs compactees utilises",
                listOf(out, "filament_colour").size() == 4
                        && "#020000".equals(
                                listOf(out, "filament_colour").get(0))
                        && "#050000".equals(
                                listOf(out, "filament_colour").get(1))
                        && "#090000".equals(
                                listOf(out, "filament_colour").get(2))
                        && "#0C0000".equals(
                                listOf(out, "filament_colour").get(3)));
        check("12 temperatures compactees",
                "202".equals(listOf(out, "nozzle_temperature").get(0))
                        && "212".equals(
                                listOf(out, "nozzle_temperature").get(3))
                        && listOf(out, "filament_flow_ratio").size() == 4);
        String modelSettings = new String(
                unzip(result.data).get("Metadata/model_settings.config"),
                StandardCharsets.UTF_8);
        check("12 extrudeurs objets remappes 1,2,3",
                modelSettings.contains(
                        "id=\"10\"><metadata key=\"extruder\" value=\"1\"")
                        && modelSettings.contains(
                                "id=\"11\"><metadata key=\"extruder\""
                                        + " value=\"2\"")
                        && modelSettings.contains(
                                "id=\"12\"><metadata key=\"extruder\""
                                        + " value=\"3\""));
        String geometry = new String(
                unzip(result.data).get("3D/Objects/object_1.model"),
                StandardCharsets.UTF_8);
        check("12 peinture etat12 remappe etat4",
                geometry.contains("paint_color=\"1C\""));
        check("12 peinture split remappee",
                geometry.contains("paint_color=\"1C41\""));
        ThreeMfConverter.Summary converted =
                ThreeMfConverter.analyze(result.data);
        check("12 converti reanalyse 4 filaments",
                converted.ok && converted.filaments.size() == 4);
    }

    /**
     * Bug 10.2 capture Fabrice : projet 4 couleurs, un seul objet
     * base filament 1 peint en 2/3/4, un seul plateau, slice_info
     * périmé ne citant que le filament 1. Les 4 couleurs doivent
     * rester, plateau compris.
     */
    private static void testSinglePlatePaintedFour() throws Exception {
        String painted = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"8\"/>"
                        + "<triangle v1=\"0\" v2=\"2\" v3=\"3\""
                        + " paint_color=\"0C\"/>"
                        + "<triangle v1=\"0\" v2=\"3\" v3=\"1\""
                        + " paint_color=\"1C\"/>");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", painted);
        entries.put("Metadata/project_settings.config",
                multiSettings(4));
        entries.put("Metadata/model_settings.config",
                "<config><plate>"
                        + "<metadata key=\"plater_id\" value=\"1\"/>"
                        + "<model_instance><metadata"
                        + " key=\"object_id\" value=\"2\"/>"
                        + "</model_instance></plate>"
                        + "<object id=\"2\"><metadata"
                        + " value=\"1\" key=\"extruder\"/></object>"
                        + "</config>");
        entries.put("Metadata/slice_info.config",
                "<config><plate>"
                        + "<filament id=\"1\" used_m=\"10\" used_g=\"30\"/>"
                        + "</plate></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("1 plateau peint analyse ok", summary.ok);
        check("1 plateau peint 4 couleurs gardees",
                summary.filaments.size() == 4
                        && summary.removedUnusedFilaments.isEmpty());
        check("1 plateau peint plateau = 4 couleurs",
                summary.plates.size() == 1
                        && summary.plates.get(0).usedSourceFilaments
                                .toString().equals("[1, 2, 3, 4]"));
    }

    /** Objets séparés sans peinture, 2 plateaux, 2 couleurs. */
    private static void testSeparateObjectsTwoPlates()
            throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        entries.put("Metadata/project_settings.config",
                multiSettings(2));
        entries.put("Metadata/model_settings.config",
                "<config>"
                        + "<plate><model_instance object_id=\"10\"/>"
                        + "</plate>"
                        + "<plate><model_instance object_id=\"11\"/>"
                        + "</plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object>"
                        + "<object id=\"11\"><part id=\"1\">"
                        + "<metadata key=\"extruder\" value=\"2\"/>"
                        + "</part></object></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("objets separes 2 couleurs", summary.ok
                && summary.filaments.size() == 2);
        check("objets separes plateaux [1] et [2]",
                summary.plates.size() == 2
                        && summary.plates.get(0).usedSourceFilaments
                                .toString().equals("[1]")
                        && summary.plates.get(1).usedSourceFilaments
                                .toString().equals("[2]"));
    }

    /**
     * Multi-plateaux peint attribuable par composants p:path :
     * plateau 1 base 1 + peinture 2, plateau 2 base 3 +
     * peinture 4.
     */
    private static void testMultiPlatePaintedAttributed()
            throws Exception {
        String main = "<?xml version=\"1.0\"?>"
                + "<model unit=\"millimeter\"><resources>"
                + "<object id=\"2\" type=\"model\"><components>"
                + "<component objectid=\"1\""
                + " p:path=\"/3D/Objects/object_1.model\"/>"
                + "</components></object>"
                + "<object id=\"3\" type=\"model\"><components>"
                + "<component objectid=\"1\""
                + " p:path=\"/3D/Objects/object_2.model\"/>"
                + "</components></object></resources><build>"
                + "<item objectid=\"2\"/><item objectid=\"3\"/>"
                + "</build></model>";
        String painted2 = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"8\"/>");
        String painted4 = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"1C\"/>");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", main);
        entries.put("3D/Objects/object_1.model", painted2);
        entries.put("3D/Objects/object_2.model", painted4);
        entries.put("Metadata/project_settings.config",
                multiSettings(4));
        entries.put("Metadata/model_settings.config",
                "<config>"
                        + "<plate><model_instance object_id=\"2\"/>"
                        + "</plate>"
                        + "<plate><model_instance object_id=\"3\"/>"
                        + "</plate>"
                        + "<object id=\"2\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object>"
                        + "<object id=\"3\"><metadata key=\"extruder\""
                        + " value=\"3\"/></object></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("multiplateaux peint 4 couleurs", summary.ok
                && summary.filaments.size() == 4);
        check("multiplateaux peint plateaux [1,2] et [3,4]",
                summary.plates.size() == 2
                        && summary.plates.get(0).usedSourceFilaments
                                .toString().equals("[1, 2]")
                        && summary.plates.get(1).usedSourceFilaments
                                .toString().equals("[3, 4]"));
    }

    /**
     * Multi-plateaux peint non attribuable (ids model_settings
     * sans correspondance géométrie) : aucune couleur masquée,
     * usedSourceFilaments vide = toutes affichées.
     */
    private static void testMultiPlatePaintedUnknown()
            throws Exception {
        String painted = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"8\"/>"
                        + "<triangle v1=\"0\" v2=\"2\" v3=\"3\""
                        + " paint_color=\"0C\"/>"
                        + "<triangle v1=\"0\" v2=\"3\" v3=\"1\""
                        + " paint_color=\"1C\"/>");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", painted);
        entries.put("Metadata/project_settings.config",
                multiSettings(4));
        entries.put("Metadata/model_settings.config",
                "<config>"
                        + "<plate><model_instance object_id=\"10\"/>"
                        + "</plate>"
                        + "<plate><model_instance object_id=\"11\"/>"
                        + "</plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object>"
                        + "<object id=\"11\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("multiplateaux inconnu 4 couleurs", summary.ok
                && summary.filaments.size() == 4);
        check("multiplateaux inconnu aucune couleur masquee",
                summary.plates.size() == 2
                        && summary.plates.get(0).usedSourceFilaments
                                .isEmpty()
                        && summary.plates.get(1).usedSourceFilaments
                                .isEmpty());
    }

    /** Lecture incomplète : objet placé non décrit, garder tout. */
    private static void testIncompleteKeepsAll() throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        entries.put("Metadata/project_settings.config",
                multiSettings(4));
        entries.put("Metadata/model_settings.config",
                "<config><plate>"
                        + "<model_instance object_id=\"99\"/></plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"1\"/></object></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("incomplet garde les 4 couleurs", summary.ok
                && summary.filaments.size() == 4
                && summary.removedUnusedFilaments.isEmpty());
    }


    /**
     * Bug 10.3 plateau 4 (jaune + blanc, liste réduite au blanc,
     * pastilles blanches) : model_settings/slice_info n'annoncent
     * que le filament 2 sur chaque plateau alors que le projet
     * utilise 1/2/3 (peinture). Attribution incomplète = aucune
     * couleur masquée. Et parties attribuables : plateau 2 =
     * base 2 + partie 3, les deux couleurs listées.
     */
    private static void testPlateColorsIncompleteAndParts()
            throws Exception {
        String painted = OBJECT_MODEL.replace(
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\""
                        + " paint_color=\"4\"/>"
                        + "<triangle v1=\"0\" v2=\"2\" v3=\"3\""
                        + " paint_color=\"0C\"/>");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", CONTENT_TYPES);
        entries.put("3D/3dmodel.model", MAIN_MODEL);
        entries.put("3D/Objects/object_1.model", painted);
        entries.put("Metadata/project_settings.config",
                multiSettings(3));
        entries.put("Metadata/model_settings.config",
                "<config>"
                        + "<plate><model_instance object_id=\"10\"/>"
                        + "</plate>"
                        + "<plate><model_instance object_id=\"11\"/>"
                        + "</plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"2\"/></object>"
                        + "<object id=\"11\"><metadata key=\"extruder\""
                        + " value=\"2\"/></object></config>");
        entries.put("Metadata/slice_info.config",
                "<config><plate>"
                        + "<filament id=\"2\" used_m=\"5\"/>"
                        + "</plate><plate>"
                        + "<filament id=\"2\" used_m=\"5\"/>"
                        + "</plate></config>");
        ThreeMfConverter.Summary summary =
                ThreeMfConverter.analyze(zip(entries));
        check("plateau incomplet 3 couleurs projet",
                summary.ok && summary.filaments.size() == 3);
        check("plateau incomplet aucune couleur masquee",
                summary.plates.size() == 2
                        && summary.plates.get(0).usedSourceFilaments
                                .isEmpty()
                        && summary.plates.get(1).usedSourceFilaments
                                .isEmpty());

        entries.put("3D/Objects/object_1.model", OBJECT_MODEL);
        entries.remove("Metadata/slice_info.config");
        entries.put("Metadata/model_settings.config",
                "<config>"
                        + "<plate><model_instance object_id=\"10\"/>"
                        + "</plate>"
                        + "<plate><model_instance object_id=\"11\"/>"
                        + "</plate>"
                        + "<object id=\"10\"><metadata key=\"extruder\""
                        + " value=\"2\"/><part id=\"1\">"
                        + "<metadata key=\"extruder\" value=\"1\"/>"
                        + "</part></object>"
                        + "<object id=\"11\"><metadata key=\"extruder\""
                        + " value=\"2\"/><part id=\"1\">"
                        + "<metadata key=\"extruder\" value=\"3\"/>"
                        + "</part></object></config>");
        summary = ThreeMfConverter.analyze(zip(entries));
        check("plateau parties jaune+blanc liste complete",
                summary.ok && summary.plates.size() == 2
                        && summary.plates.get(0).usedSourceFilaments
                                .toString().equals("[1, 2]")
                        && summary.plates.get(1).usedSourceFilaments
                                .toString().equals("[2, 3]"));
    }


    /**
     * Gros fichier type ROCKY MULTIPART 30 Mo : 1,5 M vertex +
     * 1,5 M triangles, miniatures plateaux. Une seule passe,
     * progression %, timing borné (ancien scan regex + 3 passes
     * de décompression = lecture extrêmement longue).
     */
    private static void testLargeAnalyzeTiming() throws Exception {
        File tmp = File.createTempFile("u1home-large-", ".3mf");
        tmp.deleteOnExit();
        ZipOutputStream zip = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(tmp)));
        zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
        zip.write(CONTENT_TYPES.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("3D/3dmodel.model"));
        zip.write(MAIN_MODEL.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("Metadata/plate_1.png"));
        zip.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3});
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("Metadata/plate_2.png"));
        zip.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 4, 5, 6});
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("Metadata/project_settings.config"));
        zip.write(multiSettings(2).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("3D/Objects/object_1.model"));
        StringBuilder chunk = new StringBuilder(1 << 20);
        chunk.append("<model><resources><object id=\"1\"><mesh>"
                + "<vertices>");
        zip.write(chunk.toString().getBytes(StandardCharsets.UTF_8));
        int vertices = 1500000;
        for (int i = 0; i < vertices; i++) {
            chunk.setLength(0);
            chunk.append("<vertex x=\"").append(i % 200)
                    .append("\" y=\"").append(i % 180)
                    .append("\" z=\"").append(i % 50).append("\"/>");
            zip.write(chunk.toString().getBytes(StandardCharsets.UTF_8));
        }
        zip.write("</vertices><triangles>"
                .getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < vertices; i++) {
            chunk.setLength(0);
            chunk.append("<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>");
            zip.write(chunk.toString().getBytes(StandardCharsets.UTF_8));
        }
        zip.write(("</triangles></mesh></object></resources>"
                + "<build/></model>").getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.close();
        final int[] progress = {-1, 0};
        long start = System.nanoTime();
        ThreeMfConverter.Analysis analysis =
                ThreeMfConverter.analyzeDetailed(tmp,
                        new ThreeMfConverter.ProgressListener() {
                            @Override public void onProgress(int percent) {
                                if (percent < progress[0]) progress[1] = -1;
                                progress[0] = percent;
                            }
                        });
        long elapsedMs = (System.nanoTime() - start) / 1000000;
        System.out.println("Gros 3MF analyse une passe : " + elapsedMs
                + " ms, fichier " + tmp.length() + " octets");
        check("gros fichier analyse ok", analysis.summary.ok);
        check("gros fichier miniatures meme passe",
                analysis.platePngs.size() == 2);
        check("gros fichier progression 100 monotone",
                progress[0] == 100 && progress[1] == 0);
        check("gros fichier timing borne", elapsedMs < 20000);
        long fastStart = System.nanoTime();
        ThreeMfConverter.Analysis fast =
                ThreeMfConverter.analyzeFast(tmp);
        long fastMs = (System.nanoTime() - fastStart) / 1000000;
        System.out.println("Gros 3MF chemin rapide : " + fastMs + " ms");
        check("chemin rapide ok sans geometrie",
                fast.summary.ok && !fast.summary.detailedAnalysis
                        && fast.platePngs.size() == 2);
        check("chemin rapide tres rapide", fastMs < 2000);
        tmp.delete();
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
