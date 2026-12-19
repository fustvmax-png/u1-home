package fr.fabrice.multiace;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-couleurs par plateau et filaments virtuels MultiACE
 * (v10.3, demande Fabrice : projet 8 couleurs, plateau choisi
 * plus petit).
 *
 * Méthode unique du pipeline (audit fiabilité) :
 * import = union slice_info (usage par plateau, raccord par
 * numéro) + model_settings objet/partie + paint_color attribué
 * par composants ; filament_colour du projet n'est pas un usage.
 * Couleurs effectives : déclarées distinctes d'abord, sinon
 * sources non ambiguës (slice_info id, plate_N.json global ou
 * zippé au plateau, matériau/métadonnée d'un seul extrudeur),
 * miniature seulement pour les blancs/doublons restants.
 * Doute à chaque étape = garder toutes les couleurs.
 * Plateau -> plan de slots (ce fichier) -> conversion slots avec
 * représentants explicites -> tranchage virtuel -> réécriture
 * G-code -> aperçu suivant le filament virtuel.
 *
 * Règles :
 * - le comptage et la fusion se font par plateau choisi, jamais
 *   sur tout le projet : un projet 8 couleurs dont le plateau
 *   choisi n'en utilise que 3 se tranche normalement sur 3 têtes ;
 * - si le plateau lui-même dépasse 4 couleurs, chaque couleur
 *   devient un filament virtuel affecté à une bobine ACE et à
 *   une tête physique T1-T4 ; fusion seulement si deux couleurs
 *   partagent exactement la même bobine ACE ;
 * - le moteur tranche en extrudeurs virtuels, puis le G-code est
 *   réécrit : outils/températures/macros vers les têtes
 *   physiques, et quand une tête doit changer de bobine,
 *   ACE_UNLOAD_HEAD puis ACE_LOAD_HEAD sont insérés au
 *   changement de couleur (après la rétraction de l'ancienne
 *   couleur, avant le chauffage et la purge de la nouvelle).
 */
final class MultiColorLogic {

    static final int MAX_VIRTUAL = 16;
    static final String HEADER_MARKER = "; U1HOME_MULTICOLOR";

    private MultiColorLogic() {
    }

    /** Plan de tranchage d'un plateau. */
    static final class Plan {
        /** Filaments du projet (indices compacts) du plateau. */
        int[] plateFilaments = new int[0];
        /** Slot virtuel par filament du projet (-1 hors plateau). */
        int[] slotOfFilament = new int[0];
        /** Tête physique 0..3 par slot virtuel. */
        int[] slotHeads = new int[0];
        /** Bobine ACE planifiée par slot (null si non choisie). */
        ColorAssignmentLogic.PlannedSpool[] slotPlanned;
        /** Filament représentatif (indice projet) par slot. */
        int[] slotFilament = new int[0];
        /** Température buse par slot, pour M109 après échange. */
        int[] slotTemps = new int[0];

        int slotCount() {
            return slotHeads.length;
        }

        /** Vrai si le G-code virtuel doit être réécrit. */
        boolean virtual() {
            if (slotCount() > ColorAssignmentLogic.HEAD_COUNT) {
                return true;
            }
            boolean[] seen = new boolean[ColorAssignmentLogic.HEAD_COUNT];
            for (int head : slotHeads) {
                if (head >= 0 && head < seen.length) {
                    if (seen[head]) {
                        return true;
                    }
                    seen[head] = true;
                }
            }
            return false;
        }

        /** Réécriture nécessaire : virtuel ou têtes permutées. */
        boolean needsRewrite() {
            if (virtual()) return true;
            for (int slot=0;slot<slotHeads.length;slot++) {
                if (slotHeads[slot]!=slot) return true;
            }
            return false;
        }

        /** Slots sans bobine ACE choisie (mode virtuel). */
        List<Integer> slotsWithoutSpool() {
            List<Integer> missing = new ArrayList<>();
            for (int slot = 0; slot < slotCount(); slot++) {
                if (slotPlanned == null || slot >= slotPlanned.length
                        || slotPlanned[slot] == null) {
                    missing.add(slot);
                }
            }
            return missing;
        }

        /** Mapping filament projet -> slot pour le convertisseur. */
        int[] converterMapping(int filamentCount) {
            int[] mapping = new int[Math.max(0, filamentCount)];
            for (int i = 0; i < mapping.length; i++) {
                int slot = i < slotOfFilament.length
                        ? slotOfFilament[i] : -1;
                // Hors plateau : slot 0, ces objets ne sont pas
                // tranchés sur ce plateau.
                mapping[i] = slot >= 0 ? slot : 0;
            }
            return mapping;
        }

        /** Bobines à charger avant départ : première par tête. */
        ColorAssignmentLogic.PlannedSpool[] initialPlanned() {
            ColorAssignmentLogic.PlannedSpool[] initial =
                    new ColorAssignmentLogic.PlannedSpool[slotCount()];
            boolean[] headSeen =
                    new boolean[ColorAssignmentLogic.HEAD_COUNT];
            for (int slot = 0; slot < slotCount(); slot++) {
                int head = slotHeads[slot];
                if (head >= 0 && head < headSeen.length
                        && !headSeen[head]) {
                    headSeen[head] = true;
                    initial[slot] = slotPlanned == null ? null
                            : slotPlanned[slot];
                }
            }
            return initial;
        }

        /** Toutes les bobines, indexées par filament virtuel. */
        ColorAssignmentLogic.PlannedSpool[] plannedBySlot() {
            return slotPlanned == null ? null : slotPlanned.clone();
        }
    }

    /**
     * Filaments (indices compacts du résumé) utilisés sur un
     * plateau. Attribution incertaine (liste vide, mono-plateau)
     * = toutes les couleurs, jamais masquées.
     */
    static int[] plateFilaments(ThreeMfConverter.Summary summary,
                                int plateIndex) {
        if (summary == null || summary.filaments.isEmpty()) {
            return new int[0];
        }
        int count = summary.filaments.size();
        if (summary.plates.size() <= 1 || plateIndex < 0
                || plateIndex >= summary.plates.size()) {
            return allIndices(count);
        }
        ThreeMfConverter.PlateInfo plate =
                summary.plates.get(plateIndex);
        if (plate.usedSourceFilaments.isEmpty()) {
            return allIndices(count);
        }
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (plate.usedSourceFilaments.contains(
                    summary.filaments.get(i).sourceIndex)) {
                indices.add(i);
            }
        }
        return indices.isEmpty() ? allIndices(count) : toArray(indices);
    }

    private static int[] allIndices(int count) {
        int[] all = new int[count];
        for (int i = 0; i < count; i++) {
            all[i] = i;
        }
        return all;
    }

    private static int[] toArray(List<Integer> values) {
        int[] out = new int[values.size()];
        for (int i = 0; i < values.size(); i++) {
            out[i] = values.get(i);
        }
        return out;
    }

    /**
     * Têtes par défaut, par plateau : sur chaque plateau, ses
     * couleurs prennent T1, T2, T3, T4 dans l'ordre du plateau
     * (puis cycle si le plateau dépasse 4, l'utilisateur
     * réaffecte ensuite). Un filament présent sur plusieurs
     * plateaux garde la tête du premier plateau qui l'utilise,
     * sauf le plateau choisi qui prime.
     */
    static int[] defaultHeads(ThreeMfConverter.Summary summary,
                              int selectedPlate) {
        if (summary == null) {
            return new int[0];
        }
        int count = summary.filaments.size();
        int[] heads = new int[count];
        boolean[] assigned = new boolean[count];
        if (summary.plates.size() <= 1) {
            for (int i = 0; i < count; i++) {
                heads[i] = i % ColorAssignmentLogic.HEAD_COUNT;
            }
            return heads;
        }
        int plates = summary.plates.size();
        for (int pass = 0; pass < plates; pass++) {
            int plateIndex = pass == 0 && selectedPlate >= 0
                    && selectedPlate < plates ? selectedPlate : pass;
            if (pass > 0 && plateIndex == selectedPlate) {
                continue;
            }
            int[] filaments = plateFilaments(summary, plateIndex);
            for (int rank = 0; rank < filaments.length; rank++) {
                int filament = filaments[rank];
                if (!assigned[filament]) {
                    heads[filament] = rank
                            % ColorAssignmentLogic.HEAD_COUNT;
                    assigned[filament] = true;
                }
            }
        }
        for (int i = 0; i < count; i++) {
            if (!assigned[i]) {
                heads[i] = i % ColorAssignmentLogic.HEAD_COUNT;
            }
        }
        return heads;
    }

    /**
     * Plan d'un plateau : un slot virtuel par couleur du
     * plateau, fusion seulement si même bobine ACE planifiée
     * (même ACE, même emplacement, même tête). Les slots sont
     * ordonnés pour que les 4 premiers couvrent les têtes
     * physiques distinctes (le G-code de départ du profil U1 ne
     * connaît que les extrudeurs 0..3).
     */
    static Plan plan(ThreeMfConverter.Summary summary, int plateIndex,
                     int[] filamentToHead,
                     ColorAssignmentLogic.PlannedSpool[] planned) {
        Plan plan = new Plan();
        if (summary == null) {
            return plan;
        }
        int count = summary.filaments.size();
        plan.plateFilaments = plateFilaments(summary, plateIndex);
        plan.slotOfFilament = new int[count];
        for (int i = 0; i < count; i++) {
            plan.slotOfFilament[i] = -1;
        }
        List<Integer> slotFilament = new ArrayList<>();
        List<Integer> slotHeads = new ArrayList<>();
        List<ColorAssignmentLogic.PlannedSpool> slotPlanned =
                new ArrayList<>();
        for (int filament : plan.plateFilaments) {
            ColorAssignmentLogic.PlannedSpool spool = planned != null
                    && filament < planned.length
                    ? planned[filament] : null;
            int head = spool != null ? spool.targetHead
                    : filamentToHead != null
                            && filament < filamentToHead.length
                            ? filamentToHead[filament]
                            : filament % ColorAssignmentLogic.HEAD_COUNT;
            head = Math.max(0, Math.min(
                    ColorAssignmentLogic.HEAD_COUNT - 1, head));
            int slot = -1;
            if (spool != null) {
                for (int s = 0; s < slotFilament.size(); s++) {
                    ColorAssignmentLogic.PlannedSpool other =
                            slotPlanned.get(s);
                    if (other != null
                            && other.aceIndex == spool.aceIndex
                            && other.slotIndex == spool.slotIndex
                            && other.targetHead == spool.targetHead) {
                        slot = s;
                        break;
                    }
                }
            }
            if (slot < 0) {
                slot = slotFilament.size();
                slotFilament.add(filament);
                slotHeads.add(head);
                slotPlanned.add(spool);
            }
            plan.slotOfFilament[filament] = slot;
        }
        // Ordre : premier slot, puis têtes physiques nouvelles,
        // puis les échanges restants.
        List<Integer> order = new ArrayList<>();
        boolean[] headSeen =
                new boolean[ColorAssignmentLogic.HEAD_COUNT];
        for (int s = 0; s < slotFilament.size(); s++) {
            int head = slotHeads.get(s);
            if (s == 0 || !headSeen[head]) {
                order.add(s);
                headSeen[head] = true;
            }
        }
        for (int s = 0; s < slotFilament.size(); s++) {
            if (!order.contains(s)) {
                order.add(s);
            }
        }
        int[] remap = new int[slotFilament.size()];
        plan.slotFilament = new int[order.size()];
        plan.slotHeads = new int[order.size()];
        plan.slotPlanned =
                new ColorAssignmentLogic.PlannedSpool[order.size()];
        plan.slotTemps = new int[order.size()];
        for (int newSlot = 0; newSlot < order.size(); newSlot++) {
            int oldSlot = order.get(newSlot);
            remap[oldSlot] = newSlot;
            int filament = slotFilament.get(oldSlot);
            plan.slotFilament[newSlot] = filament;
            plan.slotHeads[newSlot] = slotHeads.get(oldSlot);
            plan.slotPlanned[newSlot] = slotPlanned.get(oldSlot);
            plan.slotTemps[newSlot] = nozzleTemp(
                    summary.filaments.get(filament));
        }
        for (int i = 0; i < count; i++) {
            if (plan.slotOfFilament[i] >= 0) {
                plan.slotOfFilament[i] =
                        remap[plan.slotOfFilament[i]];
            }
        }
        return plan;
    }

    private static int nozzleTemp(ThreeMfConverter.Filament filament) {
        if (filament == null || filament.nozzleTemp == null) {
            return 0;
        }
        try {
            return (int) Math.round(
                    Double.parseDouble(filament.nozzleTemp.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // Réécriture du G-code virtuel
    // ------------------------------------------------------------------

    private static final Pattern TOOL_COMMAND = Pattern.compile(
            "^T(\\d+)\\s*(;.*)?$");
    private static final Pattern TEMP_TOOL = Pattern.compile(
            "\\b(M104|M109)\\b([^;]*?)\\bT(\\d+)\\b");
    private static final Pattern MACRO_INDEX = Pattern.compile(
            "\\b(SM_PRINT_AUTO_FEED|SM_PRINT_FLOW_CALIBRATE"
                    + "|SM_PRINT_START_LINE)\\b([^;]*?)"
                    + "\\b(EXTRUDER|INDEX)=(\\d+)\\b");
    private static final Pattern TOOLCHANGE = Pattern.compile(
            "(?:toolchange\\s+|Change Tool)(\\d+)\\s*->\\s*(?:Tool)?(\\d+)",
            Pattern.CASE_INSENSITIVE);

    /** En-tête lu dans un G-code multi-couleurs réécrit. */
    static final class Header {
        int virtualCount;
        int[] slotHeads = new int[0];
        /** ace, slot par filament virtuel (-1 si inconnu). */
        int[] slotAce = new int[0];
        int[] slotSlot = new int[0];
    }

    static String headerLine(Plan plan) {
        StringBuilder heads = new StringBuilder();
        StringBuilder spools = new StringBuilder();
        for (int slot = 0; slot < plan.slotCount(); slot++) {
            if (slot > 0) {
                heads.append(',');
                spools.append(',');
            }
            heads.append(plan.slotHeads[slot]);
            ColorAssignmentLogic.PlannedSpool spool =
                    plan.slotPlanned == null ? null
                            : plan.slotPlanned[slot];
            spools.append(spool == null ? "-1:-1"
                    : spool.aceIndex + ":" + spool.slotIndex);
        }
        return HEADER_MARKER + " virtual=" + plan.slotCount()
                + " heads=" + heads + " spools=" + spools;
    }

    static Header parseHeader(String line) {
        if (line == null || !line.contains("U1HOME_MULTICOLOR")) {
            return null;
        }
        Header header = new Header();
        Matcher virtual = Pattern.compile("virtual=(\\d+)")
                .matcher(line);
        if (virtual.find()) {
            header.virtualCount = Integer.parseInt(virtual.group(1));
        }
        header.slotHeads = parseIntList(line, "heads=");
        Matcher spools = Pattern.compile("spools=([0-9:,-]+)")
                .matcher(line);
        if (spools.find()) {
            String[] parts = spools.group(1).split(",");
            header.slotAce = new int[parts.length];
            header.slotSlot = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                String[] pair = parts[i].split(":");
                header.slotAce[i] = pair.length > 0
                        ? parseInt(pair[0], -1) : -1;
                header.slotSlot[i] = pair.length > 1
                        ? parseInt(pair[1], -1) : -1;
            }
        }
        if (header.virtualCount <= 0) {
            header.virtualCount = header.slotHeads.length;
        }
        return header.virtualCount > 0 ? header : null;
    }

    private static int[] parseIntList(String line, String key) {
        Matcher matcher = Pattern.compile(
                Pattern.quote(key) + "([0-9,-]+)").matcher(line);
        if (!matcher.find()) {
            return new int[0];
        }
        String[] parts = matcher.group(1).split(",");
        int[] values = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            values[i] = parseInt(parts[i], 0);
        }
        return values;
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /**
     * Réécrit un G-code tranché en extrudeurs virtuels vers les
     * 4 têtes physiques, en flux (gros fichiers). Retourne le
     * nombre d'échanges de bobine ACE insérés.
     */
    static int rewriteGcode(File source, File destination, Plan plan)
            throws java.io.IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(source),
                        StandardCharsets.UTF_8), 64 * 1024);
        BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(destination),
                        StandardCharsets.UTF_8), 64 * 1024);
        try {
            return rewrite(reader, writer, plan);
        } finally {
            reader.close();
            writer.close();
        }
    }

    /** Réécriture pure sur texte, testable hors ligne. */
    static String rewriteText(String gcode, Plan plan) {
        StringBuilder out = new StringBuilder();
        try {
            BufferedReader reader = new BufferedReader(
                    new java.io.StringReader(gcode));
            BufferedWriter writer = new BufferedWriter(
                    new java.io.StringWriter() {
                        @Override public void write(String text) {
                            out.append(text);
                        }
                        @Override public void write(char[] buf, int off,
                                                    int len) {
                            out.append(buf, off, len);
                        }
                    });
            rewrite(reader, writer, plan);
            writer.flush();
        } catch (java.io.IOException impossible) {
            return gcode;
        }
        return out.toString();
    }

    private static int rewrite(BufferedReader reader,
                               BufferedWriter writer, Plan plan)
            throws java.io.IOException {
        int swaps = 0;
        int currentVirtual = -1;
        // Bobine virtuelle actuellement chargée par tête physique,
        // initialisée à la première bobine de chaque tête (celle
        // que l'application charge avant le départ).
        int[] loadedSlotByHead =
                new int[ColorAssignmentLogic.HEAD_COUNT];
        for (int head = 0; head < loadedSlotByHead.length; head++) {
            loadedSlotByHead[head] = -1;
        }
        for (int slot = 0; slot < plan.slotCount(); slot++) {
            int head = plan.slotHeads[slot];
            if (loadedSlotByHead[head] < 0) {
                loadedSlotByHead[head] = slot;
            }
        }
        boolean headerWritten = false;
        String pendingSwap = null;
        String lastMacro = "";
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (!headerWritten && !trimmed.startsWith(";")) {
                writer.write(headerLine(plan));
                writer.write('\n');
                headerWritten = true;
            }
            if (trimmed.startsWith(";")) {
                Matcher change = TOOLCHANGE.matcher(trimmed);
                if (change.find()) {
                    int from = Integer.parseInt(change.group(1));
                    int to = Integer.parseInt(change.group(2));
                    writer.write("; toolchange " + from + " -> " + to
                            + " (T" + (physical(plan, from) + 1)
                            + " -> T" + (physical(plan, to) + 1)
                            + ", MultiACE)");
                    writer.write('\n');
                    continue;
                }
                writer.write(line);
                writer.write('\n');
                continue;
            }
            // Échange ACE en attente : inséré juste avant le
            // chauffage/changement d'outil de la nouvelle couleur,
            // donc après la rétraction de l'ancienne.
            Matcher tool = TOOL_COMMAND.matcher(trimmed);
            Matcher temp = TEMP_TOOL.matcher(trimmed);
            boolean isTempTool = temp.find();
            int targetVirtual = -1;
            if (tool.matches()) {
                targetVirtual = Integer.parseInt(tool.group(1));
            } else if (isTempTool) {
                targetVirtual = Integer.parseInt(temp.group(3));
            }
            if (targetVirtual >= 0
                    && targetVirtual < plan.slotCount()
                    && targetVirtual != currentVirtual) {
                int head = plan.slotHeads[targetVirtual];
                if (loadedSlotByHead[head] != targetVirtual) {
                    pendingSwap = swapCommands(plan, targetVirtual);
                    loadedSlotByHead[head] = targetVirtual;
                    swaps++;
                }
            }
            if (pendingSwap != null
                    && (tool.matches() || isTempTool)) {
                writer.write(pendingSwap);
                pendingSwap = null;
            }
            if (tool.matches()) {
                int virtual = Integer.parseInt(tool.group(1));
                currentVirtual = virtual;
                writer.write("T" + physical(plan, virtual));
                if (tool.group(2) != null) {
                    writer.write(' ');
                    writer.write(tool.group(2));
                }
                writer.write('\n');
                lastMacro = "";
                continue;
            }
            String rewritten = line;
            if (isTempTool) {
                rewritten = TEMP_TOOL.matcher(line).replaceAll(
                        "$1$2T" + physical(plan,
                                Integer.parseInt(temp.group(3))));
            }
            Matcher macro = MACRO_INDEX.matcher(rewritten);
            if (macro.find()) {
                int virtual = Integer.parseInt(macro.group(4));
                rewritten = MACRO_INDEX.matcher(rewritten).replaceAll(
                        "$1$2$3=" + physical(plan, virtual));
                // Macros de départ dédupliquées par tête physique.
                if (rewritten.trim().equals(lastMacro)) {
                    continue;
                }
                lastMacro = rewritten.trim();
            } else if (!trimmed.isEmpty()) {
                lastMacro = "";
            }
            writer.write(rewritten);
            writer.write('\n');
        }
        if (!headerWritten) {
            writer.write(headerLine(plan));
            writer.write('\n');
        }
        return swaps;
    }

    private static int physical(Plan plan, int virtual) {
        if (virtual >= 0 && virtual < plan.slotCount()) {
            return plan.slotHeads[virtual];
        }
        return Math.max(0, Math.min(
                ColorAssignmentLogic.HEAD_COUNT - 1, virtual));
    }

    private static String swapCommands(Plan plan, int slot) {
        int head = plan.slotHeads[slot];
        ColorAssignmentLogic.PlannedSpool spool =
                plan.slotPlanned == null ? null : plan.slotPlanned[slot];
        StringBuilder text = new StringBuilder();
        text.append("; U1HOME échange bobine MultiACE : filament ")
                .append(slot + 1).append(" sur T").append(head + 1)
                .append('\n');
        text.append("M400\n");
        text.append("ACE_UNLOAD_HEAD HEAD=").append(head).append('\n');
        if (spool != null) {
            text.append("ACE_LOAD_HEAD HEAD=").append(head)
                    .append(" ACE=").append(spool.aceIndex)
                    .append(" SLOT=").append(spool.slotIndex)
                    .append('\n');
        }
        int temp = slot < plan.slotTemps.length
                ? plan.slotTemps[slot] : 0;
        if (temp > 0) {
            text.append("M109 S").append(temp)
                    .append(" T").append(head).append('\n');
        }
        return text.toString();
    }
}
