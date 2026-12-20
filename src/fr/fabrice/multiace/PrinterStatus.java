package fr.fabrice.multiace;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * État de l'imprimante lu depuis Moonraker (/printer/objects/query),
 * parsing tolérant : tout champ absent donne une valeur neutre
 * (null / -1 / NaN) affichée « — », jamais un faux chiffre.
 * Sans dépendance Android : testé hors ligne.
 */
final class PrinterStatus {

    static final class Toolhead {
        String name = "";
        double temperature = Double.NaN;
        double target = Double.NaN;
        String material = "";
        String color = "";          // "#RRGGBB" ou ""
        String vendor = "";
        String subtype = "";
        /** Capteur filament de la tête (print_task_config.filament_exist). */
        boolean loadedKnown;
        boolean loaded;
        /** Bobine RFID Snapmaker (écriture config refusée sans FORCE). */
        boolean official;
        /** Tête alimentée par un ACE (état MultiACE). */
        boolean aceFed;
        /** Origine couleur/matériau : printer, ace, declared ou "". */
        String filamentSource = "";
        /** Grammes restants déclarés dans l'app, -1 inconnu. */
        int declaredGrams = -1;
    }

    String state = "";              // printing, paused, standby, complete, cancelled, error
    String filename = "";
    double printDuration = -1;      // secondes d'impression effective
    double totalDuration = -1;      // secondes depuis le début du job
    int currentLayer = -1;
    int totalLayer = -1;
    double progress = -1;           // 0..1 progression de l'écran (display_status/M73), -1 si inconnu
    double fileProgress = -1;       // 0..1 progression fichier (virtual_sdcard)
    double estimatedTimeSeconds = -1; // estimation du slicer (métadonnées Moonraker)
    double directRemainingSeconds = -1; // restant exposé directement, si un jour présent
    private double remainingAnchorSeconds = -1;
    private long remainingAnchorAtMillis = 0;
    final List<Toolhead> toolheads = new ArrayList<>();
    int activeToolhead = -1;
    double bedTemperature = Double.NaN;
    double bedTarget = Double.NaN;
    double chamberTemperature = Double.NaN;
    double chamberTarget = Double.NaN;
    boolean hasChamber = false;
    /** Instant de réception de cette réponse (ms), pour l'interpolation. */
    long receivedAtMillis = 0;

    boolean isPrinting() {
        return "printing".equals(state);
    }

    boolean isPaused() {
        return "paused".equals(state);
    }

    boolean isActiveJob() {
        return isPrinting() || isPaused();
    }

    /** Temps restant estimé en secondes, ou -1 si non estimable. */
    double remainingSeconds() {
        return remainingSecondsAt(receivedAtMillis);
    }

    /**
     * Secondes écoulées depuis la réponse, comptées seulement pendant
     * l'impression : en pause tout est figé, et on ne projette jamais
     * plus de 30 s (au-delà, la réponse est trop vieille pour extrapoler).
     */
    private double projectedSeconds(long nowMillis) {
        if (!isPrinting() || receivedAtMillis <= 0 || nowMillis <= receivedAtMillis) {
            return 0;
        }
        return Math.min((nowMillis - receivedAtMillis) / 1000.0, 30.0);
    }

    /** Durée d'impression interpolée à l'instant donné. */
    double elapsedSecondsAt(long nowMillis) {
        if (printDuration < 0) {
            return totalDuration < 0 ? -1
                    : totalDuration + projectedSeconds(nowMillis);
        }
        return printDuration + projectedSeconds(nowMillis);
    }

    /**
     * Progression interpolée entre deux réponses Moonraker : la barre
     * et le pourcentage avancent en continu au lieu de sauter à chaque
     * réponse, recalés dès qu'une réponse fraîche arrive.
     */
    double progressAt(long nowMillis) {
        if (progress < 0) {
            return -1;
        }
        double projected = projectedSeconds(nowMillis);
        if (projected <= 0 || progress >= 1.0) {
            return progress;
        }
        double ratePerSecond;
        if (estimatedTimeSeconds > 0) {
            // Même rythme que l'écran : le restant slicer diminue
            // d'une seconde par seconde, donc la progression avance
            // de 1/estimated_time par seconde.
            ratePerSecond = 1.0 / estimatedTimeSeconds;
        } else if (progress > 0.005 && printDuration > 0) {
            ratePerSecond = progress / printDuration;
        } else {
            return progress;
        }
        return Math.min(progress + projected * ratePerSecond, 0.999);
    }

