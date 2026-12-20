package fr.fabrice.multiace;

import java.util.Locale;

/**
 * Filament par tête sur l'Accueil (v7.8), logique pure testée hors
 * ligne.
 *
 * Sources publiques (formats exacts) :
 * - Objet Klipper Snapmaker {@code print_task_config} (Moonraker
 *   /printer/objects/query?print_task_config) : tableaux par tête
 *   physique (0..3) filament_exist bool[4] (capteur : filament
 *   présent dans la tête), filament_type / filament_sub_type /
 *   filament_vendor str[4] (« NONE » = non renseigné),
 *   filament_color_rgba str[4] « RRGGBBAA » (défaut FFFFFFFF),
 *   filament_official bool[4] (bobine RFID Snapmaker : l'écriture
 *   de config est refusée sans FORCE).
 * - Chargement/déchargement natif U1 (sans ACE), vérifié sur machine
 *   réelle par le projet HelixScreen (doc FILAMENT_BACKEND_SNAPMAKER_U1) :
 *     AUTO_FEEDING EXTRUDER=<n> LOAD=1
 *     AUTO_FEEDING EXTRUDER=<n> UNLOAD=1
 *   Le firmware chauffe lui-même à la température du matériau
 *   déclaré pour la tête, alimente/purge (load) ou rétracte
 *   (unload). C'est la commande de l'écran d'origine ; pas de
 *   mouvement à froid inventé ici.
 * - Déclaration matériau/couleur d'une tête, même commande que
 *   l'écran d'origine :
 *     SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=<n> VENDOR=Generic
 *         FILAMENT_TYPE=<type> FILAMENT_SUBTYPE='Basic'
 *     SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=<n>
 *         FILAMENT_COLOR_RGBA=RRGGBBFF
 *   Refusée sur une tête « official » (RFID) : on ne force jamais.
 */
final class ToolheadFilamentLogic {

    private ToolheadFilamentLogic() {
    }

    static final int ACTION_LOAD = 0;
    static final int ACTION_UNLOAD = 1;
    static final int ACTION_DECLARE = 2;

    /** Matériaux proposés (type firmware) + température indicative. */
    static final String[] MATERIALS = {
            "PLA", "PLA+", "PETG", "ABS", "ASA", "TPU", "PA", "PC"};
    static final int[] MATERIAL_TEMPS = {210, 215, 240, 260, 260, 230, 270, 270};

    /** Palette déclarable : noms français + #RRGGBB. */
    static final String[] COLOR_NAMES = {
            "Blanc", "Noir", "Gris", "Argent", "Rouge", "Orange",
            "Jaune", "Vert vif", "Vert foncé", "Bleu", "Bleu foncé",
            "Violet", "Rose", "Marron", "Beige", "Transparent"};
    /** Marques proposées (liste fermée, aucun texte libre en G-code). */
    static final String[] BRANDS = {
            "Generic", "Cailab", "Anycubic", "Snapmaker", "eSUN", "Polymaker", "Bambu Lab",
            "Sunlu", "Elegoo", "Creality", "Prusament", "Overture"};
    /** Sous-types proposés (liste fermée). */
    static final String[] SUBTYPES = {
            "Basic", "Matte", "Silk", "High Speed", "CF", "GF",
            "Wood", "Metal", "Glow", "Translucent"};

    static final String[] COLOR_HEX = {
            "#FFFFFF", "#1A1A1A", "#8A8D93", "#C0C4CC", "#E53935",
            "#FB8C00", "#FDD835", "#43D17C", "#1E7B34", "#1E88E5",
            "#0D3B8C", "#8E24AA", "#EC7FA5", "#6D4C41", "#D9C7A7",
            "#BFE3EA"};

    // ------------------------------------------------------------ Commandes

    static String loadCommand(int head) {
        checkHead(head);
        return "AUTO_FEEDING EXTRUDER=" + head + " LOAD=1";
    }

    static String unloadCommand(int head) {
        checkHead(head);
        return "AUTO_FEEDING EXTRUDER=" + head + " UNLOAD=1";
    }

