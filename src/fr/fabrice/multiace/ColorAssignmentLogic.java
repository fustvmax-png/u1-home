package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Affectation des couleurs avant impression (v9.7), logique pure.
 *
 * Chaque couleur/filament du projet est assigné à une tête précise
 * T1-T4 ; on montre la bobine ACE réelle présente sur cette tête
 * (état MultiACE déjà lu par l'Accueil) et on avertit si la tête
 * est vide ou si la matière de la bobine diffère de celle du
 * modèle.
 *
 * Après tranchage, changer de tête n'est PAS appliqué en réécrivant
 * le G-code : le fichier contient des macros par extrudeur avec
 * températures liées à l'index (SM_PRINT_AUTO_FEED EXTRUDER=n,
 * SM_PRINT_FLOW_CALIBRATE / SM_PRINT_START_LINE INDEX=n
 * TARGET_TEMP=…, M104/M109 T=n, listes filament_colour/type par
 * extrudeur lues par MultiACE). Un remapping des seuls T0-T3
 * chaufferait les mauvaises têtes. Tout changement après tranchage
 * impose donc de re-trancher avec le nouveau mapping
 * (mappingChanged ci-dessous, prouvé par ColorAssignmentLogicTest).
 */
final class ColorAssignmentLogic {

    static final int HEAD_COUNT = 4;

    /** Bobine réelle d'une tête, d'après l'état MultiACE. */
    static final class HeadSpool {
        int head;                 // 0-based, affiché T(head+1)
        boolean stateKnown;       // l'état de cette tête est connu
        boolean present;          // une bobine alimente la tête
        String material = "";
        String color = "";        // "#RRGGBB" ou ""
        String sourceLabel = "";  // "ACE 1 · emplacement 3", I18n.t("chargé à la main")…
    }

    enum Warning { OK, ABSENT, MATERIAL_MISMATCH, UNKNOWN }

    /**
     * Bobine ACE choisie pour préparer un fichier, sans la charger
     * tout de suite (v10.2) : l'affectation couleur -> tête ->
     * bobine est planifiée, le chargement physique reste à faire
     * avant l'impression. On peut donc préparer et envoyer un
     * fichier en attente pendant qu'une autre impression tourne.
     */
    static final class PlannedSpool {
        int aceIndex = -1;      // 0-based
        int slotIndex = -1;     // 0-based
        int targetHead = -1;    // 0-based
        String material = "";
        String color = "";
        String brand = "";
        String subtype = "";
        boolean loadedAtSelection;

        static PlannedSpool fromChoice(AvailableSpool choice) {
            if (choice == null || choice.slot == null
                    || choice.targetHead < 0) {
                return null;
            }
            PlannedSpool planned = new PlannedSpool();
            planned.aceIndex = choice.slot.aceIndex;
            planned.slotIndex = choice.slot.slotIndex;
            planned.targetHead = choice.targetHead;
            planned.material = safe(choice.slot.material);
            planned.color = safe(choice.slot.color);
            planned.brand = safe(choice.slot.brand);
            planned.subtype = safe(choice.slot.subtype);
            planned.loadedAtSelection = choice.alreadyLoaded()
                    && choice.fedHead == choice.targetHead;
            return planned;
        }

        /** À charger physiquement avant impression ? */
        boolean needsLoad(AceStateParser.State state) {
            if (state != null && state.hasData()) {
                return state.headFedBy(aceIndex, slotIndex)
                        != targetHead;
            }
            return !loadedAtSelection;
        }

        String label(AceStateParser.State state) {
            StringBuilder text = new StringBuilder("ACE ")
                    .append(state == null ? aceIndex + 1
                            : state.displayIndex(aceIndex))
                    .append(I18n.t(" · emplacement "))
                    .append(state == null ? slotIndex + 1
                            : state.displayIndex(slotIndex));
            if (!material.isEmpty()) {
                text.append(" · ").append(material);
            }
            if (!brand.isEmpty()) {
                text.append(' ').append(brand);
            }
            if (!subtype.isEmpty()) {
                text.append(' ').append(subtype);
            }
            if (!color.isEmpty()) {
                text.append(' ').append(color);
            }
            return text.toString();
        }