    /**
     * Temps restant « comme l'écran de l'imprimante », ou -1.
     * L'écran U1 affiche l'estimation du slicer contenue dans le
     * fichier (M73 P<percent> R<minutes> du fichier) :
     * restant = estimated_time × (1 − progression écran), où
     * estimated_time vient des métadonnées Moonraker du fichier et
     * la progression de display_status (M73). L'ancienne estimation
     * par progression fichier (print_duration / progress) donnait
     * par exemple 3 h 49 là où l'écran disait 1 h 54, car elle
     * extrapole la lenteur réelle (changements d'outil...) sur tout
     * le reste du fichier. Elle ne sert plus que de repli si
     * estimated_time est absent. Si un champ expose un jour le
     * restant M73 directement, il est préféré.
     */
    double screenRemainingSeconds() {
        if (!isActiveJob() || progress < 0) {
            return -1;
        }
        if (progress >= 1.0) {
            return 0;
        }
        if (directRemainingSeconds >= 0) {
            return directRemainingSeconds;
        }
        if (estimatedTimeSeconds > 0) {
            return estimatedTimeSeconds * (1.0 - progress);
        }
        return -1;
    }

    /** Ancienne estimation par progression fichier (repli seulement). */
    private double fallbackRemainingSecondsAt(long nowMillis) {
        if (!isActiveJob() || progress <= 0.005 || progress >= 1.0
                || printDuration <= 0) {
            return -1;
        }
        double estimatedTotal = printDuration / progress;
        double remaining = estimatedTotal - elapsedSecondsAt(nowMillis);
        return remaining < 0 ? 0 : remaining;
    }

    /**
     * Ancre le compte à rebours sur la réponse précédente : entre
     * deux M73, la progression écran reste identique d'une réponse
     * à l'autre, donc recalculer estimated×(1−p) à chaque réponse
     * ferait remonter le restant d'une seconde à chaque poll. On
     * garde donc un compte à rebours continu, recalé sans jamais
     * remonter quand la progression avance, sauf écart énorme
     * (> 90 s) où l'écran a manifestement raison contre nous.
     * Figé en pause, repris sans compter la durée de pause.
     */
    void anchorRemainingFrom(PrinterStatus previous, long nowMillis) {
        double candidate = screenRemainingSeconds();
        if (candidate < 0) {
            remainingAnchorSeconds = -1;
            remainingAnchorAtMillis = 0;
            return;
        }
        double chosen = candidate;
        if (previous != null && previous.remainingAnchorSeconds >= 0
                && filename.equals(previous.filename)
                && estimatedTimeSeconds == previous.estimatedTimeSeconds
                && progress >= previous.progress) {
            double projectedPrevious = previous.remainingSecondsAt(nowMillis);
            if (projectedPrevious >= 0 && candidate - projectedPrevious <= 90.0) {
                chosen = Math.min(candidate, projectedPrevious);
            }
        }
        remainingAnchorSeconds = chosen;
        remainingAnchorAtMillis = nowMillis;
    }

    /** Temps restant interpolé à l'instant donné, ou -1. */
    double remainingSecondsAt(long nowMillis) {
        if (!isActiveJob()) {
            return -1;
        }
        if (remainingAnchorSeconds >= 0 && remainingAnchorAtMillis > 0) {
            double projected = 0;
            if (isPrinting() && nowMillis > remainingAnchorAtMillis) {
                projected = Math.min(
                        (nowMillis - remainingAnchorAtMillis) / 1000.0, 30.0);
            }
            return Math.max(0, remainingAnchorSeconds - projected);
        }
        double screen = screenRemainingSeconds();
        if (screen >= 0) {
            return Math.max(0, screen - projectedSeconds(nowMillis));
        }
        return fallbackRemainingSecondsAt(nowMillis);
    }