    /**
     * Deux lignes SET_PRINT_FILAMENT_CONFIG (identité puis couleur),
     * ou null si matériau/couleur invalides. Le type est restreint à
     * la liste connue : aucun texte libre ne part en G-code.
     */
    static String[] filamentConfigCommands(int head, String material,
                                           String colorHex) {
        return filamentConfigCommands(head, material, colorHex,
                "Generic", "Basic");
    }

    static String[] filamentConfigCommands(int head, String material,
                                           String colorHex, String brand,
                                           String subtype) {
        checkHead(head);
        String type = normalizeMaterial(material);
        String color = normalizeColor(colorHex);
        String vendor = normalizeChoice(brand, BRANDS, "Generic");
        String sub = normalizeChoice(subtype, SUBTYPES, "Basic");
        if (type.isEmpty() || color.isEmpty()
                || vendor.isEmpty() || sub.isEmpty()) {
            return null;
        }
        String rgba = color.substring(1) + "FF";
        return new String[]{
                "SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=" + head
                        + " VENDOR='" + vendor + "' FILAMENT_TYPE=" + type
                        + " FILAMENT_SUBTYPE='" + sub + "'",
                "SET_PRINT_FILAMENT_CONFIG CONFIG_EXTRUDER=" + head
                        + " FILAMENT_COLOR_RGBA=" + rgba};
    }

    /** Choix exact dans une liste fermée, repli si vide, "" si libre. */
    static String normalizeChoice(String value, String[] choices,
                                  String fallback) {
        if (value == null || value.trim().isEmpty()) return fallback;
        String wanted = value.trim();
        for (String choice : choices) {
            if (choice.equalsIgnoreCase(wanted)) return choice;
        }
        return "";
    }

    /** Script complet de chargement : déclaration (si permise) + feed. */
    static String loadScript(int head, String material, String colorHex,
                             boolean official) {
        return loadScript(head, material, colorHex, official,
                "Generic", "Basic");
    }

    static String loadScript(int head, String material, String colorHex,
                             boolean official, String brand, String subtype) {
        StringBuilder script = new StringBuilder();
        if (!official) {
            String[] config = filamentConfigCommands(head, material,
                    colorHex, brand, subtype);
            if (config != null) {
                script.append(config[0]).append('\n').append(config[1])
                        .append('\n');
            }
        }
        script.append(loadCommand(head));
        return script.toString();
    }

    static String declareScript(int head, String material, String colorHex) {
        return declareScript(head, material, colorHex, "Generic", "Basic");
    }

    static String declareScript(int head, String material, String colorHex,
                                String brand, String subtype) {
        String[] config = filamentConfigCommands(head, material, colorHex,
                brand, subtype);
        return config == null ? null : config[0] + "\n" + config[1];
    }

    // ------------------------------------------------------------ Garde-fous

    /**
     * Raison de refus en français, ou "" si l'action peut partir.
     * Chargement/déchargement refusés pendant impression ET pause
     * (le feed natif perturberait le job ; l'écran d'origine les
     * réserve hors impression), état inconnu refusé aussi. Une tête
     * alimentée par un ACE renvoie vers l'onglet MultiACE.
     */
    static String refusalReason(int action, String printState, boolean aceFed,
                                boolean loadedKnown, boolean loaded,
                                boolean official) {
        if (aceFed) {
            return I18n.t("Cette tête est alimentée par un ACE : utilise ")
                    + I18n.t("l'onglet MultiACE pour charger/décharger.");
        }
        if ("printing".equals(printState) || "paused".equals(printState)) {
            return I18n.t("Impression en cours")
                    + ("paused".equals(printState) ? I18n.t(" (en pause)") : "")
                    + I18n.t(" : chargement/déchargement refusé pour ne pas ")
                    + I18n.t("ruiner l'impression.");
        }
        if (printState == null || printState.isEmpty()) {
            return I18n.t("État d'impression inconnu (imprimante injoignable ?) : ")
                    + I18n.t("action refusée par sécurité.");
        }
        if (action == ACTION_LOAD && loadedKnown && loaded) {
            return I18n.t("Un filament est déjà chargé dans cette tête : ")
                    + I18n.t("décharge-le d'abord.");
        }
        if (action == ACTION_UNLOAD && loadedKnown && !loaded) {
            return I18n.t("Aucun filament détecté dans cette tête : ")
                    + I18n.t("rien à décharger.");
        }
        if (action == ACTION_DECLARE && official) {
            return I18n.t("Bobine Snapmaker reconnue par RFID : l'imprimante ")
                    + I18n.t("garde sa couleur/matériau, rien à déclarer.");
        }
        return "";
    }

