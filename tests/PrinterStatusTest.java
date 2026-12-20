package fr.fabrice.multiace;

/**
 * Tests hors ligne du parsing Moonraker et des calculs du tableau de bord.
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/MiniJson.java \
 *       src/fr/fabrice/multiace/PrinterStatus.java tests/PrinterStatusTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.PrinterStatusTest
 */
public final class PrinterStatusTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        printing();
        paused();
        standbyAndMissingFields();
        aceMerge();
        aceMergeHome79();
        printTaskConfig();
        formatting();
        interpolation();
        screenRemaining();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void printing() {
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"filename\":\"piece.gcode\","
                + "\"print_duration\":3600,\"total_duration\":3700,"
                + "\"info\":{\"current_layer\":42,\"total_layer\":120}},"
                + "\"virtual_sdcard\":{\"progress\":0.5},"
                + "\"display_status\":{\"progress\":0.49},"
                + "\"toolhead\":{\"extruder\":\"extruder1\"},"
                + "\"extruder\":{\"temperature\":25.2,\"target\":0},"
                + "\"extruder1\":{\"temperature\":209.6,\"target\":210},"
                + "\"extruder2\":{\"temperature\":24.8,\"target\":0},"
                + "\"extruder3\":{\"temperature\":25.0,\"target\":0},"
                + "\"heater_bed\":{\"temperature\":59.7,\"target\":60},"
                + "\"temperature_sensor chamber\":{\"temperature\":34.4}"
                + "}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        check("state", "printing".equals(s.state));
        check("label écran 49 %", "Occupé • 49 %".equals(s.stateLabel()));
        check("filename", "piece.gcode".equals(s.filename));
        check("layers", s.currentLayer == 42 && s.totalLayer == 120);
        check("progress écran prioritaire", s.progressPercent() == 49
                && Math.abs(s.fileProgress - 0.5) < 1e-9);
        // Sans estimated_time : repli progression, 3600/0,49-3600.
        check("remaining repli", Math.abs(s.remainingSeconds()
                - (3600 / 0.49 - 3600)) < 1);
        check("toolheads", s.toolheads.size() == 4);
        check("active", s.activeToolhead == 1);
        check("temp T2", Math.abs(s.toolheads.get(1).temperature - 209.6) < 0.01);
        check("bed", Math.abs(s.bedTemperature - 59.7) < 0.01 && s.bedTarget == 60);
        check("chamber", s.hasChamber && Math.abs(s.chamberTemperature - 34.4) < 0.01);
        check("finish clock format", s.estimatedFinishClock(0).matches("\\d{2}:\\d{2}"));
    }

    private static void paused() {
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"paused\",\"filename\":\"a.gcode\","
                + "\"print_duration\":600,\"total_duration\":900,\"info\":{}},"
                + "\"virtual_sdcard\":{\"progress\":0.25}"
                + "}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        check("paused label", "En pause".equals(s.stateLabel()));
        check("paused remaining", Math.abs(s.remainingSeconds() - 1800) < 1);
        check("paused layers absentes", s.currentLayer == -1 && s.totalLayer == -1);
        check("paused pas de têtes", s.toolheads.isEmpty() && s.activeToolhead == -1);
        check("paused pas de cavité", !s.hasChamber);
    }

    private static void standbyAndMissingFields() {
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"standby\",\"filename\":\"\","
                + "\"print_duration\":0,\"total_duration\":0},"
                + "\"virtual_sdcard\":{\"progress\":0}"
                + "}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        check("standby label", "Libre".equals(s.stateLabel()));
        check("standby remaining inconnu", s.remainingSeconds() == -1);
        check("standby finish —", "—".equals(s.estimatedFinishClock(0)));

        // Progression 0 en impression : pas d'estimation inventée.
        String start = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":5},"
                + "\"virtual_sdcard\":{\"progress\":0}}}}";
        check("début remaining inconnu",
                PrinterStatus.fromMoonrakerJson(start).remainingSeconds() == -1);

        // Réponse quasi vide : aucun plantage, valeurs neutres.
        PrinterStatus empty = PrinterStatus.fromMoonrakerJson("{\"result\":{\"status\":{}}}");
        check("vide", empty.state.isEmpty() && empty.progressPercent() == -1
                && empty.toolheads.isEmpty());
        PrinterStatus garbage = PrinterStatus.fromMoonrakerJson("{}");
        check("sans result", garbage != null && garbage.state.isEmpty());

        // display_status seul.
        String displayOnly = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":100},"
                + "\"display_status\":{\"progress\":0.2}}}}";
        check("display progress",
                PrinterStatus.fromMoonrakerJson(displayOnly).progressPercent() == 20);
    }

    private static void aceMerge() {
        String moonraker = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"standby\"},"
                + "\"extruder\":{\"temperature\":25},\"extruder1\":{\"temperature\":26}"
                + "}}}";
        // Forme réelle mUlt1ACE+ : toolheads avec source ace/slot,
        // identité effective dans aces[].slots[].
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(moonraker);
        s.mergeAceStateJson("{\"aces\":[{\"index\":0,\"slots\":["
                + "{\"index\":0,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#8A8D93\"},"
                + "{\"index\":1,\"state\":\"ready\",\"material\":\"PETG\","
                + "\"color\":\"#E53935\"}]}],"
                + "\"toolheads\":[{\"index\":0,\"ace\":0,\"slot\":0},"
                + "{\"index\":1,\"ace\":0,\"slot\":1}]}");
        check("ace tete alimentee", s.toolheads.get(0).aceFed
                && s.toolheads.get(1).aceFed);
        check("ace couleur slot", "#8A8D93".equals(s.toolheads.get(0).color)
                && "#E53935".equals(s.toolheads.get(1).color));
        check("ace materiau slot", "PLA".equals(s.toolheads.get(0).material)
                && "PETG".equals(s.toolheads.get(1).material));
        check("ace source", "ace".equals(s.toolheads.get(0).filamentSource)
                && s.toolheads.get(0).loaded);

        // head_source seul : complète aussi.
        PrinterStatus s2 = PrinterStatus.fromMoonrakerJson(moonraker);
        s2.mergeAceStateJson("{\"head_source\":[{\"ace\":0,\"slot\":1},null],"
                + "\"aces\":[{\"slots\":[{\"material\":\"ASA\"},"
                + "{\"material\":\"PLA\",\"color\":\"#43A047\"}]}]}");
        check("ace head_source", "PLA".equals(s2.toolheads.get(0).material)
                && "#43A047".equals(s2.toolheads.get(0).color)
                && !s2.toolheads.get(1).aceFed);

        // JSON ACE illisible : ignoré sans planter ni effacer.
        s2.mergeAceStateJson("pas du json");
        check("ace illisible toléré", "PLA".equals(s2.toolheads.get(0).material));
    }

    /** Cas capture 19/12 : Accueil direct, impression, couleurs ACE. */
    private static void aceMergeHome79() {
        String moonraker = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\","
                + "\"filename\":\"multiace_queue/x_DoomFaceSmall.gcode\"},"
                + "\"toolhead\":{\"extruder\":\"extruder\"},"
                + "\"extruder\":{\"temperature\":220},"
                + "\"extruder1\":{\"temperature\":21},"
                + "\"extruder2\":{\"temperature\":20},"
                + "\"extruder3\":{\"temperature\":20},"
                + "\"print_task_config\":{"
                + "\"filament_exist\":[true,false,false,false],"
                + "\"filament_type\":[\"NONE\",\"NONE\",\"NONE\",\"NONE\"],"
                + "\"filament_color_rgba\":[\"FFFFFFFF\",\"FFFFFFFF\","
                + "\"FFFFFFFF\",\"FFFFFFFF\"]}}}}";
        String aceJson = "{\"mode\":\"multi\",\"active_ace\":0,\"aces\":["
                + "{\"idx\":0,\"connected\":true,\"slots\":["
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#8A8D93\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#FFFFFF\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#43D17C\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#1E7B34\"}]},"
                + "{\"idx\":1,\"connected\":true,\"slots\":["
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#1A1A1A\"},"
                + "{\"state\":\"empty\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#E53935\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#D9C7A7\"}]}]}";
        // Cache vide au démarrage : inconnu honnête, pas de faux blanc.
        PrinterStatus cold = PrinterStatus.fromMoonrakerJson(moonraker);
        check("79 cache vide inconnu", cold.toolheads.get(0).color.isEmpty()
                && cold.toolheads.get(0).material.isEmpty());
        // Cache rempli, aucune source explicite : correspondance multi
        // emplacement N -> tête N, ACE actif (ACE 1) prioritaire.
        cold.mergeAceStateJson(aceJson);
        check("79 multi T1 gris", "#8A8D93".equals(cold.toolheads.get(0).color)
                && cold.toolheads.get(0).aceFed);
        check("79 multi T2 blanc", "#FFFFFF".equals(cold.toolheads.get(1).color));
        check("79 multi T3 vert vif", "#43D17C".equals(cold.toolheads.get(2).color));
        check("79 multi T4 vert fonce", "#1E7B34".equals(cold.toolheads.get(3).color));
        check("79 multi materiaux", "PLA".equals(cold.toolheads.get(3).material)
                && "ace".equals(cold.toolheads.get(3).filamentSource));

        // Source explicite ACE 2 : elle gagne sur la correspondance.
        PrinterStatus explicit = PrinterStatus.fromMoonrakerJson(moonraker);
        explicit.mergeAceStateJson("{\"mode\":\"multi\",\"active_ace\":0,"
                + "\"head_source\":[{\"ace\":1,\"slot\":0},null,null,null],"
                + "\"aces\":[{\"idx\":0,\"slots\":[{\"state\":\"ready\","
                + "\"material\":\"PLA\",\"color\":\"#8A8D93\"}]},"
                + "{\"idx\":1,\"slots\":[{\"state\":\"ready\","
                + "\"material\":\"PLA\",\"color\":\"#1A1A1A\"}]}]}");
        check("79 source explicite gagne",
                "#1A1A1A".equals(explicit.toolheads.get(0).color));

        // head_source en tableau [ace, slot] et en chaîne "ace_slot".
        PrinterStatus forms = PrinterStatus.fromMoonrakerJson(moonraker);
        forms.mergeAceStateJson("{\"head_source\":[[1,2],\"0_1\",null,null],"
                + "\"aces\":[{\"idx\":0,\"slots\":[{\"state\":\"empty\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#FFFFFF\"}]},"
                + "{\"idx\":1,\"slots\":[{\"state\":\"empty\"},"
                + "{\"state\":\"empty\"},"
                + "{\"state\":\"ready\",\"material\":\"PLA\",\"color\":\"#E53935\"}]}]}");
        check("79 head_source tableau", "#E53935".equals(forms.toolheads.get(0).color));
        check("79 head_source chaine", "#FFFFFF".equals(forms.toolheads.get(1).color));

        // Identité toolheads[] sans source : appliquée quand même.
        PrinterStatus identity = PrinterStatus.fromMoonrakerJson(moonraker);
        identity.mergeAceStateJson("{\"toolheads\":[{\"material\":\"PETG\","
                + "\"color\":\"#1E88E5\",\"loaded\":true}]}");
        check("79 identite tete sans source",
                "#1E88E5".equals(identity.toolheads.get(0).color)
                && "PETG".equals(identity.toolheads.get(0).material));

        // Tête manuelle + live_slots seuls.
        PrinterStatus manual = PrinterStatus.fromMoonrakerJson(moonraker);
        manual.mergeAceStateJson("{\"head_ctx\":{\"mode\":\"multi\","
                + "\"manual_heads\":[{\"head\":1,\"material\":\"TPU\","
                + "\"color\":\"#FB8C00\"}]},"
                + "\"live_slots\":[{\"ace\":0,\"slot\":0,\"material\":\"PLA\","
                + "\"color\":\"#8A8D93\"}]}");
        check("79 live_slots T1", "#8A8D93".equals(manual.toolheads.get(0).color));
        check("79 tete manuelle T2", "#FB8C00".equals(manual.toolheads.get(1).color)
                && "TPU".equals(manual.toolheads.get(1).material));

        // Tête non alimentée, aucun candidat : reste inconnue, pas grise.
        PrinterStatus none = PrinterStatus.fromMoonrakerJson(moonraker);
        none.mergeAceStateJson("{\"mode\":\"multi\",\"aces\":[{\"idx\":0,"
                + "\"slots\":[{\"state\":\"empty\"}]}]}");
        check("79 aucun candidat inconnu",
                none.toolheads.get(0).color.isEmpty()
                && !none.toolheads.get(0).aceFed);
    }

    private static void printTaskConfig() {
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"standby\"},"
                + "\"extruder\":{\"temperature\":25},"
                + "\"extruder1\":{\"temperature\":26},"
                + "\"extruder2\":{\"temperature\":25},"
                + "\"extruder3\":{\"temperature\":25},"
                + "\"print_task_config\":{"
                + "\"filament_exist\":[true,true,true,false],"
                + "\"filament_type\":[\"PLA\",\"PLA\",\"NONE\",\"NONE\"],"
                + "\"filament_sub_type\":[\"Basic\",\"Basic\",\"NONE\",\"NONE\"],"
                + "\"filament_vendor\":[\"Generic\",\"Snapmaker\",\"NONE\",\"NONE\"],"
                + "\"filament_color_rgba\":[\"8A8D93FF\",\"FFFFFFFF\","
                + "\"43D17CFF\",\"FFFFFFFF\"],"
                + "\"filament_official\":[false,true,false,false]}"
                + "}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        check("ptc T1 gris PLA charge", "#8A8D93".equals(s.toolheads.get(0).color)
                && "PLA".equals(s.toolheads.get(0).material)
                && s.toolheads.get(0).loaded && !s.toolheads.get(0).official);
        check("ptc T2 blanc officiel", "#FFFFFF".equals(s.toolheads.get(1).color)
                && s.toolheads.get(1).official);
        check("ptc T3 couleur sans materiau", "#43D17C".equals(s.toolheads.get(2).color)
                && s.toolheads.get(2).material.isEmpty());
        check("ptc T4 vide blanc defaut inconnu",
                s.toolheads.get(3).loadedKnown && !s.toolheads.get(3).loaded
                && s.toolheads.get(3).color.isEmpty());
        check("ptc source printer",
                "printer".equals(s.toolheads.get(0).filamentSource));

        // Déclaration locale : repli seulement, marquée declared.
        String[] colors = {"", "", "", "#1E88E5"};
        String[] materials = {"", "", "", "PETG"};
        s.applyDeclaredFilaments(colors, materials);
        check("declare repli T4", "#1E88E5".equals(s.toolheads.get(3).color)
                && "PETG".equals(s.toolheads.get(3).material)
                && "declared".equals(s.toolheads.get(3).filamentSource));
        check("declare necrase pas T1", "#8A8D93".equals(s.toolheads.get(0).color));
    }

    private static void formatting() {
        check("duration —", "—".equals(PrinterStatus.formatDuration(-1)));
        check("duration <1min", "< 1 min".equals(PrinterStatus.formatDuration(20)));
        check("duration min", "45 min".equals(PrinterStatus.formatDuration(45 * 60)));
        check("duration h", "2 h 05".equals(PrinterStatus.formatDuration(125 * 60)));
        check("temp —", "—".equals(PrinterStatus.formatTemperature(Double.NaN)));
        check("temp arrondie", "210 °C".equals(PrinterStatus.formatTemperature(209.6)));
        check("extruder names", PrinterStatus.isExtruderName("extruder")
                && PrinterStatus.isExtruderName("extruder3")
                && !PrinterStatus.isExtruderName("extruder_stepper")
                && !PrinterStatus.isExtruderName("heater_bed"));
        check("chamber names", PrinterStatus.isChamberName("temperature_sensor chamber")
                && !PrinterStatus.isChamberName("temperature_sensor mcu"));
    }

    private static void interpolation() {
        // 3600 s à 50 % : total estimé 7200 s, vitesse 1/7200 par s.
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"filename\":\"p.gcode\","
                + "\"print_duration\":3600,\"total_duration\":3700},"
                + "\"virtual_sdcard\":{\"progress\":0.5}}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        long t0 = 1000000L;
        s.receivedAtMillis = t0;
        check("interp à t0", Math.abs(s.progressAt(t0) - 0.5) < 1e-9
                && Math.abs(s.elapsedSecondsAt(t0) - 3600) < 1e-9
                && Math.abs(s.remainingSecondsAt(t0) - 3600) < 1e-9);
        // +10 s : écoulé +10, restant -10, progression +10/7200.
        check("interp +10s", Math.abs(s.elapsedSecondsAt(t0 + 10000) - 3610) < 1e-9
                && Math.abs(s.remainingSecondsAt(t0 + 10000) - 3590) < 1e-9
                && Math.abs(s.progressAt(t0 + 10000) - (0.5 + 10.0 / 7200)) < 1e-9);
        // Projection plafonnée à 30 s même si la réponse vieillit.
        check("interp plafond 30s",
                Math.abs(s.elapsedSecondsAt(t0 + 3600000) - 3630) < 1e-9);
        // Recalage : une réponse fraîche remplace la projection.
        String json2 = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":3620},"
                + "\"virtual_sdcard\":{\"progress\":0.503}}}}";
        PrinterStatus s2 = PrinterStatus.fromMoonrakerJson(json2);
        s2.receivedAtMillis = t0 + 20000;
        check("interp recalée", Math.abs(s2.elapsedSecondsAt(t0 + 20000) - 3620) < 1e-9
                && Math.abs(s2.progressAt(t0 + 20000) - 0.503) < 1e-9);

        // Pause : tout est figé, quel que soit le temps écoulé.
        String pausedJson = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"paused\",\"print_duration\":600},"
                + "\"virtual_sdcard\":{\"progress\":0.25}}}}";
        PrinterStatus paused = PrinterStatus.fromMoonrakerJson(pausedJson);
        paused.receivedAtMillis = t0;
        check("interp pause figée",
                Math.abs(paused.elapsedSecondsAt(t0 + 60000) - 600) < 1e-9
                && Math.abs(paused.progressAt(t0 + 60000) - 0.25) < 1e-9
                && Math.abs(paused.remainingSecondsAt(t0 + 60000) - 1800) < 1e-9);

        // Fin d'impression : progression complète, pas de restant.
        String doneJson = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"complete\",\"print_duration\":7200},"
                + "\"virtual_sdcard\":{\"progress\":1}}}}";
        PrinterStatus done = PrinterStatus.fromMoonrakerJson(doneJson);
        done.receivedAtMillis = t0;
        check("interp terminée", done.progressAt(t0 + 10000) == 1.0
                && done.remainingSecondsAt(t0 + 10000) == -1);

        // Format précis avec secondes défilantes.
        check("précis 1:02:03", "1:02:03".equals(
                PrinterStatus.formatDurationPrecise(3723)));
        check("précis 4:05", "4:05".equals(
                PrinterStatus.formatDurationPrecise(245)));
        check("précis —", "—".equals(PrinterStatus.formatDurationPrecise(-1)));
    }


    /** Temps restant comme l'écran : estimated_time × (1 − progression écran). */
    private static void screenRemaining() {
        // Cas réel Fabrice : fichier « ..._2h34m_... » (154 min slicer),
        // écran 26 %, couche 66/145, restant écran 1h54. L'ancienne
        // estimation donnait 3 h 49.
        String json = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\","
                + "\"filename\":\"J1_PLA_2h34m_modele.gcode\","
                + "\"print_duration\":4920,\"total_duration\":5100,"
                + "\"info\":{\"current_layer\":66,\"total_layer\":145}},"
                + "\"virtual_sdcard\":{\"progress\":0.264},"
                + "\"display_status\":{\"progress\":0.26}}}}";
        PrinterStatus s = PrinterStatus.fromMoonrakerJson(json);
        s.estimatedTimeSeconds = 154 * 60;
        long t0 = 2000000L;
        s.receivedAtMillis = t0;
        s.anchorRemainingFrom(null, t0);
        check("écran progression 26 %", s.progressPercent() == 26
                && "Occupé • 26 %".equals(s.stateLabel()));
        // 9240 × 0,74 = 6837,6 s = 1 h 54 (à la minute près).
        check("écran restant 1h54",
                Math.abs(s.remainingSecondsAt(t0) - 6837.6) < 0.1
                && "1 h 54".equals(PrinterStatus.formatDuration(
                        s.remainingSecondsAt(t0))));
        check("écran fin estimée", s.estimatedFinishClock(t0)
                .matches("\\d{2}:\\d{2}"));
        // Compte à rebours seconde par seconde entre réponses.
        check("écran décompte", Math.abs(s.remainingSecondsAt(t0 + 10000)
                - 6827.6) < 0.1);
        // Réponse suivante, même progression écran : pas de remontée.
        PrinterStatus s2 = PrinterStatus.fromMoonrakerJson(json);
        s2.estimatedTimeSeconds = 154 * 60;
        s2.receivedAtMillis = t0 + 1000;
        s2.anchorRemainingFrom(s, t0 + 1000);
        check("écran sans remontée au poll",
                Math.abs(s2.remainingSecondsAt(t0 + 1000) - 6836.6) < 0.1
                && Math.abs(s2.remainingSecondsAt(t0 + 11000) - 6826.6) < 0.1);
        // Progression écran avance à 27 % : recalage 9240×0,73=6745,2.
        String json27 = json.replace("0.26", "0.27");
        PrinterStatus s3 = PrinterStatus.fromMoonrakerJson(json27);
        s3.estimatedTimeSeconds = 154 * 60;
        s3.receivedAtMillis = t0 + 92000;
        s3.anchorRemainingFrom(s2, t0 + 92000);
        check("écran recalé à 27 %",
                Math.abs(s3.remainingSecondsAt(t0 + 92000) - 6745.2) < 0.1);
        // Interpolation progression au rythme slicer : +92,4 s = +1 %.
        check("écran progression interpolée",
                Math.abs(s.progressAt(t0 + 30000)
                        - (0.26 + 30.0 / 9240)) < 1e-9);

        // Progression 0 : restant = estimation complète. 100 % : 0.
        String start = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":10},"
                + "\"display_status\":{\"progress\":0.001}}}}";
        PrinterStatus st = PrinterStatus.fromMoonrakerJson(start);
        st.estimatedTimeSeconds = 9240;
        check("écran début", Math.abs(st.remainingSeconds() - 9240 * 0.999) < 1);
        String done = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":9000},"
                + "\"display_status\":{\"progress\":1}}}}";
        PrinterStatus dn = PrinterStatus.fromMoonrakerJson(done);
        dn.estimatedTimeSeconds = 9240;
        check("écran 100 %", dn.remainingSeconds() == 0
                && dn.progressPercent() == 100);

        // Pause : restant figé, reprise sans compter la pause.
        String pausedJson = json.replace("printing", "paused");
        PrinterStatus paused = PrinterStatus.fromMoonrakerJson(pausedJson);
        paused.estimatedTimeSeconds = 154 * 60;
        paused.receivedAtMillis = t0;
        paused.anchorRemainingFrom(null, t0);
        check("écran pause figée",
                Math.abs(paused.remainingSecondsAt(t0 + 600000) - 6837.6) < 0.1);
        PrinterStatus resumed = PrinterStatus.fromMoonrakerJson(json);
        resumed.estimatedTimeSeconds = 154 * 60;
        resumed.receivedAtMillis = t0 + 600000;
        resumed.anchorRemainingFrom(paused, t0 + 600000);
        check("écran reprise sans saut",
                Math.abs(resumed.remainingSecondsAt(t0 + 600000) - 6837.6) < 0.1
                && Math.abs(resumed.remainingSecondsAt(t0 + 610000) - 6827.6) < 0.1);

        // estimated_time absent : repli ancienne estimation, sans planter.
        PrinterStatus noEst = PrinterStatus.fromMoonrakerJson(json);
        noEst.receivedAtMillis = t0;
        noEst.anchorRemainingFrom(null, t0);
        check("écran sans estimated = repli",
                Math.abs(noEst.remainingSecondsAt(t0)
                        - (4920 / 0.26 - 4920)) < 1);

        // Restant direct exposé (fork) : préféré à la formule.
        String direct = "{\"result\":{\"status\":{"
                + "\"print_stats\":{\"state\":\"printing\",\"print_duration\":4920},"
                + "\"display_status\":{\"progress\":0.26,"
                + "\"remaining_time\":6840}}}}";
        PrinterStatus dir = PrinterStatus.fromMoonrakerJson(direct);
        dir.estimatedTimeSeconds = 154 * 60;
        check("écran restant direct préféré", dir.remainingSeconds() == 6840);

        // Chambre U1 : cavity prioritaire, candidat vide ignoré.
        PrinterStatus cav = PrinterStatus.fromMoonrakerJson(
                "{\"result\":{\"status\":{"
                + "\"temperature_sensor chamber\":{},"
                + "\"temperature_sensor cavity\":{\"temperature\":31.2}}}}");
        check("chambre cavity", cav.hasChamber
                && Math.abs(cav.chamberTemperature - 31.2) < 0.01);
        PrinterStatus none = PrinterStatus.fromMoonrakerJson(
                "{\"result\":{\"status\":{\"heater_bed\":{\"temperature\":65}}}}");
        check("chambre absente", !none.hasChamber);

        // Parsing métadonnées Moonraker, formes tolérées.
        check("metadata estimated_time", PrinterStatus.parseEstimatedTimeJson(
                "{\"result\":{\"estimated_time\":9240.5}}") == 9240.5);
        check("metadata imbriquée", PrinterStatus.parseEstimatedTimeJson(
                "{\"result\":{\"metadata\":{\"estimated_time\":3600}}}") == 3600);
        check("metadata absente", PrinterStatus.parseEstimatedTimeJson(
                "{\"result\":{}}") == -1
                && PrinterStatus.parseEstimatedTimeJson("pas du json") == -1);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
