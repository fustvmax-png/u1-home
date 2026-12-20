package fr.fabrice.multiace;

/** Tests détection MultiACE v12.1 : 404/502 répétés, réseau, retour. */
public final class MultiAceAvailabilityTest {
    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        check("404 absent", MultiAceAvailabilityLogic.fromHttpCode(404)
                == MultiAceAvailabilityLogic.ABSENT);
        check("502 candidat absent", MultiAceAvailabilityLogic.fromHttpCode(502)
                == MultiAceAvailabilityLogic.ABSENT);
        check("500 inconnu", MultiAceAvailabilityLogic.fromHttpCode(500)
                == MultiAceAvailabilityLogic.UNKNOWN);
        check("message 404 absent",
                MultiAceAvailabilityLogic.fromErrorMessage("HTTP 404")
                        == MultiAceAvailabilityLogic.ABSENT);
        check("réseau inconnu",
                MultiAceAvailabilityLogic.fromErrorMessage("timeout")
                        == MultiAceAvailabilityLogic.UNKNOWN);
        check("état présent", MultiAceAvailabilityLogic.fromState(true, true)
                == MultiAceAvailabilityLogic.PRESENT);
        check("état vide inconnu",
                MultiAceAvailabilityLogic.fromState(true, false)
                        == MultiAceAvailabilityLogic.UNKNOWN);
        check("absent affiche Têtes", MultiAceAvailabilityLogic
                .showNormalHeads(MultiAceAvailabilityLogic.ABSENT));
        check("présent garde MultiACE", !MultiAceAvailabilityLogic
                .showNormalHeads(MultiAceAvailabilityLogic.PRESENT));
        check("inconnu garde MultiACE", !MultiAceAvailabilityLogic
                .showNormalHeads(MultiAceAvailabilityLogic.UNKNOWN));
        MultiAceAvailabilityLogic.Tracker t =
                new MultiAceAvailabilityLogic.Tracker();
        check("502 x1 pas bascule", t.record(
                MultiAceAvailabilityLogic.ABSENT)
                == MultiAceAvailabilityLogic.UNKNOWN);
        check("502 x2 pas bascule", t.record(
                MultiAceAvailabilityLogic.ABSENT)
                == MultiAceAvailabilityLogic.UNKNOWN);
        check("502 x3 absent Têtes", t.record(
                MultiAceAvailabilityLogic.ABSENT)
                == MultiAceAvailabilityLogic.ABSENT);
        check("retour présent réactive", t.record(
                MultiAceAvailabilityLogic.PRESENT)
                == MultiAceAvailabilityLogic.PRESENT);
        check("compteur remis zéro", t.totalFailures() == 0);
        MultiAceAvailabilityLogic.Tracker net =
                new MultiAceAvailabilityLogic.Tracker();
        int result = MultiAceAvailabilityLogic.UNKNOWN;
        for (int i = 0; i < 4; i++) {
            result = net.record(MultiAceAvailabilityLogic.UNKNOWN);
        }
        check("réseau x4 pas bascule", result
                == MultiAceAvailabilityLogic.UNKNOWN);
        check("réseau x5 absent", net.record(
                MultiAceAvailabilityLogic.UNKNOWN)
                == MultiAceAvailabilityLogic.ABSENT);
        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) System.exit(1);
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
