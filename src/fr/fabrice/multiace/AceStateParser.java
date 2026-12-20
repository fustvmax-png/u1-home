package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;

/**
 * Parsing tolérant de GET /multiace/api/state (multiACE / multiACE+)
 * et génération des commandes de chargement/déchargement.
 *
 * Syntaxe documentée (ENGINE_API.md du projet multiACE, contrat
 * stable) : tous les indices machine sont 0-based sur le fil
 * (HEAD=, ACE=, SLOT= dans 0..3), display_index_base ne change que
 * l'affichage humain. Commandes :
 *   ACE_LOAD_HEAD HEAD=n ACE=n SLOT=n
 *   ACE_UNLOAD_HEAD HEAD=n
 * envoyées via POST /printer/gcode/script?script=...
 *
 * Sans dépendance Android : testé hors ligne. Aucun champ absent ou
 * malformé ne plante le parsing ; il donne une valeur neutre
 * (chaîne vide / -1 / NaN) affichée « — » ou omise, jamais un faux
 * chiffre.
 */
final class AceStateParser {

    private AceStateParser() {
    }

    // ------------------------------------------------------------- Modèle


    /**
     * Tri visuel par couleur : neutres (blanc -> gris -> noir),
     * puis arc-en-ciel par teinte, inconnues en dernier. A couleur
     * egale : matiere, marque, type, puis ACE/emplacement.
     */
    static int compareSlotsByColor(Slot a, Slot b) {
        double[] ca = colorSortKey(a == null ? "" : a.color);
        double[] cb = colorSortKey(b == null ? "" : b.color);
        for (int i = 0; i < ca.length; i++) {
            int c = Double.compare(ca[i], cb[i]);
            if (c != 0) return c;
        }
        int c = safe(a == null ? "" : a.material)
                .compareToIgnoreCase(safe(b == null ? "" : b.material));
        if (c != 0) return c;
        c = safe(a == null ? "" : a.brand)
                .compareToIgnoreCase(safe(b == null ? "" : b.brand));
        if (c != 0) return c;
        c = safe(a == null ? "" : a.subtype)
                .compareToIgnoreCase(safe(b == null ? "" : b.subtype));
        if (c != 0) return c;
        c = Integer.compare(a == null ? -1 : a.aceIndex,
                b == null ? -1 : b.aceIndex);
        return c != 0 ? c : Integer.compare(
                a == null ? -1 : a.slotIndex,
                b == null ? -1 : b.slotIndex);
    }

    static void sortSlotsByColor(List<Slot> slots) {
        if (slots == null) return;
        Collections.sort(slots, new Comparator<Slot>() {
            @Override public int compare(Slot a, Slot b) {
                return compareSlotsByColor(a, b);
            }
        });
    }

    private static String safe(String text) {
        return text == null ? "" : text;
    }

    /** {groupe, teinte, -saturation, -valeur} ; inconnu groupe 2. */
    private static double[] colorSortKey(String color) {
        int[] rgb = parseRgb(color);
        if (rgb == null) {
            return new double[] {2, 0, 0, 0};
        }
        double r = rgb[0] / 255.0;
        double g = rgb[1] / 255.0;
        double b = rgb[2] / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double delta = max - min;
        double saturation = max == 0 ? 0 : delta / max;
        if (saturation < 0.12) {
            // Neutres : blanc, argent, gris, noir.
            return new double[] {0, 0, 0, -max};
        }
        double hue;
        if (delta == 0) {
            hue = 0;
        } else if (max == r) {
            hue = 60 * (((g - b) / delta) % 6);
        } else if (max == g) {
            hue = 60 * (((b - r) / delta) + 2);
        } else {
            hue = 60 * (((r - g) / delta) + 4);
        }
        if (hue < 0) hue += 360;
        return new double[] {1, hue, -saturation, -max};
    }

    private static int[] parseRgb(String color) {
        if (color == null) return null;
        String text = color.trim();
        if (text.startsWith("#")) text = text.substring(1);
        if (text.length() == 8) text = text.substring(0, 6);
        if (text.length() != 6) return null;
        try {
            int value = Integer.parseInt(text, 16);
            return new int[] {(value >> 16) & 255,
                    (value >> 8) & 255, value & 255};
        } catch (Exception ignored) {
            return null;
        }
    }

    static final class Dryer {
        boolean known;                 // un objet dryer était présent
        boolean activeKnown;
        boolean active;
        String state = "";             // running, idle, ...
        double temperature = Double.NaN;
        double target = Double.NaN;
        double remainingSeconds = -1;
    }

    static final class Slot {
        int aceIndex = -1;             // 0-based, sur le fil
        int slotIndex = -1;            // 0-based, sur le fil
        String state = "";             // empty, ready, loaded, ...
        String material = "";
        String color = "";             // "#RRGGBB" normalisé, ou ""
        String brand = "";
        String subtype = "";
        String sku = "";
        String source = "";            // rfid, override, derived, ...
        String spoolId = "";           // bobine liée (spool_binding), "" si aucune
        String location = "";          // stock, feeder, etc. si connu
        double remainingPercent = Double.NaN; // 0..100, NaN inconnu
        double remainingGrams = Double.NaN;   // grammes, NaN inconnu

        boolean isEmpty() {
            String s = state.toLowerCase(Locale.ROOT);
            return "empty".equals(s) || "none".equals(s)
                    || "no_filament".equals(s) || "absent".equals(s)
                    || "missing".equals(s);
        }

        /** Bobine utilisable : pas vide et (état prêt ou matériau connu). */
        boolean isOccupied() {
            if (isEmpty()) {
                return false;
            }
            String s = state.toLowerCase(Locale.ROOT);
            return !material.isEmpty() || "ready".equals(s)
                    || "loaded".equals(s) || "present".equals(s)
                    || "available".equals(s) || "ok".equals(s);
        }
    }

    static final class AceUnit {
        int index = -1;                // 0-based
        boolean connectedKnown;
        boolean connected = true;
        String name = "";
        String protocol = "";
        double humidity = Double.NaN;  // % (ACE 2 surtout)
        double temperature = Double.NaN;
        final Dryer dryer = new Dryer();
        final List<Slot> slots = new ArrayList<>();
    }

