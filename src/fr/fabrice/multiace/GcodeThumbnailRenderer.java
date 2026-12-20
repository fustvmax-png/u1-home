package fr.fabrice.multiace;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Fabrique et insère la miniature image du G-code tranché (v9.3).
 * Source prioritaire : miniature plateau du 3MF (rendu fidèle) ;
 * sinon rendu maison vu de dessus depuis l'aperçu G-code 9.2
 * (couleurs des têtes sur fond plateau). Tailles du profil U1 :
 * 48×48 et 300×300 PNG. Bloquant : appeler hors thread UI.
 */
final class GcodeThumbnailRenderer {

    private static final int BG = Color.rgb(16, 19, 25);
    private static final int[] FALLBACK = {
            Color.rgb(16, 185, 129), Color.rgb(45, 212, 191),
            Color.rgb(120, 230, 120), Color.rgb(255, 90, 90),
            Color.rgb(200, 160, 255), Color.rgb(255, 220, 90),
            Color.rgb(120, 255, 220), Color.rgb(240, 240, 240)};

    private GcodeThumbnailRenderer() {
    }

    /** Miniature déjà embarquée, lecture tête seulement. */
    static Bitmap existingThumbnail(File gcode) {
        try {
            String head = readHead(gcode, 1024 * 1024);
            for (GcodeThumbnailLogic.Thumbnail t
                    : GcodeThumbnailLogic.extract(head)) {
                if (t.width >= 300 && t.png != null) {
                    return BitmapFactory.decodeByteArray(
                            t.png, 0, t.png.length);
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * Garantit les miniatures dans le fichier (idempotent) et
     * renvoie le bitmap 300×300 pour l'affichage local, ou null
     * si impossible (jamais bloquant pour l'envoi).
     * model3mf/preview peuvent être null.
     */
    static Bitmap ensureThumbnail(File gcode, File model3mf,
            GcodePreviewLogic.Preview preview) {
        return ensureThumbnail(gcode, model3mf, preview, -1, false);
    }

    /**
     * Miniature du plateau réellement tranché. forceReplace :
     * régénère même si un bloc valide existe (il peut montrer le
     * plateau 1 alors qu'un autre plateau a été tranché).
     */
    static Bitmap ensureThumbnail(File gcode, File model3mf,
            GcodePreviewLogic.Preview preview, int plateIndex,
            boolean forceReplace) {
        try {
            String head = readHead(gcode, 1024 * 1024);
            // Ne conserver les blocs existants que s'ils sont
            // valides pour Moonraker. Les blocs 9.3 déclaraient
            // la taille du PNG au lieu de la longueur base64 :
            // rejetés par Moonraker, ils sont remplacés ici
            // (insertIntoFile retire les anciens blocs).
            if (!forceReplace
                    && GcodeThumbnailLogic.validForMoonraker(head)) {
                for (GcodeThumbnailLogic.Thumbnail t
                        : GcodeThumbnailLogic.extract(head)) {
                    if (t.width >= 300) {
                        return BitmapFactory.decodeByteArray(
                                t.png, 0, t.png.length);
                    }
                }
            }
            Bitmap big = null;
            // Bloc défectueux (9.3) mais image bonne : on réutilise
            // son PNG 300 pour réinsérer au format correct sans
            // perdre le rendu plateau du 3MF source.
            for (GcodeThumbnailLogic.Thumbnail t
                    : forceReplace
                            ? new ArrayList<GcodeThumbnailLogic.Thumbnail>()
                            : GcodeThumbnailLogic.extract(head)) {
                if (t.width >= 300 && t.png != null) {
                    big = BitmapFactory.decodeByteArray(
                            t.png, 0, t.png.length);
                    if (big != null
                            && (big.getWidth() != 300
                                    || big.getHeight() != 300)) {
                        big = Bitmap.createScaledBitmap(
                                big, 300, 300, true);
                    }
                    break;
                }
            }
            if (big == null && model3mf != null && model3mf.isFile()
                    && model3mf.length() <= 150L * 1024 * 1024) {
                byte[] plate = GcodeThumbnailLogic.platePngFrom3mf(
                        model3mf, plateIndex);
                if (plate != null) {
                    big = squareFromPng(plate, 300);
                }
            }
            if (big == null) {
                GcodePreviewLogic.Preview parsed = preview;
                if (parsed == null || !parsed.ok) {
                    parsed = GcodePreviewLogic.parse(
                            new FileInputStream(gcode));
                }
                if (parsed != null && parsed.ok) {
                    big = renderPreview(parsed, 300);
                }
            }
            if (big == null) {
                return null;
            }
            List<GcodeThumbnailLogic.Thumbnail> thumbs =
                    new ArrayList<>();
            for (int size : GcodeThumbnailLogic.SIZES) {
                Bitmap scaled = size == 300 ? big
                        : Bitmap.createScaledBitmap(big, size, size,
                                true);
                GcodeThumbnailLogic.Thumbnail t =
                        new GcodeThumbnailLogic.Thumbnail();
                t.width = size;
                t.height = size;
                t.png = toPng(scaled);
                thumbs.add(t);
            }
            insertIntoFile(gcode, thumbs);
            return big;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Réécriture en flux : anciens blocs retirés, nouveaux en tête. */
    private static void insertIntoFile(File gcode,
            List<GcodeThumbnailLogic.Thumbnail> thumbs)
            throws Exception {
        StringBuilder blocks = new StringBuilder();
        for (GcodeThumbnailLogic.Thumbnail t : thumbs) {
            blocks.append(GcodeThumbnailLogic.block(
                    t.width, t.height, t.png));
        }
        File tmp = new File(gcode.getParentFile(),
                gcode.getName() + ".thumb.tmp");
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(gcode),
                        "UTF-8"), 64 * 1024);
        BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(tmp),
                        "UTF-8"), 64 * 1024);
        boolean insideOld = false;
        boolean inserted = false;
        long lines = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            lines++;
            String trimmed = line.trim();
            if (trimmed.startsWith("; thumbnail begin")) {
                insideOld = true;
                continue;
            }
            if (insideOld) {
                if (trimmed.startsWith("; thumbnail end")) {
                    insideOld = false;
                }
                continue;
            }
            writer.write(line);
            writer.write('\n');
            if (!inserted && lines < 200
                    && trimmed.equals("; HEADER_BLOCK_END")) {
                writer.write('\n');
                writer.write(blocks.toString());
                inserted = true;
            }
        }
        reader.close();
        writer.close();
        if (!inserted) {
            // Pas de HEADER_BLOCK : blocs tout en tête, deuxième passe.
            File tmp2 = new File(gcode.getParentFile(),
                    gcode.getName() + ".thumb2.tmp");
            BufferedWriter head = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(tmp2),
                            "UTF-8"), 64 * 1024);
            head.write(blocks.toString());
            head.write('\n');
            java.io.InputStream in = new FileInputStream(tmp);
            byte[] buffer = new byte[65536];
            int read;
            java.io.OutputStream raw = new FileOutputStream(
                    tmp2, true);
            head.close();
            while ((read = in.read(buffer)) > 0) {
                raw.write(buffer, 0, read);
            }
            in.close();
            raw.close();
            tmp.delete();
            tmp = tmp2;
        }
        if (!tmp.renameTo(gcode)) {
            // Repli : copie par-dessus.
            java.io.InputStream in = new FileInputStream(tmp);
            java.io.OutputStream out = new FileOutputStream(gcode);
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            in.close();
            out.close();
            tmp.delete();
        }
    }

