package fr.fabrice.multiace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Matrice d'import fiable (v10.3) : MakerWorld/3MF multi-plateaux,
 * couleurs blanches/peintes, objets/parties, G-code, STL, gros
 * fichier. Règle : union slice_info + model_settings objet/partie
 * + paint_color par plateau ; doute = garder toutes les couleurs ;
 * aucun blocage faux positif quand le plateau choisi est <= 4.
 */
public final class ImportMatrixTest {
    private static int checks, failures;

    private static final String CT = "<?xml version=\"1.0\"?>"
            + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
            + "<Default Extension=\"model\" ContentType=\"application/vnd.ms-package.3dmanufacturing-3dmodel+xml\"/>"
            + "<Default Extension=\"config\" ContentType=\"text/plain\"/></Types>";
    private static final String MAIN = "<?xml version=\"1.0\"?>"
            + "<model unit=\"millimeter\"><resources>"
            + "<object id=\"2\" type=\"model\"><components>"
            + "<component objectid=\"1\"/></components></object></resources>"
            + "<build><item objectid=\"2\" transform=\"1 0 0 0 1 0 0 0 1 10 20 0\"/></build></model>";
    private static final String OBJ = "<?xml version=\"1.0\"?>"
            + "<model unit=\"millimeter\"><resources><object id=\"1\" type=\"model\"><mesh>"
            + "<vertices><vertex x=\"0\" y=\"0\" z=\"0\"/><vertex x=\"50\" y=\"0\" z=\"0\"/>"
            + "<vertex x=\"50\" y=\"40\" z=\"10\"/><vertex x=\"0\" y=\"40\" z=\"10\"/></vertices>"
            + "<triangles><triangle v1=\"0\" v2=\"1\" v3=\"2\"/></triangles></mesh></object>"
            + "</resources><build/></model>";
    private static final String[] COLORS = {"#FF0000","#00FF00","#0000FF","#FFFF00",
            "#FF00FF","#00FFFF","#FF8000","#8000FF","#008000","#000000"};

    public static void main(String[] args) throws Exception {
        testEightColorsThreePlates();
        testPlateItselfEightVirtual();
        testWhiteDeclaredSliceInfoColors();
        testPaintedAndPartsUnion();
        testDoubtKeepsAll();
        testSliceInfoPlateNumberOrder();
        testGcodeExternalAndVirtual();
        testStlAndEmbedCounts();
        testLargeFastSummary();
        testAuditPlateJsonAndPreviewVirtual();
        System.out.println("ImportMatrixTest: " + checks + " checks, "
                + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) { failures++; System.out.println("FAIL " + name); }
    }

    private static String settings(int n, boolean white) {
        StringBuilder sb = new StringBuilder("{\"printer_model\":\"Bambu Lab P1S\","
                + "\"print_settings_id\":\"0.20mm Standard\",\"layer_height\":\"0.2\","
                + "\"wall_loops\":\"2\",\"sparse_infill_density\":\"15%\",\"enable_support\":\"0\",");
        array(sb, "filament_colour", n, white);
        sb.append("\"filament_type\":[");
        for (int i=0;i<n;i++) sb.append(i==0?"":",").append("\"PLA\"");
        sb.append("],\"filament_settings_id\":[");
        for (int i=0;i<n;i++) sb.append(i==0?"":",").append("\"Bambu PLA @BBL P1S\"");
        sb.append("],\"nozzle_temperature\":[");
        for (int i=0;i<n;i++) sb.append(i==0?"":",").append("\"").append(210+i*2).append("\"");
        sb.append("],\"hot_plate_temp\":[");
        for (int i=0;i<n;i++) sb.append(i==0?"":",").append("\"60\"");
        return sb.append("],\"machine_start_gcode\":\"G28\"}").toString();
    }
    private static void array(StringBuilder sb, String key, int n, boolean white) {
        sb.append('"').append(key).append("\":[");
        for (int i=0;i<n;i++) sb.append(i==0?"":",").append('"')
                .append(white ? "#FFFFFF" : COLORS[i % COLORS.length]).append('"');
        sb.append("],");
    }

