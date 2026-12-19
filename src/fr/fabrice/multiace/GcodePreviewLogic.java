package fr.fabrice.multiace;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Aperçu du G-code tranché (v9.2) : parse le vrai G-code
 * (extrusions G0/G1/G2/G3 avec E positif, couches Z, outils
 * T0-T3) en segments échantillonnés, mémoire bornée même sur
 * un fichier de 48 Mo : au-delà du plafond, on garde un segment
 * sur 2, puis 4, etc. (les couches et dimensions restent exactes).
 * Logique pure, testable hors ligne.
 */
final class GcodePreviewLogic {

    static final int MAX_SEGMENTS = 40000;
    static final double PLATE_MM = 270.0;

    static final class Layer {
        double z;
        float[] segments = new float[0]; // x1,y1,x2,y2 par segment
        byte[] tools = new byte[0];
        int count;
    }

    static final class Preview {
        final List<Layer> layers = new ArrayList<>();
        final List<String> filamentColors = new ArrayList<>();
        /** Matières par extrudeur (; filament_type), v9.7. */
        final List<String> filamentTypes = new ArrayList<>();
        final boolean[] toolsUsed = new boolean[16];
        /** En-tête multi-couleurs virtuel, si présent. */
        MultiColorLogic.Header multiColor;
        long totalSegments;
        int keptSegments;
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ;
        /** Couches annoncées par le slicer (; total layer number). */
        int declaredLayers;
        boolean ok;

        int layerCount() {
            return layers.size();
        }

        double widthMm() {
            return ok ? maxX - minX : 0;
        }

        double depthMm() {
            return ok ? maxY - minY : 0;
        }

        String dimensionsText() {
            if (!ok) {
                return I18n.t("Aperçu non lisible dans ce G-code.");
            }
            int shown = declaredLayers > 0 ? declaredLayers
                    : layerCount();
            return String.format(I18n.locale(),
                    I18n.t("Pièce : %.0f × %.0f mm, hauteur %.0f mm, %d couches"),
                    widthMm(), depthMm(), maxZ, shown);
        }
    }

    private GcodePreviewLogic() {
    }

    static Preview parse(InputStream input) throws Exception {
        return parse(input, MAX_SEGMENTS);
    }

