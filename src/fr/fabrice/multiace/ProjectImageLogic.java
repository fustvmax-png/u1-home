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

    static String hexOf(int rgb) {
        return rgb < 0 ? "" : String.format(
                java.util.Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
    }

    private static final class Cluster {
        int count;
        long r;
        long g;
        long b;
        long brightR;
        long brightG;
        long brightB;
        int brightCount;
        double hue;
        boolean neutral;
        int representative = -1;
    }

    /**
     * Palette source effective d'une miniature. Les couleurs
     * déclarées distinctes sont conservées telles quelles. Quand
     * le projet déclare des blancs/doublons alors que les objets
     * de la miniature sont rouge/jaune/etc. (captures 10.3), les
     * zones dominantes de l'image donnent la vraie couleur de
     * chaque emplacement ambigu, dans l'ordre des filaments.
     * active=null signifie tous les emplacements actifs.
     */
    static int[] inferPalette(int[] pixels, int[] declared,
                              boolean[] active) {
        if (declared == null) {
            return new int[0];
        }
        int[] result = declared.clone();
        if (pixels == null || pixels.length == 0) {
            return result;
        }
        java.util.List<Cluster> clusters = dominantClusters(pixels);
        if (clusters.isEmpty()) {
            return result;
        }
        boolean[] isActive = new boolean[declared.length];
        for (int i = 0; i < declared.length; i++) {
            isActive[i] = active == null || i >= active.length
                    || active[i];
            if (!isActive[i]) {
                result[i] = -1;
            }
        }
        // Emplacements sûrs : couleur valide, non blanche, unique.
        java.util.List<Integer> ambiguous =
                new java.util.ArrayList<>();
        java.util.List<Integer> whiteSlots =
                new java.util.ArrayList<>();
        for (int i = 0; i < declared.length; i++) {
            if (!isActive[i]) {
                continue;
            }
            int rgb = declared[i] & 0xFFFFFF;
            if (declared[i] < 0) {
                ambiguous.add(i);
            } else if (rgb == 0xFFFFFF) {
                whiteSlots.add(i);
            } else if (countDeclared(declared, isActive, rgb) > 1
                    && firstDeclared(declared, isActive, rgb) != i) {
                ambiguous.add(i);
            }
        }
        // Retirer les zones déjà expliquées par une couleur sûre.
        for (int i = 0; i < declared.length; i++) {
            if (!isActive[i] || declared[i] < 0
                    || (declared[i] & 0xFFFFFF) == 0xFFFFFF
                    || ambiguous.contains(i)) {
                continue;
            }
            removeMatchingCluster(clusters, declared[i]);
        }
        // Un blanc unique peut être un vrai blanc : il ne devient
        // ambigu que s'il reste une zone saturée inexpliquée en
        // plus des emplacements déjà ambigus. Plusieurs blancs
        // sont ambigus d'emblée (bug captures : 2 x #FFFFFF).
        int saturated = 0;
        for (Cluster cluster : clusters) {
            if (!cluster.neutral) {
                saturated++;
            }
        }
        if (whiteSlots.size() > 1 || saturated > ambiguous.size()) {
            ambiguous.addAll(whiteSlots);
            java.util.Collections.sort(ambiguous);
        } else if (!whiteSlots.isEmpty()) {
            removeMatchingCluster(clusters, 0xFFFFFF);
        }
        if (ambiguous.isEmpty()) {
            return result;
        }
        // Zones saturées d'abord (la couleur de l'objet), puis
        // blanc/neutres : plateau jaune + blanc -> jaune sur le
        // premier emplacement ambigu, blanc sur le second.
        java.util.Collections.sort(clusters,
                new java.util.Comparator<Cluster>() {
                    @Override public int compare(Cluster a,
                                                 Cluster b) {
                        if (a.neutral != b.neutral) {
                            return a.neutral ? 1 : -1;
                        }
                        return b.count - a.count;
                    }
                });
        int clusterIndex = 0;
        for (int slot : ambiguous) {
            if (clusterIndex < clusters.size()) {
                result[slot] =
                        clusters.get(clusterIndex++).representative;
            } else if (result[slot] < 0) {
                result[slot] = 0xFFFFFF;
            }
        }
        return result;
    }

    private static int countDeclared(int[] declared,
                                     boolean[] active, int rgb) {
        int count = 0;
        for (int i = 0; i < declared.length; i++) {
            if (active[i] && declared[i] >= 0
                    && (declared[i] & 0xFFFFFF) == rgb) {
                count++;
            }
        }
        return count;
    }

    private static int firstDeclared(int[] declared,
                                     boolean[] active, int rgb) {
        for (int i = 0; i < declared.length; i++) {
            if (active[i] && declared[i] >= 0
                    && (declared[i] & 0xFFFFFF) == rgb) {
                return i;
            }
        }
        return -1;
    }

    private static void removeMatchingCluster(
            java.util.List<Cluster> clusters, int rgb) {
        double[] declaredHsv = hsv((rgb >> 16) & 0xFF,
                (rgb >> 8) & 0xFF, rgb & 0xFF);
        Cluster best = null;
        double bestScore = Double.MAX_VALUE;
        for (Cluster cluster : clusters) {
            int rep = cluster.representative;
            double score = score((rep >> 16) & 0xFF,
                    (rep >> 8) & 0xFF, rep & 0xFF, rgb);
            if (declaredHsv[1] < 0.14 && cluster.neutral
                    && declaredHsv[2] > 0.72) {
                score = Math.abs(1.0 - value(rep));
            }
            if (score < bestScore) {
                bestScore = score;
                best = cluster;
            }
        }
        if (best != null && bestScore <= 0.85) {
            clusters.remove(best);
        }
    }

    /** Zones dominantes hors fond sombre, ombrages regroupés. */
    private static java.util.List<Cluster> dominantClusters(
            int[] pixels) {
        java.util.Map<Integer, Cluster> bins =
                new java.util.LinkedHashMap<>();
        int step = Math.max(1, pixels.length / 200000);
        int foreground = 0;
        for (int i = 0; i < pixels.length; i += step) {
            int argb = pixels[i];
            if (((argb >>> 24) & 0xFF) < 128) {
                continue;
            }
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            double[] hsv = hsv(r, g, b);
            // Fond/plateau sombre et contours quasi noirs.
            if (hsv[2] < 0.16
                    || (hsv[1] < 0.16 && hsv[2] < 0.34)) {
                continue;
            }
            foreground++;
            boolean neutral = hsv[1] < 0.16;
            int key;
            if (neutral) {
                key = hsv[2] > 0.68 ? 1000
                        : hsv[2] > 0.42 ? 1001 : 1002;
            } else {
                key = (int) Math.round(hsv[0] / 15.0) % 24;
            }
            Cluster cluster = bins.get(key);
            if (cluster == null) {
                cluster = new Cluster();
                cluster.neutral = neutral;
                cluster.hue = neutral ? -1 : key * 15.0;
                bins.put(key, cluster);
            }
            cluster.count++;
            cluster.r += r;
            cluster.g += g;
            cluster.b += b;
            if (hsv[2] >= 0.62) {
                cluster.brightCount++;
                cluster.brightR += r;
                cluster.brightG += g;
                cluster.brightB += b;
            }
        }
        java.util.List<Cluster> clusters =
                new java.util.ArrayList<>();
        for (Cluster cluster : bins.values()) {
            if (cluster.count >= Math.max(12, foreground / 300)) {
                clusters.add(cluster);
            }
        }
        // Fusionner les teintes voisines (rouge 345/0/15...).
        boolean merged = true;
        while (merged) {
            merged = false;
            outer:
            for (int i = 0; i < clusters.size(); i++) {
                for (int j = i + 1; j < clusters.size(); j++) {
                    Cluster a = clusters.get(i);
                    Cluster b = clusters.get(j);
                    if (a.neutral || b.neutral) {
                        continue;
                    }
                    double diff = Math.abs(a.hue - b.hue);
                    if (diff > 180) {
                        diff = 360 - diff;
                    }
                    if (diff <= 22) {
                        mergeInto(a, b);
                        clusters.remove(j);
                        merged = true;
                        break outer;
                    }
                }
            }
        }
        for (Cluster cluster : clusters) {
            cluster.representative = representative(cluster);
        }
        java.util.Collections.sort(clusters,
                new java.util.Comparator<Cluster>() {
                    @Override public int compare(Cluster a,
                                                 Cluster b) {
                        return b.count - a.count;
                    }
                });
        return clusters;
    }

    private static void mergeInto(Cluster a, Cluster b) {
        double total = a.count + b.count;
        double hueB = b.hue;
        if (Math.abs(a.hue - hueB) > 180) {
            hueB += a.hue > hueB ? 360 : -360;
        }
        a.hue = (a.hue * a.count + hueB * b.count) / total;
        if (a.hue >= 360) {
            a.hue -= 360;
        }
        a.count += b.count;
        a.r += b.r;
        a.g += b.g;
        a.b += b.b;
        a.brightCount += b.brightCount;
        a.brightR += b.brightR;
        a.brightG += b.brightG;
        a.brightB += b.brightB;
    }

    private static int representative(Cluster cluster) {
        long count = cluster.brightCount >= 8
                ? cluster.brightCount : cluster.count;
        long sumR = cluster.brightCount >= 8
                ? cluster.brightR : cluster.r;
        long sumG = cluster.brightCount >= 8
                ? cluster.brightG : cluster.g;
        long sumB = cluster.brightCount >= 8
                ? cluster.brightB : cluster.b;
        int r = (int) Math.round(sumR / (double) count);
        int g = (int) Math.round(sumG / (double) count);
        int b = (int) Math.round(sumB / (double) count);
        if (cluster.neutral) {
            int value = Math.max(r, Math.max(g, b));
            if (value > 168) {
                return 0xFFFFFF;
            }
            int grey = value > 105 ? 0x8A : 0x55;
            return (grey << 16) | (grey << 8) | grey;
        }
        // Dé-ombrager : porter le canal max à pleine valeur pour
        // afficher le vrai rouge/jaune, pas sa moyenne sombre.
        int max = Math.max(r, Math.max(g, b));
        if (max > 40 && max < 255) {
            double scale = 255.0 / max;
            r = clamp((int) Math.round(r * scale));
            g = clamp((int) Math.round(g * scale));
            b = clamp((int) Math.round(b * scale));
        }
        return (r << 16) | (g << 8) | b;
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
        if (bestScore <= MAX_SCORE) {
            return best;
        }
        // Miniature dont la teinte objet diffère de la palette
        // G-code (rouge affiché, filament jaune) : rattacher au
        // filament saturé le plus proche plutôt que laisser la
        // pièce inchangée ou la capter par un blanc.
        if (best >= 0) {
            double[] pixelHsv = hsv(r, g, b);
            int src = source[best];
            double[] sourceHsv = hsv((src >> 16) & 0xFF,
                    (src >> 8) & 0xFF, src & 0xFF);
            double hueDiff = Math.abs(pixelHsv[0] - sourceHsv[0]);
            if (hueDiff > 180) {
                hueDiff = 360 - hueDiff;
            }
            if (pixelHsv[1] > 0.35 && sourceHsv[1] > 0.35
                    && hueDiff <= 85 && bestScore <= 1.75) {
                return best;
            }
        }
        return -1;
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
            // Un pixel saturé (rouge) ne doit jamais être capté
            // par un filament blanc/gris de remplissage.
            if (!pixelGrey && sourceGrey && pixel[2] >= 0.16) {
                return 1.35 + satDiff + valDiff * 0.3;
            }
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
