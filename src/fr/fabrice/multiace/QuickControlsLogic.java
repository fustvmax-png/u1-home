package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Logique pure des contrôles rapides : découverte des objets
 * Moonraker (lumière, ventilateurs, chauffages) depuis
 * /printer/objects/list, bornes sûres, génération des commandes
 * G-code Klipper standard et parsing de /printer/objects/query.
 *
 * Commandes (documentation Klipper, G-Codes) :
 *   lumière led/neopixel/dotstar : SET_LED LED=&lt;nom&gt; RED=.. GREEN=.. BLUE=.. WHITE=..
 *   lumière output_pin           : SET_PIN PIN=&lt;nom&gt; VALUE=1|0
 *   ventilateur fan_generic      : SET_FAN_SPEED FAN=&lt;nom&gt; SPEED=0..1
 *   ventilateur [fan]            : M106 S0..255 (SET_FAN_SPEED
 *                                  n'existe que pour fan_generic)
 *   chauffage                    : SET_HEATER_TEMPERATURE HEATER=&lt;nom&gt; TARGET=&lt;°C&gt;
 *
 * Sans dépendance Android : testé hors ligne. Aucune commande n'est
 * générée sans les paramètres explicites de l'appelant.
 */
final class QuickControlsLogic {

    private QuickControlsLogic() {
    }

    static final int NOZZLE_MIN_C = 0;
    static final int NOZZLE_MAX_C = 300;
    static final int BED_MIN_C = 0;
    static final int BED_MAX_C = 110;
    static final int TEMP_STEP_C = 5;

    // ------------------------------------------------------------- Modèle

    enum LightKind {
        LED, OUTPUT_PIN
    }

    static final class Light {
        String objectName = "";        // ex. "led chamber_light"
        String configName = "";        // ex. "chamber_light"
        LightKind kind = LightKind.LED;
        String label = "";
    }

    static final class Fan {
        String objectName = "";        // "fan" ou "fan_generic exhaust_fan"
        String configName = "";        // "" pour l'objet [fan]
        boolean generic;               // fan_generic (SET_FAN_SPEED)
        String label = "";
    }

    static final class Discovery {
        final List<Light> lights = new ArrayList<>();
        final List<Fan> fans = new ArrayList<>();
        final List<String> extruders = new ArrayList<>(); // extruder, extruder1...
        boolean hasBed;

        boolean isEmpty() {
            return lights.isEmpty() && fans.isEmpty()
                    && extruders.isEmpty() && !hasBed;
        }

        /** Objets à interroger pour l'état initial puis le suivi. */
        List<String> queryObjects() {
            List<String> objects = new ArrayList<>();
            objects.add("print_stats");
            objects.add("toolhead");
            objects.addAll(extruders);
            if (hasBed) {
                objects.add("heater_bed");
            }
            for (Light light : lights) {
                objects.add(light.objectName);
            }
            for (Fan fan : fans) {
                objects.add(fan.objectName);
            }
            return objects;
        }

        String signature() {
            StringBuilder sb = new StringBuilder();
            for (Light light : lights) {
                sb.append("L:").append(light.objectName).append(';');
            }
            for (Fan fan : fans) {
                sb.append("F:").append(fan.objectName).append(';');
            }
            for (String extruder : extruders) {
                sb.append("E:").append(extruder).append(';');
            }
            sb.append("bed:").append(hasBed);
            return sb.toString();
        }
    }

    /** État lu via /printer/objects/query, valeurs neutres si absentes. */
    static final class Snapshot {
        boolean parseOk;
        String printState = "";
        String activeExtruder = "";    // nom d'objet, ex. "extruder1"
        final Map<String, Boolean> lightOn = new LinkedHashMap<>();
        final Map<String, Integer> fanPercent = new LinkedHashMap<>();
        final Map<String, Double> temperature = new LinkedHashMap<>();
        final Map<String, Double> target = new LinkedHashMap<>();

        double temperatureOf(String objectName) {
            Double value = temperature.get(objectName);
            return value == null ? Double.NaN : value;
        }

        double targetOf(String objectName) {
            Double value = target.get(objectName);
            return value == null ? Double.NaN : value;
        }
    }

    // ---------------------------------------------------------- Découverte

    /** Depuis le corps JSON de /printer/objects/list. Ne lève jamais. */
    static Discovery discoverFromListJson(String json) {
        List<String> names = new ArrayList<>();
        try {
            Map<String, Object> root = AceStateParser.asMap(MiniJson.parse(json));
            Map<String, Object> result =
                    AceStateParser.asMap(root == null ? null : root.get("result"));
            List<Object> objects = AceStateParser.asList(
                    result == null ? null : result.get("objects"));
            if (objects == null && root != null) {
                objects = AceStateParser.asList(root.get("objects"));
            }
            if (objects != null) {
                for (Object object : objects) {
                    if (object instanceof String) {
                        names.add((String) object);
                    }
                }
            }
        } catch (Exception ignored) {
            // Liste illisible : découverte vide, l'UI l'explique.
        }
        return discover(names);
    }

    static Discovery discover(List<String> objectNames) {
        Discovery discovery = new Discovery();
        if (objectNames == null) {
            return discovery;
        }
        List<Light> lightCandidates = new ArrayList<>();
        for (String name : objectNames) {
            if (name == null) {
                continue;
            }
            String objectName = name.trim();
            String lower = objectName.toLowerCase(Locale.ROOT);
            if (isExtruderName(objectName)) {
                if (!discovery.extruders.contains(objectName)) {
                    discovery.extruders.add(objectName);
                }
            } else if ("heater_bed".equals(objectName)) {
                discovery.hasBed = true;
            } else if ("fan".equals(objectName)) {
                Fan fan = new Fan();
                fan.objectName = "fan";
                fan.configName = "";
                fan.generic = false;
                fan.label = I18n.t("Pièce");
                discovery.fans.add(fan);
            } else if (lower.startsWith("fan_generic ")) {
                String configName = objectName.substring("fan_generic ".length()).trim();
                if (!configName.isEmpty() && isRelevantFan(configName)) {
                    Fan fan = new Fan();
                    fan.objectName = objectName;
                    fan.configName = configName;
                    fan.generic = true;
                    fan.label = fanLabel(configName);
                    discovery.fans.add(fan);
                }
            } else {
                Light light = asLight(objectName, lower);
                if (light != null) {
                    lightCandidates.add(light);
                }
            }
        }
        sortExtruders(discovery.extruders);
        sortFans(discovery.fans);
        sortLights(lightCandidates);
        // Une seule lumière principale par défaut d'affichage, mais on
        // garde toutes les candidates : l'UI montre un interrupteur
        // par lumière trouvée (en pratique une seule sur l'U1).
        discovery.lights.addAll(lightCandidates);
        return discovery;
    }

    /**
     * Lumière = led/neopixel/dotstar/output_pin dont le nom évoque
     * l'éclairage (light, lamp, chamber, led). Les autres output_pin
     * (beeper, relais, alimentation...) ne sont jamais touchés.
     */
    private static Light asLight(String objectName, String lower) {
        String[] prefixes = {"led ", "neopixel ", "dotstar ", "output_pin "};
        for (String prefix : prefixes) {
            if (!lower.startsWith(prefix)) {
                continue;
            }
            String configName = objectName.substring(prefix.length()).trim();
            String configLower = configName.toLowerCase(Locale.ROOT);
            if (configName.isEmpty() || !isLightName(configLower)
                    || isNotLightName(configLower)) {
                return null;
            }
            Light light = new Light();
            light.objectName = objectName;
            light.configName = configName;
            light.kind = "output_pin ".equals(prefix)
                    ? LightKind.OUTPUT_PIN : LightKind.LED;
            light.label = lightLabel(configName);
            return light;
        }
        return null;
    }

    static boolean isLightName(String lowerConfigName) {
        return lowerConfigName.contains("light")
                || lowerConfigName.contains("lamp")
                || lowerConfigName.contains("chamber")
                || lowerConfigName.contains("cavity")
                || lowerConfigName.contains("led");
    }

    /** Garde-fou : « chamber_fan »/« chamber_heater » ne sont pas des lumières. */
    static boolean isNotLightName(String lowerConfigName) {
        return lowerConfigName.contains("fan")
                || lowerConfigName.contains("heater")
                || lowerConfigName.contains("power")
                || lowerConfigName.contains("relay")
                || lowerConfigName.contains("pump")
                || lowerConfigName.contains("motor")
                || lowerConfigName.contains("valve");
    }

    /**
     * Ventilateurs manuels pertinents : fan_generic est par nature
     * commandable. On écarte ceux qui évoquent un refroidissement
     * automatique de tête (ils relèvent de heater_fan/controller_fan,
     * jamais proposés ici).
     */
    static boolean isRelevantFan(String configName) {
        String lower = configName.toLowerCase(Locale.ROOT);
        return !lower.contains("hotend") && !lower.contains("heater")
                && !lower.contains("nozzle") && !lower.contains("toolhead");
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

    private static void sortExtruders(List<String> names) {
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

    private static void sortFans(List<Fan> fans) {
        // [fan] (refroidissement pièce) d'abord, puis alphabétique.
        for (int i = 1; i < fans.size(); i++) {
            Fan current = fans.get(i);
            int j = i - 1;
            while (j >= 0 && fanRank(fans.get(j)) > fanRank(current)) {
                fans.set(j + 1, fans.get(j));
                j--;
            }
            fans.set(j + 1, current);
        }
    }

    private static int fanRank(Fan fan) {
        return fan.generic ? 1 : 0;
    }

    private static void sortLights(List<Light> lights) {
        for (int i = 1; i < lights.size(); i++) {
            Light current = lights.get(i);
            int j = i - 1;
            while (j >= 0 && lightScore(lights.get(j)) < lightScore(current)) {
                lights.set(j + 1, lights.get(j));
                j--;
            }
            lights.set(j + 1, current);
        }
    }

    /** La lumière de cavité d'abord : c'est celle qu'on cherche. */
    private static int lightScore(Light light) {
        String lower = light.configName.toLowerCase(Locale.ROOT);
        int score = 0;
        // « cavity » : nom réel de la lumière U1 (led cavity_led).
        if (lower.contains("chamber") || lower.contains("cavity")) {
            score += 40;
        }
        if (lower.contains("light")) {
            score += 30;
        }
        if (lower.contains("lamp")) {
            score += 20;
        }
        if ("light".equals(lower) || "chamber_light".equals(lower)
                || "cavity_led".equals(lower)
                || "caselight".equals(lower) || "case_light".equals(lower)) {
            score += 10;
        }
        if (lower.contains("status") || lower.contains("rgb")) {
            score -= 15;
        }
        return score;
    }

    // -------------------------------------------------------------- Bornes

    static int clampNozzleTarget(int celsius) {
        return clamp(celsius, NOZZLE_MIN_C, NOZZLE_MAX_C);
    }

    static int clampBedTarget(int celsius) {
        return clamp(celsius, BED_MIN_C, BED_MAX_C);
    }

    static int clampPercent(int percent) {
        return clamp(percent, 0, 100);
    }

    /** Cible après un pas +/- , toujours dans les bornes sûres. */
    static int stepTarget(int currentCelsius, int deltaCelsius,
                          int minCelsius, int maxCelsius) {
        return clamp(currentCelsius + deltaCelsius, minCelsius, maxCelsius);
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : value > max ? max : value;
    }

    // ------------------------------------------------------------ Commandes

    static String lightCommand(Light light, boolean on) {
        if (light == null || light.configName.isEmpty()) {
            throw new IllegalArgumentException(I18n.t("Lumière inconnue"));
        }
        if (light.kind == LightKind.OUTPUT_PIN) {
            return "SET_PIN PIN=" + light.configName + " VALUE=" + (on ? 1 : 0);
        }
        int value = on ? 1 : 0;
        return "SET_LED LED=" + light.configName
                + " RED=" + value + " GREEN=" + value
                + " BLUE=" + value + " WHITE=" + value;
    }

    static String fanCommand(Fan fan, int percent) {
        if (fan == null) {
            throw new IllegalArgumentException(I18n.t("Ventilateur inconnu"));
        }
        int clamped = clampPercent(percent);
        if (!fan.generic) {
            int pwm = (int) Math.round(clamped * 255.0 / 100.0);
            return "M106 S" + pwm;
        }
        if (fan.configName.isEmpty()) {
            throw new IllegalArgumentException(I18n.t("Ventilateur inconnu"));
        }
        return "SET_FAN_SPEED FAN=" + fan.configName
                + " SPEED=" + formatSpeed(clamped);
    }

    /** 0 -> "0", 50 -> "0.5", 33 -> "0.33", 100 -> "1". */
    static String formatSpeed(int percent) {
        int clamped = clampPercent(percent);
        if (clamped == 0) {
            return "0";
        }
        if (clamped == 100) {
            return "1";
        }
        if (clamped % 10 == 0) {
            return "0." + (clamped / 10);
        }
        return "0." + (clamped < 10 ? "0" : "") + clamped;
    }

    /**
     * SET_HEATER_TEMPERATURE, cible bornée selon le chauffage :
     * buse 0-300 °C, plateau 0-110 °C. Refuse tout autre objet.
     */
    static String heaterCommand(String heaterObjectName, int targetCelsius) {
        if ("heater_bed".equals(heaterObjectName)) {
            return "SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET="
                    + clampBedTarget(targetCelsius);
        }
        if (isExtruderName(heaterObjectName)) {
            return "SET_HEATER_TEMPERATURE HEATER=" + heaterObjectName
                    + " TARGET=" + clampNozzleTarget(targetCelsius);
        }
        throw new IllegalArgumentException(I18n.t("Chauffage inconnu : ")
                + heaterObjectName);
    }

    static boolean isBed(String heaterObjectName) {
        return "heater_bed".equals(heaterObjectName);
    }

    static int minTargetFor(String heaterObjectName) {
        return isBed(heaterObjectName) ? BED_MIN_C : NOZZLE_MIN_C;
    }

    static int maxTargetFor(String heaterObjectName) {
        return isBed(heaterObjectName) ? BED_MAX_C : NOZZLE_MAX_C;
    }

    static int clampTargetFor(String heaterObjectName, int celsius) {
        return clamp(celsius, minTargetFor(heaterObjectName),
                maxTargetFor(heaterObjectName));
    }

    // ------------------------------------------------------ Requête d'état

    /**
     * URL /printer/objects/query limitée aux champs utiles
     * (objet=champ1,champ2), espaces encodés %20.
     */
    static String objectsQueryUrl(String origin, List<String> objects) {
        StringBuilder url = new StringBuilder();
        url.append(origin == null ? "" : origin).append("/printer/objects/query?");
        for (int i = 0; i < objects.size(); i++) {
            if (i > 0) {
                url.append('&');
            }
            String name = objects.get(i);
            url.append(name.replace(" ", "%20"));
            String fields = fieldsFor(name);
            if (fields != null) {
                url.append('=').append(fields);
            }
        }
        return url.toString();
    }

    private static String fieldsFor(String objectName) {
        if ("print_stats".equals(objectName)) {
            return "state";
        }
        if ("toolhead".equals(objectName)) {
            return "extruder";
        }
        if ("heater_bed".equals(objectName) || isExtruderName(objectName)) {
            return "temperature,target";
        }
        if (objectName.startsWith("output_pin")) {
            return "value";
        }
        if (objectName.startsWith("fan")) {
            return "speed";
        }
        // led/neopixel/dotstar : color_data, champ unique.
        return "color_data";
    }

    /** Parsing tolérant de la réponse objects/query. Ne lève jamais. */
    static Snapshot parseQueryJson(String json, Discovery discovery) {
        Snapshot snapshot = new Snapshot();
        Map<String, Object> objects;
        try {
            Map<String, Object> root = AceStateParser.asMap(MiniJson.parse(json));
            Map<String, Object> result =
                    AceStateParser.asMap(root == null ? null : root.get("result"));
            objects = AceStateParser.asMap(
                    result == null ? null : result.get("status"));
            if (objects == null) {
                objects = root;
            }
        } catch (Exception e) {
            return snapshot;
        }
        if (objects == null) {
            return snapshot;
        }
        snapshot.parseOk = true;

        Map<String, Object> printStats =
                AceStateParser.asMap(objects.get("print_stats"));
        if (printStats != null) {
            snapshot.printState = AceStateParser.asString(
                    printStats.get("state"), "").toLowerCase(Locale.ROOT);
        }
        Map<String, Object> toolhead =
                AceStateParser.asMap(objects.get("toolhead"));
        if (toolhead != null) {
            snapshot.activeExtruder = AceStateParser.asString(
                    toolhead.get("extruder"), "");
        }

        if (discovery == null) {
            return snapshot;
        }
        for (String extruder : discovery.extruders) {
            readHeater(snapshot, objects, extruder);
        }
        if (discovery.hasBed) {
            readHeater(snapshot, objects, "heater_bed");
        }
        for (Light light : discovery.lights) {
            Map<String, Object> value =
                    AceStateParser.asMap(objects.get(light.objectName));
            if (value == null) {
                continue;
            }
            if (light.kind == LightKind.OUTPUT_PIN) {
                double pin = AceStateParser.asDouble(value.get("value"),
                        Double.NaN);
                if (!Double.isNaN(pin)) {
                    snapshot.lightOn.put(light.objectName, pin > 0.02);
                }
            } else {
                Boolean on = ledIsOn(value.get("color_data"));
                if (on != null) {
                    snapshot.lightOn.put(light.objectName, on);
                }
            }
        }
        for (Fan fan : discovery.fans) {
            Map<String, Object> value =
                    AceStateParser.asMap(objects.get(fan.objectName));
            if (value == null) {
                continue;
            }
            double speed = AceStateParser.asDouble(value.get("speed"),
                    Double.NaN);
            if (!Double.isNaN(speed)) {
                snapshot.fanPercent.put(fan.objectName,
                        clampPercent((int) Math.round(speed * 100.0)));
            }
        }
        return snapshot;
    }

    private static void readHeater(Snapshot snapshot,
                                   Map<String, Object> objects, String name) {
        Map<String, Object> heater = AceStateParser.asMap(objects.get(name));
        if (heater == null) {
            return;
        }
        double temperature = AceStateParser.asDouble(
                heater.get("temperature"), Double.NaN);
        double target = AceStateParser.asDouble(
                heater.get("target"), Double.NaN);
        if (!Double.isNaN(temperature)) {
            snapshot.temperature.put(name, temperature);
        }
        if (!Double.isNaN(target)) {
            snapshot.target.put(name, target);
        }
    }

    /** color_data = [[r,g,b,w], ...] : allumé si un canal > 0. */
    static Boolean ledIsOn(Object colorData) {
        List<Object> chain = AceStateParser.asList(colorData);
        if (chain == null) {
            return null;
        }
        for (Object pixel : chain) {
            List<Object> channels = AceStateParser.asList(pixel);
            if (channels == null) {
                continue;
            }
            for (Object channel : channels) {
                double value = AceStateParser.asDouble(channel, 0);
                if (value > 0.02) {
                    return Boolean.TRUE;
                }
            }
        }
        return Boolean.FALSE;
    }

    /** Buse active : toolhead.extruder si connu, sinon première buse. */
    static String activeNozzle(Discovery discovery, Snapshot snapshot) {
        if (discovery == null || discovery.extruders.isEmpty()) {
            return "";
        }
        if (snapshot != null
                && discovery.extruders.contains(snapshot.activeExtruder)) {
            return snapshot.activeExtruder;
        }
        return discovery.extruders.get(0);
    }

    /** Libellé tête depuis un nom d'extrudeur : extruder1 -> T2. */
    static String nozzleLabel(String extruderName) {
        int number = extruderNumber(extruderName == null ? "" : extruderName);
        return number >= 0 && number < 90 ? "T" + (number + 1) : "";
    }

    // ---------------------------------------------------------- Libellés FR

    static String lightLabel(String configName) {
        String lower = configName.toLowerCase(Locale.ROOT);
        if (lower.contains("chamber") || lower.contains("cavity")) {
            return I18n.t("Lumière cavité");
        }
        if (lower.contains("case") || lower.contains("enclosure")) {
            return I18n.t("Lumière boîtier");
        }
        if (lower.contains("status")) {
            return I18n.t("Voyant d'état");
        }
        return I18n.t("Lumière");
    }

    /**
     * Nom français propre d'un ventilateur, jamais le nom technique
     * fan_generic en gros : Pièce, Cavité, Extraction, Circulation,
     * Capot, Filtration, Tête n, etc.
     */
    static String fanLabel(String configName) {
        String lower = configName.toLowerCase(Locale.ROOT);
        // Têtes numérotées : head0, tool1, extruder2, fan3...
        java.util.regex.Matcher head = java.util.regex.Pattern
                .compile("(?:head|tool|extruder|nozzle)[_ -]?(\\d)")
                .matcher(lower);
        if (head.find()) {
            return I18n.t("Tête ") + (Integer.parseInt(head.group(1)) + 1);
        }
        if (lower.contains("exhaust") || lower.contains("extraction")
                || lower.contains("outlet")) {
            return "Extraction";
        }
        if (lower.contains("circulat")) {
            return "Circulation";
        }
        if (lower.contains("chamber") || lower.contains("cavity")) {
            return I18n.t("Cavité");
        }
        if (lower.contains("top_cover") || lower.contains("topcover")
                || lower.contains("cover") || lower.contains("lid")
                || lower.contains("hood")) {
            return I18n.t("Capot");
        }
        if (lower.contains("aux")) {
            return I18n.t("Auxiliaire");
        }
        if (lower.contains("part") || lower.contains("model")
                || lower.contains("piece") || lower.contains("print")) {
            return I18n.t("Pièce");
        }
        if (lower.contains("nevermore") || lower.contains("filter")
                || lower.contains("carbon") || lower.contains("purifier")) {
            return "Filtration";
        }
        if (lower.contains("board") || lower.contains("mcu")
                || lower.contains("controller") || lower.contains("electronic")
                || lower.contains("mainboard")) {
            return I18n.t("Carte mère");
        }
        if (lower.contains("psu") || lower.contains("power")) {
            return I18n.t("Alimentation");
        }
        if (lower.contains("cooling")) {
            return I18n.t("Refroidissement");
        }
        // Repli : retirer fan_/…_fan puis franciser les mots connus,
        // "fan2" devient I18n.t("Ventilateur 2") plutôt que I18n.t("Ventilateur Fan2").
        String cleaned = lower
                .replaceAll("^fan[_ -]", "")
                .replaceAll("[_ -]fan$", "")
                .replace('_', ' ').replace('-', ' ').trim();
        java.util.regex.Matcher numbered = java.util.regex.Pattern
                .compile("^fan\\s*(\\d+)$").matcher(cleaned);
        if (numbered.matches()) {
            return I18n.t("Ventilateur ") + numbered.group(1);
        }
        if (cleaned.isEmpty() || "fan".equals(cleaned)) {
            return I18n.t("Ventilateur");
        }
        StringBuilder sb = new StringBuilder();
        for (String word : cleaned.split("\\s+")) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(translateWord(word));
        }
        String label = sb.toString().trim();
        if (label.isEmpty()) {
            return I18n.t("Ventilateur");
        }
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    private static String translateWord(String word) {
        switch (word) {
            case "fan": return "ventilateur";
            case "chamber": case "cavity": return I18n.t("cavité");
            case "exhaust": return "extraction";
            case "auxiliary": case "aux": return "auxiliaire";
            case "part": case "model": return I18n.t("pièce");
            case "cooling": return "refroidissement";
            case "cover": case "lid": case "hood": return "capot";
            case "top": return I18n.t("supérieur");
            case "bottom": return I18n.t("inférieur");
            case "front": return "avant";
            case "rear": case "back": return I18n.t("arrière");
            case "left": return "gauche";
            case "right": return "droit";
            case "filter": return "filtration";
            case "heater": return "chauffage";
            case "board": return "carte";
            case "power": return "alimentation";
            default: return word;
        }
    }

    /** "exhaust_fan" -> "Exhaust Fan" (repli lisible). */
    static String prettify(String configName) {
        String cleaned = configName.replace('_', ' ').replace('-', ' ').trim();
        if (cleaned.isEmpty()) {
            return configName;
        }
        StringBuilder sb = new StringBuilder();
        boolean capitalize = true;
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (c == ' ') {
                capitalize = true;
                sb.append(c);
            } else if (capitalize) {
                sb.append(Character.toUpperCase(c));
                capitalize = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