    static final class Toolhead {
        int index = -1;                // 0-based ; affiché T(index+1)
        String material = "";
        String color = "";
        String brand = "";
        String state = "";
        String source = "";            // rfid/override/derived si chaîne
        int sourceAce = -1;            // 0-based, -1 inconnu
        int sourceSlot = -1;           // 0-based, -1 inconnu
        boolean loadedKnown;
        boolean loaded;

        boolean hasFilament() {
            if (loadedKnown) {
                return loaded;
            }
            return sourceAce >= 0 || !material.isEmpty();
        }
    }

    static final class State {
        boolean parseOk;
        final List<AceUnit> aces = new ArrayList<>();
        final List<Toolhead> toolheads = new ArrayList<>();
        /** Décalage d'affichage humain (0 ou 1), défaut 1 comme l'UI web. */
        int displayIndexBase = 1;
        boolean displayIndexBaseKnown;
        String mode = "";              // multi, head, normal, ou ""
        boolean swapKnown;
        boolean swapInProgress;
        String swapPhase = "";
        int activeAceIndex = -1;
        /** Mode head : head_ace[tête] = ACE câblé, -1 inconnu. */
        final int[] headAce = {-1, -1, -1, -1};
        boolean headAceKnown;
        /** Têtes manuelles (head_ctx.manual_heads) : identité par tête. */
        final String[] manualMaterial = {"", "", "", ""};
        final String[] manualColor = {"", "", "", ""};
        /** live_slots (livedata) : identités physiques par emplacement. */
        final List<Slot> liveSlots = new ArrayList<>();

        boolean hasData() {
            return parseOk && (!aces.isEmpty() || !toolheads.isEmpty()
                    || !liveSlots.isEmpty());
        }

        /** Numéro humain d'un indice 0-based (ACE/emplacement). */
        int displayIndex(int zeroBased) {
            return zeroBased + displayIndexBase;
        }

        Toolhead toolheadAt(int index) {
            for (Toolhead head : toolheads) {
                if (head.index == index) {
                    return head;
                }
            }
            return null;
        }

        /** Tête alimentée par cet emplacement, ou -1. */
        int headFedBy(int aceIndex, int slotIndex) {
            for (Toolhead head : toolheads) {
                if (head.sourceAce == aceIndex && head.sourceSlot == slotIndex) {
                    return head.index;
                }
            }
            return -1;
        }

