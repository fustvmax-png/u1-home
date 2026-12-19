package fr.fabrice.multiace;

import java.util.Arrays;
import java.util.List;

/**
 * Tests hors ligne de la vue native MultiACE et des contrôles
 * rapides : parsing ACE (variantes), commandes exactes, découverte
 * lumière/ventilateurs, bornes températures, réponses malformées.
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/MiniJson.java \
 *       src/fr/fabrice/multiace/AceStateParser.java \
 *       src/fr/fabrice/multiace/QuickControlsLogic.java \
 *       tests/AceQuickControlsTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.AceQuickControlsTest
 */
public final class AceQuickControlsTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        aceFullState();
        aceVariants();
        aceMalformed();
        aceCommands();
        aceCandidateHeads();
        discovery();
        quickCommandsAndBounds();
        quickQueryParsing();
        fanLabelsFrench();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------- ACE

    private static void aceFullState() {
        String json = "{\"mode\":\"multi\",\"display_index_base\":1,"
                + "\"swap_in_progress\":false,\"active_ace\":1,"
                + "\"aces\":["
                + "{\"idx\":0,\"connected\":true,\"protocol\":\"v1\","
                + "\"slots\":["
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#e53935\","
                + "\"brand\":\"MarqueA\",\"source\":\"rfid\"},"
                + "{\"state\":\"empty\"},"
                + "{\"state\":\"ready\",\"material\":\"PETG\",\"color\":255,"
                + "\"source\":\"derived\"},"
                + "{\"state\":\"ready\",\"material\":\"ASA\",\"color\":\"43A047\","
                + "\"brand\":\"MarqueB\",\"subtype\":\"CF\",\"source\":\"override\"}]},"
                + "{\"idx\":1,\"connected\":true,\"protocol\":\"v2\","
                + "\"humidity\":32.4,\"temp\":28.2,"
                + "\"dryer\":{\"active\":true,\"temp\":44.6,\"target\":50,"
                + "\"remaining\":4800},"
                + "\"slots\":[{\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#F4E2C1\",\"source\":\"rfid\"}]}"
                + "],"
                + "\"toolheads\":["
                + "{\"material\":\"PLA\",\"color\":\"#E53935\",\"ace\":0,\"slot\":0,"
                + "\"loaded\":true},"
                + "{\"loaded\":false},"
                + "{\"material\":\"PETG\",\"source\":{\"ace\":0,\"slot\":2}},"
                + "{\"material\":\"ASA\",\"ace\":0,\"slot\":3}],"
                + "\"head_source\":[{\"ace\":0,\"slot\":0},null,"
                + "{\"ace\":0,\"slot\":2},{\"ace\":0,\"slot\":3}]}";
        AceStateParser.State s = AceStateParser.parse(json);
        check("ace parseOk", s.parseOk && s.hasData());
        check("ace mode/base", "multi".equals(s.mode)
                && s.displayIndexBase == 1 && s.displayIndexBaseKnown
                && s.displayIndex(0) == 1 && s.displayIndex(3) == 4);
        check("ace pas de swap", s.swapKnown && !s.swapInProgress);
        check("ace actif", s.activeAceIndex == 1);
        check("ace unités", s.aces.size() == 2
                && s.aces.get(0).connected && "v1".equals(s.aces.get(0).protocol));
        AceStateParser.Slot slot0 = s.aces.get(0).slots.get(0);
        check("ace slot0", slot0.aceIndex == 0 && slot0.slotIndex == 0
                && slot0.isOccupied() && !slot0.isEmpty()
                && "PLA".equals(slot0.material)
                && "#E53935".equals(slot0.color)
                && "MarqueA".equals(slot0.brand)
                && "rfid".equals(slot0.source));
        check("ace slot vide", s.aces.get(0).slots.get(1).isEmpty()
                && !s.aces.get(0).slots.get(1).isOccupied());
        check("ace couleur nombre", "#0000FF".equals(
                s.aces.get(0).slots.get(2).color));
        check("ace couleur sans #", "#43A047".equals(
                s.aces.get(0).slots.get(3).color)
                && "CF".equals(s.aces.get(0).slots.get(3).subtype));
        AceStateParser.AceUnit ace1 = s.aces.get(1);
        check("ace humidité/temp", Math.abs(ace1.humidity - 32.4) < 0.01
                && Math.abs(ace1.temperature - 28.2) < 0.01);
        check("ace séchage", ace1.dryer.known && ace1.dryer.activeKnown
                && ace1.dryer.active
                && Math.abs(ace1.dryer.temperature - 44.6) < 0.01
                && ace1.dryer.target == 50
                && ace1.dryer.remainingSeconds == 4800);
        check("ace têtes", s.toolheads.size() == 4
                && s.toolheadAt(0).hasFilament()
                && s.toolheadAt(0).sourceAce == 0
                && s.toolheadAt(0).sourceSlot == 0
                && !s.toolheadAt(1).hasFilament()
                && s.toolheadAt(2).sourceAce == 0
                && s.toolheadAt(2).sourceSlot == 2);
        check("ace headFedBy", s.headFedBy(0, 2) == 2 && s.headFedBy(1, 0) == -1);
        check("ace libellés", "Prêt".equals(AceStateParser.slotStateLabel("ready"))
                && "Vide".equals(AceStateParser.slotStateLabel("empty"))
                && "RFID".equals(AceStateParser.sourceLabel("rfid"))
                && "Déduit (à vérifier)".equals(
                        AceStateParser.sourceLabel("derived"))
                && "Mode Multi".equals(AceStateParser.modeLabel("multi")));
    }

    private static void aceVariants() {
        // Enveloppe result, champs alternatifs, dryer chaîne, couleurs
        // tableau/objet/courte, identité nichée, head_ace objet.
        String json = "{\"result\":{\"mode\":\"head\",\"display_index_base\":0,"
                + "\"swap_phase\":\"load\","
                + "\"head_ace\":{\"0\":0,\"1\":0,\"2\":1,\"3\":1},"
                + "\"units\":[{\"index\":0,\"unit_present\":false,"
                + "\"unit_name\":\"Atelier\",\"kind\":\"v2\","
                + "\"humidity_percent\":\"41\",\"temperature\":26,"
                + "\"dryer\":\"running\","
                + "\"lanes\":["
                + "{\"status\":\"present\",\"type\":\"TPU\","
                + "\"colour\":[1.0,0.5,0.0],\"manufacturer\":\"M\"},"
                + "{\"status\":\"ready\",\"filament\":{\"material\":\"PLA\","
                + "\"color\":\"#abc\",\"brand\":\"N\"}},"
                + "{\"status\":\"ready\",\"material\":\"ABS\","
                + "\"color\":{\"r\":255,\"g\":0,\"b\":128}}]}]}}";
        AceStateParser.State s = AceStateParser.parse(json);
        check("variantes enveloppe", s.parseOk && s.aces.size() == 1);
        check("variantes base 0", s.displayIndexBase == 0
                && s.displayIndex(0) == 0);
        check("variantes swap_phase", s.swapInProgress
                && "load".equals(s.swapPhase));
        AceStateParser.AceUnit unit = s.aces.get(0);
        check("variantes unité", !unit.connected && unit.connectedKnown
                && "Atelier".equals(unit.name) && "v2".equals(unit.protocol)
                && unit.humidity == 41 && unit.temperature == 26);
        check("variantes dryer chaîne", unit.dryer.known && unit.dryer.active);
        check("variantes couleur tableau", "#FF8000".equals(
                unit.slots.get(0).color)
                && "TPU".equals(unit.slots.get(0).material)
                && unit.slots.get(0).isOccupied());
        check("variantes identité nichée", "PLA".equals(unit.slots.get(1).material)
                && "#AABBCC".equals(unit.slots.get(1).color)
                && "N".equals(unit.slots.get(1).brand));
        check("variantes couleur objet", "#FF0080".equals(
                unit.slots.get(2).color));
        check("variantes head_ace", s.headAceKnown
                && s.headAce[0] == 0 && s.headAce[2] == 1);

        // head_source seul (sans toolheads) + matériau complété du slot.
        String headSourceOnly = "{\"aces\":[{\"slots\":["
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#111111\"},"
                + "{\"state\":\"ready\",\"material\":\"PETG\",\"color\":\"#222222\"}]}],"
                + "\"head_source\":[{\"ace\":0,\"slot\":1},null]}";
        AceStateParser.State s2 = AceStateParser.parse(headSourceOnly);
        check("head_source seul", s2.toolheads.size() == 2
                && s2.toolheadAt(0).hasFilament()
                && "PETG".equals(s2.toolheadAt(0).material)
                && "#222222".equals(s2.toolheadAt(0).color)
                && !s2.toolheadAt(1).hasFilament());
        check("base par défaut 1", s2.displayIndexBase == 1
                && !s2.displayIndexBaseKnown);

        // Dryer plat + booléen, swap objet.
        String flat = "{\"swap\":{\"in_progress\":true,\"phase\":\"unload\"},"
                + "\"aces\":[{\"dryer_active\":false,\"dryer_temp\":30,"
                + "\"slots\":[]}]}";
        AceStateParser.State s3 = AceStateParser.parse(flat);
        check("dryer plat", s3.aces.get(0).dryer.known
                && s3.aces.get(0).dryer.activeKnown
                && !s3.aces.get(0).dryer.active
                && s3.aces.get(0).dryer.temperature == 30);
        check("swap objet", s3.swapInProgress && "unload".equals(s3.swapPhase));
    }

    private static void aceMalformed() {
        String[] garbage = {null, "", "pas du json", "[]", "42", "\"texte\"",
                "{\"aces\":", "{\"aces\":\"non\"}", "{\"aces\":[42,null]}",
                "{\"toolheads\":[{\"material\":42,\"color\":\"rouge\"}]}"};
        for (int i = 0; i < garbage.length; i++) {
            AceStateParser.State s = AceStateParser.parse(garbage[i]);
            check("malformé " + i + " sans plantage", s != null);
        }
        check("malformé parseOk faux",
                !AceStateParser.parse("pas du json").parseOk
                && !AceStateParser.parse("[]").parseOk
                && !AceStateParser.parse(null).hasData());
        AceStateParser.State empty = AceStateParser.parse("{}");
        check("vide propre", empty.parseOk && !empty.hasData()
                && empty.aces.isEmpty() && empty.toolheads.isEmpty());
        AceStateParser.State odd = AceStateParser.parse(
                "{\"toolheads\":[{\"material\":42,\"color\":\"rouge\"}]}");
        check("types inattendus tolérés", odd.toolheads.size() == 1
                && odd.toolheads.get(0).color.isEmpty());
        check("couleur illisible", "".equals(AceStateParser.normalizeColor("rouge"))
                && "".equals(AceStateParser.normalizeColor(null))
                && "#FF0000".equals(AceStateParser.normalizeColor("#f00")));
        check("print_stats parsing",
                "printing".equals(AceStateParser.parsePrintState(
                        "{\"result\":{\"status\":{\"print_stats\":"
                                + "{\"state\":\"printing\"}}}}"))
                && "".equals(AceStateParser.parsePrintState("nimporte"))
                && AceStateParser.isPrintActive("printing")
                && AceStateParser.isPrintActive("paused")
                && !AceStateParser.isPrintActive("standby")
                && !AceStateParser.isPrintActive(""));
        check("erreur Moonraker", "Printer is busy".equals(
                AceStateParser.errorMessage(
                        "{\"error\":{\"message\":\"Printer is busy\"}}"))
                && "".equals(AceStateParser.errorMessage("pas du json")));
    }

    private static void aceCommands() {
        // Syntaxe documentée ENGINE_API : indices 0-based sur le fil.
        check("ACE_LOAD_HEAD exact", "ACE_LOAD_HEAD HEAD=0 ACE=1 SLOT=0".equals(
                AceStateParser.loadCommand(0, 1, 0)));
        check("ACE_LOAD_HEAD T4", "ACE_LOAD_HEAD HEAD=3 ACE=3 SLOT=3".equals(
                AceStateParser.loadCommand(3, 3, 3)));
        check("ACE_UNLOAD_HEAD exact", "ACE_UNLOAD_HEAD HEAD=2".equals(
                AceStateParser.unloadCommand(2)));
        check("URL gcode encodée",
                ("http://printer.local/printer/gcode/script?script="
                        + "ACE_LOAD_HEAD%20HEAD%3D0%20ACE%3D1%20SLOT%3D0")
                        .equals(AceStateParser.gcodeScriptUrl(
                                "http://printer.local",
                                AceStateParser.loadCommand(0, 1, 0))));
        check("indices hors limites refusés",
                throwsIllegal(new Runnable() {
                    @Override public void run() {
                        AceStateParser.loadCommand(4, 0, 0);
                    }
                }) && throwsIllegal(new Runnable() {
                    @Override public void run() {
                        AceStateParser.loadCommand(0, -1, 0);
                    }
                }) && throwsIllegal(new Runnable() {
                    @Override public void run() {
                        AceStateParser.unloadCommand(-1);
                    }
                }));
    }

    private static void aceCandidateHeads() {
        AceStateParser.State multi = AceStateParser.parse(
                "{\"mode\":\"multi\",\"aces\":[{\"slots\":[]}]}");
        check("multi : slot N -> tête N",
                AceStateParser.candidateHeads(multi, 1, 2).equals(
                        Arrays.asList(2)));
        AceStateParser.State head = AceStateParser.parse(
                "{\"mode\":\"head\",\"head_ace\":[0,0,1,1],"
                        + "\"aces\":[{\"slots\":[]}]}");
        check("head : têtes câblées ACE0",
                AceStateParser.candidateHeads(head, 0, 3).equals(
                        Arrays.asList(0, 1)));
        check("head : têtes câblées ACE1",
                AceStateParser.candidateHeads(head, 1, 0).equals(
                        Arrays.asList(2, 3)));
        AceStateParser.State unknown = AceStateParser.parse(
                "{\"aces\":[{\"slots\":[]}]}");
        check("mode inconnu : choix T1-T4",
                AceStateParser.candidateHeads(unknown, 0, 0).equals(
                        Arrays.asList(0, 1, 2, 3)));
        AceStateParser.State normal = AceStateParser.parse(
                "{\"mode\":\"normal\",\"aces\":[{\"slots\":[]}]}");
        check("normal : choix T1-T4",
                AceStateParser.candidateHeads(normal, 0, 1).size() == 4);
        AceStateParser.State headUnwired = AceStateParser.parse(
                "{\"mode\":\"head\",\"head_ace\":[0,0,0,0],"
                        + "\"aces\":[{\"slots\":[]}]}");
        check("head : unité sans tête câblée",
                AceStateParser.candidateHeads(headUnwired, 1, 0).isEmpty());
    }

    // ---------------------------------------------------- Contrôles rapides

    private static void discovery() {
        String json = "{\"result\":{\"objects\":["
                + "\"print_stats\",\"toolhead\",\"extruder\",\"extruder1\","
                + "\"extruder2\",\"extruder3\",\"heater_bed\",\"fan\","
                + "\"fan_generic exhaust_fan\",\"fan_generic chamber_fan\","
                + "\"fan_generic hotend_fan\",\"heater_fan nozzle\","
                + "\"controller_fan board\",\"led chamber_light\","
                + "\"output_pin beeper\",\"output_pin caselight\","
                + "\"neopixel status_led\",\"temperature_sensor chamber\","
                + "\"ace\",\"gcode_macro PRINT_START\"]}}";
        QuickControlsLogic.Discovery d =
                QuickControlsLogic.discoverFromListJson(json);
        check("découverte extrudeurs", d.extruders.equals(Arrays.asList(
                "extruder", "extruder1", "extruder2", "extruder3"))
                && d.hasBed);
        check("découverte ventilateurs", d.fans.size() == 3
                && "fan".equals(d.fans.get(0).objectName)
                && !d.fans.get(0).generic);
        boolean hasExhaust = false;
        boolean hasHotend = false;
        for (QuickControlsLogic.Fan fan : d.fans) {
            hasExhaust |= "exhaust_fan".equals(fan.configName);
            hasHotend |= fan.configName.contains("hotend");
        }
        check("découverte fan_generic pertinents", hasExhaust && !hasHotend);
        check("découverte lumières triées", d.lights.size() == 3
                && "chamber_light".equals(d.lights.get(0).configName)
                && d.lights.get(0).kind == QuickControlsLogic.LightKind.LED);
        boolean hasBeeper = false;
        boolean hasCaselightPin = false;
        for (QuickControlsLogic.Light light : d.lights) {
            hasBeeper |= "beeper".equals(light.configName);
            hasCaselightPin |= "caselight".equals(light.configName)
                    && light.kind == QuickControlsLogic.LightKind.OUTPUT_PIN;
        }
        check("découverte output_pin filtrés", !hasBeeper && hasCaselightPin);
        check("découverte queryObjects", d.queryObjects().contains("print_stats")
                && d.queryObjects().contains("led chamber_light")
                && d.queryObjects().contains("fan_generic exhaust_fan")
                && d.queryObjects().contains("heater_bed"));

        // Aucun objet commandable : découverte vide propre.
        QuickControlsLogic.Discovery empty = QuickControlsLogic.discover(
                Arrays.asList("print_stats", "toolhead", "mcu"));
        check("découverte vide", empty.isEmpty()
                && empty.lights.isEmpty() && empty.fans.isEmpty()
                && empty.extruders.isEmpty() && !empty.hasBed);
        check("découverte malformée",
                QuickControlsLogic.discoverFromListJson("pas du json").isEmpty()
                && QuickControlsLogic.discoverFromListJson(null).isEmpty()
                && QuickControlsLogic.discover(null).isEmpty());

        // output_pin lumière seule + fan_generic seul (pas de [fan]).
        QuickControlsLogic.Discovery pinOnly = QuickControlsLogic.discover(
                Arrays.asList("output_pin chamber_lamp",
                        "fan_generic aux_fan", "extruder", "heater_bed"));
        check("découverte pin/fan_generic seuls", pinOnly.lights.size() == 1
                && pinOnly.lights.get(0).kind
                        == QuickControlsLogic.LightKind.OUTPUT_PIN
                && "Lumière cavité".equals(pinOnly.lights.get(0).label)
                && pinOnly.fans.size() == 1 && pinOnly.fans.get(0).generic
                && "Auxiliaire".equals(pinOnly.fans.get(0).label));
        QuickControlsLogic.Discovery notLights = QuickControlsLogic.discover(
                Arrays.asList("output_pin chamber_fan",
                        "output_pin chamber_heater_power",
                        "led chamber_light"));
        check("output_pin non-lumière exclus", notLights.lights.size() == 1
                && "chamber_light".equals(notLights.lights.get(0).configName));
        check("noms lumière", QuickControlsLogic.isLightName("chamber_light")
                && QuickControlsLogic.isLightName("desk_lamp")
                && QuickControlsLogic.isLightName("led_strip")
                && !QuickControlsLogic.isLightName("beeper")
                && !QuickControlsLogic.isLightName("power_relay"));
    }

    private static void quickCommandsAndBounds() {
        QuickControlsLogic.Discovery d = QuickControlsLogic.discover(
                Arrays.asList("led chamber_light", "output_pin caselight",
                        "fan", "fan_generic exhaust_fan",
                        "extruder", "extruder1", "heater_bed"));
        QuickControlsLogic.Light led = d.lights.get(0);
        QuickControlsLogic.Light pin = null;
        for (QuickControlsLogic.Light light : d.lights) {
            if (light.kind == QuickControlsLogic.LightKind.OUTPUT_PIN) {
                pin = light;
            }
        }
        check("SET_LED on/off exact",
                "SET_LED LED=chamber_light RED=1 GREEN=1 BLUE=1 WHITE=1"
                        .equals(QuickControlsLogic.lightCommand(led, true))
                && "SET_LED LED=chamber_light RED=0 GREEN=0 BLUE=0 WHITE=0"
                        .equals(QuickControlsLogic.lightCommand(led, false)));
        check("SET_PIN exact", pin != null
                && "SET_PIN PIN=caselight VALUE=1".equals(
                        QuickControlsLogic.lightCommand(pin, true))
                && "SET_PIN PIN=caselight VALUE=0".equals(
                        QuickControlsLogic.lightCommand(pin, false)));

        QuickControlsLogic.Fan partFan = d.fans.get(0);
        QuickControlsLogic.Fan exhaust = d.fans.get(1);
        check("M106 fan exact", "M106 S128".equals(
                QuickControlsLogic.fanCommand(partFan, 50))
                && "M106 S255".equals(QuickControlsLogic.fanCommand(partFan, 100))
                && "M106 S0".equals(QuickControlsLogic.fanCommand(partFan, 0)));
        check("SET_FAN_SPEED exact",
                "SET_FAN_SPEED FAN=exhaust_fan SPEED=0.5".equals(
                        QuickControlsLogic.fanCommand(exhaust, 50))
                && "SET_FAN_SPEED FAN=exhaust_fan SPEED=0.33".equals(
                        QuickControlsLogic.fanCommand(exhaust, 33))
                && "SET_FAN_SPEED FAN=exhaust_fan SPEED=1".equals(
                        QuickControlsLogic.fanCommand(exhaust, 100))
                && "SET_FAN_SPEED FAN=exhaust_fan SPEED=0".equals(
                        QuickControlsLogic.fanCommand(exhaust, 0))
                && "SET_FAN_SPEED FAN=exhaust_fan SPEED=0.05".equals(
                        QuickControlsLogic.fanCommand(exhaust, 5)));
        check("ventilateur borné", "M106 S255".equals(
                QuickControlsLogic.fanCommand(partFan, 150))
                && "M106 S0".equals(QuickControlsLogic.fanCommand(partFan, -20)));

        check("SET_HEATER_TEMPERATURE buse exact",
                "SET_HEATER_TEMPERATURE HEATER=extruder1 TARGET=210".equals(
                        QuickControlsLogic.heaterCommand("extruder1", 210))
                && "SET_HEATER_TEMPERATURE HEATER=extruder TARGET=0".equals(
                        QuickControlsLogic.heaterCommand("extruder", 0)));
        check("SET_HEATER_TEMPERATURE plateau exact",
                "SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=60".equals(
                        QuickControlsLogic.heaterCommand("heater_bed", 60)));
        check("bornes températures",
                QuickControlsLogic.clampNozzleTarget(350) == 300
                && QuickControlsLogic.clampNozzleTarget(-10) == 0
                && QuickControlsLogic.clampBedTarget(200) == 110
                && QuickControlsLogic.clampBedTarget(-5) == 0
                && "SET_HEATER_TEMPERATURE HEATER=extruder TARGET=300".equals(
                        QuickControlsLogic.heaterCommand("extruder", 999))
                && "SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=110".equals(
                        QuickControlsLogic.heaterCommand("heater_bed", 999)));
        check("pas +/- borné",
                QuickControlsLogic.stepTarget(295, 5, 0, 300) == 300
                && QuickControlsLogic.stepTarget(300, 5, 0, 300) == 300
                && QuickControlsLogic.stepTarget(0, -5, 0, 110) == 0
                && QuickControlsLogic.stepTarget(60, 5, 0, 110) == 65);
        check("chauffage inconnu refusé", throwsIllegal(new Runnable() {
            @Override public void run() {
                QuickControlsLogic.heaterCommand("heater_generic chamber", 50);
            }
        }) && throwsIllegal(new Runnable() {
            @Override public void run() {
                QuickControlsLogic.heaterCommand("output_pin caselight", 1);
            }
        }));
    }

    private static void quickQueryParsing() {
        QuickControlsLogic.Discovery d = QuickControlsLogic.discover(
                Arrays.asList("led chamber_light", "output_pin caselight",
                        "fan", "fan_generic exhaust_fan",
                        "extruder", "extruder1", "heater_bed"));
        String url = QuickControlsLogic.objectsQueryUrl(
                "http://printer.local", d.queryObjects());
        check("URL query", url.startsWith(
                "http://printer.local/printer/objects/query?print_stats=state")
                && url.contains("toolhead=extruder")
                && url.contains("extruder1=temperature,target")
                && url.contains("heater_bed=temperature,target")
                && url.contains("led%20chamber_light=color_data")
                && url.contains("output_pin%20caselight=value")
                && url.contains("fan=speed")
                && url.contains("fan_generic%20exhaust_fan=speed"));

        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\"},"
                + "\"toolhead\":{\"extruder\":\"extruder1\"},"
                + "\"extruder\":{\"temperature\":25.0,\"target\":0},"
                + "\"extruder1\":{\"temperature\":209.6,\"target\":210},"
                + "\"heater_bed\":{\"temperature\":59.7,\"target\":60},"
                + "\"led chamber_light\":{\"color_data\":[[1,1,1,1]]},"
                + "\"output_pin caselight\":{\"value\":0},"
                + "\"fan\":{\"speed\":0.5},"
                + "\"fan_generic exhaust_fan\":{\"speed\":1.0}"
                + "}}}";
        QuickControlsLogic.Snapshot s =
                QuickControlsLogic.parseQueryJson(json, d);
        check("query parseOk", s.parseOk && "printing".equals(s.printState));
        check("query buse active", "extruder1".equals(
                QuickControlsLogic.activeNozzle(d, s))
                && "T2".equals(QuickControlsLogic.nozzleLabel("extruder1"))
                && Math.abs(s.temperatureOf("extruder1") - 209.6) < 0.01
                && s.targetOf("extruder1") == 210);
        check("query plateau", Math.abs(s.temperatureOf("heater_bed") - 59.7) < 0.01
                && s.targetOf("heater_bed") == 60);
        check("query lumières", Boolean.TRUE.equals(
                s.lightOn.get("led chamber_light"))
                && Boolean.FALSE.equals(s.lightOn.get("output_pin caselight")));
        check("query ventilateurs", s.fanPercent.get("fan") == 50
                && s.fanPercent.get("fan_generic exhaust_fan") == 100);

        // LED éteinte, valeurs absentes, réponse malformée.
        String off = "{\"result\":{\"status\":{"
                + "\"led chamber_light\":{\"color_data\":[[0,0,0,0],[0,0,0,0]]}}}}";
        QuickControlsLogic.Snapshot sOff =
                QuickControlsLogic.parseQueryJson(off, d);
        check("query LED éteinte", Boolean.FALSE.equals(
                sOff.lightOn.get("led chamber_light"))
                && Double.isNaN(sOff.temperatureOf("extruder"))
                && sOff.fanPercent.isEmpty());
        QuickControlsLogic.Snapshot garbage =
                QuickControlsLogic.parseQueryJson("pas du json", d);
        check("query malformée", !garbage.parseOk
                && garbage.printState.isEmpty()
                && "extruder".equals(QuickControlsLogic.activeNozzle(d, garbage)));
        check("query découverte nulle",
                QuickControlsLogic.parseQueryJson(json, null).parseOk);
        List<String> none = Arrays.asList("print_stats");
        check("buse active sans extrudeur", "".equals(
                QuickControlsLogic.activeNozzle(
                        QuickControlsLogic.discover(none), s)));
    }

    private static boolean throwsIllegal(Runnable runnable) {
        try {
            runnable.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

/** Noms français propres, jamais le nom technique en gros. */
    private static void fanLabelsFrench() {
        check("exhaust_fan -> Extraction",
                "Extraction".equals(QuickControlsLogic.fanLabel("exhaust_fan")));
        check("chamber_fan -> Cavité",
                "Cavité".equals(QuickControlsLogic.fanLabel("chamber_fan")));
        check("circulation_fan -> Circulation",
                "Circulation".equals(
                        QuickControlsLogic.fanLabel("circulation_fan")));
        check("aux_fan -> Auxiliaire",
                "Auxiliaire".equals(QuickControlsLogic.fanLabel("aux_fan")));
        check("part_cooling -> Pièce",
                "Pièce".equals(QuickControlsLogic.fanLabel("part_cooling_fan")));
        check("top_cover_fan -> Capot",
                "Capot".equals(QuickControlsLogic.fanLabel("top_cover_fan")));
        check("nevermore -> Filtration",
                "Filtration".equals(QuickControlsLogic.fanLabel("nevermore")));
        check("head2_fan -> Tête 3",
                "Tête 3".equals(QuickControlsLogic.fanLabel("head2_fan")));
        check("fan2 -> Ventilateur 2",
                "Ventilateur 2".equals(QuickControlsLogic.fanLabel("fan2")));
        check("rear_exhaust -> Extraction",
                "Extraction".equals(
                        QuickControlsLogic.fanLabel("rear_exhaust_fan")));
        check("board_fan -> Carte mère",
                "Carte mère".equals(QuickControlsLogic.fanLabel("board_fan")));
        check("inconnu lisible sans fan_generic",
                !QuickControlsLogic.fanLabel("side_blower")
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains("fan_generic"));
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
