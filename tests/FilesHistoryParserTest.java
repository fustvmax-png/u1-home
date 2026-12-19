package fr.fabrice.multiace;

import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Tests hors ligne des parsers Fichiers et Historique (Moonraker).
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/MiniJson.java \
 *       src/fr/fabrice/multiace/PrinterStatus.java \
 *       src/fr/fabrice/multiace/FilesParser.java \
 *       src/fr/fabrice/multiace/HistoryParser.java \
 *       tests/FilesHistoryParserTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.FilesHistoryParserTest
 */
public final class FilesHistoryParserTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        filesList();
        filesVariantsAndErrors();
        filesSearch();
        filesFormatting();
        metadataAndThumbnails();
        history();
        historyVariantsAndErrors();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void filesList() {
        String json = "{\"result\":["
                + "{\"path\":\"ancien.gcode\",\"modified\":1000,\"size\":2048,"
                + "\"permissions\":\"rw\"},"
                + "{\"path\":\"projets/pièce récente.gcode\",\"modified\":3000.5,"
                + "\"size\":12897485},"
                + "{\"path\":\"milieu.gcode\",\"modified\":2000,\"size\":512},"
                + "{\"modified\":4000,\"size\":1},"
                + "\"pas un objet\""
                + "]}";
        List<FilesParser.GcodeFile> files = FilesParser.parseList(json);
        check("liste taille (sans chemin ignoré)", files.size() == 3);
        check("tri récents d'abord",
                "projets/pièce récente.gcode".equals(files.get(0).path)
                        && "milieu.gcode".equals(files.get(1).path)
                        && "ancien.gcode".equals(files.get(2).path));
        check("displayName", "pièce récente.gcode".equals(files.get(0).displayName()));
        check("folder", "projets".equals(files.get(0).folder())
                && "".equals(files.get(1).folder()));
        check("size/modified", files.get(0).sizeBytes == 12897485
                && Math.abs(files.get(0).modifiedSeconds - 3000.5) < 1e-9);
        check("cacheKey distincte",
                !files.get(0).cacheKey().equals(files.get(1).cacheKey()));

        // À date égale : ordre alphabétique stable.
        List<FilesParser.GcodeFile> ties = FilesParser.parseList(
                "{\"result\":[{\"path\":\"b.gcode\",\"modified\":10},"
                        + "{\"path\":\"A.gcode\",\"modified\":10}]}");
        check("tri égalité alphabétique",
                "A.gcode".equals(ties.get(0).path)
                        && "b.gcode".equals(ties.get(1).path));
        check("champs absents neutres", ties.get(0).sizeBytes == -1);
    }

    private static void filesVariantsAndErrors() {
        check("variante result.files", FilesParser.parseList(
                "{\"result\":{\"files\":[{\"filename\":\"x.gcode\","
                        + "\"modified\":\"1234\",\"size\":\"1024\"}]}}")
                .get(0).sizeBytes == 1024);
        check("variante tableau direct", FilesParser.parseList(
                "[{\"name\":\"y.gcode\",\"mtime\":5}]").size() == 1);
        check("liste vide", FilesParser.parseList("{\"result\":[]}").isEmpty());
        check("liste vide variante",
                FilesParser.parseList("{\"result\":{\"files\":[]}}").isEmpty());
        check("malformé lève", throwsOnFiles("pas du json"));
        check("forme inattendue lève", throwsOnFiles("{\"result\":42}"));
        check("sans result lève", throwsOnFiles("{\"autre\":[]}"));
        check("vide lève", throwsOnFiles(""));
        check("null lève", throwsOnFiles(null));
    }

    private static boolean throwsOnFiles(String json) {
        try {
            FilesParser.parseList(json);
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static void filesSearch() {
        List<FilesParser.GcodeFile> files = FilesParser.parseList(
                "{\"result\":["
                        + "{\"path\":\"projets/Pièce Été.gcode\",\"modified\":3},"
                        + "{\"path\":\"support.gcode\",\"modified\":2},"
                        + "{\"path\":\"projets/boite.gcode\",\"modified\":1}]}");
        check("recherche vide = tout",
                FilesParser.filter(files, "").size() == 3
                        && FilesParser.filter(files, "  ").size() == 3
                        && FilesParser.filter(files, null).size() == 3);
        check("recherche casse/accents",
                FilesParser.filter(files, "piece ete").size() == 1
                        && FilesParser.filter(files, "PIÈCE").size() == 1);
        check("recherche dossier",
                FilesParser.filter(files, "projets/").size() == 2);
        check("recherche sans résultat",
                FilesParser.filter(files, "introuvable").isEmpty());
        check("recherche ordre conservé",
                "support.gcode".equals(
                        FilesParser.filter(files, "gcode").get(1).path));
    }

    private static void filesFormatting() {
        check("taille inconnue", "—".equals(FilesParser.formatSize(-1)));
        check("taille octets", "0 o".equals(FilesParser.formatSize(0))
                && "512 o".equals(FilesParser.formatSize(512))
                && "1023 o".equals(FilesParser.formatSize(1023)));
        check("taille Ko", "1 Ko".equals(FilesParser.formatSize(1024))
                && "1,5 Ko".equals(FilesParser.formatSize(1536)));
        check("taille Mo", "12,3 Mo".equals(FilesParser.formatSize(12897485)));
        check("taille Go",
                "1 Go".equals(FilesParser.formatSize(1024L * 1024 * 1024)));

        check("filament inconnu", "—".equals(FilesParser.formatFilament(-1))
                && "—".equals(FilesParser.formatFilament(0)));
        check("filament mm", "850 mm".equals(FilesParser.formatFilament(850)));
        check("filament m", "12,4 m".equals(FilesParser.formatFilament(12400))
                && "12 m".equals(FilesParser.formatFilament(12000)));

        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        calendar.clear();
        calendar.set(2026, Calendar.DECEMBER, 18, 14, 32, 0);
        double epoch = calendar.getTimeInMillis() / 1000.0;
        check("date formatée UTC", "18/12/2026 14:32".equals(
                FilesParser.formatDate(epoch, TimeZone.getTimeZone("UTC"))));
        check("date inconnue", "—".equals(FilesParser.formatDate(-1))
                && "—".equals(FilesParser.formatDate(0)));

        check("estimation durée",
                "2 h 05".equals(FilesParser.formatEstimatedTime(125 * 60))
                        && "—".equals(FilesParser.formatEstimatedTime(-1)));
    }

    private static void metadataAndThumbnails() {
        String json = "{\"result\":{\"estimated_time\":9240.5,"
                + "\"filament_total\":12400,\"thumbnails\":["
                + "{\"width\":32,\"height\":32,"
                + "\"relative_path\":\".thumbs/p-32x32.png\"},"
                + "{\"width\":600,\"height\":600,"
                + "\"relative_path\":\".thumbs/p-600x600.png\"},"
                + "{\"width\":300,\"height\":300,"
                + "\"relative_path\":\".thumbs/p-300x300.png\"}]}}";
        FilesParser.Metadata metadata =
                FilesParser.parseMetadata(json, "projets/p.gcode");
        check("metadata estimation", metadata.estimatedTimeSeconds == 9240.5
                && metadata.filamentTotalMm == 12400
                && metadata.hasEstimates());
        check("vignette plus grande <= 300",
                metadata.thumbnailWidth == 300
                        && "projets/.thumbs/p-300x300.png"
                                .equals(metadata.thumbnailPath));

        // Toutes au-dessus du seuil : la plus petite.
        FilesParser.Metadata big = FilesParser.parseMetadata(
                "{\"result\":{\"thumbnails\":["
                        + "{\"width\":800,\"relative_path\":\".thumbs/a.png\"},"
                        + "{\"width\":400,\"relative_path\":\".thumbs/b.png\"}]}}",
                "a.gcode");
        check("vignette toutes grandes = plus petite",
                big.thumbnailWidth == 400
                        && ".thumbs/b.png".equals(big.thumbnailPath));
        check("vignette racine sans préfixe",
                ".thumbs/b.png".equals(
                        FilesParser.thumbnailPath("a.gcode", ".thumbs/b.png")));
        check("vignette dossier déjà présent non doublé",
                "projets/.thumbs/p.png".equals(FilesParser.thumbnailPath(
                        "projets/p.gcode", "projets/.thumbs/p.png")));
        check("vignette vide", "".equals(FilesParser.thumbnailPath("a.gcode", ""))
                && "".equals(FilesParser.thumbnailPath("a.gcode", null)));

        // Variantes et absences.
        FilesParser.Metadata nested = FilesParser.parseMetadata(
                "{\"result\":{\"metadata\":{\"estimated_time\":3600,"
                        + "\"filament_used\":5000}}}", "a.gcode");
        check("metadata imbriquée", nested.estimatedTimeSeconds == 3600
                && nested.filamentTotalMm == 5000
                && nested.thumbnailPath.isEmpty());
        FilesParser.Metadata empty = FilesParser.parseMetadata(
                "{\"result\":{}}", "a.gcode");
        check("metadata vide neutre", empty.estimatedTimeSeconds == -1
                && empty.filamentTotalMm == -1 && !empty.hasEstimates());
        FilesParser.Metadata noPath = FilesParser.parseMetadata(
                "{\"result\":{\"thumbnails\":[{\"width\":300}]}}", "a.gcode");
        check("vignette sans chemin ignorée", noPath.thumbnailPath.isEmpty());
        check("metadata malformée lève", throwsOnMetadata("pas du json"));
        check("metadata forme inattendue lève",
                throwsOnMetadata("{\"result\":42}"));
    }

    private static boolean throwsOnMetadata(String json) {
        try {
            FilesParser.parseMetadata(json, "a.gcode");
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static void history() {
        String json = "{\"result\":{\"count\":3,\"jobs\":["
                + "{\"job_id\":\"1\",\"filename\":\"projets/piece.gcode\","
                + "\"status\":\"completed\",\"start_time\":1000,"
                + "\"end_time\":8200,\"print_duration\":7000,"
                + "\"total_duration\":7200,\"filament_used\":12400},"
                + "{\"filename\":\"annulee.gcode\",\"status\":\"cancelled\","
                + "\"start_time\":500,\"end_time\":1250,"
                + "\"print_duration\":750,\"filament_used\":850},"
                + "{\"filename\":\"erreur.gcode\",\"status\":\"error\","
                + "\"start_time\":100,\"end_time\":145}"
                + "]}}";
        List<HistoryParser.Job> jobs = HistoryParser.parse(json);
        check("historique taille/ordre", jobs.size() == 3
                && "projets/piece.gcode".equals(jobs.get(0).filename));
        check("historique displayName",
                "piece.gcode".equals(jobs.get(0).displayName()));
        check("historique statuts", "Terminée".equals(jobs.get(0).statusLabel())
                && "Annulée".equals(jobs.get(1).statusLabel())
                && "Erreur".equals(jobs.get(2).statusLabel()));
        check("historique durée print prioritaire",
                jobs.get(0).durationSeconds() == 7000);
        check("historique durée repli fin-début",
                jobs.get(2).durationSeconds() == 45);
        check("historique filament", jobs.get(0).filamentUsedMm == 12400
                && jobs.get(2).filamentUsedMm == -1);
        check("historique dates", jobs.get(0).startTimeSeconds == 1000
                && jobs.get(0).endTimeSeconds == 8200);

        check("statut en cours", "En cours".equals(
                HistoryParser.statusLabel("in_progress")));
        check("statut pause", "En pause".equals(
                HistoryParser.statusLabel("paused")));
        check("statut klippy", "Interrompue (arrêt Klippy)".equals(
                HistoryParser.statusLabel("klippy_shutdown")));
        check("statut déconnexion", "Interrompue (déconnexion)".equals(
                HistoryParser.statusLabel("klippy_disconnect")));
        check("statut serveur", "Interrompue (serveur arrêté)".equals(
                HistoryParser.statusLabel("server_exit")));
        check("statut inconnu brut",
                "custom_state".equals(HistoryParser.statusLabel("custom_state")));
        check("statut vide", "Inconnu".equals(HistoryParser.statusLabel(""))
                && "Inconnu".equals(HistoryParser.statusLabel(null)));

        check("durée historique s", "45 s".equals(HistoryParser.formatDuration(45))
                && "0 s".equals(HistoryParser.formatDuration(0)));
        check("durée historique min s",
                "12 min 30 s".equals(HistoryParser.formatDuration(750))
                        && "45 min".equals(HistoryParser.formatDuration(2700)));
        check("durée historique h",
                "2 h 05".equals(HistoryParser.formatDuration(7500)));
        check("durée historique inconnue",
                "—".equals(HistoryParser.formatDuration(-1)));
    }

    private static void historyVariantsAndErrors() {
        check("variante result tableau", HistoryParser.parse(
                "{\"result\":[{\"filename\":\"a.gcode\","
                        + "\"status\":\"completed\"}]}").size() == 1);
        check("variante jobs direct", HistoryParser.parse(
                "{\"jobs\":[{\"file\":\"b.gcode\",\"state\":\"printing\","
                        + "\"duration\":600}]}").get(0).durationSeconds() == 600);
        check("variante tableau direct", HistoryParser.parse(
                "[{\"filename\":\"c.gcode\"}]").size() == 1);
        HistoryParser.Job metadataFilament = HistoryParser.parse(
                "{\"result\":{\"jobs\":[{\"filename\":\"d.gcode\","
                        + "\"status\":\"completed\",\"metadata\":"
                        + "{\"filament_total\":3000}}]}}").get(0);
        check("filament via metadata", metadataFilament.filamentUsedMm == 3000);
        check("entrée vide ignorée", HistoryParser.parse(
                "{\"result\":{\"jobs\":[{},{\"filename\":\"e.gcode\"}]}}")
                .size() == 1);
        check("historique vide", HistoryParser.parse(
                "{\"result\":{\"count\":0,\"jobs\":[]}}").isEmpty());
        check("historique vide variante",
                HistoryParser.parse("{\"result\":[]}").isEmpty());
        check("historique malformé lève", throwsOnHistory("pas du json"));
        check("historique forme inattendue lève",
                throwsOnHistory("{\"result\":42}"));
        check("historique sans result lève",
                throwsOnHistory("{\"autre\":[]}"));
        check("historique vide lève", throwsOnHistory(""));
    }

    private static boolean throwsOnHistory(String json) {
        try {
            HistoryParser.parse(json);
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
