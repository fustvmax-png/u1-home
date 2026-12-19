package fr.fabrice.multiace;

/**
 * Conversion des coordonnées tactiles du téléphone vers l'espace pixel
 * de l'écran de l'imprimante (480×320).
 *
 * L'image de l'écran miroir est affichée en « fit center » : elle est
 * mise à l'échelle pour tenir entièrement dans la vue, centrée, avec
 * des marges (letterbox) en haut/bas en portrait ou à gauche/droite
 * en paysage. Cette classe, sans dépendance Android, est testée hors
 * ligne (tests/ScreenMirrorMapperTest.java).
 */
final class ScreenMirrorMapper {

    static final int PRINTER_WIDTH = 480;
    static final int PRINTER_HEIGHT = 320;

    private ScreenMirrorMapper() {
    }

    /**
     * Convertit un point tactile (x, y) dans une vue de taille
     * viewWidth×viewHeight en coordonnées imprimante {x, y} bornées à
     * 0..479 / 0..319.
     *
     * Retourne null si le point est dans une marge letterbox (hors de
     * l'image affichée) ou si la vue a une taille invalide. Le bord
     * exact droit/bas de l'image est accepté et borné au dernier pixel.
     */
    static int[] map(float viewWidth, float viewHeight, float x, float y) {
        if (viewWidth <= 0 || viewHeight <= 0
                || Float.isNaN(x) || Float.isNaN(y)) {
            return null;
        }
        float scale = Math.min(viewWidth / PRINTER_WIDTH,
                viewHeight / PRINTER_HEIGHT);
        if (scale <= 0) {
            return null;
        }
        float displayedWidth = PRINTER_WIDTH * scale;
        float displayedHeight = PRINTER_HEIGHT * scale;
        float left = (viewWidth - displayedWidth) / 2f;
        float top = (viewHeight - displayedHeight) / 2f;

        if (x < left || x > left + displayedWidth
                || y < top || y > top + displayedHeight) {
            return null;
        }
        int printerX = (int) Math.floor((x - left) / scale);
        int printerY = (int) Math.floor((y - top) / scale);
        if (printerX < 0) {
            printerX = 0;
        } else if (printerX > PRINTER_WIDTH - 1) {
            printerX = PRINTER_WIDTH - 1;
        }
        if (printerY < 0) {
            printerY = 0;
        } else if (printerY > PRINTER_HEIGHT - 1) {
            printerY = PRINTER_HEIGHT - 1;
        }
        return new int[]{printerX, printerY};
    }
}
