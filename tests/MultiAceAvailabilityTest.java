package fr.fabrice.multiace;

/** Tests détection MultiACE v12.0 : présent, absent prouvé, inconnu. */
public final class MultiAceAvailabilityTest {
    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        check("404 absent", MultiAceAvailabilityLogic.fromHttpCode(404)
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