        /** Sérialisation locale (fichier en attente), champs sûrs. */
        String encode() {
            return aceIndex + "," + slotIndex + "," + targetHead + ","
                    + (loadedAtSelection ? "1" : "0") + ","
                    + clean(material) + "," + clean(color) + ","
                    + clean(brand) + "," + clean(subtype);
        }

        static PlannedSpool decode(String text) {
            if (text == null || text.isEmpty()) {
                return null;
            }
            String[] parts = text.split(",", -1);
            if (parts.length < 4) {
                return null;
            }
            try {
                PlannedSpool planned = new PlannedSpool();
                planned.aceIndex = Integer.parseInt(parts[0]);
                planned.slotIndex = Integer.parseInt(parts[1]);
                planned.targetHead = Integer.parseInt(parts[2]);
                planned.loadedAtSelection = "1".equals(parts[3]);
                planned.material = parts.length > 4 ? parts[4] : "";
                planned.color = parts.length > 5 ? parts[5] : "";
                planned.brand = parts.length > 6 ? parts[6] : "";
                planned.subtype = parts.length > 7 ? parts[7] : "";
                if (planned.aceIndex < 0 || planned.slotIndex < 0
                        || planned.targetHead < 0
                        || planned.targetHead >= HEAD_COUNT) {
                    return null;
                }
                return planned;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static String clean(String value) {
            return safe(value).replace(',', ' ').replace(';', ' ')
                    .replace('\n', ' ');
        }
    }

    /** Ligne affichée sous une couleur avec bobine planifiée. */
    static String plannedLine(PlannedSpool planned,
                              AceStateParser.State state) {
        if (planned == null) {
            return "";
        }
        StringBuilder text = new StringBuilder(
                I18n.t("Bobine choisie : "))
                .append(planned.label(state));
        if (planned.needsLoad(state)) {
            text.append(I18n.t(" · chargement automatique sur T"))
                    .append(planned.targetHead + 1)
                    .append(I18n.t(" au lancement"));
        } else {
            text.append(I18n.t(" · déjà sur T"))
                    .append(planned.targetHead + 1);
        }
        return text.toString();
    }

    /**
     * Avertissement adapté à une bobine planifiée : ce n'est plus
     * « aucune bobine », c'est « bobine choisie, à charger avant
     * impression ». Matière différente signalée en plus.
     */
    static String plannedWarningText(String modelMaterial,
                                     PlannedSpool planned,
                                     AceStateParser.State state) {
        if (planned == null) {
            return "";
        }
        // Une seule ligne claire (plannedLine) annonce le
        // chargement automatique au lancement : pas de second
        // message orange en double. Seule la matière différente
        // reste un avertissement ici.
        StringBuilder text = new StringBuilder();
        if (!safe(modelMaterial).isEmpty()
                && !planned.material.isEmpty()
                && !materialsMatch(modelMaterial, planned.material)) {
            if (text.length() > 0) {
                text.append("\n");
            }
            text.append(I18n.t("⚠ Matière différente : le modèle demande "))
                    .append(safe(modelMaterial))
                    .append(I18n.t(", la bobine choisie est en "))
                    .append(planned.material).append('.');
        }
        return text.toString();
    }

    /**
     * Réindexe un plan modèle vers les lignes du fichier converti/
     * tranché : sans fusion, la ligne est la tête cible ; en fusion
     * (>4 ou doublons), les slots suivent la première apparition
     * des têtes, comme le convertisseur.
     */
    static PlannedSpool[] plannedBySlot(PlannedSpool[] planned,
                                        int[] mapping) {
        if (planned == null) {
            return null;
        }
        if (mapping == null) {
            return planned.clone();
        }
        boolean duplicate = false;
        boolean[] seen = new boolean[HEAD_COUNT];
        for (int head : mapping) {
            if (head >= 0 && head < HEAD_COUNT) {
                duplicate |= seen[head];
                seen[head] = true;
            }
        }
        if (!duplicate && mapping.length <= HEAD_COUNT) {
            int maxHead = -1;
            for (int head : mapping) {
                maxHead = Math.max(maxHead, head);
            }
            PlannedSpool[] out = new PlannedSpool[maxHead + 1];
            for (PlannedSpool spool : planned) {
                if (spool != null && spool.targetHead < out.length) {
                    out[spool.targetHead] = spool;
                }
            }
            return out;
        }
        int[] slotOfHead = {-1, -1, -1, -1};
        int slots = 0;
        for (int head : mapping) {
            if (head >= 0 && head < HEAD_COUNT
                    && slotOfHead[head] < 0) {
                slotOfHead[head] = slots++;
            }
        }
        PlannedSpool[] out = new PlannedSpool[slots];
        for (PlannedSpool spool : planned) {
            if (spool != null && spool.targetHead >= 0
                    && spool.targetHead < HEAD_COUNT) {
                int slot = slotOfHead[spool.targetHead];
                if (slot >= 0 && out[slot] == null) {
                    out[slot] = spool;
                }
            }
        }
        return out;
    }

    /**
     * Sans ACE : têtes utilisées dont la bobine déclarée/chargée
     * à la main est absente ou inconnue. Lancement bloqué : pas
     * de chargement automatique possible sans ACE.
     */
    static List<Integer> manualMissingHeads(HeadSpool[] heads,
                                            int[] wantedHeads,
                                            boolean[] usedSlots) {
        List<Integer> missing = new ArrayList<>();
        if (wantedHeads == null) {
            return missing;
        }
        for (int i = 0; i < wantedHeads.length; i++) {
            if (usedSlots != null && i < usedSlots.length
                    && !usedSlots[i]) {
                continue;
            }
            int head = wantedHeads[i];
            if (head < 0 || head >= HEAD_COUNT
                    || missing.contains(head)) {
                continue;
            }
            HeadSpool spool = heads != null && head < heads.length
                    ? heads[head] : null;
            if (spool == null || !spool.present) {
                missing.add(head);
            }
        }
        Collections.sort(missing);
        return missing;
    }

    static String manualMissingText(List<Integer> missing) {
        StringBuilder text = new StringBuilder(
                I18n.t("Sans ACE, pas de chargement automatique : "));
        for (int i = 0; i < missing.size(); i++) {
            if (i > 0) {
                text.append(", ");
            }
            text.append('T').append(missing.get(i) + 1);
        }
        text.append(I18n.t(" sans bobine déclarée/chargée. "))
                .append(I18n.t("Charge la bobine à la main sur "))
                .append(missing.size() == 1
                        ? "T" + (missing.get(0) + 1)
                        : I18n.t("ces têtes"))
                .append(I18n.t(" et déclare-la avant de lancer : "))
                .append(I18n.t("impression non lancée."));
        return text.toString();
    }

    /** Résumé des bobines à charger, pour envoi/lancement. */
    static String plannedToLoadSummary(PlannedSpool[] planned,
                                       AceStateParser.State state) {
        if (planned == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < planned.length; i++) {
            PlannedSpool spool = planned[i];
            if (spool == null || !spool.needsLoad(state)) {
                continue;
            }
            if (text.length() > 0) {
                text.append("\n");
            }
            text.append(I18n.t("Filament ")).append(i + 1)
                    .append(" → T").append(spool.targetHead + 1)
                    .append(" : ").append(spool.label(state))
                    .append(I18n.t(" : chargement automatique au lancement"));
        }
        return text.toString();
    }

    private ColorAssignmentLogic() {
    }

    /**
     * Bobine de chaque tête T1-T4. Priorité : tête déclarée par
     * MultiACE (matière/couleur + ACE/emplacement source), sinon
     * identité manuelle par tête (chargement sans ACE). Sans donnée
     * pour une tête, stateKnown reste faux : on n'affirme jamais
     * « vide » sans preuve.
     */
    static HeadSpool[] resolveHeads(AceStateParser.State state) {
        HeadSpool[] heads = new HeadSpool[HEAD_COUNT];
        for (int i = 0; i < HEAD_COUNT; i++) {
            HeadSpool spool = new HeadSpool();
            spool.head = i;
            heads[i] = spool;
            if (state == null || !state.hasData()) {
                continue;
            }
            AceStateParser.Toolhead toolhead = state.toolheadAt(i);
            if (toolhead != null) {
                spool.stateKnown = true;
                if (toolhead.hasFilament()) {
                    spool.present = true;
                    spool.material = safe(toolhead.material);
                    spool.color = safe(toolhead.color);
                    if (toolhead.sourceAce >= 0
                            && toolhead.sourceSlot >= 0) {
                        spool.sourceLabel = "ACE "
                                + state.displayIndex(toolhead.sourceAce)
                                + " · emplacement "
                                + state.displayIndex(toolhead.sourceSlot);
                    }
                }
                continue;
            }
            String manualMaterial = i < state.manualMaterial.length
                    ? safe(state.manualMaterial[i]) : "";
            if (!manualMaterial.isEmpty()) {
                spool.stateKnown = true;
                spool.present = true;
                spool.material = manualMaterial;
                spool.color = i < state.manualColor.length
                        ? safe(state.manualColor[i]) : "";
                spool.sourceLabel = I18n.t("chargé à la main");
            }
        }
        return heads;
    }

    /**
     * Une bobine ACE proposée dans le sélecteur « Bobine ACE »
     * (v10.2, demande Fabrice : choisir parmi les couleurs
     * disponibles dans les ACE, pas seulement cycler les têtes).
     * Tous les emplacements sont listés, vides compris (grisés),
     * pour voir d'un coup ACE 1 / ACE 2 et leurs couleurs.
     */
    static final class AvailableSpool {
        AceStateParser.Slot slot;
        boolean aceConnectedKnown;
        boolean aceConnected = true;
        /** Tête déjà alimentée par cette bobine, -1 si aucune. */
        int fedHead = -1;
        /**
         * Tête visée si on choisit cette bobine : la tête déjà
         * alimentée, sinon la tête choisie pour la couleur si le
         * câblage MultiACE l'autorise, sinon l'unique tête
         * possible. -1 = chargement impossible sur une tête.
         */
        int targetHead = -1;

        boolean selectable() {
            return slot != null && slot.aceIndex >= 0
                    && slot.aceIndex <= 3 && slot.slotIndex >= 0
                    && slot.slotIndex <= 3 && slot.isOccupied()
                    && (!aceConnectedKnown || aceConnected)
                    && targetHead >= 0;
        }

        /** Déjà chargée sur sa tête : choix = simple affectation. */
        boolean alreadyLoaded() {
            return fedHead >= 0;
        }
    }

    /**
     * Toutes les bobines des ACE, rangees par couleur (neutres
     * puis arc-en-ciel), avec tête alimentée / tête cible pour la
     * couleur en cours d'affectation sur chosenHead.
     */
    static List<AvailableSpool> availableSpools(
            AceStateParser.State state, int chosenHead) {
        List<AvailableSpool> choices = new ArrayList<>();
        if (state == null || !state.hasData()) {
            return choices;
        }
        List<AceStateParser.AceUnit> aces =
                new ArrayList<>(state.aces);
        Collections.sort(aces, new Comparator<AceStateParser.AceUnit>() {
            @Override public int compare(AceStateParser.AceUnit a,
                                         AceStateParser.AceUnit b) {
                return Integer.compare(a.index, b.index);
            }
        });
        for (AceStateParser.AceUnit ace : aces) {
            List<AceStateParser.Slot> slots =
                    new ArrayList<>(ace.slots);
            Collections.sort(slots,
                    new Comparator<AceStateParser.Slot>() {
                        @Override public int compare(
                                AceStateParser.Slot a,
                                AceStateParser.Slot b) {
                            return Integer.compare(a.slotIndex,
                                    b.slotIndex);
                        }
                    });
            for (AceStateParser.Slot slot : slots) {
                AvailableSpool choice = new AvailableSpool();
                choice.slot = slot;
                choice.aceConnectedKnown = ace.connectedKnown;
                choice.aceConnected = ace.connected;
                fillTargetHead(state, choice, chosenHead);
                choices.add(choice);
            }
        }
        if (choices.isEmpty()) {
            // Repli livedata : identités physiques par emplacement.
            List<AceStateParser.Slot> slots =
                    new ArrayList<>(state.liveSlots);
            Collections.sort(slots,
                    new Comparator<AceStateParser.Slot>() {
                        @Override public int compare(
                                AceStateParser.Slot a,
                                AceStateParser.Slot b) {
                            int byAce = Integer.compare(a.aceIndex,
                                    b.aceIndex);
                            return byAce != 0 ? byAce
                                    : Integer.compare(a.slotIndex,
                                            b.slotIndex);
                        }
                    });
            for (AceStateParser.Slot slot : slots) {
                AvailableSpool choice = new AvailableSpool();
                choice.slot = slot;
                fillTargetHead(state, choice, chosenHead);
                choices.add(choice);
            }
        }
        Collections.sort(choices,
                new Comparator<AvailableSpool>() {
                    @Override public int compare(
                            AvailableSpool a, AvailableSpool b) {
                        return AceStateParser.compareSlotsByColor(
                                a.slot, b.slot);
                    }
                });
        return choices;
    }

    private static void fillTargetHead(AceStateParser.State state,
                                       AvailableSpool choice,
                                       int chosenHead) {
        AceStateParser.Slot slot = choice.slot;
        if (slot == null || slot.aceIndex < 0 || slot.slotIndex < 0) {
            return;
        }
        choice.fedHead = state.headFedBy(slot.aceIndex, slot.slotIndex);
        if (choice.fedHead >= 0) {
            choice.targetHead = choice.fedHead;
            return;
        }
        List<Integer> candidates = AceStateParser.candidateHeads(
                state, slot.aceIndex, slot.slotIndex);
        if (candidates.contains(chosenHead)) {
            choice.targetHead = chosenHead;
        } else if (!candidates.isEmpty()) {
            // Câblage ACE incompatible avec la tête choisie :
            // première tête possible, affichée « à charger sur Tx »
            // et affectée après chargement.
            choice.targetHead = candidates.get(0);
        }
    }

    /**
     * Ligne du sélecteur : « ACE 1 · emplacement 2 · PLA #FFFFFF
     * · 94 % · 942 g · sur T3 » ou « … · à charger sur T2 ».
     */
    static String availableSpoolLabel(AceStateParser.State state,
                                      AvailableSpool choice) {
        AceStateParser.Slot slot = choice.slot;
        StringBuilder text = new StringBuilder("ACE ")
                .append(state == null ? slot.aceIndex + 1
                        : state.displayIndex(slot.aceIndex))
                .append(I18n.t(" · emplacement "))
                .append(state == null ? slot.slotIndex + 1
                        : state.displayIndex(slot.slotIndex));
        if (slot.isEmpty() || !slot.isOccupied()) {
            text.append(I18n.t(" · Vide"));
            return text.toString();
        }
        if (!slot.material.isEmpty()) {
            text.append(" · ").append(slot.material);
        }
        if (!slot.brand.isEmpty()) {
            text.append(' ').append(slot.brand);
        }
        if (!slot.subtype.isEmpty()) {
            text.append(' ').append(slot.subtype);
        }
        if (!slot.color.isEmpty()) {
            text.append(' ').append(slot.color);
        }
        String quantity = AcePhotoLogic.quantityDetail(
                slot.remainingPercent, slot.remainingGrams);
        if (!quantity.isEmpty()) {
            text.append(" · ").append(quantity);
        }
        if (choice.aceConnectedKnown && !choice.aceConnected) {
            text.append(I18n.t(" · ACE non connecté"));
        } else if (choice.fedHead >= 0) {
            text.append(I18n.t(" · sur T")).append(choice.fedHead + 1);
        } else if (choice.targetHead >= 0) {
            text.append(I18n.t(" · à charger sur T"))
                    .append(choice.targetHead + 1);
        } else {
            text.append(I18n.t(" · aucune tête possible"));
        }
        return text.toString();
    }

    /** Un ACE est-il détecté (1 ou plusieurs, jamais 2 en dur) ? */
    static boolean hasAce(AceStateParser.State state) {
        return state != null && (!state.aces.isEmpty()
                || !state.liveSlots.isEmpty());
    }

    /** Nombre d'ACE détectés dynamiquement dans l'état MultiACE. */
    static int aceCount(AceStateParser.State state) {
        if (state == null) {
            return 0;
        }
        java.util.Set<Integer> indexes = new java.util.HashSet<>();
        for (AceStateParser.AceUnit ace : state.aces) {
            if (ace.index >= 0) {
                indexes.add(ace.index);
            }
        }
        if (indexes.isEmpty()) {
            for (AceStateParser.Slot slot : state.liveSlots) {
                if (slot.aceIndex >= 0) {
                    indexes.add(slot.aceIndex);
                }
            }
        }
        return indexes.size();
    }

    /**
     * Bobine sans ACE d'une tête : identité lue sur l'imprimante
     * (print_task_config), tête manuelle MultiACE, ou déclaration
     * locale de l'application. Choisir = affecter cette tête.
     */
    static final class ManualSpool {
        int head;
        String material = "";
        String color = "";
        boolean presentKnown;
        boolean present;
        boolean official;
        boolean declared;
        boolean aceFed;
    }

    static List<ManualSpool> manualSpools(
            AceStateParser.State aceState, PrinterStatus printer,
            String[] declaredColors, String[] declaredMaterials) {
        List<ManualSpool> spools = new ArrayList<>();
        for (int head = 0; head < HEAD_COUNT; head++) {
            ManualSpool spool = new ManualSpool();
            spool.head = head;
            PrinterStatus.Toolhead tool = printer != null
                    && head < printer.toolheads.size()
                    ? printer.toolheads.get(head) : null;
            if (tool != null) {
                spool.material = safe(tool.material);
                spool.color = safe(tool.color);
                spool.presentKnown = tool.loadedKnown;
                spool.present = tool.loaded;
                spool.official = tool.official;
                spool.aceFed = tool.aceFed;
            }
            if (aceState != null) {
                AceStateParser.Toolhead aceHead =
                        aceState.toolheadAt(head);
                if (aceHead != null && aceHead.sourceAce >= 0) {
                    spool.aceFed = true;
                    spool.presentKnown = true;
                    spool.present = true;
                }
                if (spool.material.isEmpty()
                        && head < aceState.manualMaterial.length) {
                    spool.material = safe(aceState.manualMaterial[head]);
                }
                if (spool.color.isEmpty()
                        && head < aceState.manualColor.length) {
                    spool.color = safe(aceState.manualColor[head]);
                }
            }
            String declaredMaterial = declaredMaterials != null
                    && head < declaredMaterials.length
                    ? safe(declaredMaterials[head]) : "";
            String declaredColor = declaredColors != null
                    && head < declaredColors.length
                    ? safe(declaredColors[head]) : "";
            if (spool.material.isEmpty() && !declaredMaterial.isEmpty()) {
                spool.material = declaredMaterial;
                spool.declared = true;
            }
            if (spool.color.isEmpty() && !declaredColor.isEmpty()) {
                spool.color = declaredColor;
                spool.declared = true;
            }
            if (!spool.presentKnown
                    && (!spool.material.isEmpty()
                            || !spool.color.isEmpty())) {
                spool.presentKnown = true;
                spool.present = true;
            }
            spools.add(spool);
        }
        return spools;
    }

    /** « T2 · PLA #FFFFFF · déclaré » / « T2 · aucune bobine déclarée ». */
    static String manualSpoolLabel(ManualSpool spool) {
        StringBuilder text = new StringBuilder("T")
                .append(spool.head + 1);
        if (spool.material.isEmpty() && spool.color.isEmpty()) {
            text.append(I18n.t(" · aucune bobine déclarée"));
            return text.toString();
        }
        if (!spool.material.isEmpty()) {
            text.append(" · ").append(spool.material);
        }
        if (!spool.color.isEmpty()) {
            text.append(' ').append(spool.color);
        }
        if (spool.official) {
            text.append(I18n.t(" · RFID"));
        } else if (spool.declared) {
            text.append(I18n.t(" · déclaré"));
        }
        if (spool.presentKnown && !spool.present) {
            text.append(I18n.t(" · capteur vide"));
        }
        return text.toString();
    }

    /**
     * Têtes pour les avertissements, toutes sources confondues :
     * ACE d'abord (bobine réelle), sinon imprimante / manuel /
     * déclaré local. Sans ACE, une bobine déclarée suffit donc à
     * lever l'avertissement « état inconnu ».
     */
    static HeadSpool[] resolveHeadsAll(AceStateParser.State aceState,
                                       PrinterStatus printer,
                                       String[] declaredColors,
                                       String[] declaredMaterials) {
        HeadSpool[] heads = resolveHeads(aceState);
        List<ManualSpool> manual = manualSpools(
                aceState, printer, declaredColors, declaredMaterials);
        for (int i = 0; i < HEAD_COUNT; i++) {
            HeadSpool head = heads[i];
            ManualSpool spool = manual.get(i);
            if (head.present || spool.aceFed) {
                continue;
            }
            if (!spool.material.isEmpty() || !spool.color.isEmpty()) {
                head.stateKnown = true;
                head.present = !spool.presentKnown || spool.present;
                head.material = spool.material;
                head.color = spool.color;
                head.sourceLabel = spool.declared
                        ? I18n.t("déclaré") : I18n.t("chargé à la main");
            } else if (spool.presentKnown) {
                head.stateKnown = true;
                head.present = spool.present;
            }
        }
        return heads;
    }

    /** Avertissement pour une couleur du modèle sur cette tête. */
    static Warning warningFor(String modelMaterial, HeadSpool spool) {
        if (spool == null || !spool.stateKnown) {
            return Warning.UNKNOWN;
        }
        if (!spool.present) {
            return Warning.ABSENT;
        }
        if (!safe(modelMaterial).isEmpty()
                && !spool.material.isEmpty()
                && !materialsMatch(modelMaterial, spool.material)) {
            return Warning.MATERIAL_MISMATCH;
        }
        return Warning.OK;
    }

    /**
     * Même famille de matière : « PLA Basic » = « PLA », mais
     * « PLA-CF » ≠ « PLA » (réglages différents). On compare le
     * premier mot, ponctuation retirée, casse ignorée.
     */
    static boolean materialsMatch(String a, String b) {
        String left = normalizeMaterial(a);
        String right = normalizeMaterial(b);
        return !left.isEmpty() && left.equals(right);
    }

    private static String normalizeMaterial(String material) {
        String value = safe(material).trim().toUpperCase(Locale.ROOT);
        int space = value.indexOf(' ');
        if (space > 0) {
            value = value.substring(0, space);
        }
        return value.replaceAll("[^A-Z0-9+]", "");
    }

    /** Ligne bobine : « T2 : ACE 1 · emplacement 3 · PLA #FF0000 ». */
    /**
     * Couleur directement affichée à la place du bouton T1-T4
     * (demande Fabrice) : bobine choisie en priorité, sinon bobine
     * présente sur la tête, sinon "" (aucune couleur choisie).
     */
    static String chosenColor(PlannedSpool planned, HeadSpool spool) {
        if (planned != null && !safe(planned.color).isEmpty()) {
            return normalizeHex(planned.color);
        }
        if (spool != null && spool.present
                && !safe(spool.color).isEmpty()) {
            return normalizeHex(spool.color);
        }
        return "";
    }

    /** Nom proche + code, ex. « Gris #808080 » ; « Choisir » si vide. */
    static String chosenColorLabel(PlannedSpool planned,
                                   HeadSpool spool) {
        String color = chosenColor(planned, spool);
        if (color.isEmpty()) {
            return I18n.t("Choisir");
        }
        return I18n.t(nearestColorName(color)) + " " + color;
    }

    static String nearestColorName(String color) {
        int[] rgb = parseHex(color);
        if (rgb == null) {
            return "Couleur";
        }
        String best = ToolheadFilamentLogic.COLOR_NAMES[0];
        long bestDistance = Long.MAX_VALUE;
        for (int i = 0; i < ToolheadFilamentLogic.COLOR_HEX.length; i++) {
            int[] other = parseHex(ToolheadFilamentLogic.COLOR_HEX[i]);
            long dr = rgb[0] - other[0];
            long dg = rgb[1] - other[1];
            long db = rgb[2] - other[2];
            long distance = dr * dr + dg * dg + db * db;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = ToolheadFilamentLogic.COLOR_NAMES[i];
            }
        }
        return best;
    }

