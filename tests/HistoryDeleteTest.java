package fr.fabrice.multiace;

import java.util.List;

/**
 * Tests hors ligne suppression Historique v7.12 : un par un,
 * en cours protégée, contrat DELETE uid, nom nettoyé, durée en cours.
 */
public final class HistoryDeleteTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        String json = "{\"result\":{\"count\":5,\"jobs\":["
                + "{\"job_id\":\"000042\","
                + "\"filename\":\"3b9da2bc5ac4_DoomFaceSmall_U1_PLA.gcode\","
                + "\"status\":\"in_progress\",\"start_time\":1000,"
                + "\"print_duration\":0,\"total_duration\":0},"
                + "{\"job_id\":\"000041\","
                + "\"filename\":\"dcae300e6b9b_DoomFaceSmall_U1_PLA.gcode\","
                + "\"status\":\"completed\",\"start_time\":100,"
                + "\"end_time\":200},"
                + "{\"job_id\":40,\"filename\":\"annulee.gcode\","
                + "\"status\":\"cancelled\",\"start_time\":50,"
                + "\"end_time\":60},"
                + "{\"filename\":\"sans-uid.gcode\","
                + "\"status\":\"completed\",\"start_time\":10,"
                + "\"end_time\":20},"
                + "{\"job_id\":\"000039\",\"filename\":\"pause.gcode\","
                + "\"status\":\"paused\",\"start_time\":900}"
                + "]}}";
        List<HistoryParser.Job> jobs = HistoryParser.parse(json);
        check("5 jobs", jobs.size() == 5);
        check("uid chaîne conservé", "000042".equals(jobs.get(0).jobId));
        check("uid numérique", "40".equals(jobs.get(2).jobId));

        // En cours / pause protégés, terminées supprimables un par un.
        check("en cours protégée", jobs.get(0).isActive()
                && !jobs.get(0).canDelete());
        check("pause protégée", jobs.get(4).isActive()
                && !jobs.get(4).canDelete());
        check("terminée supprimable", jobs.get(1).canDelete());
        check("annulée supprimable", jobs.get(2).canDelete());
        check("sans uid non supprimable", !jobs.get(3).canDelete());

        // Statuts échoués/interrompus supprimables, inconnu protégé.
        check("erreur supprimable", job("1", "error").canDelete());
        check("klippy supprimable",
                job("1", "klippy_shutdown").canDelete());
        check("interrupted supprimable",
                job("1", "interrupted").canDelete());
        check("statut inconnu protégé", !job("1", "custom").canDelete());
        check("statut vide protégé", !job("1", "").canDelete());

        // Contrat exact : DELETE uid seul, jamais all=true.
        check("deletePath uid",
                "/server/history/job?uid=000041"
                        .equals(HistoryParser.deletePath(jobs.get(1))));
        check("deletePath encodé",
                "/server/history/job?uid=a%20b%26c"
                        .equals(HistoryParser.deletePath(job("a b&c",
                                "completed"))));
        check("deletePath sans all",
                !HistoryParser.deletePath(jobs.get(1)).contains("all"));

        // Nom nettoyé du préfixe hash.
        check("nom hash retiré",
                "DoomFaceSmall_U1_PLA.gcode"
                        .equals(jobs.get(0).displayName()));
        check("nom sans hash intact",
                "annulee.gcode".equals(jobs.get(2).displayName()));
        check("nom dossier+hash",
                "piece.gcode".equals(HistoryParser.cleanDisplayName(
                        "multiace_queue/abcdef123456_piece.gcode")));
        check("nom court non hash intact",
                "abc_piece.gcode".equals(
                        HistoryParser.cleanDisplayName("abc_piece.gcode")));

        // Durée en cours : écoulée depuis le début, pas 0 s.
        check("durée en cours écoulée",
                jobs.get(0).durationSeconds(1000 + 3 * 3600 + 1800)
                        == 3 * 3600 + 1800);
        check("durée terminée inchangée",
                jobs.get(1).durationSeconds(999999) == 100);

        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static HistoryParser.Job job(String uid, String status) {
        HistoryParser.Job job = new HistoryParser.Job();
        job.jobId = uid;
        job.status = status;
        return job;
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
