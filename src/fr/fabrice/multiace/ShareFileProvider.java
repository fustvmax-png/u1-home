package fr.fabrice.multiace;

import android.content.ContentProvider;
import android.content.Context;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Fournisseur de fichiers minimal (sans AndroidX FileProvider) pour
 * lire/partager les timelapses MP4 stockés dans l'espace privé de
 * l'application. Ne sert que des fichiers sous filesDir/timelapses,
 * filesDir/timelapse_videos et filesDir/makerworld (modèles
 * convertis envoyés au slicer, v8.0), chemin canonique vérifié
 * (pas de traversée « .. »). Déclaré non exporté avec
 * grantUriPermissions : seules les applications choisies par
 * l'utilisateur via le partage y accèdent, temporairement.
 */
public class ShareFileProvider extends ContentProvider {

    static final String AUTHORITY = "fr.fabrice.multiace.files";

    /** Uri de partage/lecture pour un fichier timelapse de l'app. */
    static Uri uriFor(Context context, File file) {
        File base = context.getFilesDir();
        String relative = base.toURI().relativize(file.toURI()).getPath();
        Uri.Builder builder = new Uri.Builder()
                .scheme("content").authority(AUTHORITY);
        for (String segment : relative.split("/")) {
            if (!segment.isEmpty()) {
                builder.appendPath(segment);
            }
        }
        return builder.build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Contexte absent");
        }
        StringBuilder relative = new StringBuilder();
        for (String segment : uri.getPathSegments()) {
            if (relative.length() > 0) {
                relative.append('/');
            }
            relative.append(segment);
        }
        File base = context.getFilesDir();
        File file = new File(base, relative.toString());
        try {
            String canonicalBase = base.getCanonicalPath();
            String canonicalFile = file.getCanonicalPath();
            boolean allowed = canonicalFile.startsWith(
                    canonicalBase + File.separator + "timelapses" + File.separator)
                    || canonicalFile.startsWith(canonicalBase + File.separator
                            + "timelapse_videos" + File.separator)
                    || canonicalFile.startsWith(canonicalBase + File.separator
                            + "makerworld" + File.separator)
                    || canonicalFile.startsWith(canonicalBase + File.separator
                            + "updates" + File.separator);
            if (!allowed) {
                throw new FileNotFoundException(I18n.t("Chemin refusé"));
            }
        } catch (java.io.IOException e) {
            throw new FileNotFoundException("Chemin illisible");
        }
        return file;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File file = resolve(uri);
        if (!file.isFile()) {
            throw new FileNotFoundException(file.getName());
        }
        return ParcelFileDescriptor.open(file,
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name != null && name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".apk")) {
            return "application/vnd.android.package-archive";
        }
        if (name != null && name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".mp4")) {
            return "video/mp4";
        }
        if (name != null && name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".3mf")) {
            return "model/3mf";
        }
        if (name != null && name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".gcode")) {
            return "text/x-gcode";
        }
        if (name != null && (name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".jpg") || name.toLowerCase(java.util.Locale.ROOT)
                .endsWith(".jpeg"))) {
            return "image/jpeg";
        }
        return "application/octet-stream";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File file = resolve(uri);
            cursor.addRow(new Object[]{file.getName(), file.length()});
        } catch (Exception ignored) {
        }
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Lecture seule");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