    private static String normalizeHex(String color) {
        int[] rgb = parseHex(color);
        if (rgb == null) {
            return safe(color).toUpperCase(Locale.ROOT);
        }
        return String.format(Locale.ROOT, "#%02X%02X%02X",
                rgb[0], rgb[1], rgb[2]);
    }

    private static int[] parseHex(String color) {
        String value = safe(color);
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() == 8) {
            value = value.substring(0, 6);
        }
        if (value.length() != 6) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(value, 16);
            return new int[] {(parsed >> 16) & 255,
                    (parsed >> 8) & 255, parsed & 255};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String spoolLine(HeadSpool spool) {
        String head = "T" + (spool.head + 1);
        if (!spool.stateKnown) {
            return head + I18n.t(" : état ACE inconnu");
        }
        if (!spool.present) {
            return head + I18n.t(" : aucune bobine");
        }
        StringBuilder text = new StringBuilder(head).append(" : ");
        if (!spool.sourceLabel.isEmpty()) {
            text.append(spool.sourceLabel).append(" · ");
        }
        if (!spool.material.isEmpty()) {
            text.append(spool.material).append(' ');
        }
        text.append(spool.color);
        return text.toString().trim();
    }

    /** Texte d'avertissement, "" si tout va bien. */
    static String warningText(String modelMaterial, HeadSpool spool) {
        switch (warningFor(modelMaterial, spool)) {
            case ABSENT:
                return I18n.t("⚠ Aucune bobine sur T") + (spool.head + 1)
                        + I18n.t(" : charge une bobine ou choisis une autre tête.");
            case MATERIAL_MISMATCH:
                return I18n.t("⚠ Matière différente : le modèle demande ")
                        + safe(modelMaterial) + I18n.t(", la bobine sur T")
                        + (spool.head + 1) + I18n.t(" est en ") + spool.material
                        + I18n.t(" (températures du modèle).");
            case UNKNOWN:
                return I18n.t("État ACE inconnu : vérifie la bobine sur T")
                        + (spool.head + 1) + I18n.t(" avant d'imprimer.");
            default:
                return "";
        }
    }

