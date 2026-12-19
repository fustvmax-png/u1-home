package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Logique pure de l'allumage automatique de la lumière de chambre
 * au lancement d'une impression depuis l'application (v9.7).
 *
 * Cause du retour « lumière éteinte pendant l'impression » : ni le
 * profil Orca embarqué (machine_start_gcode = PRINT_START, aucune
 * commande LED) ni l'application n'allumaient la lumière ; le
 * firmware U1 ne l'allume de lui-même que pour le timelapse ou la
 * détection d'erreur. La lumière réelle de l'U1 est l'objet Klipper
 * « led cavity_led » (commande SET_LED LED=cavity_led WHITE=1),
 * mais on ne la code pas en dur : elle est découverte via
 * /printer/objects/list comme les contrôles rapides
 * (QuickControlsLogic), donc un autre nom de lumière continue de
 * marcher et aucune commande n'est envoyée si la machine n'expose
 * aucune lumière.
 *
 * Seule la lumière principale (la mieux classée par la découverte,
 * cavité d'abord) est allumée : pas les voyants d'état ni les
 * éclairages secondaires éventuels.
 *
 * Sans dépendance Android : testé hors ligne.
 */
final class PrintLightLogic {

    private PrintLightLogic() {
    }

    /**
     * Commandes G-code à envoyer juste avant le lancement, selon le
     * réglage « Allumer la lumière à l'impression » (activé par
     * défaut côté préférences). Liste vide si le réglage est coupé,
     * si aucune lumière n'est découverte ou si la découverte est
     * absente : le lancement ne doit jamais dépendre de la lumière.
     */
    static List<String> turnOnCommands(boolean settingEnabled,
                                       QuickControlsLogic.Discovery discovery) {
        if (!settingEnabled || discovery == null
                || discovery.lights.isEmpty()) {
            return Collections.emptyList();
        }
        QuickControlsLogic.Light primary = discovery.lights.get(0);
        try {
            List<String> commands = new ArrayList<>();
            commands.add(QuickControlsLogic.lightCommand(primary, true));
            return commands;
        } catch (IllegalArgumentException e) {
            // Lumière sans nom exploitable : ne rien envoyer.
            return Collections.emptyList();
        }
    }

    /** Même décision depuis le corps JSON de /printer/objects/list. */
    static List<String> turnOnCommandsFromListJson(boolean settingEnabled,
                                                   String objectsListJson) {
        if (!settingEnabled) {
            return Collections.emptyList();
        }
        return turnOnCommands(true,
                QuickControlsLogic.discoverFromListJson(objectsListJson));
    }
}
