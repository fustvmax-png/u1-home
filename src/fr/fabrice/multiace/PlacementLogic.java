package fr.fabrice.multiace;

/** Placement des objets sur le plateau U1 270 x 270 (v10.3). */
final class PlacementLogic {
    static final double PLATE_MM = 270.0;

    private PlacementLogic() {
    }

    /** Borne un déplacement pour garder l'objet dans le plateau. */
    static double[] clampOffset(double minX, double minY,
            double maxX, double maxY, double dx, double dy) {
        double lowX = -minX;
        double highX = PLATE_MM - maxX;
        double lowY = -minY;
        double highY = PLATE_MM - maxY;
        if (highX < lowX) {
            dx = (lowX + highX) / 2.0;
        } else {
            dx = Math.max(lowX, Math.min(highX, dx));
        }
        if (highY < lowY) {
            dy = (lowY + highY) / 2.0;
        } else {
            dy = Math.max(lowY, Math.min(highY, dy));
        }
        return new double[] {dx, dy};
    }

    static boolean outside(double minX, double minY,
            double maxX, double maxY) {
        return minX < -0.01 || minY < -0.01
                || maxX > PLATE_MM + 0.01
                || maxY > PLATE_MM + 0.01;
    }

    static boolean overlaps(double aMinX, double aMinY,
            double aMaxX, double aMaxY, double bMinX, double bMinY,
            double bMaxX, double bMaxY) {
        return aMinX < bMaxX - 0.5 && aMaxX > bMinX + 0.5
                && aMinY < bMaxY - 0.5 && aMaxY > bMinY + 0.5;
    }
}