    // ------------------------------------------------------------ Couleurs

    /**
     * « RRGGBBAA » firmware -> « #RRGGBB », ou "" si illisible,
     * alpha 00, ou blanc par défaut sans matériau déclaré
     * (FFFFFFFF est à la fois le blanc et la valeur d'usine).
     */
    static String colorFromRgba(String rgba, boolean materialKnown) {
        if (rgba == null) {
            return "";
        }
        String value = rgba.trim().toUpperCase(Locale.ROOT);
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() == 6) {
            value = value + "FF";
        }
        if (value.length() != 8 || !isHex(value)) {
            return "";
        }
        if ("00".equals(value.substring(6))) {
            return "";
        }
        if ("FFFFFFFF".equals(value) && !materialKnown) {
            return "";
        }
        return "#" + value.substring(0, 6);
    }

    /** « #RRGGBB » normalisé majuscules, ou "". */
    static String normalizeColor(String color) {
        if (color == null) {
            return "";
        }
        String value = color.trim().toUpperCase(Locale.ROOT);
        if (!value.startsWith("#")) {
            value = "#" + value;
        }
        if (value.length() == 9 && isHex(value.substring(1))) {
            value = value.substring(0, 7);
        }
        return value.length() == 7 && isHex(value.substring(1)) ? value : "";
    }

    /** Matériau connu (liste fermée), ou "". NONE -> "". */
    static String normalizeMaterial(String material) {
        if (material == null) {
            return "";
        }
        String value = material.trim().toUpperCase(Locale.ROOT);
        // Aucun caractère de commande ne doit passer (anti-injection).
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '+' || c == ' ' || c == '-')) {
                return "";
            }
        }
        for (String known : MATERIALS) {
            if (known.equals(value)) {
                return known;
            }
        }
        // Variantes firmware fréquentes ramenées au type de base.
        if (value.startsWith("PLA")) {
            return value.contains("+") || value.contains("PLUS")
                    ? "PLA+" : "PLA";
        }
        if (value.startsWith("PETG")) {
            return "PETG";
        }
        if (value.startsWith("ABS")) {
            return "ABS";
        }
        if (value.startsWith("ASA")) {
            return "ASA";
        }
        if (value.startsWith("TPU")) {
            return "TPU";
        }
        return "";
    }

    /** Matériau affichable : brut sauf NONE/vide -> "". */
    static String displayMaterial(String material) {
        if (material == null) {
            return "";
        }
        String value = material.trim();
        return value.isEmpty() || "NONE".equalsIgnoreCase(value) ? "" : value;
    }

    /**
     * Température indicative selon matière et marque. Demande Fabrice
     * du 2026-12-20 : Cailab à 220 °C pour tout PLA (PLA et PLA+,
     * quel que soit le sous-type) ; autres matières inchangées.
     */
    static int filamentTemp(String material, String brand) {
        String type = normalizeMaterial(material);
        if ("Cailab".equalsIgnoreCase(brand == null ? "" : brand.trim())
                && ("PLA".equals(type) || "PLA+".equals(type))) {
            return 220;
        }
        return materialTemp(material);
    }

    static int materialTemp(String material) {
        String type = normalizeMaterial(material);
        for (int i = 0; i < MATERIALS.length; i++) {
            if (MATERIALS[i].equals(type)) {
                return MATERIAL_TEMPS[i];
            }
        }
        return 240;
    }

    // ------------------------------------------- Déclaration locale (repli)

    /**
     * Déclarations locales par profil, format compact
     * « 0:#RRGGBB:PLA;2:#RRGGBB:PETG ». Repli d'affichage quand
     * l'imprimante ne rapporte ni couleur ni matériau (jamais
     * présenté comme lu sur l'imprimante).
     */
    static String encodeDeclared(String[] colors, String[] materials) {
        StringBuilder out = new StringBuilder();
        for (int head = 0; head < 4; head++) {
            String color = colors != null && head < colors.length
                    ? normalizeColor(colors[head]) : "";
            String material = materials != null && head < materials.length
                    ? normalizeMaterial(materials[head]) : "";
            if (color.isEmpty() && material.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(';');
            }
            out.append(head).append(':').append(color).append(':')
                    .append(material);
        }
        return out.toString();
    }

    /** Remplit colors[4]/materials[4] depuis le format encodé. */
    static void decodeDeclared(String encoded, String[] colors,
                               String[] materials) {
        for (int i = 0; i < 4; i++) {
            colors[i] = "";
            materials[i] = "";
        }
        if (encoded == null) {
            return;
        }
        for (String part : encoded.split(";")) {
            String[] fields = part.split(":", -1);
            if (fields.length != 3) {
                continue;
            }
            int head;
            try {
                head = Integer.parseInt(fields[0].trim());
            } catch (Exception e) {
                continue;
            }
            if (head < 0 || head > 3) {
                continue;
            }
            colors[head] = normalizeColor(fields[1]);
            materials[head] = normalizeMaterial(fields[2]);
        }
    }

    /**
     * Déclaration complète locale : couleur, matière, marque,
     * sous-type, grammes restants (-1 inconnu). Format par tête
     * « head:#RRGGBB:PLA:Generic:Basic:850 ». La quantité n'a pas
     * de champ connu dans print_task_config : elle reste dans
     * l'application, jamais inventée côté imprimante.
     */
    static String encodeDeclaredFull(String[] colors, String[] materials,
                                     String[] brands, String[] subtypes,
                                     int[] grams) {
        StringBuilder out = new StringBuilder();
        for (int head = 0; head < 4; head++) {
            String color = colors != null && head < colors.length
                    ? normalizeColor(colors[head]) : "";
            String material = materials != null && head < materials.length
                    ? normalizeMaterial(materials[head]) : "";
            String brand = brands != null && head < brands.length
                    ? normalizeChoice(brands[head], BRANDS, "") : "";
            String subtype = subtypes != null && head < subtypes.length
                    ? normalizeChoice(subtypes[head], SUBTYPES, "") : "";
            int weight = grams != null && head < grams.length
                    ? grams[head] : -1;
            if (weight < 0 || weight > 10000) weight = -1;
            if (color.isEmpty() && material.isEmpty() && brand.isEmpty()
                    && subtype.isEmpty() && weight < 0) continue;
            if (out.length() > 0) out.append(';');
            out.append(head).append(':').append(color).append(':')
                    .append(material).append(':').append(brand)
                    .append(':').append(subtype).append(':').append(weight);
        }
        return out.toString();
    }

    static void decodeDeclaredFull(String encoded, String[] colors,
                                   String[] materials, String[] brands,
                                   String[] subtypes, int[] grams) {
        for (int i = 0; i < 4; i++) {
            colors[i] = ""; materials[i] = ""; brands[i] = "";
            subtypes[i] = ""; grams[i] = -1;
        }
        if (encoded == null) return;
        for (String part : encoded.split(";")) {
            String[] f = part.split(":", -1);
            if (f.length != 6) continue;
            int head;
            try { head = Integer.parseInt(f[0].trim()); }
            catch (Exception e) { continue; }
            if (head < 0 || head > 3) continue;
            colors[head] = normalizeColor(f[1]);
            materials[head] = normalizeMaterial(f[2]);
            brands[head] = normalizeChoice(f[3], BRANDS, "");
            subtypes[head] = normalizeChoice(f[4], SUBTYPES, "");
            try {
                int weight = Integer.parseInt(f[5].trim());
                grams[head] = weight >= 0 && weight <= 10000 ? weight : -1;
            } catch (Exception e) { grams[head] = -1; }
        }
    }

    /** Libellé d'état d'une tête pour la carte Accueil. */
    static String stateLabel(boolean aceFed, boolean loadedKnown,
                             boolean loaded, String source) {
        if (aceFed) {
            return "ACE";
        }
        if (loadedKnown) {
            return loaded ? I18n.t("Chargé") : I18n.t("Vide");
        }
        return "declared".equals(source) ? I18n.t("Déclaré") : "";
    }

    private static boolean isHex(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static void checkHead(int head) {
        if (head < 0 || head > 3) {
            throw new IllegalArgumentException(I18n.t("Tête hors limites : ") + head);
        }
    }
}