    /** Estimation slicer depuis /server/files/metadata, ou -1. */
    static double parseEstimatedTimeJson(String json) {
        try {
            Map<String, Object> root = asMap(MiniJson.parse(json));
            Map<String, Object> result =
                    asMap(root == null ? null : root.get("result"));
            double estimated = asDouble(
                    result == null ? null : result.get("estimated_time"), -1);
            if (estimated <= 0 && result != null) {
                Map<String, Object> metadata = asMap(result.get("metadata"));
                estimated = asDouble(
                        metadata == null ? null : metadata.get("estimated_time"), -1);
            }
            return estimated > 0 ? estimated : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    int progressPercent() {
        if (progress < 0) {
            return -1;
        }
        // Plancher, comme l'écran (M73 P26 -> 26 %, pas 26,4 %) :
        // le pourcentage affiché correspond à celui de l'imprimante.
        int percent = (int) Math.floor(progress * 100.0 + 1e-9);
        if (percent < 0) {
            percent = 0;
        } else if (percent > 100) {
            percent = 100;
        }
        return percent;
    }

    /** Libellé d'état en français pour l'en-tête. */
    String stateLabel() {
        if (isPrinting()) {
            int percent = progressPercent();
            return percent >= 0 ? I18n.t("Occupé • ") + percent + " %" : I18n.t("Occupé");
        }
        if (isPaused()) {
            return I18n.t("En pause");
        }
        if ("standby".equals(state)) {
            return I18n.t("Libre");
        }
        if ("complete".equals(state)) {
            return I18n.t("Terminée");
        }
        if ("cancelled".equals(state)) {
            return I18n.t("Annulée");
        }
        if ("error".equals(state)) {
            return I18n.t("Erreur");
        }
        return state == null || state.isEmpty() ? "—" : state;
    }

    static String formatDuration(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) {
            return "—";
        }
        long totalMinutes = Math.round(seconds / 60.0);
        if (totalMinutes < 1) {
            return "< 1 min";
        }
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;
        if (hours <= 0) {
            return minutes + " min";
        }
        return hours + " h " + (minutes < 10 ? "0" : "") + minutes;
    }

    static String formatTemperature(double temperature) {
        if (Double.isNaN(temperature)) {
            return "—";
        }
        return Math.round(temperature) + " °C";
    }

    /** Durée précise H:MM:SS (ou MM:SS) : les secondes défilent. */
    static String formatDurationPrecise(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) {
            return "—";
        }
        long total = Math.round(seconds);
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long secs = total % 60;
        if (hours > 0) {
            return hours + ":" + pad2(minutes) + ":" + pad2(secs);
        }
        return minutes + ":" + pad2(secs);
    }

    private static String pad2(long value) {
        return value < 10 ? "0" + value : Long.toString(value);
    }

    /** Heure de fin estimée HH:mm, ou « — ». */
    String estimatedFinishClock(long nowMillis) {
        double remaining = remainingSecondsAt(nowMillis);
        if (remaining < 0) {
            return "—";
        }
        long finish = nowMillis + (long) (remaining * 1000.0);
        return new SimpleDateFormat("HH:mm", I18n.locale()).format(new Date(finish));
    }

    // ------------------------------------------------------------ Parsing