        String signature() {
            StringBuilder sb = new StringBuilder();
            sb.append(parseOk).append('|').append(mode).append('|')
                    .append(displayIndexBase).append('|')
                    .append(swapInProgress).append('|').append(swapPhase)
                    .append('|').append(activeAceIndex);
            for (AceUnit ace : aces) {
                sb.append("|A").append(ace.index).append(',').append(ace.connected)
                        .append(',').append(ace.name).append(',').append(ace.protocol)
                        .append(',').append(Math.round(ace.humidity))
                        .append(',').append(Math.round(ace.temperature))
                        .append(',').append(ace.dryer.active)
                        .append(',').append(ace.dryer.state)
                        .append(',').append(Math.round(ace.dryer.temperature))
                        .append(',').append(Math.round(ace.dryer.target))
                        .append(',').append(Math.round(ace.dryer.remainingSeconds / 30.0));
                for (Slot slot : ace.slots) {
                    sb.append("|S").append(slot.slotIndex).append(',')
                            .append(slot.state).append(',').append(slot.material)
                            .append(',').append(slot.color).append(',')
                            .append(slot.brand).append(',').append(slot.subtype)
                            .append(',').append(slot.sku).append(',')
                            .append(slot.source).append(',')
                            .append(Math.round(slot.remainingPercent))
                            .append(',')
                            .append(Math.round(slot.remainingGrams))
                            .append(',').append(slot.spoolId);
                }
            }
            for (Toolhead head : toolheads) {
                sb.append("|H").append(head.index).append(',')
                        .append(head.material).append(',').append(head.color)
                        .append(',').append(head.brand).append(',')
                        .append(head.state).append(',').append(head.sourceAce)
                        .append(',').append(head.sourceSlot).append(',')
                        .append(head.loadedKnown).append(',').append(head.loaded);
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------ Parsing

    /** Ne lève jamais : JSON illisible -> State vide, parseOk=false. */
    static State parse(String json) {
        State state = new State();
        Map<String, Object> root;
        try {
            root = asMap(MiniJson.parse(json));
        } catch (Exception e) {
            return state;
        }
        if (root == null) {
            return state;
        }
        root = unwrap(root);
        state.parseOk = true;

        state.mode = firstString(root, "mode", "routing_mode", "ace_mode");
        Map<String, Object> headCtx = asMap(root.get("head_ctx"));
        if (state.mode.isEmpty() && headCtx != null) {
            state.mode = firstString(headCtx, "mode");
        }
        state.mode = state.mode.toLowerCase(Locale.ROOT);

        int base = firstInt(root, -1, "display_index_base", "index_base",
                "display_base");
        if (base < 0) {
            Map<String, Object> config = asMap(root.get("config"));
            if (config != null) {
                base = firstInt(config, -1, "display_index_base");
            }
        }
        if (base == 0 || base == 1) {
            state.displayIndexBase = base;
            state.displayIndexBaseKnown = true;
        }

        Object swap = root.get("swap_in_progress");
        if (swap instanceof Boolean) {
            state.swapKnown = true;
            state.swapInProgress = (Boolean) swap;
        }
        Map<String, Object> swapMap = asMap(root.get("swap"));
        if (swapMap != null) {
            Boolean inProgress = asBoolean(firstPresent(swapMap,
                    "in_progress", "active", "running"));
            if (inProgress != null) {
                state.swapKnown = true;
                state.swapInProgress = inProgress;
            }
            state.swapPhase = firstString(swapMap, "phase", "state");
        }
        if (state.swapPhase.isEmpty()) {
            state.swapPhase = firstString(root, "swap_phase");
        }
        if (!state.swapPhase.isEmpty()
                && !"idle".equalsIgnoreCase(state.swapPhase)
                && !"done".equalsIgnoreCase(state.swapPhase)) {
            state.swapKnown = true;
            state.swapInProgress = true;
        }

        state.activeAceIndex = firstInt(root, -1, "active_ace", "current_ace",
                "active_device", "selected_ace", "active_ace_index");

        parseHeadAce(state, root);
        if (!state.headAceKnown && headCtx != null) {
            parseHeadAce(state, headCtx);
        }
        parseManualHeads(state, root);
        if (headCtx != null) {
            parseManualHeads(state, headCtx);
        }
        parseLiveSlots(state, root);

        List<Object> aces = firstList(root, "aces", "units", "mmus", "mmu");
        if (aces != null) {
            for (int i = 0; i < aces.size(); i++) {
                Map<String, Object> aceMap = asMap(aces.get(i));
                if (aceMap != null) {
                    state.aces.add(parseAce(aceMap, i));
                }
            }
        }

        List<Object> heads = firstList(root, "toolheads", "tool_heads", "heads");
        if (heads != null) {
            for (int i = 0; i < heads.size(); i++) {
                Map<String, Object> headMap = asMap(heads.get(i));
                if (headMap != null) {
                    state.toolheads.add(parseToolhead(headMap, i));
                }
            }
        }
        // Ordre d'affichage garanti comme la page web : ACE 1 puis
        // ACE 2, emplacements S1..S4 de gauche à droite, quel que
        // soit l'ordre des tableaux JSON reçus.
        Collections.sort(state.aces, new Comparator<AceUnit>() {
            @Override public int compare(AceUnit a, AceUnit b) {
                return Integer.compare(a.index, b.index);
            }
        });
        for (AceUnit ace : state.aces) {
            Collections.sort(ace.slots, new Comparator<Slot>() {
                @Override public int compare(Slot a, Slot b) {
                    return Integer.compare(a.slotIndex, b.slotIndex);
                }
            });
        }
        resolveSpoolBindings(state, root);
        mergeHeadSource(state, root);
        // Complète matériau/couleur des têtes depuis l'emplacement source.
        for (Toolhead head : state.toolheads) {
            Slot slot = findSlot(state, head.sourceAce, head.sourceSlot);
            if (slot != null) {
                if (head.material.isEmpty()) {
                    head.material = slot.material;
                }
                if (head.color.isEmpty()) {
                    head.color = slot.color;
                }
                if (head.brand.isEmpty()) {
                    head.brand = slot.brand;
                }
            }
        }
        return state;
    }

    /**
     * Quantité et liaison bobine, forme réelle de /multiace/api/state
     * (source decay71/multiACE) : "spool_binding":{"ace_slot":"id"} et
     * "spools":{"id":{...,"weight_g":942.0}}. Le pourcentage suit la
     * jauge de la page web : grammes/10, borné à 100 (bobine 1 kg).
     * L'identité déjà résolue par le serveur (override > RFID > bobine)
     * n'est jamais écrasée ; on ne comble que les champs vides.
     */
    private static void resolveSpoolBindings(State state,
                                             Map<String, Object> root) {
        Map<String, Object> binding = asMap(root.get("spool_binding"));
        Map<String, Object> spools = asMap(root.get("spools"));
        if (binding == null || spools == null) {
            return;
        }
        for (AceUnit ace : state.aces) {
            for (Slot slot : ace.slots) {
                Object id = binding.get(slot.aceIndex + "_"
                        + slot.slotIndex);
                if (id == null) {
                    continue;
                }
                String sid = String.valueOf(id).trim();
                if (sid.endsWith(".0")) {
                    sid = sid.substring(0, sid.length() - 2);
                }
                Map<String, Object> spool = asMap(spools.get(sid));
                if (spool == null || sid.isEmpty()) {
                    continue;
                }
                slot.spoolId = sid;
                double grams = firstDouble(spool, Double.NaN,
                        "weight_g", "remaining_weight", "remaining_g");
                if (!Double.isNaN(grams) && grams >= 0
                        && Double.isNaN(slot.remainingGrams)) {
                    slot.remainingGrams = grams;
                }
                if (Double.isNaN(slot.remainingPercent)
                        && !Double.isNaN(slot.remainingGrams)) {
                    slot.remainingPercent = Math.min(100.0,
                            Math.round(slot.remainingGrams / 10.0));
                }
                if (slot.material.isEmpty()) {
                    slot.material = firstString(spool, "material", "type");
                }
                if (slot.brand.isEmpty()) {
                    slot.brand = firstString(spool, "vendor", "brand");
                }
                if (slot.subtype.isEmpty()) {
                    slot.subtype = firstString(spool, "subtype");
                }
                if (slot.color.isEmpty()) {
                    slot.color = normalizeColor(
                            firstString(spool, "color"));
                }
            }
        }
    }

    private static Map<String, Object> unwrap(Map<String, Object> root) {
        // Formes enveloppées tolérées : {result:{...}}, {state:{...}},
        // {data:{...}} quand la racine ne porte pas directement les ACE.
        if (root.containsKey("aces") || root.containsKey("toolheads")
                || root.containsKey("units") || root.containsKey("head_source")
                || root.containsKey("live_slots")) {
            return root;
        }
        String[] wrappers = {"result", "state", "data"};
        for (String key : wrappers) {
            Map<String, Object> inner = asMap(root.get(key));
            if (inner != null && (inner.containsKey("aces")
                    || inner.containsKey("toolheads")
                    || inner.containsKey("units")
                    || inner.containsKey("head_source")
                    || inner.containsKey("live_slots"))) {
                return inner;
            }
        }
        return root;
    }

    private static AceUnit parseAce(Map<String, Object> map, int position) {
        AceUnit ace = new AceUnit();
        ace.index = firstInt(map, position, "idx", "index", "ace", "id", "place");
        Boolean connected = asBoolean(firstPresent(map,
                "connected", "unit_present", "present", "online", "is_connected"));
        if (connected != null) {
            ace.connectedKnown = true;
            ace.connected = connected;
        }
        ace.name = firstString(map, "unit_name", "name", "label");
        ace.protocol = firstString(map, "protocol", "kind", "type", "model");
        ace.humidity = firstDouble(map, Double.NaN,
                "humidity", "humidity_percent", "rh", "humidity_pct");
        ace.temperature = firstDouble(map, Double.NaN,
                "temp", "temperature", "temperature_c", "temp_c");
        parseDryer(ace.dryer, map.get("dryer"));
        if (!ace.dryer.known) {
            // Variantes plates : dryer_active / drying / dryer_temp...
            Boolean drying = asBoolean(firstPresent(map,
                    "dryer_active", "drying", "dryer_running", "is_drying"));
            double dryerTemp = firstDouble(map, Double.NaN,
                    "dryer_temp", "dryer_temperature");
            double dryerTarget = firstDouble(map, Double.NaN,
                    "dryer_target", "dryer_target_temp");
            if (drying != null || !Double.isNaN(dryerTemp)
                    || !Double.isNaN(dryerTarget)) {
                ace.dryer.known = true;
                if (drying != null) {
                    ace.dryer.activeKnown = true;
                    ace.dryer.active = drying;
                }
                ace.dryer.temperature = dryerTemp;
                ace.dryer.target = dryerTarget;
            }
        }

        List<Object> slots = firstList(map, "slots", "lanes", "channels");
        if (slots != null) {
            for (int i = 0; i < slots.size(); i++) {
                Map<String, Object> slotMap = asMap(slots.get(i));
                if (slotMap != null) {
                    ace.slots.add(parseSlot(slotMap, ace.index, i));
                }
            }
        }
        return ace;
    }

    private static void parseDryer(Dryer dryer, Object value) {
        if (value instanceof Boolean) {
            dryer.known = true;
            dryer.activeKnown = true;
            dryer.active = (Boolean) value;
            return;
        }
        if (value instanceof String) {
            dryer.known = true;
            dryer.state = (String) value;
            dryer.activeKnown = true;
            dryer.active = isActiveState(dryer.state);
            return;
        }
        Map<String, Object> map = asMap(value);
        if (map == null) {
            return;
        }
        dryer.known = true;
        dryer.state = firstString(map, "state", "status", "mode");
        Boolean active = asBoolean(firstPresent(map,
                "active", "running", "on", "is_drying", "drying", "enabled"));
        if (active != null) {
            dryer.activeKnown = true;
            dryer.active = active;
        } else if (!dryer.state.isEmpty()) {
            dryer.activeKnown = true;
            dryer.active = isActiveState(dryer.state);
        }
        dryer.temperature = firstDouble(map, Double.NaN,
                "temp", "temperature", "current_temp", "current_temperature");
        dryer.target = firstDouble(map, Double.NaN,
                "target", "target_temp", "target_temperature", "set_temp",
                "setpoint");
        dryer.remainingSeconds = firstDouble(map, -1,
                "remaining", "remaining_time", "time_remaining",
                "remaining_seconds", "time_left");
        if (dryer.remainingSeconds < 0) {
            double minutes = firstDouble(map, -1,
                    "remaining_minutes", "time_remaining_min");
            if (minutes >= 0) {
                dryer.remainingSeconds = minutes * 60.0;
            }
        }
    }

    private static boolean isActiveState(String state) {
        String s = state.toLowerCase(Locale.ROOT);
        return "running".equals(s) || "active".equals(s) || "drying".equals(s)
                || "on".equals(s) || "heating".equals(s);
    }

    /**
     * Identité d'un emplacement. La page web mUlt1ACE+ fait foi :
     * quand l'utilisateur y change la bobine liée ou l'étiquette
     * (override), l'identité effective est dans l'objet niché
     * spool/override/identity, alors que les champs de premier
     * niveau peuvent garder l'ancienne identité RFID. Priorité
     * croissante : filament niché (brut) < premier niveau <
     * identity < bobine liée (spool) < override/étiquette manuelle.
     * Un champ absent dans un niveau ne masque jamais le niveau
     * inférieur. Quantité (% et grammes, affichée par la page web)
     * lue aux mêmes niveaux.
     */
    private static Slot parseSlot(Map<String, Object> map, int aceIndex,
                                  int position) {
        Slot slot = new Slot();
        slot.aceIndex = aceIndex;
        slot.slotIndex = firstInt(map, position, "idx", "index", "slot", "id");
        slot.state = firstString(map, "state", "status");
        applyIdentity(slot, asMap(map.get("filament")));
        applyIdentity(slot, map);
        applyIdentity(slot, asMap(map.get("identity")));
        applyIdentity(slot, asMap(firstPresent(map,
                "spool", "bound_spool", "assigned_spool", "spool_binding",
                "linked_spool")));
        applyIdentity(slot, asMap(firstPresent(map,
                "override", "label", "manual_label", "user_label")));
        if (slot.isEmpty()) {
            // Un emplacement vide n'affiche aucune quantité, même si
            // une ancienne bobine liée traîne dans l'état.
            slot.remainingPercent = Double.NaN;
            slot.remainingGrams = Double.NaN;
        }
        return slot;
    }

    /** Applique les champs d'identité présents dans un niveau. */
    private static void applyIdentity(Slot slot, Map<String, Object> map) {
        if (map == null) {
            return;
        }
        String material = firstString(map, "material", "type",
                "material_type", "filament_type");
        if (!material.isEmpty()) {
            slot.material = material;
        }
        String brand = firstString(map, "brand", "manufacturer", "vendor");
        if (!brand.isEmpty()) {
            slot.brand = brand;
        }
        String subtype = firstString(map, "subtype", "sub_type", "variant");
        if (!subtype.isEmpty()) {
            slot.subtype = subtype;
        }
        String sku = firstString(map, "sku", "spool_id", "id");
        if (!sku.isEmpty() && map.containsKey("sku")) {
            slot.sku = sku;
        }
        String source = firstString(map, "source", "identity_source");
        if (!source.isEmpty()) {
            slot.source = source;
        }
        String color = normalizeColor(firstPresent(map,
                "color", "colour", "color_hex"));
        if (!color.isEmpty()) {
            slot.color = color;
        }
        applyQuantity(slot, map);
        // Quantité parfois nichée : remaining{percent,grams},
        // weight{remaining_g,...}, quantity{...}.
        applyQuantity(slot, asMap(firstPresent(map,
                "remaining", "weight", "quantity", "amount")));
    }

    private static void applyQuantity(Slot slot, Map<String, Object> map) {
        if (map == null) {
            return;
        }
        double grams = firstDouble(map, Double.NaN,
                "remaining_g", "remaining_grams", "remaining_weight_g",
                "grams_remaining", "weight_g", "current_weight_g",
                "spool_weight_g", "remaining_weight", "grams", "weight");
        if (!Double.isNaN(grams) && grams >= 0) {
            slot.remainingGrams = grams;
        }
        double percent = firstDouble(map, Double.NaN,
                "remaining_percent", "remaining_pct", "percent_remaining",
                "fill_percent", "level_percent", "remaining_percentage",
                "percent", "percentage", "fill_level");
        if (Double.isNaN(percent)) {
            double fraction = firstDouble(map, Double.NaN,
                    "remaining_fraction", "fraction_remaining", "fraction");
            if (!Double.isNaN(fraction)) {
                percent = fraction * 100.0;
            }
        } else if (percent > 0 && percent <= 1.0) {
            percent = percent * 100.0; // forme 0..1
        }
        if (!Double.isNaN(percent) && percent >= 0) {
            slot.remainingPercent = Math.min(100.0, percent);
        }
        // Pourcentage déduit si seuls restant et total sont fournis.
        if (Double.isNaN(slot.remainingPercent)
                && !Double.isNaN(slot.remainingGrams)) {
            double total = firstDouble(map, Double.NaN,
                    "initial_g", "total_g", "capacity_g", "full_weight_g",
                    "initial_weight_g", "nominal_g");
            if (!Double.isNaN(total) && total > 0) {
                slot.remainingPercent = Math.min(100.0,
                        slot.remainingGrams / total * 100.0);
            }
        }
    }

    private static Toolhead parseToolhead(Map<String, Object> map, int position) {
        Toolhead head = new Toolhead();
        head.index = firstInt(map, position, "idx", "index", "head", "id");
        head.material = firstString(map, "material", "type", "material_type",
                "filament_type");
        head.brand = firstString(map, "brand", "manufacturer", "vendor");
        head.state = firstString(map, "state", "status");
        head.color = normalizeColor(firstPresent(map, "color", "colour",
                "color_hex"));
        head.sourceAce = firstInt(map, -1, "ace", "ace_index", "source_ace",
                "ace_idx", "source_ace_idx", "loaded_ace", "feeding_ace");
        head.sourceSlot = firstInt(map, -1, "slot", "slot_index", "source_slot",
                "slot_idx", "source_slot_idx", "loaded_slot", "feeding_slot");
        Object source = firstPresent(map, "source", "loaded_from", "from",
                "origin", "feeding", "fed_by");
        if (source instanceof String) {
            head.source = (String) source;
        } else {
            Map<String, Object> sourceMap = asMap(source);
            if (sourceMap != null) {
                if (head.sourceAce < 0) {
                    head.sourceAce = firstInt(sourceMap, -1, "ace", "ace_index",
                            "ace_idx");
                }
                if (head.sourceSlot < 0) {
                    head.sourceSlot = firstInt(sourceMap, -1, "slot",
                            "slot_index", "slot_idx");
                }
                head.source = firstString(sourceMap, "kind", "type", "source");
            }
        }
        Boolean loaded = asBoolean(firstPresent(map,
                "loaded", "has_filament", "is_loaded", "present"));
        if (loaded != null) {
            head.loadedKnown = true;
            head.loaded = loaded;
        } else if (!head.state.isEmpty()) {
            String s = head.state.toLowerCase(Locale.ROOT);
            if ("loaded".equals(s) || "ready".equals(s)) {
                head.loadedKnown = true;
                head.loaded = true;
            } else if ("empty".equals(s) || "unloaded".equals(s)
                    || "none".equals(s)) {
                head.loadedKnown = true;
                head.loaded = false;
            }
        }
        return head;
    }

    /** head_source[h] = {ace, slot} | [ace, slot] | "ace_slot" | null. */
    private static void mergeHeadSource(State state, Map<String, Object> root) {
        List<Object> headSource = asList(root.get("head_source"));
        if (headSource == null) {
            Map<String, Object> headCtx = asMap(root.get("head_ctx"));
            if (headCtx != null) {
                headSource = asList(headCtx.get("head_source"));
            }
        }
        if (headSource == null) {
            return;
        }
        for (int i = 0; i < headSource.size(); i++) {
            Object entry = headSource.get(i);
            Toolhead head = state.toolheadAt(i);
            if (head == null) {
                head = new Toolhead();
                head.index = i;
                state.toolheads.add(head);
            }
            int ace = -1;
            int slot = -1;
            Map<String, Object> source = asMap(entry);
            List<Object> pair = asList(entry);
            if (source != null) {
                ace = firstInt(source, -1, "ace", "ace_index", "ace_idx");
                slot = firstInt(source, -1, "slot", "slot_index", "slot_idx");
            } else if (pair != null && pair.size() >= 2) {
                ace = asInt(pair.get(0), -1);
                slot = asInt(pair.get(1), -1);
            } else if (entry instanceof String) {
                String[] parts = ((String) entry).trim().split("[_:\\-/ ]+");
                if (parts.length >= 2) {
                    ace = asInt(parts[0], -1);
                    slot = asInt(parts[1], -1);
                }
            }
            if (ace < 0) {
                if (entry == null && !head.loadedKnown
                        && head.sourceAce < 0) {
                    head.loadedKnown = true;
                    head.loaded = false;
                }
                continue;
            }
            if (head.sourceAce < 0) {
                head.sourceAce = ace;
            }
            if (slot >= 0 && head.sourceSlot < 0) {
                head.sourceSlot = slot;
            }
            head.loadedKnown = true;
            head.loaded = true;
        }
    }

    /** manual_heads : [{head, material, color}] (têtes nourries à la main). */
    private static void parseManualHeads(State state,
                                         Map<String, Object> map) {
        List<Object> manual = asList(map.get("manual_heads"));
        if (manual == null) {
            return;
        }
        for (int i = 0; i < manual.size(); i++) {
            Map<String, Object> entry = asMap(manual.get(i));
            if (entry == null) {
                continue;
            }
            int head = firstInt(entry, i, "head", "index", "idx", "id");
            if (head < 0 || head > 3) {
                continue;
            }
            String material = firstString(entry, "material", "type",
                    "filament_type");
            String color = normalizeColor(firstPresent(entry, "color",
                    "colour", "color_hex"));
            if (!material.isEmpty()) {
                state.manualMaterial[head] = material;
            }
            if (!color.isEmpty()) {
                state.manualColor[head] = color;
            }
        }
    }

    /** live_slots : [{ace, slot, material, color}] (identité physique). */
    private static void parseLiveSlots(State state,
                                       Map<String, Object> root) {
        List<Object> live = asList(root.get("live_slots"));
        if (live == null) {
            return;
        }
        for (int i = 0; i < live.size(); i++) {
            Map<String, Object> entry = asMap(live.get(i));
            if (entry == null) {
                continue;
            }
            Slot slot = new Slot();
            slot.aceIndex = firstInt(entry, -1, "ace", "ace_index", "ace_idx");
            slot.slotIndex = firstInt(entry, -1, "slot", "slot_index",
                    "slot_idx");
            slot.material = firstString(entry, "material", "type",
                    "filament_type");
            slot.color = normalizeColor(firstPresent(entry, "color",
                    "colour", "color_hex"));
            slot.brand = firstString(entry, "brand", "manufacturer", "vendor");
            slot.state = "ready";
            if (slot.aceIndex >= 0 && slot.slotIndex >= 0
                    && (!slot.material.isEmpty() || !slot.color.isEmpty())) {
                state.liveSlots.add(slot);
            }
        }
    }

    /** head_ace : objet {"0":0,...} ou tableau [0,1,...]. */
    private static void parseHeadAce(State state, Map<String, Object> root) {
        Object value = root.get("head_ace");
        Map<String, Object> map = asMap(value);
        if (map != null) {
            for (int head = 0; head < 4; head++) {
                int ace = asInt(map.get(Integer.toString(head)), -1);
                if (ace >= 0) {
                    state.headAce[head] = ace;
                    state.headAceKnown = true;
                }
            }
            return;
        }
        List<Object> list = asList(value);
        if (list != null) {
            for (int head = 0; head < list.size() && head < 4; head++) {
                int ace = asInt(list.get(head), -1);
                if (ace >= 0) {
                    state.headAce[head] = ace;
                    state.headAceKnown = true;
                }
            }
        }
    }

    /** URL anti-cache : jamais une réponse d'état périmée. */
    static String cacheBusted(String url, long nowMs) {
        String value = url == null ? "" : url;
        return value + (value.contains("?") ? "&" : "?") + "_=" + nowMs;
    }

    static Slot findSlot(State state, int aceIndex, int slotIndex) {
        if (state == null || aceIndex < 0 || slotIndex < 0) {
            return null;
        }
        for (AceUnit ace : state.aces) {
            if (ace.index != aceIndex) {
                continue;
            }
            for (Slot slot : ace.slots) {
                if (slot.slotIndex == slotIndex) {
                    return slot;
                }
            }
        }
        return null;
    }

    // --------------------------------------------------- Commandes et choix

    /**
     * Têtes pouvant recevoir cet emplacement, selon le mode :
     * multi = l'emplacement N alimente la tête N sur chaque unité ;
     * head = seules les têtes câblées à cette unité (head_ace) ;
     * inconnu/normal = choix libre T1-T4.
     */
    static List<Integer> candidateHeads(State state, int aceIndex, int slotIndex) {
        List<Integer> heads = new ArrayList<>();
        if (state != null && "multi".equals(state.mode)
                && slotIndex >= 0 && slotIndex < 4) {
            heads.add(slotIndex);
            return heads;
        }
        if (state != null && "head".equals(state.mode) && state.headAceKnown) {
            for (int head = 0; head < 4; head++) {
                if (state.headAce[head] == aceIndex) {
                    heads.add(head);
                }
            }
            // Vide = aucune tête câblée à cette unité : l'UI refuse
            // proprement au lieu de proposer un chargement impossible.
            return heads;
        }
        for (int head = 0; head < 4; head++) {
            heads.add(head);
        }
        return heads;
    }

    /** ACE_LOAD_HEAD HEAD=n ACE=n SLOT=n, indices 0-based (contrat). */
    static String loadCommand(int head, int ace, int slot) {
        checkIndex(I18n.t("tête"), head);
        checkIndex("ACE", ace);
        checkIndex("emplacement", slot);
        return "ACE_LOAD_HEAD HEAD=" + head + " ACE=" + ace + " SLOT=" + slot;
    }

    /** ACE_UNLOAD_HEAD HEAD=n, indice 0-based (contrat). */
    static String unloadCommand(int head) {
        checkIndex(I18n.t("tête"), head);
        return "ACE_UNLOAD_HEAD HEAD=" + head;
    }

    private static void checkIndex(String label, int value) {
        if (value < 0 || value > 3) {
            throw new IllegalArgumentException(
                    "Indice " + label + " hors limites : " + value);
        }
    }

    /**
     * URL Moonraker d'envoi G-code : POST .../printer/gcode/script
     * avec le script en paramètre de requête, encodé (%20, %3D...).
     */
    static String gcodeScriptUrl(String origin, String script) {
        StringBuilder url = new StringBuilder();
        url.append(origin == null ? "" : origin)
                .append("/printer/gcode/script?script=");
        String value = script == null ? "" : script;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                url.append(c);
            } else {
                byte[] bytes;
                try {
                    bytes = String.valueOf(c).getBytes("UTF-8");
                } catch (Exception e) {
                    bytes = new byte[0];
                }
                for (byte b : bytes) {
                    url.append('%');
                    String hex = Integer.toHexString(b & 0xFF).toUpperCase(Locale.ROOT);
                    if (hex.length() == 1) {
                        url.append('0');
                    }
                    url.append(hex);
                }
            }
        }
        return url.toString();
    }

