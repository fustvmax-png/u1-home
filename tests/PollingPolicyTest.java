package fr.fabrice.multiace;

/**
 * Tests hors ligne des cadences adaptatives (single-flight, backoff,
 * échantillonnage bitmap).
 *
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/PollingPolicy.java \
 *       tests/PollingPolicyTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.PollingPolicyTest
 */
public final class PollingPolicyTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        status();
        camera();
        sampling();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void status() {
        // Lien rapide : période totale ~1 s.
        check("status local 100ms -> 900", PollingPolicy.statusDelayMs(100, 0) == 900);
        check("status 600ms -> 400", PollingPolicy.statusDelayMs(600, 0) == 400);
        // Lien lent : courte respiration, pas d'empilement.
        check("status 1500ms -> 150", PollingPolicy.statusDelayMs(1500, 0) == 150);
        check("status 4000ms -> 150", PollingPolicy.statusDelayMs(4000, 0) == 150);
        // Backoff borné sur échecs.
        check("status échec 1 -> 1000", PollingPolicy.statusDelayMs(300, 1) == 1000);
        check("status échec 2 -> 2000", PollingPolicy.statusDelayMs(300, 2) == 2000);
        check("status échec 3 -> 4000", PollingPolicy.statusDelayMs(300, 3) == 4000);
        check("status échec 9 -> 5000 max", PollingPolicy.statusDelayMs(300, 9) == 5000);
    }

    private static void camera() {
        // Local rapide : période plancher 400 ms (~2,5 img/s).
        check("caméra 100ms -> 300", PollingPolicy.cameraDelayMs(100, 0) == 300);
        check("caméra 320ms -> 80", PollingPolicy.cameraDelayMs(320, 0) == 80);
        // Lien lent : période ~1,25× le temps de réponse.
        check("caméra 800ms -> 200", PollingPolicy.cameraDelayMs(800, 0) == 200);
        check("caméra 1600ms -> 400", PollingPolicy.cameraDelayMs(1600, 0) == 400);
        // Très lent : période plafonnée à 2,5 s, respiration minimale.
        check("caméra 3000ms -> 80", PollingPolicy.cameraDelayMs(3000, 0) == 80);
        check("caméra échec -> backoff", PollingPolicy.cameraDelayMs(300, 2) == 2000);
        check("caméra échec max", PollingPolicy.cameraDelayMs(300, 9) == 5000);
    }

    private static void sampling() {
        check("sample 1920x1080 -> 2", PollingPolicy.sampleSize(1920, 1080, 960, 540) == 2);
        check("sample 1280x720 -> 1", PollingPolicy.sampleSize(1280, 720, 960, 540) == 1);
        check("sample 3840x2160 -> 4", PollingPolicy.sampleSize(3840, 2160, 960, 540) == 4);
        check("sample petit -> 1", PollingPolicy.sampleSize(640, 480, 960, 540) == 1);
        check("sample inconnu -> 1", PollingPolicy.sampleSize(-1, -1, 960, 540) == 1);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