    /** Depuis le corps JSON complet de /printer/objects/query. */
    static PrinterStatus fromMoonrakerJson(String json) {
        PrinterStatus status = new PrinterStatus();
        Object root = MiniJson.parse(json);
        Map<String, Object> rootMap = asMap(root);
        Map<String, Object> result = asMap(rootMap == null ? null : rootMap.get("result"));
        Map<String, Object> objects = asMap(result == null ? null : result.get("status"));
        if (objects == null) {
            // Certaines réponses donnent directement les objets.
            objects = rootMap;
        }
        if (objects == null) {
            return status;
        }

        Map<String, Object> printStats = asMap(objects.get("print_stats"));
        if (printStats != null) {
            status.state = asString(printStats.get("state"), "");
            status.filename = asString(printStats.get("filename"), "");
            status.printDuration = asDouble(printStats.get("print_duration"), -1);
            status.totalDuration = asDouble(printStats.get("total_duration"), -1);
            Map<String, Object> info = asMap(printStats.get("info"));
            if (info != null) {
                status.currentLayer = asInt(info.get("current_layer"), -1);
                status.totalLayer = asInt(info.get("total_layer"), -1);
            }
        }

        Map<String, Object> sdcard = asMap(objects.get("virtual_sdcard"));
        if (sdcard != null) {
            status.fileProgress = asDouble(sdcard.get("progress"), -1);
        }
        // Progression de l'écran d'abord (display_status, alimentée
        // par M73) : c'est celle que l'imprimante affiche. Repli sur
        // la progression fichier si l'écran n'en donne pas (0 ou
        // absent, fichier sans M73).
        Map<String, Object> display = asMap(objects.get("display_status"));
        double displayProgress = display == null ? -1
                : asDouble(display.get("progress"), -1);
        status.progress = displayProgress > 0 ? displayProgress
                : status.fileProgress;
        if (status.progress > 1.0) {
            status.progress = 1.0;
        }
        if (status.fileProgress > 1.0) {
            status.fileProgress = 1.0;
        }
        // Restant M73 exposé directement ? Klipper ne l'expose pas
        // (display_status = progress + message), mais on accepte
        // tolérant tout champ plausible d'un fork, préféré ensuite.
        status.directRemainingSeconds = firstPositiveSeconds(
                display, printStats, sdcard);

        // Têtes : extruder, extruder1, extruder2, ... triées par numéro.
        List<String> extruderNames = new ArrayList<>();
        for (String key : objects.keySet()) {
            if (isExtruderName(key)) {
                extruderNames.add(key);
            }
        }
        sortExtruderNames(extruderNames);
        for (String name : extruderNames) {
            Map<String, Object> extruder = asMap(objects.get(name));
            Toolhead toolhead = new Toolhead();
            toolhead.name = name;
            if (extruder != null) {
                toolhead.temperature = asDouble(extruder.get("temperature"), Double.NaN);
                toolhead.target = asDouble(extruder.get("target"), Double.NaN);
            }
            status.toolheads.add(toolhead);
        }

        Map<String, Object> toolheadObj = asMap(objects.get("toolhead"));
        if (toolheadObj != null) {
            String active = asString(toolheadObj.get("extruder"), "");
            for (int i = 0; i < status.toolheads.size(); i++) {
                if (status.toolheads.get(i).name.equals(active)) {
                    status.activeToolhead = i;
                    break;
                }
            }
        }

        // Filament par tête déclaré sur l'imprimante (écran/RFID) :
        // print_task_config, tableaux par tête physique 0..3.
        Map<String, Object> taskConfig = asMap(objects.get("print_task_config"));
        if (taskConfig != null) {
            List<Object> exist = asList(taskConfig.get("filament_exist"));
            List<Object> types = asList(taskConfig.get("filament_type"));
            List<Object> subtypes = asList(taskConfig.get("filament_sub_type"));
            List<Object> vendors = asList(taskConfig.get("filament_vendor"));
            List<Object> colors = asList(taskConfig.get("filament_color_rgba"));
            List<Object> officials = asList(taskConfig.get("filament_official"));
            for (Toolhead tool : status.toolheads) {
                int index = extruderNumber(tool.name);
                if (index < 0 || index > 3) {
                    continue;
                }
                Boolean present = asBooleanAt(exist, index);
                if (present != null) {
                    tool.loadedKnown = true;
                    tool.loaded = present;
                }
                tool.material = ToolheadFilamentLogic.displayMaterial(
                        asStringAt(types, index));
                tool.subtype = ToolheadFilamentLogic.displayMaterial(
                        asStringAt(subtypes, index));
                tool.vendor = ToolheadFilamentLogic.displayMaterial(
                        asStringAt(vendors, index));
                tool.color = ToolheadFilamentLogic.colorFromRgba(
                        asStringAt(colors, index), !tool.material.isEmpty());
                Boolean official = asBooleanAt(officials, index);
                tool.official = official != null && official;
                if (!tool.material.isEmpty() || !tool.color.isEmpty()) {
                    tool.filamentSource = "printer";
                }
            }
        }

        Map<String, Object> bed = asMap(objects.get("heater_bed"));
        if (bed != null) {
            status.bedTemperature = asDouble(bed.get("temperature"), Double.NaN);
            status.bedTarget = asDouble(bed.get("target"), Double.NaN);
        }

        // Cavité/chambre : meilleur candidat capteur/chauffage au nom
        // évocateur. Ne pas s'arrêter au premier objet illisible :
        // via Tailscale, un candidat vide ne doit pas masquer cavity.
        int bestScore = -1;
        for (Map.Entry<String, Object> entry : objects.entrySet()) {
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            if (!(key.startsWith("temperature_sensor")
                    || key.startsWith("heater_generic")
                    || key.equals("cavity") || key.equals("chamber"))
                    || !isChamberName(key)) {
                continue;
            }
            Map<String, Object> sensor = asMap(entry.getValue());
            if (sensor == null) continue;
            double temp = asDouble(sensor.get("temperature"), Double.NaN);
            if (Double.isNaN(temp)) continue;
            int score = chamberScore(key);
            if (score > bestScore) {
                bestScore = score;
                status.chamberTemperature = temp;
                status.chamberTarget = asDouble(sensor.get("target"), Double.NaN);
                status.hasChamber = true;
            }
        }
        return status;
    }

