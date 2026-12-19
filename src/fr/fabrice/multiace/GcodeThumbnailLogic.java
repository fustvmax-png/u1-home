package fr.fabrice.multiace;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Miniature image embarquée dans le G-code (v9.3), au format
 * Orca/Prusa attendu par Moonraker et l'écran U1 : le profil
 * Snapmaker U1 demande « thumbnails = 48x48/PNG, 300x300/PNG »
 * mais le moteur Android ne les génère pas (pas d'interface
 * graphique), donc on les insère nous-mêmes en tête du fichier :
 *
 *   ; thumbnail begin 300x300 12345
 *   ; <base64 du PNG, lignes préfixées « ; »>
 *   ; thumbnail end
 *
 * ATTENTION (bug 9.3 corrigé en 9.4) : le nombre après les
 * dimensions est la longueur du texte BASE64, pas la taille
 * du PNG en octets. Moonraker (metadata.py parse_thumbnails)
 * compare len(base64) au nombre déclaré et rejette le bloc
 * en cas d'écart (« Thumbnail Size Mismatch ») : déclarer
 * png.length rendait la miniature invisible partout.
 *
 * Moonraker les expose ensuite dans metadata.thumbnails[]
 * (relative_path) et l'écran de l'imprimante les affiche dans
 * « Fichiers locaux ». Logique pure, testable hors ligne.
 */
final class GcodeThumbnailLogic {

    static final int[] SIZES = {48, 300};

    static final class Thumbnail {
        int width;
        int height;
        byte[] png;
        /** Taille déclarée dans l'en-tête du bloc relu. */
        int declaredSize = -1;
        /** Longueur du base64 relu (doit égaler declaredSize). */
        int base64Length = -1;
    }

    private GcodeThumbnailLogic() {
    }

    /** Bloc commentaire complet pour un PNG donné. */
    static String block(int width, int height, byte[] png) {
        String b64 = Base64.getEncoder().encodeToString(png);
        StringBuilder out = new StringBuilder();
        // Taille déclarée = longueur du base64 (format Prusa/
        // Orca lu par Moonraker), surtout pas png.length.
        out.append("; thumbnail begin ").append(width).append('x')
                .append(height).append(' ').append(b64.length())
                .append('\n');
        for (int i = 0; i < b64.length(); i += 76) {
            out.append("; ").append(b64, i,
                    Math.min(b64.length(), i + 76)).append('\n');
        }
        out.append("; thumbnail end\n");
        return out.toString();
    }

    static boolean hasThumbnail(String head) {
        return head != null && head.contains("; thumbnail begin");
    }

    /**
     * Blocs relus acceptables par Moonraker : 48 et 300 présents,
     * taille déclarée = longueur base64, PNG aux dimensions
     * annoncées. Faux pour les blocs 9.3 (taille PNG déclarée) :
     * ils doivent être remplacés, pas conservés.
     */
    static boolean validForMoonraker(String head) {
        boolean has48 = false;
        boolean has300 = false;
        for (Thumbnail t : extract(head)) {
            if (t.declaredSize != t.base64Length
                    || t.declaredSize <= 0) {
                return false;
            }
            int[] size = pngSize(t.png);
            if (size == null || size[0] != t.width
                    || size[1] != t.height) {
                return false;
            }
            if (t.width == 48 && t.height == 48) {
                has48 = true;
            }
            if (t.width == 300 && t.height == 300) {
                has300 = true;
            }
        }
        return has48 && has300;
    }

    /** Retire tous les blocs thumbnail existants (idempotence). */
    static String stripThumbnails(String gcode) {
        StringBuilder out = new StringBuilder(gcode.length());
        boolean inside = false;
        boolean skipBlankAfter = false;
        for (String line : gcode.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("; thumbnail begin")) {
                inside = true;
                // Retire la ligne vide qui précède le bloc
                // (celle ajoutée par insert) pour l'idempotence.
                if (out.length() >= 2
                        && out.charAt(out.length() - 1) == '\n'
                        && out.charAt(out.length() - 2) == '\n') {
                    out.setLength(out.length() - 1);
                }
                continue;
            }
            if (inside) {
                if (trimmed.startsWith("; thumbnail end")) {
                    inside = false;
                    skipBlankAfter = true;
                }
                continue;
            }
            if (skipBlankAfter && trimmed.isEmpty()) {
                skipBlankAfter = false;
                continue;
            }
            skipBlankAfter = false;
            out.append(line).append('\n');
        }
        // split(-1) + '\n' ajoute un saut final en trop si le
        // fichier finissait déjà par '\n' : on le retire.
        if (gcode.endsWith("\n") && out.length() > 0
                && out.charAt(out.length() - 1) == '\n') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /**
     * Insère les blocs après le HEADER_BLOCK d'Orca s'il est là
     * (métadonnées intactes), sinon tout en tête. Les anciens
     * blocs sont retirés d'abord : réinsérer ne duplique jamais.
     */
    static String insert(String gcode, List<Thumbnail> thumbnails) {
        String clean = stripThumbnails(gcode);
        StringBuilder blocks = new StringBuilder();
        for (Thumbnail t : thumbnails) {
            blocks.append(block(t.width, t.height, t.png));
        }
        String marker = "; HEADER_BLOCK_END\n";
        int at = clean.indexOf(marker);
        if (at >= 0 && at < 8192) {
            int pos = at + marker.length();
            return clean.substring(0, pos) + "\n" + blocks + "\n"
                    + clean.substring(pos);
        }
        return blocks + "\n" + clean;
    }

