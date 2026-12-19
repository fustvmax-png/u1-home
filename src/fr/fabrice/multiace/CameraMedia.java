package fr.fabrice.multiace;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Photo caméra (v5.0) : snapshot haute résolution de l'imprimante
 * active, enregistré dans la galerie Android (album
 * « U1 Home ») et partageable. Réutilise les adresses
 * snapshot existantes (/webcam/snapshot.jpg, repli
 * /server/files/camera/monitor.jpg).
 *
 * Android 10+ : MediaStore sans permission. Android 8/9 :
 * WRITE_EXTERNAL_STORAGE (déclarée maxSdk 28) demandée par l'UI.
 */
final class CameraMedia {

    static final String ALBUM = "U1 Home";
    private static final int MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024;

    private CameraMedia() {
    }

    /** Nom daté : U1Home-20261218-171500.jpg */
    static String photoFileName(long nowMillis) {
        return "U1Home-" + stamp(nowMillis) + ".jpg";
    }

    static String stamp(long nowMillis) {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", I18n.locale())
                .format(new Date(nowMillis));
    }

    /**
     * Récupère un snapshot JPEG (principal puis repli).
     * Lève Exception avec message français si les deux échouent.
     */
    static byte[] fetchSnapshotBytes(String serverUrl) throws Exception {
        Exception lastError = null;
        String[] urls = {ServerConfig.snapshotUrl(serverUrl),
                ServerConfig.snapshotFallbackUrl(serverUrl)};
        for (String url : urls) {
            try {
                byte[] bytes = httpGetBytes(url);
                if (isJpeg(bytes)) {
                    return bytes;
                }
                lastError = new IllegalStateException(
                        I18n.t("réponse qui n'est pas une image JPEG"));
            } catch (Exception e) {
                lastError = e;
            }
        }
        throw new Exception(I18n.t("Impossible de récupérer l'image de la caméra")
                + (lastError == null ? "." : " : " + lastError.getMessage()));
    }

    static boolean isJpeg(byte[] bytes) {
        return bytes != null && bytes.length > 4
                && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8;
    }

    /** Photo complète : capture + galerie. Renvoie l'Uri galerie. */
    static Uri capturePhotoToGallery(Context context, String serverUrl)
            throws Exception {
        byte[] jpeg = fetchSnapshotBytes(serverUrl);
        return saveImageToGallery(context, jpeg,
                photoFileName(System.currentTimeMillis()));
    }

    /** Enregistre un JPEG dans Pictures/U1 Home. */
    static Uri saveImageToGallery(Context context, byte[] jpeg, String fileName)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + ALBUM);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), ALBUM);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new Exception(I18n.t("Dossier galerie inaccessible."));
            }
            values.put(MediaStore.Images.Media.DATA,
                    new File(dir, fileName).getAbsolutePath());
        }
        Uri uri = context.getContentResolver().insert(collection, values);
        if (uri == null) {
            throw new Exception(I18n.t("La galerie a refusé l'enregistrement."));
        }
        try {
            OutputStream out = context.getContentResolver().openOutputStream(uri);
            if (out == null) {
                throw new Exception(I18n.t("Écriture galerie impossible."));
            }
            out.write(jpeg);
            out.close();
        } catch (Exception e) {
            context.getContentResolver().delete(uri, null, null);
            throw e;
        }
        markNotPending(context, uri);
        return uri;
    }

    /** Copie un MP4 local dans Movies/U1 Home. */
    static Uri saveVideoToGallery(Context context, File video, String fileName)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/" + ALBUM);
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_MOVIES), ALBUM);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new Exception(I18n.t("Dossier galerie inaccessible."));
            }
            values.put(MediaStore.Video.Media.DATA,
                    new File(dir, fileName).getAbsolutePath());
        }
        Uri uri = context.getContentResolver().insert(collection, values);
        if (uri == null) {
            throw new Exception(I18n.t("La galerie a refusé l'enregistrement."));
        }
        try {
            OutputStream out = context.getContentResolver().openOutputStream(uri);
            if (out == null) {
                throw new Exception(I18n.t("Écriture galerie impossible."));
            }
            InputStream in = new FileInputStream(video);
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            in.close();
            out.close();
        } catch (Exception e) {
            context.getContentResolver().delete(uri, null, null);
            throw e;
        }
        markNotPending(context, uri);
        return uri;
    }

    private static void markNotPending(Context context, Uri uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try {
                context.getContentResolver().update(uri, done, null, null);
            } catch (Exception ignored) {
            }
        }
    }

    /** Intent de partage Android pour une image ou une vidéo. */
    static Intent shareIntent(Uri uri, String mimeType, String subject) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mimeType);
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_SUBJECT, subject);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(intent, subject);
    }

    private static byte[] httpGetBytes(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/5.0");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[32768];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_SNAPSHOT_BYTES) {
                    throw new IllegalStateException(I18n.t("image trop grande"));
                }
                output.write(buffer, 0, read);
            }
            input.close();
            return output.toByteArray();
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