    private static double firstPositiveSeconds(Map<String, Object>... maps) {
        String[] keys = {"remaining_time", "time_remaining", "remaining",
                "estimated_time_remaining", "print_time_left"};
        for (Map<String, Object> map : maps) {
            if (map == null) {
                continue;
            }
            for (String key : keys) {
                double value = asDouble(map.get(key), -1);
                if (value > 0) {
                    return value;
                }
            }
        }
        return -1;
    }

    /**
     * Complète matériau/couleur par tête depuis /multiace/api/state
     * (même source que l'onglet MultiACE). Cascade honnête, par tête :
     * 1. emplacement source explicite (toolheads[].ace/slot ou
     *    head_source) -> bobine de cet emplacement ;
     * 2. identité portée par toolheads[] elle-même, même sans source ;
     * 3. tête manuelle (head_ctx.manual_heads) ;
     * 4. mode multi : l'emplacement N alimente la tête N sur chaque
     *    unité (contrat multiACE) — candidat unique, sinon l'ACE
     *    actif, sinon le premier ACE connecté occupé à cet
     *    emplacement ; live_slots compte aussi comme candidat.
     * N'efface jamais l'info imprimante (print_task_config) quand
     * l'ACE ne sait pas ; une couleur ACE connue la remplace.
     */
    void mergeAceStateJson(String json) {
        try {
            AceStateParser.State ace = AceStateParser.parse(json);
            if (!ace.hasData()) {
                return;
            }
            for (int i = 0; i < toolheads.size() && i < 4; i++) {
                Toolhead tool = toolheads.get(i);
                AceStateParser.Toolhead head = ace.toolheadAt(i);
                String material = "";
                String color = "";
                boolean aceFed = false;
                boolean loaded = false;
                AceStateParser.Slot slot = null;
                if (head != null && head.sourceAce >= 0) {
                    aceFed = true;
                    loaded = true;
                    slot = AceStateParser.findSlot(
                            ace, head.sourceAce, head.sourceSlot);
                    if (slot == null) {
                        slot = liveSlotAt(ace, head.sourceAce,
                                head.sourceSlot);
                    }
                }
                if (slot != null && slot.isOccupied()) {
                    material = slot.material;
                    color = slot.color;
                }
                if (head != null) {
                    if (material.isEmpty()) {
                        material = head.material;
                    }
                    if (color.isEmpty()) {
                        color = head.color;
                    }
                    if (head.loadedKnown && head.loaded) {
                        loaded = true;
                    }
                }
                if (material.isEmpty() && color.isEmpty()
                        && i < ace.manualMaterial.length
                        && (!ace.manualMaterial[i].isEmpty()
                                || !ace.manualColor[i].isEmpty())) {
                    material = ace.manualMaterial[i];
                    color = ace.manualColor[i];
                    loaded = true;
                }
                boolean explicitlyUnloaded = head != null
                        && head.loadedKnown && !head.loaded
                        && head.sourceAce < 0;
                if (material.isEmpty() && color.isEmpty()
                        && !explicitlyUnloaded) {
                    AceStateParser.Slot mapped = mappedSlot(ace, i);
                    if (mapped != null) {
                        material = mapped.material;
                        color = mapped.color;
                        aceFed = true;
                        loaded = true;
                    }
                }
                if (aceFed) {
                    tool.aceFed = true;
                }
                if (loaded) {
                    tool.loadedKnown = true;
                    tool.loaded = true;
                }
                boolean applied = false;
                if (!material.isEmpty()) {
                    tool.material = material;
                    applied = true;
                }
                String normalized =
                        ToolheadFilamentLogic.normalizeColor(color);
                if (!normalized.isEmpty()) {
                    tool.color = normalized;
                    applied = true;
                }
                if (applied || aceFed) {
                    tool.filamentSource = "ace";
                }
            }
        } catch (Exception ignored) {
            // État ACE illisible : info imprimante seule, sans inventer.
        }
    }