    /** État d'impression depuis /printer/objects/query?print_stats=state. */
    static String parsePrintState(String json) {
        try {
            Map<String, Object> root = asMap(MiniJson.parse(json));
            Map<String, Object> result = asMap(root == null ? null : root.get("result"));
            Map<String, Object> status = asMap(result == null ? null : result.get("status"));
            if (status == null) {
                status = root;
            }
            Map<String, Object> printStats =
                    asMap(status == null ? null : status.get("print_stats"));
            return printStats == null ? ""
                    : asString(printStats.get("state"), "")
                            .toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    static boolean isPrintActive(String printState) {
        return "printing".equals(printState) || "paused".equals(printState);
    }

    /** Message d'erreur Moonraker {"error":{"message":...}}, ou "". */
    static String errorMessage(String json) {
        try {
            Map<String, Object> root = asMap(MiniJson.parse(json));
            if (root == null) {
                return "";
            }
            Map<String, Object> error = asMap(root.get("error"));
            if (error != null) {
                String message = asString(error.get("message"), "");
                if (!message.isEmpty()) {
                    return message;
                }
            }
            return asString(root.get("message"), "");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------------------------------------------------- Libellés FR

    static String slotStateLabel(String state) {
        String s = state == null ? "" : state.toLowerCase(Locale.ROOT);
        if ("empty".equals(s) || "none".equals(s) || "absent".equals(s)) {
            return I18n.t("Vide");
        }
        if ("ready".equals(s) || "available".equals(s) || "ok".equals(s)) {
            return I18n.t("Prêt");
        }
        if ("loaded".equals(s)) {
            return I18n.t("Chargé");
        }
        if ("present".equals(s)) {
            return I18n.t("Présent");
        }
        if ("feeding".equals(s) || "loading".equals(s)) {
            return "Chargement…";
        }
        if ("retracting".equals(s) || "unloading".equals(s)) {
            return I18n.t("Déchargement…");
        }
        if ("error".equals(s) || "fault".equals(s)) {
            return I18n.t("Erreur");
        }
        return state == null ? "" : state;
    }

    static String sourceLabel(String source) {
        String s = source == null ? "" : source.toLowerCase(Locale.ROOT);
        if ("rfid".equals(s)) {
            return "RFID";
        }
        if ("override".equals(s) || "manual".equals(s) || "user".equals(s)) {
            return I18n.t("Saisi à la main");
        }
        if ("derived".equals(s) || "inherited".equals(s)) {
            return I18n.t("Déduit (à vérifier)");
        }
        return source == null ? "" : source;
    }

    static String modeLabel(String mode) {
        if ("multi".equals(mode)) {
            return "Mode Multi";
        }
        if ("head".equals(mode)) {
            return "Mode Head";
        }
        if ("normal".equals(mode)) {
            return "Mode Normal";
        }
        return "";
    }

    /** "#RRGGBB" depuis chaîne, nombre ou [r,g,b(,w)] ; "" si illisible. */
    static String normalizeColor(Object value) {
        if (value instanceof String) {
            String color = ((String) value).trim();
            if (color.startsWith("#")) {
                color = color.substring(1);
            }
            if (color.length() == 3 && isHex(color)) {
                StringBuilder expanded = new StringBuilder();
                for (int i = 0; i < 3; i++) {
                    expanded.append(color.charAt(i)).append(color.charAt(i));
                }
                color = expanded.toString();
            }
            if (color.length() == 8 && isHex(color)) {
                color = color.substring(2); // AARRGGBB -> RRGGBB
            }
            return color.length() == 6 && isHex(color)
                    ? "#" + color.toUpperCase(Locale.ROOT) : "";
        }
        if (value instanceof Number) {
            long rgb = ((Number) value).longValue() & 0xFFFFFFL;
            return String.format(Locale.ROOT, "#%06X", rgb);
        }
        List<Object> list = asList(value);
        if (list != null && list.size() >= 3) {
            int[] rgb = new int[3];
            for (int i = 0; i < 3; i++) {
                double component = asDouble(list.get(i), Double.NaN);
                if (Double.isNaN(component)) {
                    return "";
                }
                // 0..1 (flottant) ou 0..255 selon la forme reçue.
                double scaled = component <= 1.0 ? component * 255.0 : component;
                rgb[i] = Math.max(0, Math.min(255, (int) Math.round(scaled)));
            }
            return String.format(Locale.ROOT, "#%02X%02X%02X",
                    rgb[0], rgb[1], rgb[2]);
        }
        Map<String, Object> map = asMap(value);
        if (map != null) {
            List<Object> components = new ArrayList<>();
            components.add(firstPresent(map, "r", "red"));
            components.add(firstPresent(map, "g", "green"));
            components.add(firstPresent(map, "b", "blue"));
            return normalizeColor(components);
        }
        return "";
    }

    private static boolean isHex(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return !text.isEmpty();
    }


    /** Inventaire complet MultiACE/tspool : root.spools + liaisons. */
    static List<Slot> extractTspools(String json) {
        List<Slot> out = new ArrayList<>();
        if (json == null) return out;
        try {
            Map<String,Object> root = unwrap(asMap(MiniJson.parse(json)));
            if (root == null) return out;
            Map<String,Object> spools = asMap(root.get("spools"));
            Map<String,Object> binding = asMap(root.get("spool_binding"));
            java.util.Map<String,String> boundAt = new java.util.HashMap<>();
            if (binding != null) for (Map.Entry<String,Object> e: binding.entrySet()) {
                String id=String.valueOf(e.getValue()).trim();
                if (id.endsWith(".0")) id=id.substring(0,id.length()-2);
                if (!id.isEmpty() && !"null".equals(id)) boundAt.put(id,e.getKey());
            }
            if (spools != null) {
                for (Map.Entry<String,Object> e: spools.entrySet()) {
                    Map<String,Object> m=asMap(e.getValue()); if(m==null) continue;
                    Slot slot=new Slot(); fillSpool(slot,m);
                    slot.spoolId=e.getKey(); if(slot.sku.isEmpty()) slot.sku=e.getKey();
                    String at=boundAt.get(e.getKey());
                    if(at!=null){ String[] a=at.split("[_-]"); if(a.length>=2){slot.aceIndex=asInt(a[0],-1);slot.slotIndex=asInt(a[1],-1);} else slot.location=at; }
                    if(slot.location.isEmpty()) slot.location=firstString(m,"location","storage","shelf","place");
                    out.add(slot);
                }
            }
            if(out.isEmpty()) collectTspools(root,out,0);
            // Compléter identité/emplacement depuis ACE + livedata intégrés.
            State state=parse(json);
            for(Slot slot:out){
                Slot ace=findSlot(state,slot.aceIndex,slot.slotIndex);
                if(ace!=null){ if(slot.material.isEmpty())slot.material=ace.material; if(slot.color.isEmpty())slot.color=ace.color; if(slot.brand.isEmpty())slot.brand=ace.brand; if(slot.subtype.isEmpty())slot.subtype=ace.subtype; if(Double.isNaN(slot.remainingGrams))slot.remainingGrams=ace.remainingGrams; if(Double.isNaN(slot.remainingPercent))slot.remainingPercent=ace.remainingPercent; }
                if(Double.isNaN(slot.remainingPercent)&&!Double.isNaN(slot.remainingGrams)) slot.remainingPercent=Math.min(100,Math.round(slot.remainingGrams/10.0));
            }
        } catch (Exception ignored) { }
        return out;
    }
    private static void fillSpool(Slot slot, Map<String,Object> map){
        slot.material=firstString(map,"material","filament_type","type","filament");
        slot.color=normalizeColor(firstString(map,"color","colour","color_hex","hex","color_code"));
        slot.brand=firstString(map,"brand","vendor","manufacturer","filament_vendor");
        slot.subtype=firstString(map,"subtype","sub_type","sub","name","label","filament_name","color_name");
        slot.sku=firstString(map,"sku","id","spool_id","uid","code");
        slot.aceIndex=asInt(firstPresent(map,"ace","ace_index","mmu"),-1);
        slot.slotIndex=asInt(firstPresent(map,"slot","slot_index","lane"),-1);
        slot.remainingGrams=asDouble(firstPresent(map,"remaining_g","weight_g","remaining_grams","grams","remaining_weight","weight"),Double.NaN);
        slot.remainingPercent=asDouble(firstPresent(map,"pct","percent","remaining_percent","fill_percent","remaining_pct"),Double.NaN);
        slot.location=firstString(map,"location","storage","shelf","place");
    }

    private static void collectTspools(Object value, List<Slot> out,
                                       int depth) {
        if (depth > 6 || value == null) return;
        Map<String, Object> map = asMap(value);
        if (map != null) {
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String key = e.getKey().toLowerCase(Locale.ROOT);
                if (key.equals("tspool") || key.equals("tspools")
                        || key.equals("spool_library")
                        || key.equals("spool_inventory")) {
                    addSpoolItems(e.getValue(), out);
                } else {
                    collectTspools(e.getValue(), out, depth + 1);
                }
            }
            return;
        }
        List<Object> list = asList(value);
        if (list != null) {
            for (Object item : list) collectTspools(item, out, depth + 1);
        }
    }

    private static void addSpoolItems(Object value, List<Slot> out) {
        List<Object> list = asList(value);
        if (list != null) {
            for (Object item : list) addSpoolItem(asMap(item), out);
            return;
        }
        Map<String, Object> map = asMap(value);
        if (map != null) {
            // Map id -> bobine, ou une seule bobine.
            boolean looksSpool = firstPresent(map, "material", "color",
                    "colour", "filament", "weight_g", "remaining_g") != null;
            if (looksSpool) {
                addSpoolItem(map, out);
            } else {
                for (Object item : map.values()) {
                    addSpoolItem(asMap(item), out);
                }
            }
        }
    }

    private static void addSpoolItem(Map<String, Object> map,
                                     List<Slot> out) {
        if (map == null) return;
        Slot slot = new Slot(); fillSpool(slot,map);
        if (!slot.material.isEmpty() || !slot.color.isEmpty() || !slot.subtype.isEmpty()) out.add(slot);
    }

    /** Poids orca/spools documente : slot-A-S -> weight_g/pct/sub. */
    static void mergeOrcaSpoolWeights(List<Slot> slots, String json) {
        if (json == null) return;
        try {
            Map<String, Object> root = asMap(MiniJson.parse(json));
            Map<String, Object> spools = root == null ? null
                    : asMap(root.get("spools"));
            if (spools == null) return;
            for (Slot slot : slots) {
                if (slot.aceIndex < 0 || slot.slotIndex < 0) continue;
                Map<String, Object> item = asMap(spools.get(
                        "slot-" + slot.aceIndex + "-" + slot.slotIndex));
                if (item == null) continue;
                double grams = asDouble(item.get("weight_g"), Double.NaN);
                double pct = asDouble(item.get("pct"), Double.NaN);
                if (!Double.isNaN(grams)) slot.remainingGrams = grams;
                if (!Double.isNaN(pct)) slot.remainingPercent = pct;
                String sub = asString(item.get("sub"), "");
                if (slot.subtype.isEmpty() && !sub.isEmpty()) {
                    slot.subtype = sub;
                }
            }
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------ Aides MiniJson

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asList(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }

    static String asString(Object value, String fallback) {
        if (value instanceof String) {
            return ((String) value).trim();
        }
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            if (number == Math.round(number)) {
                return Long.toString(Math.round(number));
            }
            return Double.toString(number);
        }
        return fallback;
    }

    static double asDouble(Object value, double fallback) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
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

    static Boolean asBoolean(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        if (value instanceof String) {
            String s = ((String) value).trim().toLowerCase(Locale.ROOT);
            if ("true".equals(s) || "yes".equals(s) || "on".equals(s)
                    || "1".equals(s)) {
                return Boolean.TRUE;
            }
            if ("false".equals(s) || "no".equals(s) || "off".equals(s)
                    || "0".equals(s)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static Object firstPresent(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            String value = asString(map.get(key), "");
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static int firstInt(Map<String, Object> map, int fallback,
                                String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null) {
                int parsed = asInt(value, Integer.MIN_VALUE);
                if (parsed != Integer.MIN_VALUE) {
                    return parsed;
                }
            }
        }
        return fallback;
    }

    private static double firstDouble(Map<String, Object> map, double fallback,
                                      String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null) {
                double parsed = asDouble(value, Double.NaN);
                if (!Double.isNaN(parsed)) {
                    return parsed;
                }
            }
        }
        return fallback;
    }

    private static List<Object> firstList(Map<String, Object> map,
                                          String... keys) {
        for (String key : keys) {
            List<Object> list = asList(map.get(key));
            if (list != null) {
                return list;
            }
        }
        return null;
    }
}
