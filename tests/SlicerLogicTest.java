package fr.fabrice.multiace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Tests hors ligne preparation embed slicer embarque (v9.0). */
public final class SlicerLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    private static final String PRINTER = "{"
            + "\"printer_model\":\"Snapmaker U1\","
            + "\"machine_start_gcode\":\"PRINT_START\\nM140 S60\","
            + "\"machine_end_gcode\":\"M104 S0\","
            + "\"change_filament_gcode\":\"; change\","
            + "\"nozzle_diameter\":[\"0.4\",\"0.4\",\"0.4\",\"0.4\"],"
            + "\"printable_area\":[\"0x0\",\"270x0\",\"270x270\",\"0x270\"]"
            + "}";
    private static final String PROCESS = "{"
            + "\"layer_height\":\"0.2\",\"wall_loops\":\"2\","
            + "\"sparse_infill_density\":\"15%\",\"enable_support\":\"0\"}";
    private static final String FILAMENT = "{"
            + "\"filament_type\":[\"PLA\"],\"fan_min_speed\":[\"100\"],"
            + "\"filament_flow_ratio\":[\"0.98\"]}";

    public static void main(String[] args) throws Exception {
        testEmbedKeepsAuthorAndAddsU1();
        testEmbedOverrides();
        testFastObjectSupports();
        testEmbedWithoutSettings();
        testDefaultsAndFormatting();
        testHeavyTriangles();
        System.out.println("SlicerLogicTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void testHeavyTriangles() {
        long plenty = 2L * 1024 * 1024 * 1024;
        check(SlicerLogic.triangleRefusal(1500000, plenty).isEmpty(),
                "1,5M accepte");
        check(SlicerLogic.triangleRefusal(3899038, plenty).isEmpty(),
                "3,9M Fabrice accepte");
        check(SlicerLogic.triangleRefusal(6000000, plenty).isEmpty(),
                "6M limite accepte");
        check(!SlicerLogic.triangleRefusal(6000001, plenty).isEmpty(),
                "au-dela 6M refuse");
        check(!SlicerLogic.triangleRefusal(3899038,
                300L * 1024 * 1024).isEmpty(),
                "lourd + memoire pleine refuse");
        check(SlicerLogic.triangleRefusal(3899038, -1).isEmpty(),
                "memoire inconnue laisse passer");
        check(!SlicerLogic.isHeavy(2000000), "2M pas lourd");
        check(SlicerLogic.isHeavy(3899038), "3,9M lourd");
        check(SlicerLogic.heavyWarning(3899038).contains("annuler"),
                "avertissement annulation");
    }

    private static void testEmbedKeepsAuthorAndAddsU1() throws Exception {
        String settings = "{"
                + "\"printer_model\":\"Bambu Lab P1S\","
                + "\"layer_height\":\"0.16\",\"wall_loops\":\"3\","
                + "\"sparse_infill_density\":\"20%\","
                + "\"enable_support\":\"1\",\"support_type\":\"tree(auto)\","
                + "\"filament_colour\":[\"#FF0000\",\"#00FF00\"],"
                + "\"filament_type\":[\"PLA\",\"PETG\"],"
                + "\"nozzle_temperature\":[\"220\",\"250\"],"
                + "\"fan_min_speed\":[\"10\",\"10\"],"
                + "\"ams_filament_setting\":[\"x\"],"
                + "\"machine_start_gcode\":\"M620 S0\""
                + "}";
        byte[] source = make3mf(settings, true);
        SlicerLogic.EmbedResult result = SlicerLogic.embed(source,
                PRINTER, PROCESS, FILAMENT, new SlicerLogic.Overrides(), 2);
        check(result.ok, "embed ok: " + result.error);
        Map<String, Object> config = result.config;
        check("0.16".equals(config.get("layer_height")),
                "couche auteur gardee");
        check("3".equals(config.get("wall_loops")), "parois auteur");
        check("20%".equals(config.get("sparse_infill_density")),
                "remplissage auteur");
        check("1".equals(config.get("enable_support")), "supports auteur");
        check(String.valueOf(config.get("machine_start_gcode"))
                .contains("PRINT_START"), "start U1 superpose");
        check("1".equals(config.get("snapmaker_authored_profile")),
                "marqueur moteur");
        check("2".equals(config.get("extruder_count")), "2 extrudeurs");
        check("1".equals(config.get("enable_prime_tower")),
                "prime tower multi");
        check(!config.containsKey("ams_filament_setting"), "AMS retire");
        check(String.valueOf(config.get("fan_min_speed")).contains("100"),
                "refroidissement sur U1");
        check("Textured PEI Plate".equals(config.get("curr_bed_type")),
                "plateau PEI texture par defaut");
        check(String.valueOf(config.get("extruder_colour"))
                .contains("#FF0000"), "couleurs extrudeurs auteur");
        check(String.valueOf(config.get("filament_colour"))
                .contains("#FF0000"), "couleurs auteur");
        String embedded = readEntry(result.data,
                "Metadata/project_settings.config");
        check(embedded != null && embedded.contains("PRINT_START"),
                "settings embarques dans le zip");
        check(readEntry(result.data, "Metadata/plate_1.gcode") == null,
                "gcode embarque retire");
        check(readEntry(result.data, "3D/3dmodel.model") != null,
                "geometrie conservee");
    }

    private static void testEmbedOverrides() throws Exception {
        byte[] source = make3mf("{\"layer_height\":\"0.2\","
                + "\"filament_colour\":[\"#FFFFFF\"]}", false);
        SlicerLogic.Overrides overrides = new SlicerLogic.Overrides();
        overrides.layerHeight = 0.12f;
        overrides.infillPercent = 30;
        overrides.wallLoops = 4;
        overrides.supports = 1;
        overrides.fast = true;
        SlicerLogic.EmbedResult result = SlicerLogic.embed(source,
                PRINTER, PROCESS, FILAMENT, overrides, 1);
        check(result.ok, "embed overrides ok");
        check("0.12".equals(result.config.get("layer_height")),
                "couche choisie");
        check("30%".equals(result.config.get("sparse_infill_density")),
                "remplissage choisi");
        check("4".equals(result.config.get("wall_loops")), "parois choisies");
        check("1".equals(result.config.get("enable_support")),
                "supports choisis");
        check("0".equals(result.config.get("enable_arc_fitting")),
                "mode rapide sans arcs");
        check("0.05".equals(result.config.get("resolution")),
                "mode rapide resolution");
        check("normal(auto)".equals(result.config.get("support_type")),
                "mode rapide supports normaux");
        check("snug".equals(result.config.get("support_style")),
                "mode rapide supports snug");
    }


    private static void testFastObjectSupports() throws Exception {
        String settings = "{\"layer_height\":\"0.2\","
                + "\"enable_support\":\"1\","
                + "\"support_type\":\"tree(auto)\","
                + "\"wall_generator\":\"arachne\","
                + "\"sparse_infill_pattern\":\"gyroid\","
                + "\"fuzzy_skin\":\"external\","
                + "\"ironing_type\":\"top surfaces\","
                + "\"adaptive_layer_height\":\"1\","
                + "\"resolution\":\"0.012\","
                + "\"filament_colour\":[\"#FFFFFF\"]}";
        String modelSettings = "<config>"
                + "<object id=\"2\">"
                + "<metadata key=\"name\" value=\"tree frog\"/>"
                + "<metadata key=\"extruder\" value=\"1\"/>"
                + "<metadata key=\"support_type\" "
                + "value=\"tree(auto)\"/>"
                + "<metadata key=\"support_style\" "
                + "value=\"organic\"/>"
                + "<part id=\"3\" support_type=\"tree(manual)\" "
                + "support_style=\"tree_strong\"/>"
                + "<metadata key=\"wall_generator\" "
                + "value=\"arachne\"/>"
                + "<metadata key=\"sparse_infill_pattern\" "
                + "value=\"gyroid\"/>"
                + "<metadata key=\"fuzzy_skin\" "
                + "value=\"external\"/>"
                + "</object></config>";
        byte[] source = make3mf(settings, false, modelSettings);
        byte[] sourceBefore = source.clone();
        SlicerLogic.Overrides fast = new SlicerLogic.Overrides();
        fast.supports = 1;
        fast.fast = true;
        SlicerLogic.EmbedResult result = SlicerLogic.embed(source,
                PRINTER, PROCESS, FILAMENT, fast, 1);
        check(result.ok, "embed rapide objets ok: " + result.error);
        check(result.fastObjectSupportChanges == 7,
                "7 reglages couteux par objet convertis");
        String converted = readEntry(result.data,
                "Metadata/model_settings.config");
        check(converted != null
                && converted.contains("key=\"support_type\" "
                        + "value=\"normal(auto)\"")
                && converted.contains("key=\"support_style\" "
                        + "value=\"snug\"")
                && converted.contains("support_type=\"normal(auto)\"")
                && converted.contains("support_style=\"snug\""),
                "supports arbre objets vers normaux snug");
        check(converted != null
                && converted.contains("key=\"wall_generator\" "
                        + "value=\"classic\"")
                && converted.contains(
                        "key=\"sparse_infill_pattern\" "
                                + "value=\"grid\"")
                && converted.contains("key=\"fuzzy_skin\" "
                        + "value=\"none\""),
                "arachne gyroid fuzzy objets simplifies");
        check("classic".equals(result.config.get("wall_generator"))
                && "grid".equals(
                        result.config.get("sparse_infill_pattern"))
                && "none".equals(result.config.get("fuzzy_skin"))
                && "no ironing".equals(
                        result.config.get("ironing_type"))
                && "0".equals(
                        result.config.get("adaptive_layer_height")),
                "mode rapide global point fort");
        check(converted != null && converted.contains("tree frog")
                && converted.contains("key=\"extruder\" value=\"1\""),
                "nom tree et extrudeur objets inchanges");
        check(java.util.Arrays.equals(source, sourceBefore),
                "fichier source non modifie mode rapide");
        check("<model><resources/></model>".equals(readEntry(
                result.data, "3D/3dmodel.model")),
                "geometrie inchangée mode rapide");

        SlicerLogic.Overrides normal = new SlicerLogic.Overrides();
        normal.supports = 1;
        SlicerLogic.EmbedResult untouched = SlicerLogic.embed(source,
                PRINTER, PROCESS, FILAMENT, normal, 1);
        check(untouched.ok
                && untouched.fastObjectSupportChanges == 0
                && modelSettings.equals(readEntry(untouched.data,
                        "Metadata/model_settings.config")),
                "hors mode rapide model_settings intact");
    }

    private static void testEmbedWithoutSettings() throws Exception {
        byte[] source = make3mf(null, false);
        SlicerLogic.EmbedResult result = SlicerLogic.embed(source,
                PRINTER, PROCESS, FILAMENT, new SlicerLogic.Overrides(), 1);
        check(result.ok, "embed sans settings ok: " + result.error);
        check("0.2".equals(result.config.get("layer_height")),
                "process standard");
        check(readEntry(result.data,
                "Metadata/project_settings.config") != null,
                "settings crees");
    }

    private static void testDefaultsAndFormatting() {
        ThreeMfConverter.Summary summary = new ThreeMfConverter.Summary();
        summary.layerHeight = "0.16";
        summary.wallLoops = "3";
        summary.infill = "20%";
        summary.supports = "oui (tree)";
        SlicerLogic.Overrides defaults =
                SlicerLogic.defaultsFromSummary(summary);
        check(Math.abs(defaults.layerHeight - 0.16f) < 0.001f,
                "defaut couche auteur");
        check(defaults.infillPercent == 20, "defaut remplissage auteur");
        check(defaults.wallLoops == 3, "defaut parois auteur");
        check(defaults.supports == 1, "defaut supports auteur");
        check("1 h 05".equals(SlicerLogic.formatDuration(3900f)),
                "duree formatee");
        check(SlicerLogic.filamentPerHead(
                "; filament used [g] = 12.3, 4.5\n; autre\n").size() == 1,
                "filament par tete lu");
        check("modele.gcode".equals(SlicerLogic.gcodeName("modele-U1.3mf")),
                "nom gcode");
    }

    private static byte[] make3mf(String settings, boolean withGcode)
            throws Exception {
        return make3mf(settings, withGcode, null);
    }

    private static byte[] make3mf(String settings, boolean withGcode,
            String modelSettings) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(out);
        write(zip, "3D/3dmodel.model",
                "<model><resources/></model>");
        if (settings != null) {
            write(zip, "Metadata/project_settings.config", settings);
        }
        if (modelSettings != null) {
            write(zip, "Metadata/model_settings.config", modelSettings);
        }
        if (withGcode) {
            write(zip, "Metadata/plate_1.gcode", "G28\n");
        }
        zip.close();
        return out.toByteArray();
    }

    private static void write(ZipOutputStream zip, String name, String text)
            throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String readEntry(byte[] data, String wanted)
            throws Exception {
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
            if (entry.getName().equals(wanted)) {
                return out.toString("UTF-8");
            }
        }
        return null;
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
