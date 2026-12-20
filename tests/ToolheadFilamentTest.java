package fr.fabrice.multiace;

/** Tests hors ligne v7.8 : commandes filament par tête + garde-fous. */
public final class ToolheadFilamentTest {

    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        commands();
        guards();
        colors();
        declared();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void commands() {
        check("load exact", "AUTO_FEEDING EXTRUDER=2 LOAD=1"
                .equals(ToolheadFilamentLogic.loadCommand(2)));
        check("unload exact", "AUTO_FEEDING EXTRUDER=0 UNLOAD=1"
                .equals(ToolheadFilamentLogic.unloadCommand(0)));
        String[] config = ToolheadFilamentLogic.filamentConfigCommands(
                1, "PETG", "#e53935");
        check("config identité", config != null && config[0].equals(
                "SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=1 VENDOR='Generic'"
                        + " FILAMENT_TYPE=PETG FILAMENT_SUBTYPE='Basic'"));
        check("config couleur RGBA", config != null && config[1].equals(
                "SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=1"
                        + " FILAMENT_COLOR_RGBA=E53935FF"));
        String[] branded = ToolheadFilamentLogic.filamentConfigCommands(
                2, "PLA", "#43D17C", "eSUN", "Matte");
        check("config marque/type", branded != null && branded[0].contains(
                "VENDOR='eSUN'") && branded[0].contains(
                "FILAMENT_SUBTYPE='Matte'"));
        check("config marque libre refusée",
                ToolheadFilamentLogic.filamentConfigCommands(
                        0, "PLA", "#FFFFFF", "X;M112", "Basic") == null);
        check("config matériau libre refusé",
                ToolheadFilamentLogic.filamentConfigCommands(
                        0, "PLA;M112", "#FFFFFF") == null);
        check("config couleur invalide refusée",
                ToolheadFilamentLogic.filamentConfigCommands(
                        0, "PLA", "rouge") == null);
        String script = ToolheadFilamentLogic.loadScript(3, "PLA", "#FFFFFF", false);
        check("load script config+feed", script.endsWith(
                "AUTO_FEEDING EXTRUDER=3 LOAD=1")
                && script.contains("FILAMENT_COLOR_RGBA=FFFFFFFF"));
        String official = ToolheadFilamentLogic.loadScript(0, "PLA", "#FFFFFF", true);
        check("load official sans config",
                official.equals("AUTO_FEEDING EXTRUDER=0 LOAD=1"));
        boolean threw = false;
        try {
            ToolheadFilamentLogic.loadCommand(4);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("tête hors limites", threw);
    }

    private static void guards() {
        int load = ToolheadFilamentLogic.ACTION_LOAD;
        int unload = ToolheadFilamentLogic.ACTION_UNLOAD;
        int declare = ToolheadFilamentLogic.ACTION_DECLARE;
        check("ace renvoi", !ToolheadFilamentLogic.refusalReason(
                load, "standby", true, true, true, false).isEmpty());
        check("impression refus load", !ToolheadFilamentLogic.refusalReason(
                load, "printing", false, true, false, false).isEmpty());
        check("pause refus unload", !ToolheadFilamentLogic.refusalReason(
                unload, "paused", false, true, true, false).isEmpty());
        check("état inconnu refus", !ToolheadFilamentLogic.refusalReason(
                load, "", false, false, false, false).isEmpty());
        check("déjà chargé refus load", !ToolheadFilamentLogic.refusalReason(
                load, "standby", false, true, true, false).isEmpty());
        check("vide refus unload", !ToolheadFilamentLogic.refusalReason(
                unload, "standby", false, true, false, false).isEmpty());
        check("load vide ok", ToolheadFilamentLogic.refusalReason(
                load, "standby", false, true, false, false).isEmpty());
        check("unload chargé ok", ToolheadFilamentLogic.refusalReason(
                unload, "complete", false, true, true, false).isEmpty());
        check("load état capteur inconnu ok",
                ToolheadFilamentLogic.refusalReason(
                        load, "standby", false, false, false, false).isEmpty());
        check("declare official refus", !ToolheadFilamentLogic.refusalReason(
                declare, "standby", false, true, true, true).isEmpty());
    }

    private static void colors() {
        check("rgba gris", "#8A8D93".equals(
                ToolheadFilamentLogic.colorFromRgba("8A8D93FF", true)));
        check("rgba blanc défaut sans matériau", "".equals(
                ToolheadFilamentLogic.colorFromRgba("FFFFFFFF", false)));
        check("rgba blanc avec matériau", "#FFFFFF".equals(
                ToolheadFilamentLogic.colorFromRgba("FFFFFFFF", true)));
        check("rgba alpha 00", "".equals(
                ToolheadFilamentLogic.colorFromRgba("E5393500", true)));
        check("rgba illisible", "".equals(
                ToolheadFilamentLogic.colorFromRgba("xyz", true)));
        check("normalize", "#E53935".equals(
                ToolheadFilamentLogic.normalizeColor("e53935ff")));
        check("matériau NONE", "".equals(
                ToolheadFilamentLogic.displayMaterial("NONE")));
        check("matériau variante", "PLA".equals(
                ToolheadFilamentLogic.normalizeMaterial("PLA Basic")));
        check("temp PETG", ToolheadFilamentLogic.materialTemp("PETG") == 240);
        check("marque Cailab proposée", java.util.Arrays.asList(
                ToolheadFilamentLogic.BRANDS).contains("Cailab"));
        check("temp Cailab PLA 220", ToolheadFilamentLogic.filamentTemp(
                "PLA", "Cailab") == 220);
        check("temp Cailab PLA+ 220", ToolheadFilamentLogic.filamentTemp(
                "PLA+", "Cailab") == 220);
        check("temp Cailab PETG inchangée",
                ToolheadFilamentLogic.filamentTemp("PETG", "Cailab") == 240);
        String[] cailab = ToolheadFilamentLogic.filamentConfigCommands(
                0, "PLA", "#E53935", "Cailab", "Basic");
        check("config Cailab", cailab != null
                && cailab[0].contains("VENDOR='Cailab'"));
        check("marque Anycubic proposée", java.util.Arrays.asList(
                ToolheadFilamentLogic.BRANDS).contains("Anycubic"));
        String[] anycubic = ToolheadFilamentLogic.filamentConfigCommands(
                0, "PLA", "#E53935", "Anycubic", "Basic");
        check("config Anycubic", anycubic != null
                && anycubic[0].contains("VENDOR='Anycubic'"));
        check("palette cohérente", ToolheadFilamentLogic.COLOR_NAMES.length
                == ToolheadFilamentLogic.COLOR_HEX.length);
    }

    private static void declared() {
        String[] colors = {"#8A8D93", "", "", "#1E88E5"};
        String[] materials = {"PLA", "", "", "PETG"};
        String encoded = ToolheadFilamentLogic.encodeDeclared(colors, materials);
        String[] colors2 = new String[4];
        String[] materials2 = new String[4];
        ToolheadFilamentLogic.decodeDeclared(encoded, colors2, materials2);
        check("declared aller-retour", "#8A8D93".equals(colors2[0])
                && "PLA".equals(materials2[0]) && colors2[1].isEmpty()
                && "#1E88E5".equals(colors2[3])
                && "PETG".equals(materials2[3]));
        ToolheadFilamentLogic.decodeDeclared("9:#FFFFFF:PLA;garbage",
                colors2, materials2);
        check("declared invalide ignoré", colors2[0].isEmpty());
        String[] bc = {"#E53935","","",""};
        String[] bm = {"PLA","","",""};
        String[] bb = {"eSUN","","",""};
        String[] bs = {"Matte","","",""};
        int[] bg = {850,-1,-1,-1};
        String full = ToolheadFilamentLogic.encodeDeclaredFull(
                bc, bm, bb, bs, bg);
        String[] dc = new String[4]; String[] dm = new String[4];
        String[] db = new String[4]; String[] ds = new String[4];
        int[] dg = new int[4];
        ToolheadFilamentLogic.decodeDeclaredFull(full, dc, dm, db, ds, dg);
        check("declared full aller-retour", "#E53935".equals(dc[0])
                && "eSUN".equals(db[0]) && "Matte".equals(ds[0])
                && dg[0] == 850);
        check("label ace", "ACE".equals(
                ToolheadFilamentLogic.stateLabel(true, true, true, "ace")));
        check("label vide", "Vide".equals(
                ToolheadFilamentLogic.stateLabel(false, true, false, "")));
        check("label déclaré", "Déclaré".equals(
                ToolheadFilamentLogic.stateLabel(false, false, false, "declared")));
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC: " + label);
        }
    }
}
