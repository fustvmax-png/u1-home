package fr.fabrice.multiace;

/** Tests hors ligne de la politique timelapse (v5.0). */
public final class TimelapsePolicyTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        intervals();
        captureDecision();
        capsAndEstimates();
        names();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void intervals() {
        check("défaut 30 s", TimelapsePolicy.DEFAULT_INTERVAL_SECONDS == 30);
        check("30 conservé", TimelapsePolicy.sanitizeIntervalSeconds(30) == 30);
        check("45 -> 30 ou 60 (plus proche)",
                TimelapsePolicy.sanitizeIntervalSeconds(45) == 30);
        check("90 -> 60 ou 120 (plus proche)",
                TimelapsePolicy.sanitizeIntervalSeconds(90) == 60);
        check("0 -> 30", TimelapsePolicy.sanitizeIntervalSeconds(0) == 30);
        check("9999 -> 120", TimelapsePolicy.sanitizeIntervalSeconds(9999) == 120);
        check("libellé 30 s", "30 s".equals(TimelapsePolicy.intervalLabel(30)));
        check("libellé 1 min", "1 min".equals(TimelapsePolicy.intervalLabel(60)));
        check("libellé 2 min", "2 min".equals(TimelapsePolicy.intervalLabel(120)));
    }

    private static void captureDecision() {
        check("première image immédiate",
                TimelapsePolicy.shouldCapture(true, false, 1000, 0, 30, 0));
        check("pas en pause",
                !TimelapsePolicy.shouldCapture(true, true, 100000, 0, 30, 0));
        check("pas hors impression",
                !TimelapsePolicy.shouldCapture(false, false, 100000, 0, 30, 0));
        check("échéance non atteinte",
                !TimelapsePolicy.shouldCapture(true, false, 20000, 1000, 30, 5));
        check("échéance atteinte",
                TimelapsePolicy.shouldCapture(true, false, 31000, 1000, 30, 5));
        check("intervalle 60 respecté",
                !TimelapsePolicy.shouldCapture(true, false, 31000, 1000, 60, 5)
                        && TimelapsePolicy.shouldCapture(
                                true, false, 61000, 1000, 60, 5));
        check("plafond atteint : plus de capture",
                !TimelapsePolicy.shouldCapture(true, false, 9999999, 1000, 30,
                        TimelapsePolicy.MAX_FRAMES));
    }

    private static void capsAndEstimates() {
        check("plafond détecté",
                TimelapsePolicy.isFrameCapReached(TimelapsePolicy.MAX_FRAMES));
        check("sous le plafond",
                !TimelapsePolicy.isFrameCapReached(TimelapsePolicy.MAX_FRAMES - 1));
        check("1 image : pas de vidéo", !TimelapsePolicy.canAssemble(1));
        check("2 images : vidéo possible", TimelapsePolicy.canAssemble(2));
        check("100 images à 10 fps = 10 s",
                TimelapsePolicy.videoDurationSeconds(100) == 10);
        check("0 image = 0 s", TimelapsePolicy.videoDurationSeconds(0) == 0);
        check("2 h à 30 s = 241 images",
                TimelapsePolicy.estimatedFrames(7200, 30) == 241);
        check("estimation plafonnée",
                TimelapsePolicy.estimatedFrames(3600 * 100, 30)
                        == TimelapsePolicy.MAX_FRAMES);
        check("durée inconnue = 0",
                TimelapsePolicy.estimatedFrames(-1, 30) == 0);
    }

    private static void names() {
        check("session simple", "20261218-171500-mon-modele".equals(
                TimelapsePolicy.sessionName("20261218-171500", "mon-modele.gcode")));
        check("sous-dossier retiré", "20261218-171500-piece".equals(
                TimelapsePolicy.sessionName("20261218-171500", "dossier/piece.gcode")));
        check("caractères spéciaux nettoyés",
                TimelapsePolicy.sessionName("d", "pièce (v2)!.gcode")
                        .startsWith("d-pi"));
        check("nom vide -> impression", "d-impression".equals(
                TimelapsePolicy.sessionName("d", "")));
        check("nom null -> impression", "d-impression".equals(
                TimelapsePolicy.sessionName("d", null)));
        check("pas de slash", !TimelapsePolicy.sessionName("d", "a/b/c.gcode")
                .contains("/"));
        check("image 1", "frame_000001.jpg".equals(
                TimelapsePolicy.frameFileName(1)));
        check("image 1234", "frame_001234.jpg".equals(
                TimelapsePolicy.frameFileName(1234)));
        check("tri lexical = tri numérique",
                TimelapsePolicy.frameFileName(9)
                        .compareTo(TimelapsePolicy.frameFileName(10)) < 0);
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
