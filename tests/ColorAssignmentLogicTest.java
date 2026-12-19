package fr.fabrice.multiace;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Tests hors ligne affectation des couleurs avant impression
 * (v9.7) : bobine ACE réelle par tête, avertissements, et preuve
 * qu'un changement après tranchage impose un re-tranchage (jamais
 * de réécriture du G-code).
 */
public final class ColorAssignmentLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        testResolveHeadsFromToolheads();
        testResolveHeadsManualAndUnknown();
        testWarnings();
        testMaterialsMatch();
        testMappingChangedRequiresReslice();
        testNextHeadAndDuplicates();
        testGcodeFilamentTypesParsing();
        System.out.println("ColorAssignmentLogicTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static AceStateParser.State stateWithHeads() {
        AceStateParser.State state = new AceStateParser.State();
        state.parseOk = true;
        AceStateParser.Toolhead t1 = new AceStateParser.Toolhead();
        t1.index = 0;
        t1.material = "PLA";
        t1.color = "#FF0000";
        t1.sourceAce = 0;
        t1.sourceSlot = 2;
        t1.loadedKnown = true;
        t1.loaded = true;
        state.toolheads.add(t1);
        AceStateParser.Toolhead t2 = new AceStateParser.Toolhead();
        t2.index = 1;
        t2.loadedKnown = true;
        t2.loaded = false;
        state.toolheads.add(t2);
        AceStateParser.Toolhead t3 = new AceStateParser.Toolhead();
        t3.index = 2;
        t3.material = "PETG";
        t3.color = "#0000FF";
        t3.sourceAce = 1;
        t3.sourceSlot = 0;
        state.toolheads.add(t3);
        return state;
    }

    private static void testResolveHeadsFromToolheads() {
        ColorAssignmentLogic.HeadSpool[] heads =
                ColorAssignmentLogic.resolveHeads(stateWithHeads());
        check(heads.length == 4, "4 tetes");
        check(heads[0].stateKnown && heads[0].present, "T1 presente");
        check("PLA".equals(heads[0].material)
                && "#FF0000".equals(heads[0].color), "T1 PLA rouge");
        check("ACE 1 · emplacement 3".equals(heads[0].sourceLabel),
                "T1 source ACE: " + heads[0].sourceLabel);
        check(heads[1].stateKnown && !heads[1].present, "T2 vide connue");
        check(heads[2].present
                && "ACE 2 · emplacement 1".equals(heads[2].sourceLabel),
                "T3 source ACE 2");
        check(!heads[3].stateKnown && !heads[3].present,
                "T4 sans donnee = inconnue, pas vide");
        check(ColorAssignmentLogic.spoolLine(heads[0])
                .contains("T1 : ACE 1 · emplacement 3 · PLA #FF0000"),
                "ligne bobine T1");
        check(ColorAssignmentLogic.spoolLine(heads[1])
                .equals("T2 : aucune bobine"), "ligne T2 vide");
        check(ColorAssignmentLogic.spoolLine(heads[3])
                .equals("T4 : état ACE inconnu"), "ligne T4 inconnue");
    }

    private static void testResolveHeadsManualAndUnknown() {
        AceStateParser.State state = new AceStateParser.State();
        state.parseOk = true;
        state.manualMaterial[3] = "ABS";
        state.manualColor[3] = "#00FF00";
        // hasData exige aces/toolheads/liveSlots : ajouter une ACE.
        AceStateParser.AceUnit ace = new AceStateParser.AceUnit();
        ace.index = 0;
        state.aces.add(ace);
        ColorAssignmentLogic.HeadSpool[] heads =
                ColorAssignmentLogic.resolveHeads(state);
        check(heads[3].present && "ABS".equals(heads[3].material)
                && "chargé à la main".equals(heads[3].sourceLabel),
                "T4 manuelle");
        check(!heads[0].stateKnown, "T1 inconnue sans toolhead");

        ColorAssignmentLogic.HeadSpool[] none =
                ColorAssignmentLogic.resolveHeads(null);
        check(!none[0].stateKnown && !none[0].present,
                "etat null = tout inconnu");
        ColorAssignmentLogic.HeadSpool[] empty =
                ColorAssignmentLogic.resolveHeads(
                        new AceStateParser.State());
        check(!empty[1].stateKnown, "etat vide = inconnu");
    }

    private static void testWarnings() {
        ColorAssignmentLogic.HeadSpool[] heads =
                ColorAssignmentLogic.resolveHeads(stateWithHeads());
        check(ColorAssignmentLogic.warningFor("PLA", heads[0])
                == ColorAssignmentLogic.Warning.OK, "PLA sur PLA ok");
        check(ColorAssignmentLogic.warningFor("PETG", heads[0])
                == ColorAssignmentLogic.Warning.MATERIAL_MISMATCH,
                "PETG sur PLA = matiere differente");
        check(ColorAssignmentLogic.warningFor("PLA", heads[1])
                == ColorAssignmentLogic.Warning.ABSENT,
                "tete vide = absente");
        check(ColorAssignmentLogic.warningFor("PLA", heads[3])
                == ColorAssignmentLogic.Warning.UNKNOWN,
                "tete inconnue = unknown");
        check(ColorAssignmentLogic.warningFor("", heads[0])
                == ColorAssignmentLogic.Warning.OK,
                "matiere modele inconnue = pas d'alerte");
        check(ColorAssignmentLogic.warningText("PETG", heads[0])
                .contains("Matière différente"), "texte mismatch");
        check(ColorAssignmentLogic.warningText("PLA", heads[1])
                .contains("Aucune bobine sur T2"), "texte absente");
        check(ColorAssignmentLogic.warningText("PLA", heads[0])
                .isEmpty(), "pas de texte si ok");
    }

    private static void testMaterialsMatch() {
        check(ColorAssignmentLogic.materialsMatch("PLA", "pla"),
                "casse ignoree");
        check(ColorAssignmentLogic.materialsMatch("PLA Basic", "PLA"),
                "PLA Basic = PLA");
        check(!ColorAssignmentLogic.materialsMatch("PLA-CF", "PLA"),
                "PLA-CF != PLA");
        check(!ColorAssignmentLogic.materialsMatch("PETG", "PLA"),
                "PETG != PLA");
        check(ColorAssignmentLogic.materialsMatch("PETG HF", "PETG"),
                "PETG HF = PETG");
        check(!ColorAssignmentLogic.materialsMatch("", "PLA"),
                "vide ne matche pas");
    }

    private static void testMappingChangedRequiresReslice() {
        // G-code tranché en identité : tout changement de tête
        // après tranchage est détecté -> re-tranchage obligatoire,
        // envoi bloqué (MakerWorldView.gcodeAssignmentChanged).
        int[] sliced = ColorAssignmentLogic.identityMapping(3);
        check(!ColorAssignmentLogic.mappingChanged(sliced,
                new int[] {0, 1, 2}), "identite = inchange");
        check(ColorAssignmentLogic.mappingChanged(sliced,
                new int[] {1, 0, 2}), "echange T1/T2 = re-trancher");
        check(ColorAssignmentLogic.mappingChanged(sliced,
                new int[] {0, 1, 3}), "filament 3 vers T4 = re-trancher");
        check(ColorAssignmentLogic.mappingChanged(sliced,
                new int[] {0, 0, 2}), "fusion sur T1 = re-trancher");
        check(ColorAssignmentLogic.mappingChanged(sliced,
                new int[] {0, 1}), "longueur differente = change");
        check(!ColorAssignmentLogic.mappingChanged(null, null),
                "null/null inchange");
        check(ColorAssignmentLogic.mappingChanged(sliced, null),
                "null = change");
        // Retour aux têtes du G-code : de nouveau imprimable.
        int[] wanted = {1, 0, 2};
        check(ColorAssignmentLogic.mappingChanged(sliced, wanted),
                "avant reset bloque");
        wanted = ColorAssignmentLogic.identityMapping(3);
        check(!ColorAssignmentLogic.mappingChanged(sliced, wanted),
                "apres reset imprimable");
    }

    private static void testNextHeadAndDuplicates() {
        check(ColorAssignmentLogic.nextHead(0) == 1, "T1->T2");
        check(ColorAssignmentLogic.nextHead(3) == 0, "T4->T1");
        check(ColorAssignmentLogic.duplicateHeadAmongFirstFour(
                new int[] {0, 0, 2}), "doublon detecte");
        check(!ColorAssignmentLogic.duplicateHeadAmongFirstFour(
                new int[] {0, 1, 2, 3}), "pas de doublon");
        check(!ColorAssignmentLogic.duplicateHeadAmongFirstFour(
                new int[] {0, 1, 2, 3, 0}),
                "5e couleur fusionnee, pas un doublon signale ici");
    }

    private static void testGcodeFilamentTypesParsing() throws Exception {
        String gcode = "; filament_colour = #FF0000;#0000FF\n"
                + "G1 X0 Y0\nT0\nG1 X10 Y10 E1\nT1\nG1 X20 Y20 E1\n"
                + "; filament_type = PLA;PETG\n"
                + "; filament_types_count = 2\n";
        GcodePreviewLogic.Preview preview = GcodePreviewLogic.parse(
                new ByteArrayInputStream(
                        gcode.getBytes(StandardCharsets.UTF_8)));
        check(preview.filamentColors.size() == 2
                && "#FF0000".equals(preview.filamentColors.get(0)),
                "couleurs G-code");
        check(preview.filamentTypes.size() == 2
                && "PLA".equals(preview.filamentTypes.get(0))
                && "PETG".equals(preview.filamentTypes.get(1)),
                "matieres G-code: " + preview.filamentTypes);
        check(preview.toolsUsed[0] && preview.toolsUsed[1]
                && !preview.toolsUsed[2], "outils utilises");
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