    /** Relit les miniatures embarquées (en-tête du fichier). */
    static List<Thumbnail> extract(String head) {
        List<Thumbnail> out = new ArrayList<>();
        if (head == null) {
            return out;
        }
        String[] lines = head.split("\n");
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].trim();
            if (!line.startsWith("; thumbnail begin")) {
                i++;
                continue;
            }
            String[] parts = line.split("\\s+");
            int w = -1;
            int h = -1;
            int declared = -1;
            if (parts.length >= 5) {
                try {
                    declared = Integer.parseInt(parts[4]);
                } catch (NumberFormatException ignored) {
                }
            }
            if (parts.length >= 4) {
                String[] wh = parts[3].split("x");
                if (wh.length == 2) {
                    try {
                        w = Integer.parseInt(wh[0]);
                        h = Integer.parseInt(wh[1]);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            StringBuilder b64 = new StringBuilder();
            i++;
            while (i < lines.length
                    && !lines[i].trim().startsWith("; thumbnail end")) {
                String l = lines[i].trim();
                if (l.startsWith(";")) {
                    b64.append(l.substring(1).trim());
                }
                i++;
            }
            i++; // ligne « thumbnail end »
            if (w > 0 && h > 0 && b64.length() > 0) {
                try {
                    Thumbnail t = new Thumbnail();
                    t.width = w;
                    t.height = h;
                    t.declaredSize = declared;
                    t.base64Length = b64.length();
                    t.png = Base64.getDecoder().decode(b64.toString());
                    out.add(t);
                } catch (IllegalArgumentException ignored) {
                    // Base64 illisible : miniature ignorée.
                }
            }
        }
        return out;
    }

    /** Dimensions lues dans l'en-tête IHDR d'un PNG, ou null. */
    static int[] pngSize(byte[] png) {
        if (png == null || png.length < 24
                || (png[0] & 0xFF) != 0x89 || png[1] != 'P'
                || png[2] != 'N' || png[3] != 'G') {
            return null;
        }
        int w = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16)
                | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
        int h = ((png[20] & 0xFF) << 24) | ((png[21] & 0xFF) << 16)
                | ((png[22] & 0xFF) << 8) | (png[23] & 0xFF);
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    /**
     * Miniature plateau du 3MF source (rendu fidèle de l'auteur) :
     * Metadata/plate_1.png de préférence, sinon premier
     * Metadata/plate_*.png (hors _small). Null si absente.
     */
    static byte[] platePngFrom3mf(byte[] data) {
        if (data == null) {
            return null;
        }
        return platePngFrom3mf(new ByteArrayInputStream(data));
    }

    /** En flux : seul le PNG plateau (plafonné) entre en mémoire. */
    static byte[] platePngFrom3mf(File file, int plateIndex) {
        if (file == null || !file.isFile()) {
            return null;
        }
        if (plateIndex >= 0) {
            byte[] exact = platePngsFrom3mf(file).get(plateIndex);
            if (exact != null) {
                return exact;
            }
            // Plateau choisi sans miniature : ne jamais retomber
            // sur le plateau 1, le rendu G-code prendra le relais.
            return null;
        }
        return platePngFrom3mf(file);
    }

    /** Plateau encodé dans un nom ...-plateau4.gcode, ou -1. */
    static int plateIndexFromGcodeName(String name) {
        if (name == null) {
            return -1;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?i)-plateau(\\d+)\\.gcode$")
                .matcher(name);
        return matcher.find()
                ? Math.max(0, Integer.parseInt(matcher.group(1)) - 1)
                : -1;
    }

    static byte[] platePngFrom3mf(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try {
            return platePngFrom3mf(new BufferedInputStream(
                    new FileInputStream(file)));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] platePngFrom3mf(InputStream input) {
        byte[] fallback = null;
        try {
            ZipInputStream zip = new ZipInputStream(input);
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                boolean plate = lower.startsWith("metadata/plate_")
                        && lower.endsWith(".png")
                        && !lower.contains("_small");
                if (plate) {
                    byte[] bytes = readEntry(zip);
                    if (lower.equals("metadata/plate_1.png")) {
                        zip.close();
                        return bytes;
                    }
                    if (fallback == null) {
                        fallback = bytes;
                    }
                }
            }
            zip.close();
        } catch (Throwable ignored) {
            return fallback;
        }
        return fallback;
    }

    /**
     * Miniatures par plateau : Metadata/plate_N.png -> N-1
     * (0-based). En flux, chaque PNG plafonné.
     */
    static java.util.Map<Integer, byte[]> platePngsFrom3mf(File file) {
        java.util.Map<Integer, byte[]> plates =
                new java.util.TreeMap<>();
        if (file == null || !file.isFile()) {
            return plates;
        }
        try {
            ZipInputStream zip = new ZipInputStream(
                    new BufferedInputStream(new FileInputStream(file)));
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String lower = entry.getName()
                        .toLowerCase(java.util.Locale.ROOT);
                java.util.regex.Matcher matcher =
                        java.util.regex.Pattern.compile(
                                "metadata/plate_(\\d+)\\.png")
                                .matcher(lower);
                if (matcher.matches()) {
                    int plate = Integer.parseInt(matcher.group(1));
                    if (plate > 0) {
                        plates.put(plate - 1, readEntry(zip));
                    }
                }
            }
            zip.close();
        } catch (Throwable ignored) {
            // Miniatures partielles conservées.
        }
        return plates;
    }

    private static byte[] readEntry(ZipInputStream zip) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        while ((read = zip.read(buffer)) > 0) {
            out.write(buffer, 0, read);
            if (out.size() > 8 * 1024 * 1024) {
                break;
            }
        }
        return out.toByteArray();
    }
}
