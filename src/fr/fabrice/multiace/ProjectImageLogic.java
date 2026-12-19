package fr.fabrice.multiace;

/**
 * Image du projet + aperçu recoloré selon les bobines
 * sélectionnées (v10.2) : remap de palette de la miniature
 * source (plateau 3MF / miniature G-code).
 *
 * Segmentation par teinte/saturation/valeur plutôt que par
 * distance RGB brute : un bleu ombré reste bleu, un rouge
 * ombré reste rouge, un blanc ombré (gris) reste rattaché au
 * blanc et un beige ombré au beige. Toutes les couleurs
 * source participent à la segmentation, y compris celles dont
 * la bobine choisie est identique : sinon les zones blanches
 * inchangées étaient rattachées à tort à une autre couleur
 * (bug signalé sur captures le 2026-12-19). Les pixels loin de
 * toute couleur du modèle (fond, plateau) restent inchangés.
 * Logique pure, testable hors ligne.
 */
final class ProjectImageLogic {

    /** Score HSV max pour rattacher un pixel à une couleur. */
    static final double MAX_SCORE = 1.05;

    private ProjectImageLogic() {
    }

    /** "#RRGGBB" / "#RRGGBBAA" / "RRGGBB" -> RGB, ou -1. */
    static int parseRgb(String hex) {
        if (hex == null) {
            return -1;
        }
        String value = hex.trim();
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() == 8) {
            // RRGGBBAA (format Bambu/MakerWorld) : l'alpha est
            // en dernier, jamais en premier.
            value = value.substring(0, 6);
        }
        if (value.length() != 6) {
            return -1;
        }
        try {
            return Integer.parseInt(value, 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** "#RRGGBBAA" -> "#RRGGBB" pour l'affichage, ou l'entrée. */
    static String displayHex(String hex) {
        int rgb = parseRgb(hex);
        if (rgb < 0) {
            return hex == null ? "" : hex;
        }
        return String.format(java.util.Locale.ROOT, "#%06X", rgb);
    }

    static int[] parsePalette(java.util.List<String> colors) {
        if (colors == null) {
            return new int[0];
        }
        int[] palette = new int[colors.size()];
        for (int i = 0; i < colors.size(); i++) {
            palette[i] = parseRgb(colors.get(i));
        }
        return palette;
    }

    /**
     * Indice du filament source auquel rattacher un pixel RGB,
     * ou -1 si le pixel est loin de toute couleur du modèle
     * (fond, plateau). Toutes les couleurs source valides
     * participent, même inchangées.
     */
    static int classify(int r, int g, int b, int[] source) {
        if (source == null) {
            return -1;
        }
        int pixel = (r << 16) | (g << 8) | b;
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < source.length; i++) {
            if (source[i] < 0) {
                continue;
            }
            if ((source[i] & 0xFFFFFF) == pixel) {
                return i;
            }
            double score = score(r, g, b, source[i]);
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return bestScore <= MAX_SCORE ? best : -1;
    }

    /**
     * Recolore un pixel ARGB : source[] et target[] alignés par
     * filament. Cible -1 ou égale à la source = inchangé pour
     * ce filament, mais le filament compte quand même dans la
     * segmentation. Alpha préservé, ombrage préservé par le
     * rapport de valeur (canal max) pixel/source.
     */
    static int recolorPixel(int argb, int[] source, int[] target) {
        int alpha = (argb >>> 24) & 0xFF;
        if (alpha == 0 || source == null || target == null) {
            return argb;
        }
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        int best = classify(r, g, b, source);
        if (best < 0 || best >= target.length
                || target[best] < 0
                || (target[best] & 0xFFFFFF)
                        == (source[best] & 0xFFFFFF)) {
            return argb;
        }
        double sourceValue = value(source[best]);
        double pixelValue = Math.max(r, Math.max(g, b)) / 255.0;
        double ratio = sourceValue < 0.04 ? 1.0
                : Math.max(0.30, Math.min(1.35,
                        pixelValue / sourceValue));
        int tr = clamp((int) Math.round(
                ((target[best] >> 16) & 0xFF) * ratio));
        int tg = clamp((int) Math.round(
                ((target[best] >> 8) & 0xFF) * ratio));
        int tb = clamp((int) Math.round(
                (target[best] & 0xFF) * ratio));
        return (alpha << 24) | (tr << 16) | (tg << 8) | tb;
    }

    static void recolorPixels(int[] pixels, int[] source,
                              int[] target) {
        if (pixels == null) {
            return;
        }
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = recolorPixel(pixels[i], source, target);
        }
    }

    /** Vrai si au moins une couleur choisie diffère du modèle. */
    static boolean paletteChanged(int[] source, int[] target) {
        if (source == null || target == null) {
            return false;
        }
        int count = Math.min(source.length, target.length);
        for (int i = 0; i < count; i++) {
            if (source[i] >= 0 && target[i] >= 0
                    && source[i] != target[i]) {
                return true;
            }
        }
        return false;
    }

    /**
     * Score de rattachement pixel -> couleur source, en HSV.
     * La teinte domine pour les couleurs saturées (bleu contre
     * rouge), la saturation sépare blanc/gris/noir des couleurs
     * et le beige du blanc, la valeur départage blanc/gris/noir
     * et les ombrages.
     */
    private static double score(int r, int g, int b, int rgb) {
        double[] pixel = hsv(r, g, b);
        double[] source = hsv((rgb >> 16) & 0xFF,
                (rgb >> 8) & 0xFF, rgb & 0xFF);
        double satDiff = Math.abs(pixel[1] - source[1]);
        double valDiff = Math.abs(pixel[2] - source[2]);
        boolean pixelGrey = pixel[1] < 0.12;
        boolean sourceGrey = source[1] < 0.12;
        // Fond/plateau sombre et peu saturé : ne le rattacher
        // qu'à une couleur source grise/noire de valeur proche,
        // jamais à un bleu ou un beige ombré.
        double backgroundGate = pixel[2] < 0.25 && pixel[1] < 0.35
                && !(sourceGrey && valDiff < 0.18) ? 0.6 : 0;
        if (pixelGrey && sourceGrey) {
            return valDiff * 1.25 + satDiff * 0.8 + backgroundGate;
        }
        if (pixelGrey != sourceGrey) {
            // Gris contre couleur (ou l'inverse) : fort écart,
            // sauf pixel très sombre où la teinte est illisible
            // et où seule la valeur compte vraiment.
            double dark = pixel[2] < 0.16 && source[2] < 0.45
                    ? 0.35 : 1.0;
            return (0.72 + satDiff * 0.7 + valDiff * 0.45) * dark
                    + (dark < 1.0 ? valDiff * 0.8 : 0)
                    + backgroundGate;
        }
        double hueDiff = Math.abs(pixel[0] - source[0]);
        if (hueDiff > 180) {
            hueDiff = 360 - hueDiff;
        }
        double valueRatio = Math.abs(Math.log(
                (pixel[2] + 0.03) / (source[2] + 0.03)));
        // Chroma absolu (max-min) : sépare un rouge éclairci
        // (rose, chroma encore fort) d'un beige proche en
        // teinte. Pondéré par la valeur pour ne pas pénaliser
        // les ombrages sombres, où le chroma s'écrase.
        double pixelChroma = (Math.max(r, Math.max(g, b))
                - Math.min(r, Math.min(g, b))) / 255.0;
        double sourceChroma = (Math.max((rgb >> 16) & 0xFF,
                Math.max((rgb >> 8) & 0xFF, rgb & 0xFF))
                - Math.min((rgb >> 16) & 0xFF,
                Math.min((rgb >> 8) & 0xFF, rgb & 0xFF))) / 255.0;
        double chromaTerm = Math.abs(pixelChroma - sourceChroma)
                * 1.8 * Math.min(pixel[2], source[2]);
        return hueDiff / 180.0 * 2.6 + satDiff * 0.55
                + valueRatio * 0.25 + chromaTerm + backgroundGate;
    }

    /** HSV : teinte 0-360, saturation 0-1, valeur 0-1. */
    private static double[] hsv(int r, int g, int b) {
        double max = Math.max(r, Math.max(g, b)) / 255.0;
        double min = Math.min(r, Math.min(g, b)) / 255.0;
        double delta = max - min;
        double hue = 0;
        if (delta > 0) {
            double rr = r / 255.0;
            double gg = g / 255.0;
            double bb = b / 255.0;
            if (max == rr) {
                hue = 60 * (((gg - bb) / delta) % 6);
            } else if (max == gg) {
                hue = 60 * ((bb - rr) / delta + 2);
            } else {
                hue = 60 * ((rr - gg) / delta + 4);
            }
            if (hue < 0) {
                hue += 360;
            }
        }
        double saturation = max == 0 ? 0 : delta / max;
        return new double[] {hue, saturation, max};
    }

    private static double value(int rgb) {
        int max = Math.max((rgb >> 16) & 0xFF,
                Math.max((rgb >> 8) & 0xFF, rgb & 0xFF));
        return max / 255.0;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