    /** PNG source -> carré size×size sur fond plateau sombre. */
    static Bitmap squareFromPng(byte[] png, int size) {
        Bitmap src = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (src == null) {
            return null;
        }
        Bitmap out = Bitmap.createBitmap(size, size,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(BG);
        int side = Math.min(src.getWidth(), src.getHeight());
        Rect from = new Rect((src.getWidth() - side) / 2,
                (src.getHeight() - side) / 2,
                (src.getWidth() + side) / 2,
                (src.getHeight() + side) / 2);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(src, from, new Rect(0, 0, size, size),
                paint);
        return out;
    }

    /** Rendu vu de dessus : toutes couches, sommet plein. */
    static Bitmap renderPreview(GcodePreviewLogic.Preview preview,
            int size) {
        Bitmap out = Bitmap.createBitmap(size, size,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(BG);
        float pad = size * 0.03f;
        float plate = size - pad * 2;
        float scale = (float) (plate / GcodePreviewLogic.PLATE_MM);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(1f);
        paint.setColor(Color.argb(50, 120, 130, 150));
        for (int mm = 50; mm < 270; mm += 50) {
            float p = pad + mm * scale;
            canvas.drawLine(p, pad, p, pad + plate, paint);
            canvas.drawLine(pad, p, pad + plate, p, paint);
        }
        int layers = preview.layerCount();
        for (int li = 0; li < layers; li++) {
            GcodePreviewLogic.Layer layer = preview.layers.get(li);
            // Fondu en profondeur : le haut de la pièce ressort.
            float depth = layers <= 1 ? 1f
                    : (float) li / (layers - 1);
            int alpha = 40 + (int) (depth * 215);
            paint.setStrokeWidth(size / 300f * (0.8f + depth));
            int lastTool = -1;
            for (int i = 0; i < layer.count; i++) {
                int tool = layer.tools[i];
                if (tool != lastTool) {
                    int color = toolColor(preview, tool);
                    paint.setColor(Color.argb(alpha, Color.red(color),
                            Color.green(color), Color.blue(color)));
                    lastTool = tool;
                }
                int o = i * 4;
                canvas.drawLine(
                        pad + layer.segments[o] * scale,
                        pad + plate - layer.segments[o + 1] * scale,
                        pad + layer.segments[o + 2] * scale,
                        pad + plate - layer.segments[o + 3] * scale,
                        paint);
            }
        }
        return out;
    }

    private static int toolColor(GcodePreviewLogic.Preview preview,
            int tool) {
        if (tool < preview.filamentColors.size()) {
            try {
                return 0xFF000000 | GcodePreviewLogic.visibleRgb(
                        Color.parseColor(
                                preview.filamentColors.get(tool)));
            } catch (Exception ignored) {
            }
        }
        return FALLBACK[Math.abs(tool) % FALLBACK.length];
    }

    private static byte[] toPng(Bitmap bitmap) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    private static String readHead(File file, int max) throws Exception {
        java.io.InputStream in = new FileInputStream(file);
        byte[] buffer = new byte[max];
        int total = 0;
        int read;
        while (total < max
                && (read = in.read(buffer, total, max - total)) > 0) {
            total += read;
        }
        in.close();
        return new String(buffer, 0, total, "UTF-8");
    }

}
