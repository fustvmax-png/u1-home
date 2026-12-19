package fr.fabrice.multiace;

import java.util.List;

/** Tests hors ligne de la détection de nouveautés firmware (v5.0). */
public final class FirmwareReleasesTest {

    private static int checks = 0;
    private static int failures = 0;

    private static final String RELEASES_V1 = "["
            + "{\"tag_name\":\"rolling\",\"name\":\"v2.2.0-paxx12-develop-aaaaaaa\","
            + "\"html_url\":\"https://github.com/x/y/releases/tag/rolling\","
            + "\"prerelease\":true,\"draft\":false,"
            + "\"published_at\":\"2026-12-17T14:18:00Z\","
            + "\"updated_at\":\"2026-12-17T14:18:00Z\","
            + "\"assets\":[{\"name\":\"firmware.bin\",\"size\":1000,"
            + "\"updated_at\":\"2026-12-17T14:18:00Z\"}]},"
            + "{\"tag_name\":\"v2.1.2-paxx12-25\",\"name\":\"v2.1.2-paxx12-25\","
            + "\"html_url\":\"https://github.com/x/y/releases/tag/v2.1.2-paxx12-25\","
            + "\"prerelease\":true,\"draft\":false,"
            + "\"published_at\":\"2026-12-14T20:39:00Z\","
            + "\"updated_at\":\"2026-12-14T20:39:00Z\",\"assets\":[]}"
            + "]";

