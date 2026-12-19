package fr.fabrice.multiace;

import java.util.Arrays;
import java.util.List;

/**
 * Tests hors ligne de l'allumage automatique de la lumière de
 * chambre au lancement (v9.7, PrintLightLogic) : lumière réelle U1
 * « led cavity_led » découverte via /printer/objects/list, réglage
 * coupé, aucune lumière, priorité cavité, output_pin.
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/MiniJson.java \
 *       src/fr/fabrice/multiace/AceStateParser.java \
 *       src/fr/fabrice/multiace/QuickControlsLogic.java \
 *       src/fr/fabrice/multiace/PrintLightLogic.java \
 *       tests/PrintLightLogicTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.PrintLightLogicTest
 */
public final class PrintLightLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        cavityLedU1();
        settingOff();
        noLightNoCommand();
        primaryLightOnly();
        outputPinLight();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    /** Objets typiques U1 paxx12 : la lumière est led cavity_led. */
    private static void cavityLedU1() {
        String json = "{\"result\":{\"objects\":["
                + "\"print_stats\",\"toolhead\",\"extruder\",\"extruder1\","
                + "\"extruder2\",\"extruder3\",\"heater_bed\",\"fan\","
                + "\"fan_generic exhaust_fan\",\"led cavity_led\","
                + "\"output_pin beeper\",\"temperature_sensor chamber\","
                + "\"print_task_config\",\"gcode_macro PRINT_START\"]}}";
        List<String> commands =
                PrintLightLogic.turnOnCommandsFromListJson(true, json);
        check("cavity_led allumée (SET_LED exact)",
                commands.size() == 1
                        && "SET_LED LED=cavity_led RED=1 GREEN=1 BLUE=1 WHITE=1"
                                .equals(commands.get(0)));
        QuickControlsLogic.Discovery d =
                QuickControlsLogic.discoverFromListJson(json);
        check("cavity_led découverte principale, libellé cavité",
                d.lights.size() == 1
                        && "cavity_led".equals(d.lights.get(0).configName)
                        && "Lumière cavité".equals(d.lights.get(0).label));
    }

    private static void settingOff() {
        String json = "{\"result\":{\"objects\":[\"led cavity_led\"]}}";
        check("réglage coupé : aucune commande",
                PrintLightLogic.turnOnCommandsFromListJson(false, json)
                        .isEmpty()
                        && PrintLightLogic.turnOnCommands(false,
                                QuickControlsLogic.discover(
                                        Arrays.asList("led cavity_led")))
                                .isEmpty());
    }

    private static void noLightNoCommand() {
        check("aucune lumière : aucune commande",
                PrintLightLogic.turnOnCommands(true,
                        QuickControlsLogic.discover(Arrays.asList(
                                "print_stats", "extruder", "heater_bed",
                                "output_pin beeper", "fan"))).isEmpty());
        check("découverte absente/malformée : aucune commande",
                PrintLightLogic.turnOnCommands(true, null).isEmpty()
                        && PrintLightLogic.turnOnCommandsFromListJson(
                                true, "pas du json").isEmpty()
                        && PrintLightLogic.turnOnCommandsFromListJson(
                                true, null).isEmpty());
        // Un ventilateur/chauffage de cavité n'est pas une lumière.
        check("cavity_fan/heater exclus",
                PrintLightLogic.turnOnCommands(true,
                        QuickControlsLogic.discover(Arrays.asList(
                                "output_pin cavity_fan",
                                "output_pin cavity_heater_power")))
                        .isEmpty());
    }

    private static void primaryLightOnly() {
        // Voyant d'état et bandeau générique présents : seule la
        // lumière de cavité est allumée, une seule commande.
        List<String> commands = PrintLightLogic.turnOnCommands(true,
                QuickControlsLogic.discover(Arrays.asList(
                        "neopixel status_led", "led led_strip",
                        "led cavity_led", "extruder", "heater_bed")));
        check("cavité prioritaire, une seule commande",
                commands.size() == 1
                        && commands.get(0).startsWith(
                                "SET_LED LED=cavity_led "));
        // Nom classique d'autres machines : toujours découvert.
        List<String> chamber = PrintLightLogic.turnOnCommands(true,
                QuickControlsLogic.discover(
                        Arrays.asList("led chamber_light")));
        check("chamber_light toujours allumée",
                chamber.size() == 1
                        && chamber.get(0).startsWith(
                                "SET_LED LED=chamber_light "));
    }

    private static void outputPinLight() {
        List<String> pin = PrintLightLogic.turnOnCommands(true,
                QuickControlsLogic.discover(
                        Arrays.asList("output_pin caselight")));
        check("output_pin caselight : SET_PIN exact",
                pin.size() == 1
                        && "SET_PIN PIN=caselight VALUE=1".equals(pin.get(0)));
        // « cavity » seul suffit désormais à reconnaître la lumière.
        List<String> cavityPin = PrintLightLogic.turnOnCommands(true,
                QuickControlsLogic.discover(
                        Arrays.asList("output_pin cavity")));
        check("output_pin cavity reconnu",
                cavityPin.size() == 1
                        && "SET_PIN PIN=cavity VALUE=1"
                                .equals(cavityPin.get(0)));
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
