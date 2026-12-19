package fr.fabrice.multiace;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Timelapse automatique (v5.0) : pendant une impression, le service
 * de surveillance capture un snapshot toutes les N secondes
 * (single-flight, échecs ignorés), puis assemble un MP4 à la fin
 * de l'impression (MediaCodec H.264 + MediaMuxer, aucun outil
 * externe), le copie dans la galerie et nettoie les images
 * temporaires.
 *
 * Limites honnêtes : le téléphone doit rester joignable à
 * l'imprimante (même Wi-Fi ou Tailscale connecté) et le service de
 * surveillance doit pouvoir tourner (Android plafonne le service
 * dataSync à ~6 h/24 h sur Android 15, relancé à l'ouverture de
 * l'app). Plafond de {@link TimelapsePolicy#MAX_FRAMES} images par
 * session pour borner le stockage.
 *
 * Stockage privé : filesDir/timelapses/&lt;session&gt;/ (images +
 * meta.txt), vidéos finies dans filesDir/timelapse_videos/.
 */
final class TimelapseManager {

    static final String PREF_ENABLED = "timelapse_enabled";
    static final String PREF_INTERVAL = "timelapse_interval_seconds";

    private static final Object LOCK = new Object();
    private static final int MAX_VIDEO_WIDTH = 960;
    private static final int MAX_VIDEO_HEIGHT = 540;

    /** Une session de timelapse (en cours, finie ou en échec). */
    static final class Session {
        String id = "";              // nom du dossier
        String profileId = "";
        String profileName = "";
        String filename = "";
        long startedAtMillis;
        long lastCaptureAtMillis;
        int intervalSeconds = TimelapsePolicy.DEFAULT_INTERVAL_SECONDS;
        int frameCount;
        /** recording, done, failed */
        String state = "recording";
        String videoFileName = "";
        String error = "";

        boolean isRecording() {
            return "recording".equals(state);
        }

        boolean isDone() {
            return "done".equals(state) && !videoFileName.isEmpty();
        }

        String displayTitle() {
            String base = PrintMonitorService.baseName(filename);
            return base.isEmpty() ? id : base;
        }
    }

    private TimelapseManager() {
    }

    // ------------------------------------------------------------ Réglages

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply();
        if (!enabled && !PrintMonitorService.isEnabled(context)) {
            PrintMonitorService.stop(context);
        }
    }

    static int intervalSeconds(Context context) {
        return TimelapsePolicy.sanitizeIntervalSeconds(
                context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                        .getInt(PREF_INTERVAL,
                                TimelapsePolicy.DEFAULT_INTERVAL_SECONDS));
    }

    static void setIntervalSeconds(Context context, int seconds) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putInt(PREF_INTERVAL,
                        TimelapsePolicy.sanitizeIntervalSeconds(seconds)).apply();
    }

    // ------------------------------------------------------------- Dossiers

    private static File sessionsDir(Context context) {
        File dir = new File(context.getFilesDir(), "timelapses");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static File videosDir(Context context) {
        File dir = new File(context.getFilesDir(), "timelapse_videos");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static File sessionDir(Context context, String sessionId) {
        return new File(sessionsDir(context), sessionId);
    }

    static File videoFile(Context context, Session session) {
        return new File(videosDir(context), session.videoFileName);
    }

    /** Première image de la session (vignette), ou null. */
    static File firstFrameFile(Context context, Session session) {
        List<File> frames = frameFiles(context, session);
        return frames.isEmpty() ? null : frames.get(0);
    }

    static List<File> frameFiles(Context context, Session session) {
        File[] files = sessionDir(context, session.id).listFiles();
        List<File> frames = new ArrayList<>();
        if (files != null) {
            for (File file : files) {
                if (file.getName().startsWith("frame_")
                        && file.getName().endsWith(".jpg")) {
                    frames.add(file);
                }
            }
        }
        Collections.sort(frames, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return frames;
    }

    /** Toutes les sessions, plus récente d'abord. */
    static List<Session> listSessions(Context context) {
        List<Session> sessions = new ArrayList<>();
        File[] dirs = sessionsDir(context).listFiles();
        if (dirs != null) {
            for (File dir : dirs) {
                if (dir.isDirectory()) {
                    Session session = readMeta(dir);
                    if (session != null) {
                        session.frameCount = frameFiles(context, session).size();
                        sessions.add(session);
                    }
                }
            }
        }
        Collections.sort(sessions, new Comparator<Session>() {
            @Override public int compare(Session a, Session b) {
                return Long.compare(b.startedAtMillis, a.startedAtMillis);
            }
        });
        return sessions;
    }

    // ------------------------------------------------- Pilotage par le service

    /**
     * Appelé par PrintMonitorService à chaque poll (thread worker,
     * single-flight) : crée/capture/finalise selon l'état du job.
     * Ne lève jamais : un timelapse raté ne doit pas gêner la
     * surveillance des notifications.
     */
    static void onStatus(Context context, PrinterProfiles.Profile profile,
                         PrinterStatus status) {
        if (profile == null || status == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                if (status.isActiveJob()) {
                    if (!isEnabled(context)) {
                        return;
                    }
                    Session session = recordingSessionFor(context, profile.id);
                    if (session != null
                            && !session.filename.equals(status.filename)
                            && session.frameCount >= TimelapsePolicy.MIN_FRAMES_FOR_VIDEO) {
                        // Nouveau fichier sans fin détectée : assembler
                        // l'ancien avant de repartir.
                        assembleLocked(context, session, true);
                        session = null;
                    }
                    if (session == null) {
                        session = createSession(context, profile, status);
                    }
                    maybeCapture(context, profile, status, session);
                } else if (isJobFinished(status.state)) {
                    Session session = recordingSessionFor(context, profile.id);
                    if (session != null) {
                        if (TimelapsePolicy.canAssemble(session.frameCount)) {
                            assembleLocked(context, session, true);
                        } else {
                            // Trop court : on ne garde pas de dossier vide.
                            deleteSessionLocked(context, session);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Jamais bloquant pour le service.
            }
        }
    }

    private static boolean isJobFinished(String state) {
        return "complete".equals(state) || "cancelled".equals(state)
                || "error".equals(state) || "standby".equals(state);
    }

    private static Session recordingSessionFor(Context context, String profileId) {
        for (Session session : listSessions(context)) {
            if (session.isRecording() && session.profileId.equals(profileId)) {
                return session;
            }
        }
        return null;
    }

    private static Session createSession(Context context,
                                         PrinterProfiles.Profile profile,
                                         PrinterStatus status) {
        long now = System.currentTimeMillis();
        Session session = new Session();
        session.id = TimelapsePolicy.sessionName(
                CameraMedia.stamp(now), status.filename);
        // Deux sessions dans la même seconde : suffixe unique.
        File dir = sessionDir(context, session.id);
        int suffix = 2;
        while (dir.exists()) {
            session.id = TimelapsePolicy.sessionName(
                    CameraMedia.stamp(now), status.filename) + "-" + suffix++;
            dir = sessionDir(context, session.id);
        }
        dir.mkdirs();
        session.profileId = profile.id;
        session.profileName = profile.name;
        session.filename = status.filename;
        session.startedAtMillis = now;
        session.intervalSeconds = intervalSeconds(context);
        session.state = "recording";
        writeMeta(context, session);
        return session;
    }

    private static void maybeCapture(Context context,
                                     PrinterProfiles.Profile profile,
                                     PrinterStatus status, Session session) {
        long now = System.currentTimeMillis();
        if (!TimelapsePolicy.shouldCapture(status.isPrinting(),
                status.isPaused(), now, session.lastCaptureAtMillis,
                session.intervalSeconds, session.frameCount)) {
            return;
        }
        // Échéance consommée même en cas d'échec : pas de retry en
        // rafale sur un lien lent, la prochaine image dans N secondes.
        session.lastCaptureAtMillis = now;
        try {
            byte[] jpeg = CameraMedia.fetchSnapshotBytes(profile.url);
            File frame = new File(sessionDir(context, session.id),
                    TimelapsePolicy.frameFileName(session.frameCount + 1));
            FileOutputStream out = new FileOutputStream(frame);
            out.write(jpeg);
            out.close();
            session.frameCount++;
        } catch (Exception ignored) {
            // Image manquée : le timelapse continue.
        }
        writeMeta(context, session);
    }

    // ------------------------------------------------------------ Assemblage

    /**
     * Assemble la vidéo d'une session (manuel depuis l'écran
     * Photos et timelapses). Renvoie la session mise à jour ;
     * state=done + videoFileName si réussi, failed + error sinon
     * (images conservées pour réessayer).
     */
    static Session assemble(Context context, String sessionId) {
        synchronized (LOCK) {
            Session session = null;
            for (Session candidate : listSessions(context)) {
                if (candidate.id.equals(sessionId)) {
                    session = candidate;
                    break;
                }
            }
            if (session == null) {
                return null;
            }
            assembleLocked(context, session, false);
            return session;
        }
    }

    private static void assembleLocked(Context context, Session session,
                                       boolean notify) {
        List<File> frames = frameFiles(context, session);
        session.frameCount = frames.size();
        if (!TimelapsePolicy.canAssemble(frames.size())) {
            session.state = "failed";
            session.error = I18n.t("Pas assez d'images (") + frames.size()
                    + I18n.t(") pour une vidéo.");
            writeMeta(context, session);
            return;
        }
        String videoName = session.id + ".mp4";
        File video = new File(videosDir(context), videoName);
        try {
            encodeMp4(frames, video);
            session.videoFileName = videoName;
            session.state = "done";
            session.error = "";
            // Copie galerie (Movies/U1 Home) : si elle échoue,
            // la vidéo reste dans l'app, partageable.
            try {
                CameraMedia.saveVideoToGallery(context, video,
                        "U1Home-timelapse-" + session.id + ".mp4");
            } catch (Exception ignored) {
            }
            // Nettoyage des images temporaires après assemblage.
            for (File frame : frames) {
                frame.delete();
            }
            session.frameCount = 0;
            writeMeta(context, session);
            if (notify) {
                notifyTimelapseReady(context, session);
            }
        } catch (Exception e) {
            video.delete();
            session.state = "failed";
            session.error = "Assemblage impossible : " + e.getMessage()
                    + I18n.t(" Les images sont conservées, réessaie depuis ")
                    + I18n.t("Photos et timelapses.");
            writeMeta(context, session);
        }
    }

    /** Supprime session + vidéo éventuelle. */
    static void deleteSession(Context context, String sessionId) {
        synchronized (LOCK) {
            for (Session session : listSessions(context)) {
                if (session.id.equals(sessionId)) {
                    deleteSessionLocked(context, session);
                    return;
                }
            }
        }
    }

    private static void deleteSessionLocked(Context context, Session session) {
        if (!session.videoFileName.isEmpty()) {
            videoFile(context, session).delete();
        }
        deleteRecursively(sessionDir(context, session.id));
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    /** Uri de lecture/partage de la vidéo d'une session finie. */
    static Uri videoUri(Context context, Session session) {
        return ShareFileProvider.uriFor(context, videoFile(context, session));
    }

    private static void notifyTimelapseReady(Context context, Session session) {
        try {
            PrintMonitorService.ensureChannels(context);
            Intent intent = new Intent(context, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(context,
                    3000 + Math.abs(session.id.hashCode() % 1000), intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            String text = session.displayTitle()
                    + I18n.t(" · vidéo dans la galerie (Movies/U1 Home) ")
                    + I18n.t("et dans Plus → Photos et timelapses.");
            Notification notification = new Notification.Builder(
                    context, PrintMonitorService.CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_nav_camera)
                    .setContentTitle(I18n.t("Timelapse prêt"))
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            NotificationManager manager = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(3000 + Math.abs(session.id.hashCode() % 1000),
                        notification);
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------- meta.txt

    private static void writeMeta(Context context, Session session) {
        File meta = new File(sessionDir(context, session.id), "meta.txt");
        try {
            OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(meta), "UTF-8");
            writer.write("profileId=" + session.profileId + "\n");
            writer.write("profileName=" + session.profileName + "\n");
            writer.write("filename=" + session.filename + "\n");
            writer.write("startedAt=" + session.startedAtMillis + "\n");
            writer.write("lastCaptureAt=" + session.lastCaptureAtMillis + "\n");
            writer.write("interval=" + session.intervalSeconds + "\n");
            writer.write("state=" + session.state + "\n");
            writer.write("video=" + session.videoFileName + "\n");
            writer.write("error=" + session.error + "\n");
            writer.close();
        } catch (Exception ignored) {
        }
    }

    private static Session readMeta(File dir) {
        File meta = new File(dir, "meta.txt");
        if (!meta.isFile()) {
            return null;
        }
        Session session = new Session();
        session.id = dir.getName();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(meta), "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq);
                String value = line.substring(eq + 1);
                if ("profileId".equals(key)) {
                    session.profileId = value;
                } else if ("profileName".equals(key)) {
                    session.profileName = value;
                } else if ("filename".equals(key)) {
                    session.filename = value;
                } else if ("startedAt".equals(key)) {
                    session.startedAtMillis = parseLong(value);
                } else if ("lastCaptureAt".equals(key)) {
                    session.lastCaptureAtMillis = parseLong(value);
                } else if ("interval".equals(key)) {
                    session.intervalSeconds =
                            TimelapsePolicy.sanitizeIntervalSeconds(
                                    (int) parseLong(value));
                } else if ("state".equals(key)) {
                    session.state = value;
                } else if ("video".equals(key)) {
                    session.videoFileName = value;
                } else if ("error".equals(key)) {
                    session.error = value;
                }
            }
            reader.close();
        } catch (Exception e) {
            return null;
        }
        return session;
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------- Encodage MP4

    /**
     * Assemble les JPEG en MP4 H.264 (MediaCodec + MediaMuxer).
     * Dimensions paires, plafond 960×540 pour un encodage rapide et
     * un fichier léger ; 10 images/s.
     */
    private static void encodeMp4(List<File> frames, File output) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(frames.get(0).getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IllegalStateException(I18n.t("première image illisible"));
        }
        double scale = Math.min(1.0, Math.min(
                (double) MAX_VIDEO_WIDTH / bounds.outWidth,
                (double) MAX_VIDEO_HEIGHT / bounds.outHeight));
        int width = Math.max(2, (int) Math.round(bounds.outWidth * scale));
        int height = Math.max(2, (int) Math.round(bounds.outHeight * scale));
        width -= width % 2;
        height -= height % 2;

        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        int bitrate = (int) Math.max(500_000,
                Math.min(6_000_000, width * height * TimelapsePolicy.VIDEO_FPS * 0.12));
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, TimelapsePolicy.VIDEO_FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);

        MediaCodec codec = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaMuxer muxer = new MediaMuxer(output.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int trackIndex = -1;
        boolean muxerStarted = false;
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long frameDurationUs = 1_000_000L / TimelapsePolicy.VIDEO_FPS;
            for (int i = 0; i < frames.size(); i++) {
                int inputIndex = codec.dequeueInputBuffer(10_000);
                while (inputIndex < 0) {
                    trackIndex = drainEncoder(codec, muxer, info,
                            trackIndex, muxerStarted);
                    muxerStarted = trackIndex >= 0;
                    inputIndex = codec.dequeueInputBuffer(10_000);
                }
                Image image = codec.getInputImage(inputIndex);
                Bitmap bitmap = decodeScaled(frames.get(i), width, height);
                if (image != null && bitmap != null) {
                    fillYuv420(image, bitmap, width, height);
                }
                if (bitmap != null) {
                    bitmap.recycle();
                }
                codec.queueInputBuffer(inputIndex, 0, width * height * 3 / 2,
                        i * frameDurationUs, 0);
                trackIndex = drainEncoder(codec, muxer, info,
                        trackIndex, muxerStarted);
                muxerStarted = trackIndex >= 0;
            }
            int inputIndex = codec.dequeueInputBuffer(10_000);
            while (inputIndex < 0) {
                trackIndex = drainEncoder(codec, muxer, info,
                        trackIndex, muxerStarted);
                muxerStarted = trackIndex >= 0;
                inputIndex = codec.dequeueInputBuffer(10_000);
            }
            codec.queueInputBuffer(inputIndex, 0, 0,
                    frames.size() * frameDurationUs,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            boolean done = false;
            while (!done) {
                int outputIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.getOutputFormat());
                        muxer.start();
                        muxerStarted = true;
                    }
                } else if (outputIndex >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            && info.size > 0 && muxerStarted) {
                        ByteBuffer buffer = codec.getOutputBuffer(outputIndex);
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, buffer, info);
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        done = true;
                    }
                }
            }
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
            try {
                if (muxerStarted) {
                    muxer.stop();
                }
            } catch (Exception ignored) {
            }
            muxer.release();
        }
        if (!output.isFile() || output.length() == 0) {
            throw new IllegalStateException(I18n.t("vidéo vide"));
        }
    }

    /** Vide les buffers de sortie disponibles ; renvoie l'index de piste. */
    private static int drainEncoder(MediaCodec codec, MediaMuxer muxer,
                                    MediaCodec.BufferInfo info,
                                    int trackIndex, boolean muxerStarted) {
        while (true) {
            int outputIndex = codec.dequeueOutputBuffer(info, 0);
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                }
            } else if (outputIndex >= 0) {
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        && info.size > 0 && trackIndex >= 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(outputIndex);
                    buffer.position(info.offset);
                    buffer.limit(info.offset + info.size);
                    muxer.writeSampleData(trackIndex, buffer, info);
                }
                codec.releaseOutputBuffer(outputIndex, false);
            } else {
                return trackIndex;
            }
        }
    }

    private static Bitmap decodeScaled(File file, int width, int height) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        int sample = 1;
        while (options.outWidth / (sample * 2) >= width
                && options.outHeight / (sample * 2) >= height) {
            sample *= 2;
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (decoded == null) {
            return null;
        }
        if (decoded.getWidth() == width && decoded.getHeight() == height) {
            return decoded;
        }
        Bitmap scaled = Bitmap.createScaledBitmap(decoded, width, height, true);
        if (scaled != decoded) {
            decoded.recycle();
        }
        return scaled;
    }

    /** RGB -> YUV420 planaire/semi-planaire selon les strides de l'Image. */
    private static void fillYuv420(Image image, Bitmap bitmap,
                                   int width, int height) {
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer yBuffer = planes[0].getBuffer();
        ByteBuffer uBuffer = planes[1].getBuffer();
        ByteBuffer vBuffer = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int uRowStride = planes[1].getRowStride();
        int vRowStride = planes[2].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vPixelStride = planes[2].getPixelStride();
        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            int yOffset = y * yRowStride;
            for (int x = 0; x < width; x++) {
                int pixel = pixels[rowOffset + x];
                int r = (pixel >> 16) & 0xFF;
                int g = (pixel >> 8) & 0xFF;
                int b = pixel & 0xFF;
                int yValue = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yBuffer.put(yOffset + x, (byte) clamp(yValue));
                if ((x & 1) == 0 && (y & 1) == 0) {
                    int uValue = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int vValue = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    uBuffer.put((y / 2) * uRowStride + (x / 2) * uPixelStride,
                            (byte) clamp(uValue));
                    vBuffer.put((y / 2) * vRowStride + (x / 2) * vPixelStride,
                            (byte) clamp(vValue));
                }
            }
        }
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : Math.min(value, 255);
    }


    static boolean hasRecordingSession(Context context) {
        for (Session session : listSessions(context)) {
            if (session.isRecording()) {
                return true;
            }
        }
        return false;
    }


    static String[] intervalLabels() {
        String[] labels = new String[TimelapsePolicy.INTERVAL_CHOICES_SECONDS.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = I18n.t("Toutes les ") + TimelapsePolicy.intervalLabel(
                    TimelapsePolicy.INTERVAL_CHOICES_SECONDS[i]);
        }
        return labels;
    }

    static int intervalChoiceIndex(int seconds) {
        int sanitized = TimelapsePolicy.sanitizeIntervalSeconds(seconds);
        for (int i = 0; i < TimelapsePolicy.INTERVAL_CHOICES_SECONDS.length; i++) {
            if (TimelapsePolicy.INTERVAL_CHOICES_SECONDS[i] == sanitized) {
                return i;
            }
        }
        return 0;
    }

}