    /** Tête suivante au toucher, T1→T2→T3→T4→T1. */
    static int nextHead(int head) {
        return ((head % HEAD_COUNT) + HEAD_COUNT + 1) % HEAD_COUNT;
    }

    /** Mapping identité : le filament i part sur la tête i. */
    static int[] identityMapping(int count) {
        int[] mapping = new int[Math.max(0, count)];
        for (int i = 0; i < mapping.length; i++) {
            mapping[i] = i;
        }
        return mapping;
    }

    /**
     * Vrai si l'affectation voulue diffère de celle déjà figée
     * (conversion ou tranchage). Dans ce cas l'impression du
     * fichier existant est bloquée : re-conversion / re-tranchage
     * obligatoire, jamais de réécriture du G-code.
     */
    static boolean mappingChanged(int[] frozen, int[] wanted) {
        if (frozen == null || wanted == null) {
            return frozen != wanted;
        }
        if (frozen.length != wanted.length) {
            return true;
        }
        for (int i = 0; i < frozen.length; i++) {
            if (frozen[i] != wanted[i]) {
                return true;
            }
        }
        return false;
    }

    /**
     * Deux couleurs du modèle (parmi les 4 premières) sur la même
     * tête : une seule bobine imprimera les deux. Au-delà de 4
     * couleurs la fusion est forcée et déjà signalée ailleurs.
     */
    static boolean duplicateHeadAmongFirstFour(int[] mapping) {
        if (mapping == null) {
            return false;
        }
        int count = Math.min(HEAD_COUNT, mapping.length);
        for (int i = 0; i < count; i++) {
            for (int j = i + 1; j < count; j++) {
                if (mapping[i] == mapping[j]) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}
