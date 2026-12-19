package fr.fabrice.multiace;

/** Tests hors ligne des mises à jour GitHub de l'app (v9.8). */
public final class AppUpdateLogicTest {

    private static int checks = 0;
    private static int failures = 0;

    private static final String RELEASE = "{"
            + "\"tag_name\":\"v9.6\",\"name\":\"U1 Home 9.6\","
            + "\"body\":\"Nouveautés\\n- Vue 3D\\n- Correctifs\","
            + "\"html_url\":\"https://github.com/fustvmax-png/"
            + "u1-home/releases/tag/v9.6\","
            + "\"draft\":false,\"prerelease\":false,"
            + "\"assets\":["
            + "{\"name\":\"sources.zip\",\"size\":123,"
            + "\"browser_download_url\":\"https://github.com/x/y.zip\"},"
            + "{\"name\":\"U1Home96.apk\",\"size\":9228433,"
            + "\"browser_download_url\":\"https://github.com/"
            + "fustvmax-png/u1-home/releases/download/v9.6/"
            + "U1Home96.apk\"}]}";

    public static void main(String[] args) {
        versions();
        parsing();
        cadence();
        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void versions() {
        check("9.6 > 9.5", AppUpdateLogic.isNewer("v9.6", "9.5"));
        check("9.5 = 9.5 pas nouveau",
                !AppUpdateLogic.isNewer("v9.5", "9.5"));
        check("9.4 < 9.5 jamais de retour arrière",
                !AppUpdateLogic.isNewer("v9.4", "9.5"));
        check("9.10 > 9.9 numérique",
                AppUpdateLogic.isNewer("v10.0", "9.9"));
        check("10.0 > 9.9", AppUpdateLogic.isNewer("v10.0", "9.9"));
        check("9.5.1 > 9.5", AppUpdateLogic.isNewer("v9.5.1", "9.5"));
        check("9.5 = 9.5.0",
                !AppUpdateLogic.isNewer("v9.5.0", "9.5"));
        check("sans v accepté", AppUpdateLogic.isNewer("9.6", "9.5"));
        check("tag libre rejeté",
                !AppUpdateLogic.isNewer("rolling", "9.5"));
        check("tag vide rejeté", !AppUpdateLogic.isNewer("", "9.5"));
        check("actuelle illisible rejetée",
                !AppUpdateLogic.isNewer("v9.6", "dev"));
        check("compare égal", AppUpdateLogic.compareVersions(
                "v9.5", "9.5") == 0);
    }

    private static void parsing() {
        AppUpdateLogic.Release release =
                AppUpdateLogic.parseRelease(RELEASE);
        check("release lue", release != null);
        check("tag", release != null && "v9.6".equals(release.tag));
        check("version affichée", release != null
                && "9.6".equals(release.versionLabel()));
        check("notes", release != null
                && release.notes.contains("Vue 3D"));
        check("asset apk choisi, pas le zip", release != null
                && "U1Home96.apk".equals(release.apkName));
        check("url apk https", release != null
                && release.apkUrl.startsWith("https://github.com/"));
        check("taille apk", release != null
                && release.apkSize == 9228433L);
        check("brouillon ignoré", AppUpdateLogic.parseRelease(
                "{\"tag_name\":\"v9.9\",\"draft\":true}") == null);
        check("pré-version ignorée", AppUpdateLogic.parseRelease(
                "{\"tag_name\":\"v9.9\",\"prerelease\":true}") == null);
        check("tag illisible ignoré", AppUpdateLogic.parseRelease(
                "{\"tag_name\":\"rolling\"}") == null);
        check("json cassé ignoré",
                AppUpdateLogic.parseRelease("{oops") == null);
        check("tableau ignoré",
                AppUpdateLogic.parseRelease("[]") == null);
        AppUpdateLogic.Release noApk = AppUpdateLogic.parseRelease(
                "{\"tag_name\":\"v9.6\",\"assets\":[]}");
        check("sans apk : release lue, apk vide",
                noApk != null && noApk.apkUrl.isEmpty());
        AppUpdateLogic.Release httpApk = AppUpdateLogic.parseRelease(
                "{\"tag_name\":\"v9.6\",\"assets\":[{\"name\":\"a.apk\","
                        + "\"browser_download_url\":"
                        + "\"http://example.com/a.apk\"}]}");
        check("apk http refusé",
                httpApk != null && httpApk.apkUrl.isEmpty());
        check("nom sûr sans chemin", "U1Home96.apk".equals(
                AppUpdateLogic.safeApkName("../../U1Home96.apk")));
        check("nom bizarre remplacé",
                AppUpdateLogic.safeApkName("???.apk")
                        .endsWith(".apk"));
    }

    private static void cadence() {
        long now = 1700000000000L;
        check("jamais vérifié : vérifier",
                AppUpdateLogic.shouldCheck(0, now));
        check("il y a 30 min : attendre (anti-spam 1 h)",
                !AppUpdateLogic.shouldCheck(now - 1800000L, now));
        check("il y a 1 h : vérifier", AppUpdateLogic.shouldCheck(
                now - AppUpdateLogic.CHECK_INTERVAL_MS, now));
        check("intervalle = 1 heure",
                AppUpdateLogic.CHECK_INTERVAL_MS == 3600000L);
        // Mise à jour connue non installée : reproposée au
        // démarrage suivant même après « Plus tard », mais pas
        // en boucle dans le même lancement.
        check("connue plus récente, nouveau lancement : proposer",
                AppUpdateLogic.shouldProposeKnown("v9.9", "9.8", ""));
        check("déjà proposée ce lancement : ne pas remontrer",
                !AppUpdateLogic.shouldProposeKnown("v9.9", "9.8", "v9.9"));
        check("nouvelle version depuis : proposer",
                AppUpdateLogic.shouldProposeKnown("v10.0", "9.9", "v9.9"));
        check("connue = installée : oublier",
                !AppUpdateLogic.shouldProposeKnown("v9.8", "9.8", ""));
        check("connue plus ancienne : jamais",
                !AppUpdateLogic.shouldProposeKnown("v9.7", "9.8", ""));
        check("aucune connue : rien",
                !AppUpdateLogic.shouldProposeKnown("", "9.8", ""));
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
