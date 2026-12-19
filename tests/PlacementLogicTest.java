package fr.fabrice.multiace;

public final class PlacementLogicTest {
    private static int checks;
    private static int failures;
    public static void main(String[] args) {
        double[] c = PlacementLogic.clampOffset(10, 20, 60, 80,
                -50, 500);
        check(c[0] == -10 && c[1] == 190, "clamp plateau");
        check(PlacementLogic.outside(-1, 0, 10, 10), "hors plateau");
        check(!PlacementLogic.outside(0, 0, 270, 270), "limites ok");
        check(PlacementLogic.overlaps(0,0,50,50,40,40,90,90),
                "collision");
        check(!PlacementLogic.overlaps(0,0,50,50,50,0,90,50),
                "bord a bord ok");
        System.out.println("PlacementLogicTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) System.exit(1);
    }
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) { failures++; System.out.println("ECHEC: " + label); }
    }
}