    private static AceStateParser.Slot liveSlotAt(
            AceStateParser.State ace, int aceIndex, int slotIndex) {
        for (AceStateParser.Slot slot : ace.liveSlots) {
            if (slot.aceIndex == aceIndex && slot.slotIndex == slotIndex) {
                return slot;
            }
        }
        return null;
    }

    /**
     * Correspondance d'emplacement quand aucune source explicite :
     * mode multi (emplacement N -> tête N), ou mode inconnu avec un
     * seul candidat occupé à cet emplacement. Plusieurs candidats :
     * ACE actif d'abord, sinon plus petit indice d'ACE connecté.
     */
    private static AceStateParser.Slot mappedSlot(
            AceStateParser.State ace, int head) {
        java.util.List<AceStateParser.Slot> candidates =
                new java.util.ArrayList<>();
        for (AceStateParser.AceUnit unit : ace.aces) {
            if (unit.connectedKnown && !unit.connected) {
                continue;
            }
            for (AceStateParser.Slot slot : unit.slots) {
                if (slot.slotIndex == head && slot.isOccupied()
                        && (!slot.material.isEmpty()
                                || !slot.color.isEmpty())) {
                    candidates.add(slot);
                }
            }
        }
        for (AceStateParser.Slot slot : ace.liveSlots) {
            if (slot.slotIndex != head) {
                continue;
            }
            boolean seen = false;
            for (AceStateParser.Slot existing : candidates) {
                if (existing.aceIndex == slot.aceIndex) {
                    seen = true;
                }
            }
            if (!seen) {
                candidates.add(slot);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        boolean multi = "multi".equals(ace.mode);
        if (!multi && candidates.size() > 1) {
            return null;
        }
        for (AceStateParser.Slot slot : candidates) {
            if (slot.aceIndex == ace.activeAceIndex) {
                return slot;
            }
        }
        AceStateParser.Slot best = candidates.get(0);
        for (AceStateParser.Slot slot : candidates) {
            if (slot.aceIndex < best.aceIndex) {
                best = slot;
            }
        }
        return best;
    }

    /**
     * Repli déclaration locale (par profil) : seulement là où ni
     * l'imprimante ni un ACE ne rapportent couleur/matériau.
     * Marquée "declared" : jamais présentée comme lue.
     */
    void applyDeclaredFull(String[] colors, String[] materials,
                           String[] brands, String[] subtypes, int[] grams) {
        applyDeclaredFilaments(colors, materials);
        for (int i = 0; i < toolheads.size() && i < 4; i++) {
            Toolhead tool = toolheads.get(i);
            if (tool.aceFed) continue;
            if (tool.vendor.isEmpty() && brands != null
                    && !brands[i].isEmpty()) tool.vendor = brands[i];
            if (tool.subtype.isEmpty() && subtypes != null
                    && !subtypes[i].isEmpty()) tool.subtype = subtypes[i];
            if (grams != null && grams[i] >= 0) {
                tool.declaredGrams = grams[i];
            }
        }
    }

    void applyDeclaredFilaments(String[] colors, String[] materials) {
        for (int i = 0; i < toolheads.size() && i < 4; i++) {
            Toolhead tool = toolheads.get(i);
            if (tool.aceFed) {
                continue;
            }
            boolean used = false;
            if (tool.color.isEmpty() && colors != null
                    && !colors[i].isEmpty()) {
                tool.color = colors[i];
                used = true;
            }
            if (tool.material.isEmpty() && materials != null
                    && !materials[i].isEmpty()) {
                tool.material = materials[i];
                used = true;
            }
            if (used && tool.filamentSource.isEmpty()) {
                tool.filamentSource = "declared";
            }
        }
    }

    private static String asStringAt(List<Object> list, int index) {
        if (list == null || index < 0 || index >= list.size()) {
            return "";
        }
        Object value = list.get(index);
        return value instanceof String ? (String) value : "";
    }

    private static Boolean asBooleanAt(List<Object> list, int index) {
        if (list == null || index < 0 || index >= list.size()) {
            return null;
        }
        Object value = list.get(index);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        return null;
    }

    /** Nom d'objet capteur évoquant la cavité/chambre ? */
    static boolean isChamberName(String lowerCaseName) {
        return lowerCaseName.contains("chamber")
                || lowerCaseName.contains("chambre")
                || lowerCaseName.contains("cavity")
                || lowerCaseName.contains("cavite")
                || lowerCaseName.contains("enclosure")
                || lowerCaseName.contains("ambient")
                || lowerCaseName.contains("case")
                || lowerCaseName.contains("box")
                || lowerCaseName.contains("interior")
                || lowerCaseName.contains("inside")
                || lowerCaseName.contains("room")
                || lowerCaseName.endsWith(" air")
                || lowerCaseName.contains("_air")
                || lowerCaseName.contains("warehouse");
    }

    private static int chamberScore(String key) {
        if (key.equals("temperature_sensor cavity")) return 100;
        if (key.contains("cavity") || key.contains("cavite")) return 90;
        if (key.contains("chamber") || key.contains("chambre")) return 80;
        if (key.contains("enclosure")) return 70;
        if (key.contains("ambient") || key.contains("room")) return 60;
        return 50;
    }

    static boolean isExtruderName(String name) {
        if ("extruder".equals(name)) {
            return true;
        }
        if (name == null || !name.startsWith("extruder") || name.length() == 8) {
            return false;
        }
        for (int i = 8; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static void sortExtruderNames(List<String> names) {
        // Tri par numéro (extruder = 0), insertion simple, liste minuscule.
        for (int i = 1; i < names.size(); i++) {
            String current = names.get(i);
            int j = i - 1;
            while (j >= 0 && extruderNumber(names.get(j)) > extruderNumber(current)) {
                names.set(j + 1, names.get(j));
                j--;
            }
            names.set(j + 1, current);
        }
    }

    private static int extruderNumber(String name) {
        if ("extruder".equals(name)) {
            return 0;
        }
        try {
            return Integer.parseInt(name.substring(8));
        } catch (Exception e) {
            return 99;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asList(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }

    static String asString(Object value, String fallback) {
        return value instanceof String ? (String) value : fallback;
    }

    static double asDouble(Object value, double fallback) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble((String) value);
            } catch (Exception ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    static int asInt(Object value, int fallback) {
        double number = asDouble(value, Double.NaN);
        return Double.isNaN(number) ? fallback : (int) Math.round(number);
    }

    private static String asColorString(Object value) {
        if (value instanceof String) {
            String color = ((String) value).trim();
            return color.startsWith("#") ? color : "";
        }
        if (value instanceof Number) {
            long rgb = ((Number) value).longValue() & 0xFFFFFFL;
            return String.format(Locale.ROOT, "#%06X", rgb);
        }
        return "";
    }
}