    public static void main(String[] args) {
        parsing();
        kinds();
        firstCheckIsSilent();
        newNumberedRelease();
        rollingChangeDetected();
        dates();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void parsing() {
        List<FirmwareReleases.Release> releases =
                FirmwareReleases.parse(RELEASES_V1);
        check("2 releases", releases.size() == 2);
        check("tag rolling", "rolling".equals(releases.get(0).tag));
        check("nom develop complet",
                "v2.2.0-paxx12-develop-aaaaaaa".equals(releases.get(0).displayName()));
        check("lien conservé", releases.get(1).htmlUrl.endsWith("v2.1.2-paxx12-25"));
        check("brouillon ignoré", FirmwareReleases.parse(
                "[{\"tag_name\":\"v9\",\"draft\":true}]").isEmpty());
        check("entrée vide ignorée", FirmwareReleases.parse("[{}]").isEmpty());
        boolean thrown = false;
        try {
            FirmwareReleases.parse("{\"message\":\"rate limit\"}");
        } catch (IllegalArgumentException e) {
            thrown = true;
        }
        check("forme inattendue rejetée", thrown);
    }

    private static void kinds() {
        List<FirmwareReleases.Release> releases =
                FirmwareReleases.parse(RELEASES_V1);
        check("rolling = develop", releases.get(0).isDevelop());
        check("numérotée pré-version",
                releases.get(1).kind() == FirmwareReleases.Kind.PRERELEASE);
        List<FirmwareReleases.Release> stable = FirmwareReleases.parse(
                "[{\"tag_name\":\"v2.2.0\",\"prerelease\":false}]");
        check("stable", stable.get(0).kind() == FirmwareReleases.Kind.STABLE);
        check("libellé develop",
                releases.get(0).kindLabel().contains("Développement"));
        check("dernière numérotée",
                "v2.1.2-paxx12-25".equals(
                        FirmwareReleases.latestNumbered(releases).tag));
        check("build develop retrouvé",
                FirmwareReleases.developBuild(releases) == releases.get(0));
        check("develop dans le nom détecté",
                FirmwareReleases.isDevelopTag("v2.2.0-paxx12-develop-abc"));
        check("numérotée pas develop",
                !FirmwareReleases.isDevelopTag("v2.1.2-paxx12-25"));
    }

    private static void firstCheckIsSilent() {
        List<FirmwareReleases.Release> releases =
                FirmwareReleases.parse(RELEASES_V1);
        FirmwareReleases.Diff diff = FirmwareReleases.diff("", releases);
        check("première vérification", diff.initial);
        check("aucune nouveauté notifiée", diff.newReleases.isEmpty());
        check("état mémorisé non vide", !diff.newState.isEmpty());
        FirmwareReleases.Diff again =
                FirmwareReleases.diff(diff.newState, releases);
        check("deuxième vérification : rien de nouveau",
                !again.initial && again.newReleases.isEmpty());
        check("état stable", again.newState.equals(diff.newState));
    }

    private static void newNumberedRelease() {
        String known = FirmwareReleases.diff("",
                FirmwareReleases.parse(RELEASES_V1)).newState;
        String withNew = "["
                + "{\"tag_name\":\"v2.1.2-paxx12-26\",\"name\":\"v2.1.2-paxx12-26\","
                + "\"prerelease\":true,"
                + "\"published_at\":\"2026-12-19T10:00:00Z\","
                + "\"updated_at\":\"2026-12-19T10:00:00Z\",\"assets\":[]},"
                + RELEASES_V1.substring(1);
        FirmwareReleases.Diff diff = FirmwareReleases.diff(known,
                FirmwareReleases.parse(withNew));
        check("1 nouveauté", diff.newReleases.size() == 1);
        check("c'est la 26",
                "v2.1.2-paxx12-26".equals(diff.newReleases.get(0).tag));
        FirmwareReleases.Diff again = FirmwareReleases.diff(diff.newState,
                FirmwareReleases.parse(withNew));
        check("pas de doublon ensuite", again.newReleases.isEmpty());
    }

    private static void rollingChangeDetected() {
        String known = FirmwareReleases.diff("",
                FirmwareReleases.parse(RELEASES_V1)).newState;
        // Même tag « rolling », nouveau nom de build + fichiers.
        String changed = RELEASES_V1
                .replace("develop-aaaaaaa", "develop-bbbbbbb")
                .replace("\"size\":1000", "\"size\":2000")
                .replace("2026-12-17T14:18:00Z", "2026-12-18T09:00:00Z");
        FirmwareReleases.Diff diff = FirmwareReleases.diff(known,
                FirmwareReleases.parse(changed));
        check("changement rolling détecté", diff.newReleases.size() == 1);
        check("c'est le build develop", diff.newReleases.get(0).isDevelop());
        check("nom complet du nouveau build",
                diff.newReleases.get(0).displayName().contains("bbbbbbb"));
        // Même nom, seul le fichier change : détecté aussi.
        String assetOnly = RELEASES_V1.replace("\"size\":1000", "\"size\":3000");
        check("fichier seul changé détecté",
                FirmwareReleases.diff(known,
                        FirmwareReleases.parse(assetOnly)).newReleases.size() == 1);
        // Plusieurs nouveautés regroupées dans un même diff.
        String both = "[{\"tag_name\":\"v2.2.0\",\"prerelease\":false,"
                + "\"published_at\":\"2026-12-20T10:00:00Z\","
                + "\"updated_at\":\"2026-12-20T10:00:00Z\",\"assets\":[]},"
                + changed.substring(1);
        check("2 nouveautés regroupées",
                FirmwareReleases.diff(known,
                        FirmwareReleases.parse(both)).newReleases.size() == 2);
    }

    private static void dates() {
        // 2026-12-14T20:39:00Z = 21 h 39 à Paris (UTC+1 en décembre).
        long millis = FirmwareReleases.parseIso8601("2026-12-14T20:39:00Z");
        check("date parsée", millis > 0);
        java.util.Calendar utc = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("UTC"));
        utc.setTimeInMillis(millis);
        check("année/mois/jour", utc.get(java.util.Calendar.YEAR) == 2026
                && utc.get(java.util.Calendar.MONTH) == 11
                && utc.get(java.util.Calendar.DAY_OF_MONTH) == 14);
        check("heure UTC", utc.get(java.util.Calendar.HOUR_OF_DAY) == 20
                && utc.get(java.util.Calendar.MINUTE) == 39);
        check("décalage +01:00",
                FirmwareReleases.parseIso8601("2026-12-14T21:39:00+01:00")
                        == millis);
        check("illisible -> -1", FirmwareReleases.parseIso8601("nimporte") == -1);
        check("null -> -1", FirmwareReleases.parseIso8601(null) == -1);
        check("epoch", FirmwareReleases.parseIso8601("1970-01-01T00:00:00Z") == 0);
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