    /** Objets 10.. par plateau, extrudeur = filament. */
    private static byte[] project(int filaments, int[][] plates,
            boolean white, String sliceInfo, String objectModel)
            throws Exception {
        Map<String,String> e = new LinkedHashMap<>();
        e.put("[Content_Types].xml", CT);
        e.put("3D/3dmodel.model", MAIN);
        e.put("3D/Objects/object_1.model", objectModel == null ? OBJ : objectModel);
        e.put("Metadata/project_settings.config", settings(filaments, white));
        StringBuilder ms = new StringBuilder("<config>");
        for (int p=0;p<plates.length;p++) {
            ms.append("<plate><metadata key=\"plater_id\" value=\"")
              .append(p+1).append("\"/>");
            for (int f : plates[p]) ms.append("<model_instance object_id=\"")
                    .append(10+f).append("\"/>");
            ms.append("</plate>");
        }
        for (int f=1;f<=filaments;f++) ms.append("<object id=\"").append(10+f)
                .append("\"><metadata key=\"extruder\" value=\"").append(f)
                .append("\"/></object>");
        e.put("Metadata/model_settings.config", ms.append("</config>").toString());
        if (sliceInfo != null) e.put("Metadata/slice_info.config", sliceInfo);
        return zip(e);
    }

    private static byte[] zip(Map<String,String> entries) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(out);
        for (Map.Entry<String,String> en : entries.entrySet()) {
            z.putNextEntry(new ZipEntry(en.getKey()));
            z.write(en.getValue().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        z.close();
        return out.toByteArray();
    }
    private static Map<String,String> unzip(byte[] data) throws Exception {
        Map<String,String> out = new LinkedHashMap<>();
        ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(data));
        ZipEntry en; byte[] buf = new byte[8192];
        while ((en = z.getNextEntry()) != null) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); int r;
            while ((r = z.read(buf)) > 0) b.write(buf,0,r);
            out.put(en.getName(), b.toString("UTF-8"));
        }
        return out;
    }

    private static void testEightColorsThreePlates() throws Exception {
        byte[] data = project(8, new int[][]{{1,2,3},{4,5},{6,7,8}},
                false, null, null);
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        check("8 couleurs projet ok", s.ok && s.filaments.size()==8);
        check("3 plateaux", s.plates.size()==3);
        check("plateau1 3 couleurs", Arrays.equals(
                MultiColorLogic.plateFilaments(s,0), new int[]{0,1,2}));
        check("plateau2 2 couleurs", Arrays.equals(
                MultiColorLogic.plateFilaments(s,1), new int[]{3,4}));
        check("plateau3 3 couleurs", Arrays.equals(
                MultiColorLogic.plateFilaments(s,2), new int[]{5,6,7}));
        int[] heads = MultiColorLogic.defaultHeads(s, 2);
        check("tetes plateau3 T1-T3", heads[5]==0 && heads[6]==1 && heads[7]==2);
        MultiColorLogic.Plan plan = MultiColorLogic.plan(s, 2, heads, null);
        check("plateau3 pas virtuel", !plan.virtual() && plan.slotCount()==3);
        check("plateau3 aucune bobine exigee", plan.slotsWithoutSpool().size()==3
                && !plan.virtual());
        ThreeMfConverter.Result r = ThreeMfConverter.convertToSlots(
                data, plan.converterMapping(8), null, plan.slotFilament);
        check("conversion plateau3 ok", r.ok);
        Map<String,String> out = unzip(r.data);
        String cfg = out.get("Metadata/project_settings.config");
        check("config plateau3 3 filaments", cfg != null
                && cfg.contains("#00FFFF") && !cfg.contains("#FF0000"));
        String ms = out.get("Metadata/model_settings.config");
        check("extrudeurs plateau3 remappes 1..3", ms != null
                && ms.contains("value=\"1\"") && ms.contains("value=\"3\""));
    }

    private static ColorAssignmentLogic.PlannedSpool spool(
            int ace, int slot, int head) {
        ColorAssignmentLogic.PlannedSpool p =
                new ColorAssignmentLogic.PlannedSpool();
        p.aceIndex=ace; p.slotIndex=slot; p.targetHead=head;
        p.material="PLA"; p.color="#FF0000";
        return p;
    }

    private static void testPlateItselfEightVirtual() throws Exception {
        byte[] data = project(8, new int[][]{{1,2,3,4,5,6,7,8}},
                false, null, null);
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        int[] heads = {0,1,2,3,0,1,2,3};
        ColorAssignmentLogic.PlannedSpool[] planned = new ColorAssignmentLogic.PlannedSpool[8];
        for (int i=0;i<8;i++) planned[i]=spool(i/4, i%4, heads[i]);
        planned[7]=spool(0,0,3); // meme bobine que filament1 mais tete diff: pas fusion
        MultiColorLogic.Plan plan = MultiColorLogic.plan(s,0,heads,planned);
        check("plateau 8 virtuel 8 slots", plan.virtual() && plan.slotCount()==8);
        // Fusion seulement meme bobine+meme tete
        planned[4]=spool(0,0,0);
        plan = MultiColorLogic.plan(s,0,heads,planned);
        check("fusion meme bobine 7 slots", plan.slotCount()==7);
        planned[4]=spool(1,0,0);
        plan = MultiColorLogic.plan(s,0,heads,planned);
        check("bobines differentes pas fusion", plan.slotCount()==8);
        check("toutes bobines choisies", plan.slotsWithoutSpool().isEmpty());
        check("initiales 4 tetes", countNonNull(plan.initialPlanned())==4);
        // G-code virtuel 8 couleurs
        StringBuilder g = new StringBuilder("; filament_colour = #FF0000,#00FF00\n"
                + "SM_PRINT_AUTO_FEED EXTRUDER=0\nSM_PRINT_AUTO_FEED EXTRUDER=1\n"
                + "M109 S210 T0\nT0\nG1 X10 Y10 E1\n");
        for (int t=1;t<8;t++) {
            g.append("; Change Tool").append(t-1).append(" -> Tool").append(t)
             .append("\nG1 E-8 F2400\nM109 S").append(210+t*2).append(" T").append(t)
             .append("\nT").append(t).append("\nG1 X").append(10+t)
             .append(" Y10 E1\n");
        }
        // retour couleur 1 : recharger bobine initiale T1
        g.append("; Change Tool7 -> Tool0\nG1 E-8 F2400\nM109 S210 T0\nT0\nG1 X20 Y10 E1\n");
        String out = MultiColorLogic.rewriteText(g.toString(), plan);
        boolean badTool = false;
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.matches("T[4-9].*")
                    || t.matches("M10[49].* T[4-9].*")) {
                badTool = true;
            }
        }
        check("gcode aucun T4-T7 physique", !badTool);
        check("gcode echanges ACE inseres", count(out,"ACE_LOAD_HEAD")>=4
                && count(out,"ACE_UNLOAD_HEAD")>=4);
        check("gcode en-tete virtuel", out.contains("U1HOME_MULTICOLOR virtual=8"));
        MultiColorLogic.Header h = MultiColorLogic.parseHeader(
                out.substring(out.indexOf("U1HOME"), out.indexOf("\n",
                        out.indexOf("U1HOME"))));
        check("en-tete relu 8 tetes", h != null && h.virtualCount==8
                && h.slotHeads.length==8);
        // Conversion slots 8 conservee
        ThreeMfConverter.Result r = ThreeMfConverter.convertToSlots(
                data, plan.converterMapping(8), null);
        check("conversion 8 slots ok", r.ok
                && unzip(r.data).get("Metadata/project_settings.config")
                        .contains("#8000FF"));
    }
    private static int countNonNull(Object[] a){int n=0;for(Object o:a)if(o!=null)n++;return n;}
    private static int count(String s,String sub){int n=0,i=0;while((i=s.indexOf(sub,i))>=0){n++;i+=sub.length();}return n;}

    private static void testWhiteDeclaredSliceInfoColors() throws Exception {
        String slice = "<config>"
                + "<plate><metadata key=\"index\" value=\"1\"/>"
                + "<filament id=\"1\" color=\"#FF0000\" used_m=\"5\"/>"
                + "<filament id=\"2\" color=\"#FFFFFF\" used_m=\"5\"/></plate>"
                + "<plate><metadata key=\"index\" value=\"2\"/>"
                + "<filament id=\"3\" color=\"#FFFF00\" used_m=\"5\"/>"
                + "<filament id=\"4\" color=\"#0000FF\" used_m=\"5\"/></plate></config>";
        byte[] data = project(4, new int[][]{{1,2},{3,4}}, true, slice, null);
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        check("blancs declares 4 filaments", s.ok && s.filaments.size()==4);
        check("vraies couleurs slice_info", "#FF0000".equals(s.filaments.get(0).color)
                && "#FFFF00".equals(s.filaments.get(2).color));
        check("plateaux blancs separes", Arrays.equals(
                MultiColorLogic.plateFilaments(s,1), new int[]{2,3}));
    }

    private static void testPaintedAndPartsUnion() throws Exception {
        // Plateau1 objet base1 peint 2 ; plateau2 base3 partie4 (model_settings)
        String painted = OBJ.replace("<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\" paint_color=\"8\"/>");
        Map<String,String> e = new LinkedHashMap<>();
        e.put("[Content_Types].xml", CT);
        e.put("3D/3dmodel.model", "<?xml version=\"1.0\"?><model><resources>"
                + "<object id=\"2\"><components><component objectid=\"1\" p:path=\"/3D/Objects/object_1.model\"/></components></object>"
                + "<object id=\"3\"><components><component objectid=\"1\" p:path=\"/3D/Objects/object_2.model\"/></components></object>"
                + "</resources><build><item objectid=\"2\"/><item objectid=\"3\"/></build></model>");
        e.put("3D/Objects/object_1.model", painted);
        e.put("3D/Objects/object_2.model", OBJ);
        e.put("Metadata/project_settings.config", settings(4,false));
        e.put("Metadata/model_settings.config", "<config>"
                + "<plate><model_instance object_id=\"2\"/></plate>"
                + "<plate><model_instance object_id=\"3\"/></plate>"
                + "<object id=\"2\"><metadata key=\"extruder\" value=\"1\"/></object>"
                + "<object id=\"3\"><metadata key=\"extruder\" value=\"3\"/>"
                + "<part id=\"1\"><metadata key=\"extruder\" value=\"4\"/></part></object></config>");
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(zip(e));
        check("union peinture+parties plateau1", s.plates.size()==2
                && s.plates.get(0).usedSourceFilaments.toString().equals("[1, 2]"));
        check("union peinture+parties plateau2", s.plates.get(1)
                .usedSourceFilaments.toString().equals("[3, 4]"));
    }

    private static void testDoubtKeepsAll() throws Exception {
        // Objets plateau inconnus en geometrie + peinture : garder tout
        String painted = OBJ.replace("<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>",
                "<triangle v1=\"0\" v2=\"1\" v3=\"2\" paint_color=\"8\"/>"
                + "<triangle v1=\"0\" v2=\"2\" v3=\"3\" paint_color=\"0C\"/>"
                + "<triangle v1=\"0\" v2=\"3\" v3=\"1\" paint_color=\"1C\"/>");
        byte[] data = project(4, new int[][]{{1},{1}}, false, null, painted);
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        check("doute 4 couleurs gardees", s.ok && s.filaments.size()==4);
        check("doute plateau = toutes", MultiColorLogic.plateFilaments(s,0).length==4);
        // Fichier illisible / vide : erreur propre, pas crash
        check("vide erreur propre", !ThreeMfConverter.analyze(new byte[0]).ok);
        check("zip casse erreur propre",
                !ThreeMfConverter.analyze("pas un zip".getBytes(StandardCharsets.UTF_8)).ok);
    }

    private static void testSliceInfoPlateNumberOrder() throws Exception {
        // slice_info dans l'ordre inverse, raccord par index
        String slice = "<config>"
                + "<plate><metadata key=\"index\" value=\"2\"/>"
                + "<filament id=\"3\" used_m=\"5\"/></plate>"
                + "<plate><metadata key=\"index\" value=\"1\"/>"
                + "<filament id=\"1\" used_m=\"5\"/></plate></config>";
        byte[] data = project(3, new int[][]{{1},{2}}, false, slice, null);
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        check("slice_info inverse plateau1 [1]", s.plates.get(0)
                .usedSourceFilaments.toString().equals("[1]"));
        check("slice_info inverse plateau2 [2,3]", s.plates.get(1)
                .usedSourceFilaments.toString().equals("[2, 3]"));
    }

    private static void testGcodeExternalAndVirtual() throws Exception {
        String g = "; filament_colour = #FF0000;#00FF00;#0000FF;#FFFF00;#FF00FF;#00FFFF;#FF8000;#8000FF\n"
                + "; filament_type = PLA;PLA;PLA;PLA;PLA;PLA;PLA;PLA\n"
                + "; filament used [g] = 1,1,1,1,1,1,1,1\n"
                + "T0\nG1 X10 Y10 E1\nT7\nG1 X20 Y10 E1\n";
        MakerWorldLogic.GcodeSummary gs = MakerWorldLogic.analyzeGcode(g);
        check("gcode externe 8 filaments", gs.filamentCount==8);
        GcodePreviewLogic.Preview pv = GcodePreviewLogic.parse(
                new ByteArrayInputStream(g.getBytes(StandardCharsets.UTF_8)));
        check("gcode externe apercu 8 couleurs", pv.filamentColors.size()==8);
        String virt = "; U1HOME_MULTICOLOR virtual=8 heads=0,1,2,3,0,1,2,3 spools=0:0,0:1,0:2,0:3,1:0,1:1,1:2,1:3\n"
                + g.replace("T7","T3");
        pv = GcodePreviewLogic.parse(new ByteArrayInputStream(
                virt.getBytes(StandardCharsets.UTF_8)));
        check("gcode virtuel en-tete apercu", pv.multiColor != null
                && pv.multiColor.virtualCount==8
                && pv.multiColor.slotHeads[7]==3);
    }

    private static void testStlAndEmbedCounts() throws Exception {
        // STL : 1 couleur, nom gcode, embed 8 extrudeurs virtuels
        check("stl nom gcode", "modele.gcode".equals(
                SlicerLogic.gcodeName("modele.stl")));
        byte[] data = project(8, new int[][]{{1,2,3,4,5,6,7,8}},
                false, null, null);
        String printer = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("assets/orca_profiles/printer/snapmaker_u1.json")),
                StandardCharsets.UTF_8);
        String process = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("assets/orca_profiles/process/standard_0.20mm.json")),
                StandardCharsets.UTF_8);
        String filament = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("assets/orca_profiles/filament/pla.json")),
                StandardCharsets.UTF_8);
        SlicerLogic.EmbedResult embed = SlicerLogic.embed(data, printer,
                process, filament, new SlicerLogic.Overrides(), 8);
        check("embed 8 extrudeurs", embed.ok && embed.extruderCount==8);
        Object offsets = embed.config.get("extruder_offset");
        check("embed offsets 8", offsets instanceof java.util.List
                && ((java.util.List<?>)offsets).size()==8);
        Object flush = embed.config.get("flush_volumes_matrix");
        check("embed flush 64", flush instanceof java.util.List
                && ((java.util.List<?>)flush).size()==64);
        SlicerLogic.EmbedResult embed3 = SlicerLogic.embed(data, printer,
                process, filament, new SlicerLogic.Overrides(), 3);
        check("embed 3 extrudeurs plateau", embed3.ok && embed3.extruderCount==3);
    }

    private static void testLargeFastSummary() throws Exception {
        // Gros objet : beaucoup de triangles, analyse bornee
        StringBuilder obj = new StringBuilder("<?xml version=\"1.0\"?><model><resources>"
                + "<object id=\"1\"><mesh><vertices>");
        for (int i=0;i<20000;i++) obj.append("<vertex x=\"").append(i%100)
                .append("\" y=\"").append(i%80).append("\" z=\"0\"/>");
        obj.append("</vertices><triangles>");
        for (int i=0;i<20000;i++) obj.append("<triangle v1=\"0\" v2=\"1\" v3=\"2\"/>");
        obj.append("</triangles></mesh></object></resources><build/></model>");
        byte[] data = project(8, new int[][]{{1,2,3},{4,5},{6,7,8}},
                false, null, obj.toString());
        long start = System.currentTimeMillis();
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(data);
        long ms = System.currentTimeMillis()-start;
        check("gros fichier analyse ok rapide", s.ok && s.filaments.size()==8 && ms<10000);
    }

    private static void testAuditPlateJsonAndPreviewVirtual() throws Exception {
        // plate_N.json par plateau, blancs declares : raccord zippe
        Map<String,String> e = new LinkedHashMap<>();
        e.put("[Content_Types].xml", CT);
        e.put("3D/3dmodel.model", MAIN);
        e.put("3D/Objects/object_1.model", OBJ);
        e.put("Metadata/project_settings.config", settings(4, true));
        e.put("Metadata/model_settings.config", "<config>"
                + "<plate><model_instance object_id=\"11\"/>"
                + "<model_instance object_id=\"12\"/></plate>"
                + "<plate><model_instance object_id=\"13\"/>"
                + "<model_instance object_id=\"14\"/></plate>"
                + "<object id=\"11\"><metadata key=\"extruder\" value=\"1\"/></object>"
                + "<object id=\"12\"><metadata key=\"extruder\" value=\"2\"/></object>"
                + "<object id=\"13\"><metadata key=\"extruder\" value=\"3\"/></object>"
                + "<object id=\"14\"><metadata key=\"extruder\" value=\"4\"/></object></config>");
        e.put("Metadata/plate_1.json",
                "{\"filament_colors\":[\"#FF0000\",\"#FFFFFF\"]}");
        e.put("Metadata/plate_2.json",
                "{\"filament_colors\":[\"#FFFF00\",\"#0000FF\"]}");
        ThreeMfConverter.Summary s = ThreeMfConverter.analyze(zip(e));
        check("audit plate json couleurs par plateau", s.ok
                && "#FF0000".equals(s.filaments.get(0).color)
                && "#FFFF00".equals(s.filaments.get(2).color)
                && "#0000FF".equals(s.filaments.get(3).color));
        // Longueur ambigue (3 pour 4 filaments, plateaux de 2) : ignore
        e.put("Metadata/plate_1.json",
                "{\"filament_colors\":[\"#FF0000\",\"#00FF00\",\"#0000FF\"]}");
        e.remove("Metadata/plate_2.json");
        s = ThreeMfConverter.analyze(zip(e));
        check("audit plate json ambigu ignore", s.ok
                && "#FFFFFF".equals(s.filaments.get(0).color));
        // Apercu virtuel : segment apres echange garde outil virtuel 4
        String g = "; U1HOME_MULTICOLOR virtual=8 heads=0,1,2,3,0,1,2,3 spools=0:0,0:1,0:2,0:3,1:0,1:1,1:2,1:3\n"
                + "; filament_colour = #FF0000;#00FF00;#0000FF;#FFFF00;#FF00FF;#00FFFF;#FF8000;#8000FF\n"
                + "T0\nG1 X10 Y10 E1\n"
                + "; Change Tool0 -> Tool4\nG1 E-8 F2400\n"
                + "ACE_UNLOAD_HEAD HEAD=0\nACE_LOAD_HEAD HEAD=0 ACE=1 SLOT=0\n"
                + "M109 S220 T0\nT0\nG1 X20 Y10 E1\n";
        GcodePreviewLogic.Preview pv = GcodePreviewLogic.parse(
                new ByteArrayInputStream(g.getBytes(StandardCharsets.UTF_8)));
        boolean hasVirtual4 = false;
        for (GcodePreviewLogic.Layer layer : pv.layers) {
            for (int i = 0; i < layer.count; i++) {
                if (layer.tools[i] == 4) hasVirtual4 = true;
            }
        }
        check("audit apercu outil virtuel conserve", hasVirtual4
                && pv.toolsUsed[4]);
    }
}