    static Preview parse(InputStream input, int maxSegments)
            throws Exception {
        Preview preview = new Preview();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(input, "UTF-8"), 64 * 1024);
        double x = 0;
        double y = 0;
        double z = 0;
        double e = 0;
        boolean hasPos = false;
        boolean relativeE = true; // Orca/Snapmaker : M83 par défaut
        boolean relativeXyz = false;
        int tool = 0;
        boolean layerChangePending = true;
        Layer current = null;
        long[] seenByTool = new long[preview.toolsUsed.length];
        int stride = 1;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                continue;
            }
            char first = line.charAt(0);
            if (first == ';') {
                if (line.startsWith("; total layer number:")) {
                    try {
                        preview.declaredLayers = Integer.parseInt(
                                line.substring(line.indexOf(':') + 1)
                                        .trim());
                    } catch (NumberFormatException ignored) {
                        // Nombre illisible : comptage maison.
                    }
                } else if (line.startsWith(";LAYER_CHANGE")
                        || line.startsWith(";LAYER:")) {
                    // Vraies couches Orca/Prusa seulement. Les
                    // « ; layer #N » de la tour de purge et les
                    // réglages « ; layer_height = … » en fin de
                    // fichier ne sont PAS des couches (v9.4 :
                    // 1319 affichées au lieu de 750 sur le loup).
                    layerChangePending = true;
                } else if (line.contains("U1HOME_MULTICOLOR")) {
                    preview.multiColor =
                            MultiColorLogic.parseHeader(line);
                } else if (line.contains("Change Tool")) {
                    // G-code virtuel réécrit : la couleur des
                    // segments suit le filament virtuel, pas la
                    // tête physique T0-T3.
                    java.util.regex.Matcher change =
                            java.util.regex.Pattern.compile(
                                    "Change Tool(\\d+)\\s*->\\s*Tool(\\d+)")
                                    .matcher(line);
                    if (change.find()) {
                        tool = Integer.parseInt(change.group(2));
                    }
                } else if (line.contains("filament_colour")
                        || line.contains("filament_color")) {
                    parseColors(line, preview.filamentColors);
                } else if (isFilamentTypeLine(line)) {
                    parseTypes(line, preview.filamentTypes);
                } else if (line.contains("filament used")) {
                    // Quantités par filament (en-tête/pied Orca) :
                    // un outil consommé ne doit jamais être masqué
                    // de la liste des couleurs, même si ses
                    // extrusions sont rares ou en macro.
                    parseUsedAmounts(line, preview.toolsUsed);
                }
                continue;
            }
            int semi = line.indexOf(';');
            String code = semi >= 0 ? line.substring(0, semi) : line;
            code = code.trim();
            if (code.isEmpty()) {
                continue;
            }
            char cmd = code.charAt(0);
            if (cmd == 'T' && code.length() <= 3) {
                try {
                    int t = Integer.parseInt(code.substring(1).trim());
                    if (t >= 0 && t < preview.toolsUsed.length) {
                        tool = physicalToVirtual(preview, tool, t);
                    }
                } catch (NumberFormatException ignored) {
                    // T sans numéro : ignoré.
                }
                continue;
            }
            Integer macroTool = macroTool(code);
            if (macroTool != null) {
                tool = physicalToVirtual(preview, tool, macroTool);
                continue;
            }
            if (code.startsWith("M82")) {
                relativeE = false;
                continue;
            }
            if (code.startsWith("M83")) {
                relativeE = true;
                continue;
            }
            if (code.startsWith("G90")) {
                relativeXyz = false;
                continue;
            }
            if (code.startsWith("G91")) {
                relativeXyz = true;
                continue;
            }
            if (code.startsWith("G92")) {
                Double ev = word(code, 'E');
                if (ev != null) {
                    e = ev;
                }
                Double xv = word(code, 'X');
                if (xv != null) {
                    x = xv;
                }
                Double yv = word(code, 'Y');
                if (yv != null) {
                    y = yv;
                }
                Double zv = word(code, 'Z');
                if (zv != null) {
                    z = zv;
                }
                continue;
            }
            boolean move = code.startsWith("G1") || code.startsWith("G0")
                    || code.startsWith("G2") || code.startsWith("G3");
            if (!move) {
                continue;
            }
            // Évite G10/G11 (rétraction firmware) confondus avec G1.
            if (code.length() > 2 && Character.isDigit(code.charAt(2))) {
                continue;
            }
            Double xv = word(code, 'X');
            Double yv = word(code, 'Y');
            Double zv = word(code, 'Z');
            Double ev = word(code, 'E');
            double nx = xv == null ? x : (relativeXyz ? x + xv : xv);
            double ny = yv == null ? y : (relativeXyz ? y + yv : yv);
            double nz = zv == null ? z : (relativeXyz ? z + zv : zv);
            double de = 0;
            if (ev != null) {
                de = relativeE ? ev : ev - e;
                e = relativeE ? e + ev : ev;
            }
            boolean extruding = de > 0.00001 && hasPos
                    && (Math.abs(nx - x) > 0.001
                            || Math.abs(ny - y) > 0.001);
            if (extruding) {
                if (current == null
                        || nz > current.z + 0.011) {
                    // Nouvelle couche seulement si Z monte vraiment.
                    // Un LAYER_CHANGE à Z égal (purge de début, tour
                    // de purge, jupe) reste dans la même couche, et
                    // le Z-hop ne crée pas de couche fantôme.
                    current = new Layer();
                    current.z = nz;
                    preview.layers.add(current);
                    layerChangePending = false;
                } else if (layerChangePending
                        && nz < current.z - 0.011) {
                    // Retour bas annoncé par le slicer (rare) :
                    // on garde la couche courante, Z inchangé.
                    layerChangePending = false;
                }
                preview.totalSegments++;
                preview.toolsUsed[Math.min(tool,
                        preview.toolsUsed.length - 1)] = true;
                preview.minX = Math.min(preview.minX, Math.min(x, nx));
                preview.maxX = Math.max(preview.maxX, Math.max(x, nx));
                preview.minY = Math.min(preview.minY, Math.min(y, ny));
                preview.maxY = Math.max(preview.maxY, Math.max(y, ny));
                preview.maxZ = Math.max(preview.maxZ, nz);
                // Échantillonnage par outil : un compteur global
                // peut tomber toujours sur le même outil quand les
                // objets alternent et faire disparaître l'autre.
                long seen = ++seenByTool[Math.min(tool,
                        seenByTool.length - 1)];
                if ((seen - 1) % stride == 0) {
                    addSegment(current, x, y, nx, ny, tool);
                    preview.keptSegments++;
                    if (preview.keptSegments > maxSegments) {
                        downsample(preview);
                        stride *= 2;
                    }
                }
            }
            x = nx;
            y = ny;
            z = nz;
            hasPos = true;
        }
        reader.close();
        preview.ok = !preview.layers.isEmpty()
                && preview.totalSegments > 0;
        return preview;
    }


    /** Métadonnées seules (tête+queue), sans relire tout le G-code. */
    static Preview parseMetadata(String text) {
        Preview preview = new Preview();
        if (text == null) return preview;
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.contains("U1HOME_MULTICOLOR")) {
                preview.multiColor = MultiColorLogic.parseHeader(t);
            } else if (t.contains("filament_colour")
                    || t.contains("filament_color")) {
                parseColors(t, preview.filamentColors);
            } else if (t.startsWith(";") && isFilamentTypeLine(t)) {
                parseTypes(t, preview.filamentTypes);
            } else if (t.contains("filament used")) {
                parseUsedAmounts(t, preview.toolsUsed);
            } else if (t.startsWith("; total layer number:")) {
                try { preview.declaredLayers = Integer.parseInt(
                        t.substring(t.indexOf(':') + 1).trim());
                } catch (Exception ignored) { }
            }
        }
        if (preview.multiColor != null) {
            for (int i = 0; i < preview.multiColor.virtualCount
                    && i < preview.toolsUsed.length; i++) {
                preview.toolsUsed[i] = true;
            }
        }
        return preview;
    }

    /**
     * G-code virtuel : T/M109 physiques ne doivent pas écraser le
     * filament virtuel courant (donné par Change Tool). Sans
     * en-tête virtuel, comportement inchangé.
     */
    private static int physicalToVirtual(Preview preview,
                                         int currentTool, int physical) {
        MultiColorLogic.Header header = preview.multiColor;
        if (header == null || header.slotHeads.length == 0) {
            return physical;
        }
        if (currentTool >= 0 && currentTool < header.slotHeads.length
                && header.slotHeads[currentTool] == physical) {
            return currentTool;
        }
        for (int slot = 0; slot < header.slotHeads.length; slot++) {
            if (header.slotHeads[slot] == physical) return slot;
        }
        return physical;
    }

    /** Outil visé par une macro/température U1, ou null. */
    private static Integer macroTool(String code) {
        java.util.regex.Matcher extruder = java.util.regex.Pattern
                .compile("(?i)\\bEXTRUDER\\s*=\\s*(\\d+)")
                .matcher(code);
        if (extruder.find()) {
            try {
                int t = Integer.parseInt(extruder.group(1));
                if (t >= 0 && t < 16) {
                    return t;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (code.startsWith("M104") || code.startsWith("M109")) {
            Double t = word(code, 'T');
            if (t != null && t >= 0 && t < 8) {
                return t.intValue();
            }
        }
        return null;
    }

    /** "; filament used [g] = 0.00, 12.30" -> outils consommés. */
    private static void parseUsedAmounts(String line,
                                         boolean[] toolsUsed) {
        int eq = Math.max(line.indexOf('='), line.indexOf(':'));
        if (eq < 0) {
            return;
        }
        String[] parts = line.substring(eq + 1).split("[,;]");
        for (int i = 0; i < parts.length
                && i < toolsUsed.length; i++) {
            try {
                if (Double.parseDouble(parts[i].trim()) > 0) {
                    toolsUsed[i] = true;
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    /** « ; filament_type = PLA;PETG », pas les clés voisines. */
    private static boolean isFilamentTypeLine(String line) {
        String trimmed = line.substring(1).trim();
        if (!trimmed.startsWith("filament_type")
                || trimmed.length() <= "filament_type".length()) {
            return false;
        }
        char next = trimmed.charAt("filament_type".length());
        return next == ' ' || next == '=' || next == '\t';
    }

    private static void parseTypes(String line, List<String> out) {
        if (!out.isEmpty()) {
            return;
        }
        int eq = line.indexOf('=');
        if (eq < 0) {
            return;
        }
        for (String part : line.substring(eq + 1).split("[;,]")) {
            out.add(part.trim());
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
            out.remove(out.size() - 1);
        }
    }

    private static void parseColors(String line, List<String> out) {
        int eq = line.indexOf('=');
        if (eq < 0) {
            return;
        }
        List<String> found = new ArrayList<>();
        for (String part : line.substring(eq + 1).split("[;,]")) {
            String color = part.trim();
            if (color.startsWith("#") && color.length() >= 7) {
                found.add(color.substring(0, 7));
            }
        }
        // Le bloc de configuration final fait foi ; une ligne
        // courte vue avant ne doit pas masquer la palette complète.
        if (found.size() >= out.size() && !found.isEmpty()) {
            out.clear();
            out.addAll(found);
        }
    }

    /** Rend une couleur sombre visible sur le fond sombre. */
    static int visibleRgb(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        double luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        if (luminance >= 72 || Math.max(r, Math.max(g, b)) >= 110) {
            return rgb & 0xFFFFFF;
        }
        double mix = Math.min(0.72, (72 - luminance) / 110.0);
        r = (int) Math.round(r + (185 - r) * mix);
        g = (int) Math.round(g + (195 - g) * mix);
        b = (int) Math.round(b + (215 - b) * mix);
        return (r << 16) | (g << 8) | b;
    }

    /** Valeur du mot (X/Y/Z/E) dans une ligne G-code, ou null. */
    static Double word(String code, char letter) {
        for (int i = 1; i < code.length(); i++) {
            if (code.charAt(i) == letter
                    && (code.charAt(i - 1) == ' '
                            || code.charAt(i - 1) == '\t')) {
                int start = i + 1;
                int end = start;
                while (end < code.length()) {
                    char c = code.charAt(end);
                    if (Character.isDigit(c) || c == '.' || c == '-'
                            || c == '+') {
                        end++;
                    } else {
                        break;
                    }
                }
                if (end > start) {
                    try {
                        return Double.parseDouble(
                                code.substring(start, end));
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
                return null;
            }
        }
        return null;
    }

    private static void addSegment(Layer layer, double x1, double y1,
            double x2, double y2, int tool) {
        if (layer.count * 4 + 4 > layer.segments.length) {
            int newSize = Math.max(256, layer.segments.length * 2);
            float[] grown = new float[newSize];
            System.arraycopy(layer.segments, 0, grown, 0,
                    layer.count * 4);
            layer.segments = grown;
            byte[] grownTools = new byte[newSize / 4];
            System.arraycopy(layer.tools, 0, grownTools, 0, layer.count);
            layer.tools = grownTools;
        }
        int i = layer.count * 4;
        layer.segments[i] = (float) x1;
        layer.segments[i + 1] = (float) y1;
        layer.segments[i + 2] = (float) x2;
        layer.segments[i + 3] = (float) y2;
        layer.tools[layer.count] = (byte) tool;
        layer.count++;
    }

    /**
     * Garde un segment sur deux par outil et par couche. Un pas
     * global sur des objets alternés T0/T3 peut supprimer tout
     * un outil ; le premier segment de chaque série est gardé.
     */
    private static void downsample(Preview preview) {
        int kept = 0;
        for (Layer layer : preview.layers) {
            int write = 0;
            int[] seenByTool = new int[preview.toolsUsed.length];
            int previousTool = -1;
            for (int read = 0; read < layer.count; read++) {
                int tool = Math.min(layer.tools[read],
                        seenByTool.length - 1);
                int seen = seenByTool[tool]++;
                if (seen % 2 != 0 && tool == previousTool) {
                    previousTool = tool;
                    continue;
                }
                previousTool = tool;
                if (write != read) {
                    System.arraycopy(layer.segments, read * 4,
                            layer.segments, write * 4, 4);
                    layer.tools[write] = layer.tools[read];
                }
                write++;
            }
            layer.count = write;
            kept += write;
        }
        preview.keptSegments = kept;
    }

    /**
     * Caméra 3D de l'aperçu (v9.4), logique pure testable :
     * azimut autour du plateau, élévation bornée (90 = dessus,
     * ~5 = face), zoom borné, projection perspective douce.
     * Coordonnées modèle en mm, origine coin du plateau, Z haut.
     */
    static final class Camera {
        static final double DEFAULT_AZIMUTH = -35.0;
        static final double DEFAULT_ELEVATION = 55.0;
        static final double MIN_ELEVATION = 5.0;
        static final double MAX_ELEVATION = 90.0;
        static final double MIN_ZOOM = 0.6;
        static final double MAX_ZOOM = 4.0;

        double azimuthDeg = DEFAULT_AZIMUTH;
        double elevationDeg = DEFAULT_ELEVATION;
        double zoom = 1.0;

        void reset3d() {
            azimuthDeg = DEFAULT_AZIMUTH;
            elevationDeg = DEFAULT_ELEVATION;
            zoom = 1.0;
        }

        void viewTop() {
            azimuthDeg = 0.0;
            elevationDeg = MAX_ELEVATION;
            zoom = 1.0;
        }

        void viewFront() {
            azimuthDeg = 0.0;
            elevationDeg = 8.0;
            zoom = 1.0;
        }

        /** Glisser doigt : dx tourne autour, dy incline. */
        void drag(double dxPx, double dyPx) {
            azimuthDeg = wrapAzimuth(azimuthDeg + dxPx * 0.35);
            elevationDeg = clamp(elevationDeg + dyPx * 0.25,
                    MIN_ELEVATION, MAX_ELEVATION);
        }

        void pinch(double factor) {
            if (factor > 0 && !Double.isNaN(factor)) {
                zoom = clamp(zoom * factor, MIN_ZOOM, MAX_ZOOM);
            }
        }

        static double wrapAzimuth(double deg) {
            double wrapped = deg % 360.0;
            if (wrapped > 180.0) {
                wrapped -= 360.0;
            } else if (wrapped <= -180.0) {
                wrapped += 360.0;
            }
            return wrapped;
        }

        static double clamp(double value, double min, double max) {
            return Math.max(min, Math.min(max, value));
        }

        /**
         * Projette un point modèle (mm) en coordonnées écran
         * relatives au centre du plateau, avant échelle/zoom.
         * out[0]=x écran, out[1]=y écran (bas positif),
         * out[2]=profondeur (grand = loin, à dessiner d'abord).
         */
        void project(double xMm, double yMm, double zMm,
                double[] out) {
            double az = Math.toRadians(azimuthDeg);
            double el = Math.toRadians(elevationDeg);
            double dx = xMm - PLATE_MM / 2.0;
            double dy = yMm - PLATE_MM / 2.0;
            double cosAz = Math.cos(az);
            double sinAz = Math.sin(az);
            double screenX = cosAz * dx - sinAz * dy;
            double depth = sinAz * dx + cosAz * dy;
            double sinEl = Math.sin(el);
            double cosEl = Math.cos(el);
            double screenY = -(depth * sinEl + zMm * cosEl);
            double camDepth = depth * cosEl - zMm * sinEl;
            // Perspective douce : focale ~3 plateaux.
            double focal = PLATE_MM * 3.0;
            double persp = focal / Math.max(1.0, focal + camDepth);
            // Vue dessus exacte : perspective estompée quand
            // l'élévation approche 90 degrés.
            persp = 1.0 + (persp - 1.0) * cosEl;
            out[0] = screenX * persp;
            out[1] = screenY * persp;
            out[2] = camDepth;
        }
    }
}
