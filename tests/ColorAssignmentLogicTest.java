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
        testSpoolColorSort();
        testAvailableSpoolsOneAce();
        testAvailableSpoolsManyAcesDynamic();
        testManualSpoolsWithoutAce();
        testPlannedSpoolWithoutLoading();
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

    private static AceStateParser.Slot slot(int ace, int index,
                                            String material,
                                            String color) {
        AceStateParser.Slot slot = new AceStateParser.Slot();
        slot.aceIndex = ace;
        slot.slotIndex = index;
        slot.material = material;
        slot.color = color;
        slot.state = material.isEmpty() ? "empty" : "ready";
        return slot;
    }

    private static AceStateParser.AceUnit aceUnit(int index,
                                                  AceStateParser.Slot... slots) {
        AceStateParser.AceUnit ace = new AceStateParser.AceUnit();
        ace.index = index;
        ace.connectedKnown = true;
        ace.connected = true;
        for (AceStateParser.Slot slot : slots) {
            ace.slots.add(slot);
        }
        return ace;
    }


    private static void testSpoolColorSort() {
        java.util.List<AceStateParser.Slot> slots =
                new java.util.ArrayList<>();
        slots.add(slot(0, 0, "PLA", "#0000FF"));
        slots.add(slot(0, 1, "PLA", "#000000"));
        slots.add(slot(0, 2, "PLA", "#00FF00"));
        slots.add(slot(0, 3, "PLA", "#FFFFFF"));
        slots.add(slot(1, 0, "PLA", "#FF0000"));
        slots.add(slot(1, 1, "PLA", "#808080"));
        slots.add(slot(1, 2, "PLA", ""));
        slots.add(slot(1, 3, "PLA", "#FFFF00"));
        AceStateParser.sortSlotsByColor(slots);
        StringBuilder order = new StringBuilder();
        for (AceStateParser.Slot slot : slots) {
            if (order.length() > 0) order.append(',');
            order.append(slot.color.isEmpty() ? "?" : slot.color);
        }
        check("#FFFFFF,#808080,#000000,#FF0000,#FFFF00,"
                .concat("#00FF00,#0000FF,?").equals(order.toString()),
                "bobines neutres puis arc-en-ciel: " + order);
    }

    private static void testAvailableSpoolsOneAce() {
        AceStateParser.State state = new AceStateParser.State();
        state.parseOk = true;
        AceStateParser.Slot white = slot(0, 1, "PLA", "#FFFFFF");
        white.remainingPercent = 94;
        white.remainingGrams = 942;
        state.aces.add(aceUnit(0,
                slot(0, 0, "PLA", "#808080"), white,
                slot(0, 2, "", ""), slot(0, 3, "PETG", "#00FF00")));
        AceStateParser.Toolhead t1 = new AceStateParser.Toolhead();
        t1.index = 0;
        t1.sourceAce = 0;
        t1.sourceSlot = 0;
        t1.loadedKnown = true;
        t1.loaded = true;
        state.toolheads.add(t1);

        check(ColorAssignmentLogic.hasAce(state), "1 ACE detecte");
        check(ColorAssignmentLogic.aceCount(state) == 1, "compte 1 ACE");
        java.util.List<ColorAssignmentLogic.AvailableSpool> choices =
                ColorAssignmentLogic.availableSpools(state, 1);
        check(choices.size() == 4, "1 ACE = 4 emplacements listes");
        check("#FFFFFF".equals(choices.get(0).slot.color)
                && "#808080".equals(choices.get(1).slot.color)
                && "#00FF00".equals(choices.get(2).slot.color),
                "choix bobine range par couleur");
        check(choices.get(1).alreadyLoaded()
                && choices.get(1).targetHead == 0,
                "bobine chargee -> sa tete T1");
        check(choices.get(0).selectable()
                && choices.get(0).targetHead == 1,
                "bobine libre -> tete choisie T2 a charger");
        check(!choices.get(3).selectable(), "emplacement vide grise");
        check(ColorAssignmentLogic.availableSpoolLabel(state,
                choices.get(0)).contains(
                        "ACE 1 · emplacement 2 · PLA #FFFFFF · 94 % · 942 g · à charger sur T2"),
                "libelle bobine quantite: "
                        + ColorAssignmentLogic.availableSpoolLabel(
                                state, choices.get(1)));
        // Mode multi : emplacement N -> tete N imposee.
        state.mode = "multi";
        choices = ColorAssignmentLogic.availableSpools(state, 1);
        check(choices.get(2).targetHead == 3,
                "mode multi emplacement 4 -> T4");
    }

    private static void testAvailableSpoolsManyAcesDynamic() {
        AceStateParser.State state = new AceStateParser.State();
        state.parseOk = true;
        // 3 ACE, ajoutes dans le desordre : aucun nombre en dur.
        state.aces.add(aceUnit(2, slot(2, 0, "ABS", "#000000")));
        state.aces.add(aceUnit(0, slot(0, 0, "PLA", "#FF0000")));
        AceStateParser.AceUnit disconnected =
                aceUnit(1, slot(1, 0, "PLA", "#0000FF"));
        disconnected.connected = false;
        state.aces.add(disconnected);
        check(ColorAssignmentLogic.aceCount(state) == 3,
                "3 ACE detectes dynamiquement");
        java.util.List<ColorAssignmentLogic.AvailableSpool> choices =
                ColorAssignmentLogic.availableSpools(state, 2);
        check(choices.size() == 3
                && choices.get(0).slot.aceIndex == 2
                && choices.get(1).slot.aceIndex == 0
                && choices.get(2).slot.aceIndex == 1,
                "multi ACE range par couleur");
        check(!choices.get(2).selectable(),
                "ACE non connecte non selectionnable");
        check(choices.get(0).selectable()
                && choices.get(0).targetHead == 2,
                "3e ACE utilisable vers tete choisie");
        check(ColorAssignmentLogic.availableSpoolLabel(state,
                choices.get(0)).startsWith("ACE 3 · emplacement 1"),
                "libelle ACE 3");
    }

    private static void testManualSpoolsWithoutAce() {
        PrinterStatus printer = new PrinterStatus();
        for (int i = 0; i < 4; i++) {
            PrinterStatus.Toolhead tool = new PrinterStatus.Toolhead();
            tool.name = i == 0 ? "extruder" : "extruder" + i;
            printer.toolheads.add(tool);
        }
        printer.toolheads.get(0).material = "PLA";
        printer.toolheads.get(0).color = "#FF0000";
        printer.toolheads.get(0).loadedKnown = true;
        printer.toolheads.get(0).loaded = true;
        String[] colors = {"", "#FFFFFF", "", ""};
        String[] materials = {"", "PLA", "", ""};
        check(!ColorAssignmentLogic.hasAce(null), "sans ACE");
        java.util.List<ColorAssignmentLogic.ManualSpool> manual =
                ColorAssignmentLogic.manualSpools(
                        null, printer, colors, materials);
        check(manual.size() == 4, "sans ACE = T1-T4 listes");
        check("PLA".equals(manual.get(0).material)
                && manual.get(0).present, "T1 lue imprimante");
        check(manual.get(1).declared
                && "#FFFFFF".equals(manual.get(1).color),
                "T2 declaree locale");
        check(ColorAssignmentLogic.manualSpoolLabel(manual.get(1))
                .contains("T2 · PLA #FFFFFF · déclaré"),
                "libelle declaree");
        check(ColorAssignmentLogic.manualSpoolLabel(manual.get(2))
                .contains("aucune bobine déclarée"),
                "libelle tete sans declaration");
        ColorAssignmentLogic.HeadSpool[] heads =
                ColorAssignmentLogic.resolveHeadsAll(
                        null, printer, colors, materials);
        check(heads[1].present
                && ColorAssignmentLogic.warningFor("PLA", heads[1])
                        == ColorAssignmentLogic.Warning.OK,
                "declaree leve avertissement sans ACE");
        check(!heads[2].stateKnown,
                "tete inconnue reste inconnue sans ACE");
    }

    private static void testPlannedSpoolWithoutLoading() {
        AceStateParser.State state = new AceStateParser.State();
        state.parseOk = true;
        state.aces.add(aceUnit(0,
                slot(0, 0, "PLA", "#FF0000"),
                slot(0, 1, "PETG", "#00FF00")));
        AceStateParser.Toolhead t1 = new AceStateParser.Toolhead();
        t1.index = 0;
        t1.sourceAce = 0;
        t1.sourceSlot = 0;
        t1.loadedKnown = true;
        t1.loaded = true;
        state.toolheads.add(t1);
        java.util.List<ColorAssignmentLogic.AvailableSpool> choices =
                ColorAssignmentLogic.availableSpools(state, 2);
        // Bobine libre : affectation planifiée seulement, aucun
        // chargement (chooseAceSpool n'envoie plus ACE_LOAD_HEAD).
        ColorAssignmentLogic.PlannedSpool planned =
                ColorAssignmentLogic.PlannedSpool.fromChoice(choices.get(1));
        check(planned != null && planned.aceIndex == 0
                && planned.slotIndex == 1 && planned.targetHead == 2,
                "plan bobine libre ACE1 emplacement2 -> T3");
        check(planned.needsLoad(state),
                "bobine libre = a charger avant impression");
        check(ColorAssignmentLogic.plannedLine(planned, state).contains(
                "Bobine choisie : ACE 1 · emplacement 2 · PETG #00FF00"
                        + " · chargement automatique sur T3 au lancement"),
                "ligne planifiee: "
                        + ColorAssignmentLogic.plannedLine(planned, state));
        check(ColorAssignmentLogic.plannedWarningText(
                "PETG", planned, state).isEmpty(),
                "pas de message orange en double");
        check(ColorAssignmentLogic.plannedWarningText(
                "PLA", planned, state).contains("Matière différente"),
                "avertissement matiere en plus");
        ColorAssignmentLogic.PlannedSpool[] all =
                new ColorAssignmentLogic.PlannedSpool[3];
        all[2] = planned;
        check(ColorAssignmentLogic.plannedToLoadSummary(all, state)
                .contains("Filament 3 → T3"),
                "resume bobines a charger");
        // Persistance fichier en attente (aller-retour).
        String encoded = PlannedSpoolStore.encodeForTest(
                all, new int[] {0, 1, 2});
        ColorAssignmentLogic.PlannedSpool[] decoded =
                PlannedSpoolStore.decode(encoded);
        check(decoded != null && decoded.length == 3
                && decoded[2] != null && decoded[2].slotIndex == 1
                && decoded[2].targetHead == 2
                && "PETG".equals(decoded[2].material),
                "persistance plan aller-retour");
        check(decoded[2].needsLoad(null),
                "plan recharge = a charger sans etat ACE");
        // Bobine déjà chargée : pas de chargement à prévoir.
        ColorAssignmentLogic.PlannedSpool loaded =
                ColorAssignmentLogic.PlannedSpool.fromChoice(choices.get(0));
        ColorAssignmentLogic.PlannedSpool[] bySlot =
                ColorAssignmentLogic.plannedBySlot(all,
                        new int[] {2, 0, 2});
        check(bySlot.length == 2 && bySlot[0] == planned,
                "plan fusion reindexe par slot");
        // Couleur choisie affichée à la place du bouton T1-T4.
        ColorAssignmentLogic.HeadSpool grey =
                new ColorAssignmentLogic.HeadSpool();
        grey.head = 0; grey.stateKnown = true; grey.present = true;
        grey.color = "#808080";
        check("#808080".equals(ColorAssignmentLogic
                .chosenColor(null, grey)), "couleur tete affichee");
        check("Gris #808080".equals(ColorAssignmentLogic
                .chosenColorLabel(null, grey)), "label Gris code");
        check("#00FF00".equals(ColorAssignmentLogic
                .chosenColor(planned, grey)),
                "bobine choisie prioritaire sur tete");
        ColorAssignmentLogic.HeadSpool empty =
                new ColorAssignmentLogic.HeadSpool();
        empty.head = 2; empty.stateKnown = true;
        check("".equals(ColorAssignmentLogic.chosenColor(null, empty))
                && "Choisir".equals(ColorAssignmentLogic
                        .chosenColorLabel(null, empty)),
                "aucune couleur = Choisir");
        check("Blanc #FFFFFF".equals(ColorAssignmentLogic
                .chosenColorLabel(null, spoolWith("#FFFFFFFF"))),
                "RGBA normalise blanc");
        // Chargement automatique au lancement : plan dédupliqué,
        // conflits refusés, tête occupée = décharger d'abord.
        ColorAssignmentLogic.PlannedSpool[] dup =
                new ColorAssignmentLogic.PlannedSpool[] {planned, planned};
        check(PlannedSpoolLoader.loadPlan(dup).size() == 1,
                "plan auto deduplique");
        ColorAssignmentLogic.PlannedSpool conflict =
                new ColorAssignmentLogic.PlannedSpool();
        conflict.aceIndex = 0; conflict.slotIndex = 0;
        conflict.targetHead = 2;
        check(PlannedSpoolLoader.loadPlan(
                new ColorAssignmentLogic.PlannedSpool[]
                        {planned, conflict}) == null,
                "meme tete deux bobines = conflit");
        AceStateParser.Toolhead occupant =
                new AceStateParser.Toolhead();
        occupant.index = 2; occupant.sourceAce = 0;
        occupant.sourceSlot = 0;
        state.toolheads.add(occupant);
        check(PlannedSpoolLoader.headOccupiedByOther(state, planned),
                "T3 occupee par autre bobine = decharger d'abord");
        check(!PlannedSpoolLoader.isUnloaded(state, 2),
                "T3 pas encore dechargee");
        occupant.sourceAce = -1; occupant.sourceSlot = -1;
        check(PlannedSpoolLoader.isUnloaded(state, 2),
                "confirmation dechargement T3");
        check(PlannedSpoolLoader.isConfirmed(state, loaded),
                "confirmation etat ACE bobine chargee");
        // Sans ACE : tête utilisée vide/non déclarée = bloqué.
        ColorAssignmentLogic.HeadSpool[] manualHeads =
                ColorAssignmentLogic.resolveHeadsAll(null, null,
                        new String[] {"#FF0000", "", "", ""},
                        new String[] {"PLA", "", "", ""});
        java.util.List<Integer> missing =
                ColorAssignmentLogic.manualMissingHeads(
                        manualHeads, new int[] {0, 1},
                        new boolean[] {true, true});
        check(missing.size() == 1 && missing.get(0) == 1,
                "sans ACE T2 vide bloquee, T1 declaree ok");
        check(ColorAssignmentLogic.manualMissingText(missing)
                .contains("Charge la bobine à la main sur T2"),
                "message sans ACE clair");
        check(ColorAssignmentLogic.manualMissingHeads(
                manualHeads, new int[] {0, 1},
                new boolean[] {true, false}).isEmpty(),
                "slot inutilise ignore sans ACE");
        check(PlannedSpoolStore.decodeWantedHeads("0:;2:")[1] == 2,
                "tetes voulues fichier en attente relues");
        check(loaded != null && !loaded.needsLoad(state)
                && ColorAssignmentLogic.plannedLine(loaded, state)
                        .contains("déjà sur T1"),
                "bobine deja chargee planifiee sans chargement");
    }

    private static ColorAssignmentLogic.HeadSpool spoolWith(String color) {
        ColorAssignmentLogic.HeadSpool spool =
                new ColorAssignmentLogic.HeadSpool();
        spool.stateKnown = true;
        spool.present = true;
        spool.color = color;
        return spool;
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
