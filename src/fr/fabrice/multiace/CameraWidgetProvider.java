package fr.fabrice.multiace;

import android.Manifest;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.util.SizeF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Widget d'écran d'accueil « Caméra Snapmaker » + suivi d'impression.
 *
 * Snapshot de la caméra interne (/webcam/snapshot.jpg, replis
 * monitor.jpg puis première image MJPEG), affiché en entier
 * (fitCenter 16:9, aucun texte sur l'image, v7.3), état
 * d'impression Moonraker (état, % entier comme
 * l'écran, temps restant façon écran, couche, fichier), barre de
 * progression, bouton Pause/Reprendre direct (réversible, jamais
 * d'annulation sur le widget) et bouton Capture vers la galerie.
 *
 * L'image et le suivi avancent TOUTS SEULS (v7.2) : alarme unique
 * reprogrammée après chaque récupération combinée bornée (9 s),
 * toutes les 60 secondes par défaut (5 minutes au choix), plus
 * déclencheurs d'opportunité anti-rafale. ↻ n'est qu'un secours.
 * Tap sur l'image = caméra live.
 */
public class CameraWidgetProvider extends AppWidgetProvider {

    static final String ACTION_REFRESH =
            "fr.fabrice.multiace.action.REFRESH_CAMERA_WIDGET";
    static final String ACTION_PAUSE_TOGGLE =
            "fr.fabrice.multiace.action.PAUSE_TOGGLE_CAMERA_WIDGET";
    static final String ACTION_CAPTURE =
            "fr.fabrice.multiace.action.CAPTURE_CAMERA_WIDGET";
    private static final String ACTION_PERIODIC =
            "fr.fabrice.multiace.action.PERIODIC_CAMERA_WIDGET";

    private static final String PREF_LAST_SUCCESS = "camera_widget_last_success";
    private static final String PREF_CACHE_OWNER = "camera_widget_cache_owner";
    private static final String PREF_LAST_ATTEMPT = "camera_widget_last_attempt";
    private static final String PREF_FAILURES = "camera_widget_failures";
    private static final String PREF_NEXT_ALARM = "camera_widget_next_alarm";
    // Suivi d'impression en cache (dernière info datée).
    private static final String PREF_TRACK_STATE = "camera_widget_track_state";
    private static final String PREF_TRACK_TEXT = "camera_widget_track_text";
    private static final String PREF_TRACK_PERCENT = "camera_widget_track_percent";
    private static final String PREF_TRACK_FILE = "camera_widget_track_file";
    private static final String PREF_TRACK_AT = "camera_widget_track_at";
    // Retour visible transitoire (Pause…, Photo enregistrée…).
    private static final String PREF_FEEDBACK = "camera_widget_feedback";
    private static final String PREF_FEEDBACK_UNTIL = "camera_widget_feedback_until";
    private static final String PREF_LAST_PAUSE_TAP = "camera_widget_last_pause_tap";
    private static final String PREF_LAST_CAPTURE_TAP = "camera_widget_last_capture_tap";
    // Cache estimated_time partagé avec le widget Impression.
    private static final String PREF_META_KEY = "print_widget_meta_key";
    private static final String PREF_META_ESTIMATED = "print_widget_meta_estimated";
    private static final String CACHE_FILE = "camera_widget_last.jpg";
    private static final int MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024;
    private static final long TAP_MIN_INTERVAL_MS = 3_000L;

    /** Une seule récupération à la fois, toutes sources confondues. */
    private static final AtomicBoolean FETCHING = new AtomicBoolean(false);
    /** Anti-double-tap Pause/Reprendre et Capture. */
    private static final AtomicBoolean COMMANDING = new AtomicBoolean(false);
    private static final AtomicBoolean CAPTURING = new AtomicBoolean(false);

    private PendingResult pendingResult;

    /** Contenu rendu du widget. */
    private static final class Content {
        Bitmap bitmap;
        String status = "";
        String tracking = I18n.t("Suivi d'impression…");
        int percent = -1;
        String state = "";
        String pendingAction;
        boolean useFeedback = true;
    }

    // ---------------------------------------------------------- Cycle de vie

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        try {
            if (ACTION_PAUSE_TOGGLE.equals(action) || ACTION_CAPTURE.equals(action)) {
                pendingResult = goAsync();
                final Context appContext = context.getApplicationContext();
                final PendingResult result = takePending();
                final boolean pause = ACTION_PAUSE_TOGGLE.equals(action);
                new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            if (pause) {
                                runPauseToggle(appContext);
                            } else {
                                runCapture(appContext);
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            if (result != null) {
                                result.finish();
                            }
                        }
                    }
                }, pause ? "camera-widget-pause" : "camera-widget-capture").start();
                return;
            }
            if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)
                    || ACTION_REFRESH.equals(action)
                    || ACTION_PERIODIC.equals(action)
                    || Intent.ACTION_BOOT_COMPLETED.equals(action)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                pendingResult = goAsync();
                if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)) {
                    super.onReceive(context, intent);
                } else {
                    int[] ids = widgetIds(context);
                    if (ids.length == 0) {
                        cancelPeriodicAlarm(context);
                        finishPending();
                    } else if (ACTION_REFRESH.equals(action)) {
                        fetchAndUpdate(context, ids, takePending(), true, true);
                    } else if (ACTION_PERIODIC.equals(action)) {
                        fetchAndUpdate(context, ids, takePending(), false, false);
                    } else {
                        fetchAndUpdate(context, ids, takePending(), false, true);
                    }
                }
                return;
            }
            super.onReceive(context, intent);
        } catch (Throwable ignored) {
            finishPending();
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        fetchAndUpdate(context, appWidgetIds, takePending(), false, true);
    }

    @Override
    public void onEnabled(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length > 0) {
            fetchAndUpdate(context, ids, null, false, true);
            WidgetRealtimeService.startIfNeeded(context);
        }
    }

    @Override
    public void onDisabled(Context context) {
        cancelPeriodicAlarm(context);
        WidgetRealtimeService.stop(context);
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        if (widgetIds(context).length == 0) {
            cancelPeriodicAlarm(context);
            WidgetRealtimeService.stop(context);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        fetchAndUpdate(context, new int[]{appWidgetId}, null, false, false);
    }

    /** Déclencheur d'opportunité, anti-rafale. */
    static void requestAutoUpdate(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return;
        }
        new CameraWidgetProvider().fetchAndUpdate(
                context.getApplicationContext(), ids, null, false, false);
    }

    static void requestUpdate(Context context) {
        requestAutoUpdate(context);
    }

    static void requestForceUpdate(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return;
        }
        new CameraWidgetProvider().fetchAndUpdate(
                context.getApplicationContext(), ids, null, false, true);
    }

    /**
     * Un tour temps réel synchrone (thread du service v7.3) :
     * image + suivi frais, single-flight partagé avec l'alarme
     * et les déclencheurs, budget 9 s. Renvoie true si une info
     * fraîche a été récupérée. L'alarme arrière-plan 1 minute
     * reste programmée en repli (écran éteint, service arrêté).
     */
    static boolean realtimeTick(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return false;
        }
        Context appContext = context.getApplicationContext();
        if (!FETCHING.compareAndSet(false, true)) {
            return true; // Récupération déjà en cours : pas d'empilement.
        }
        boolean success = false;
        try {
            prefs(appContext).edit()
                    .putLong(PREF_LAST_ATTEMPT, System.currentTimeMillis())
                    .apply();
            success = new CameraWidgetProvider()
                    .updateWidgets(appContext, ids);
        } catch (Throwable ignored) {
        } finally {
            FETCHING.set(false);
            int failures = success ? 0
                    : prefs(appContext).getInt(PREF_FAILURES, 0) + 1;
            prefs(appContext).edit().putInt(PREF_FAILURES, failures).apply();
            WidgetRefreshScheduler.ensureScheduled(appContext,
                    periodicPendingIntent(appContext), PREF_NEXT_ALARM,
                    WidgetRefreshScheduler.cadenceMs(appContext));
        }
        return success;
    }

    static void onCadenceChanged(Context context) {
        if (widgetIds(context).length == 0) {
            return;
        }
        WidgetRefreshScheduler.scheduleNext(context, periodicPendingIntent(context),
                PREF_NEXT_ALARM, WidgetRefreshScheduler.cadenceMs(context));
    }

    private PendingResult takePending() {
        PendingResult result = pendingResult;
        pendingResult = null;
        return result;
    }

    private void finishPending() {
        PendingResult result = takePending();
        if (result != null) {
            result.finish();
        }
    }

    static int[] widgetIds(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        return manager.getAppWidgetIds(
                new ComponentName(context, CameraWidgetProvider.class));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- Alarme

    private static PendingIntent periodicPendingIntent(Context context) {
        Intent intent = new Intent(context, CameraWidgetProvider.class);
        intent.setAction(ACTION_PERIODIC);
        return PendingIntent.getBroadcast(context, 3000, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void scheduleNextAlarm(Context context, long delayMs) {
        if (widgetIds(context).length == 0) {
            return;
        }
        WidgetRefreshScheduler.scheduleNext(context, periodicPendingIntent(context),
                PREF_NEXT_ALARM, delayMs);
    }

    static void cancelPeriodicAlarm(Context context) {
        WidgetRefreshScheduler.cancel(context, periodicPendingIntent(context),
                PREF_NEXT_ALARM);
    }

    // ------------------------------------------------------- Récupération

    private void fetchAndUpdate(final Context context, final int[] appWidgetIds,
                                final PendingResult result, final boolean manual,
                                boolean force) {
        if (appWidgetIds == null || appWidgetIds.length == 0) {
            if (result != null) {
                result.finish();
            }
            return;
        }
        final Context appContext = context.getApplicationContext();
        long now = System.currentTimeMillis();
        long cadence = WidgetRefreshScheduler.cadenceMs(appContext);
        long lastAttempt = prefs(appContext).getLong(PREF_LAST_ATTEMPT, 0L);
        if (!manual && !WidgetLogic.shouldAutoFetch(now, lastAttempt, cadence, force)) {
            WidgetRefreshScheduler.ensureScheduled(appContext,
                    periodicPendingIntent(appContext), PREF_NEXT_ALARM,
                    WidgetLogic.delayUntilNextMs(now, lastAttempt, cadence));
            if (result != null) {
                result.finish();
            }
            return;
        }
        if (!FETCHING.compareAndSet(false, true)) {
            if (result != null) {
                result.finish();
            }
            return;
        }
        prefs(appContext).edit().putLong(PREF_LAST_ATTEMPT, now).apply();
        if (manual) {
            showRefreshing(appContext, appWidgetIds);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean success = false;
                try {
                    success = updateWidgets(appContext, appWidgetIds);
                } catch (Throwable ignored) {
                } finally {
                    FETCHING.set(false);
                    int failures = success ? 0
                            : prefs(appContext).getInt(PREF_FAILURES, 0) + 1;
                    prefs(appContext).edit().putInt(PREF_FAILURES, failures).apply();
                    scheduleNextAlarm(appContext, WidgetLogic.nextDelayMs(
                            success, failures,
                            WidgetRefreshScheduler.cadenceMs(appContext)));
                    if (result != null) {
                        result.finish();
                    }
                }
            }
        }, "camera-widget-update").start();
    }

    /** Retour visuel immédiat au tap ↻, suivi en cache conservé. */
    private void showRefreshing(Context context, int[] appWidgetIds) {
        try {
            Content content = cachedContent(context, PrinterProfiles.activeUrl(context));
            content.status = "Actualisation…";
            content.useFeedback = false;
            pushContent(context, appWidgetIds, content);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Récupération combinée bornée (9 s) : image + état Moonraker
     * en parallèle, dernière info datée conservée en cas d'échec.
     * @return true si image ou état frais récupéré.
     */
    private boolean updateWidgets(final Context context, int[] appWidgetIds) {
        final String serverUrl = PrinterProfiles.activeUrl(context);
        if (serverUrl == null) {
            Content content = new Content();
            content.tracking = I18n.t("Aucune imprimante configurée");
            content.status = I18n.t("Ouvrez U1 Home pour configurer l'adresse");
            content.useFeedback = false;
            pushContent(context, appWidgetIds, content);
            return false;
        }
        final long deadline = SystemClock.elapsedRealtime() + WidgetLogic.FETCH_BUDGET_MS;
        final PrinterStatus[] statusBox = new PrinterStatus[1];
        Thread statusThread = new Thread(new Runnable() {
            @Override public void run() {
                statusBox[0] = fetchStatus(context, serverUrl, deadline);
            }
        }, "camera-widget-status");
        statusThread.start();

        Bitmap bitmap = fetchCameraBitmap(serverUrl, deadline);
        try {
            long joinMs = Math.max(0L, deadline - SystemClock.elapsedRealtime());
            statusThread.join(joinMs);
        } catch (InterruptedException ignored) {
        }
        PrinterStatus status = statusBox[0];

        SharedPreferences prefs = prefs(context);
        boolean imageOnline = bitmap != null;
        long lastSuccess = prefs.getLong(PREF_LAST_SUCCESS, 0L);
        if (imageOnline) {
            lastSuccess = System.currentTimeMillis();
            prefs.edit()
                    .putLong(PREF_LAST_SUCCESS, lastSuccess)
                    .putString(PREF_CACHE_OWNER, serverUrl)
                    .apply();
            saveCachedBitmap(context, bitmap);
        } else if (WidgetLogic.cacheBelongsTo(
                prefs.getString(PREF_CACHE_OWNER, null), serverUrl)) {
            bitmap = loadCachedBitmap(context, serverUrl);
        } else {
            lastSuccess = 0L;
        }

        Content content = new Content();
        content.bitmap = bitmap;
        boolean statusOnline = status != null;
        if (statusOnline) {
            applyStatusToContent(content, status);
            saveTrackingCache(context, serverUrl, content, status);
            content.status = imageOnline
                    ? statusText(true, System.currentTimeMillis(), true)
                            + fileSuffix(status.filename)
                    : offlineImageText(bitmap != null, lastSuccess);
        } else {
            Content cached = cachedContent(context, serverUrl);
            content.tracking = cached.tracking;
            content.percent = cached.percent;
            content.state = cached.state;
            content.status = imageOnline
                    ? statusText(true, lastSuccess, true)
                            + fileSuffix(prefs.getString(PREF_TRACK_FILE, ""))
                    : offlineImageText(bitmap != null, lastSuccess);
        }
        pushContent(context, appWidgetIds, content);
        return imageOnline || statusOnline;
    }

    private void applyStatusToContent(Content content, PrinterStatus status) {
        content.state = status.state;
        content.percent = status.isActiveJob() ? status.progressPercent() : -1;
        String remaining = status.isActiveJob()
                ? PrinterStatus.formatDuration(status.remainingSeconds()) : null;
        content.tracking = WidgetLogic.trackingText(status.state, content.percent,
                remaining, status.currentLayer, status.totalLayer);
    }

    private String fileSuffix(String filename) {
        String clean = WidgetLogic.cleanFileName(filename);
        return clean.isEmpty() ? "" : " · " + clean;
    }

    /** Échec caméra explicite, jamais un fond sombre silencieux. */
    private String offlineImageText(boolean hasImage, long lastSuccess) {
        if (hasImage && lastSuccess > 0) {
            return I18n.t("Caméra hors ligne · dernière image de ")
                    + clockShort(lastSuccess);
        }
        return I18n.t("Caméra hors ligne · aucune image");
    }

    private void saveTrackingCache(Context context, String serverUrl,
                                   Content content, PrinterStatus status) {
        prefs(context).edit()
                .putString(PREF_CACHE_OWNER, serverUrl)
                .putString(PREF_TRACK_STATE, content.state)
                .putString(PREF_TRACK_TEXT, content.tracking)
                .putInt(PREF_TRACK_PERCENT, content.percent)
                .putString(PREF_TRACK_FILE, WidgetLogic.cleanFileName(status.filename))
                .putLong(PREF_TRACK_AT, System.currentTimeMillis())
                .apply();
    }

    /** Contenu depuis les caches (image + suivi) de l'imprimante active. */
    private Content cachedContent(Context context, String serverUrl) {
        Content content = new Content();
        if (serverUrl == null) {
            content.tracking = I18n.t("Aucune imprimante configurée");
            return content;
        }
        SharedPreferences prefs = prefs(context);
        boolean mine = WidgetLogic.cacheBelongsTo(
                prefs.getString(PREF_CACHE_OWNER, null), serverUrl);
        if (mine) {
            content.bitmap = loadCachedBitmap(context, serverUrl);
            content.state = prefs.getString(PREF_TRACK_STATE, "");
            content.tracking = prefs.getString(PREF_TRACK_TEXT, I18n.t("Suivi d'impression…"));
            content.percent = prefs.getInt(PREF_TRACK_PERCENT, -1);
            long at = prefs.getLong(PREF_TRACK_AT, 0L);
            content.status = at > 0
                    ? I18n.t("Mis à jour à ") + clock(at)
                            + fileSuffix(prefs.getString(PREF_TRACK_FILE, ""))
                    : offlineImageText(content.bitmap != null,
                            prefs.getLong(PREF_LAST_SUCCESS, 0L));
        } else {
            content.tracking = I18n.t("Suivi d'impression…");
            content.status = "Chargement…";
        }
        return content;
    }

    private void pushContent(Context context, int[] appWidgetIds, Content content) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        for (int widgetId : appWidgetIds) {
            manager.updateAppWidget(widgetId,
                    buildRemoteViews(context, widgetId, content));
        }
    }

    private String statusText(boolean online, long lastSuccess, boolean hasImage) {
        String time = lastSuccess > 0 ? clock(lastSuccess) : null;
        return WidgetLogic.cameraStatus(online, time, hasImage);
    }

    private static String clock(long millis) {
        return new SimpleDateFormat("HH:mm:ss", I18n.locale()).format(new Date(millis));
    }

    private static String clockShort(long millis) {
        return new SimpleDateFormat("HH:mm", I18n.locale()).format(new Date(millis));
    }

    // ------------------------------------------------------------- Boutons

    /**
     * Pause/Reprendre direct : état revérifié juste avant envoi,
     * commande Moonraker standard, retour visible, anti-double-tap.
     * Réversible par le même bouton ; aucune annulation ici.
     */
    private void runPauseToggle(Context context) {
        int[] ids = widgetIds(context);
        long now = System.currentTimeMillis();
        if (!WidgetLogic.shouldAcceptTap(now,
                prefs(context).getLong(PREF_LAST_PAUSE_TAP, 0L), TAP_MIN_INTERVAL_MS)
                || !COMMANDING.compareAndSet(false, true)) {
            return;
        }
        prefs(context).edit().putLong(PREF_LAST_PAUSE_TAP, now).apply();
        try {
            String serverUrl = PrinterProfiles.activeUrl(context);
            if (serverUrl == null) {
                setFeedback(context, I18n.t("Aucune imprimante configurée"));
                pushCached(context, ids, null);
                return;
            }
            long deadline = SystemClock.elapsedRealtime() + WidgetLogic.FETCH_BUDGET_MS;
            PrinterStatus status = fetchStatus(context, serverUrl, deadline);
            String action = status == null ? null
                    : WidgetLogic.commandForState(status.state);
            if (action == null) {
                setFeedback(context, status == null
                        ? I18n.t("Pause impossible · imprimante injoignable")
                        : I18n.t("Aucune impression en cours"));
                pushCached(context, ids, null);
                return;
            }
            // Retour immédiat : « Pause… » / « Reprise… », bouton figé.
            Content pending = cachedContent(context, serverUrl);
            pending.state = status.state;
            pending.pendingAction = action;
            pending.status = WidgetLogic.pauseButtonLabel(status.state, action);
            pending.useFeedback = false;
            pushContent(context, ids, pending);

            boolean sent = postCommand(serverUrl, action, deadline);
            String stateAfter = null;
            if (sent) {
                // Laisser Moonraker appliquer, puis revérifier l'état.
                try {
                    Thread.sleep(700L);
                } catch (InterruptedException ignored) {
                }
                PrinterStatus after = fetchStatus(context, serverUrl,
                        SystemClock.elapsedRealtime() + 4_000L);
                if (after != null) {
                    stateAfter = after.state;
                }
            }
            setFeedback(context, WidgetLogic.commandFeedback(action, sent, stateAfter));
            pushCached(context, ids, null);
        } finally {
            COMMANDING.set(false);
            // Recaler image + suivi tout de suite après la commande.
            requestForceUpdate(context);
            PrintWidgetProvider.requestForceUpdate(context);
        }
    }

    /**
     * Capture : photo fraîche vers la galerie album U1 Home,
     * sans ouvrir l'app. Android 10+ sans permission ; Android 8/9
     * exige WRITE_EXTERNAL_STORAGE (demandée via le bouton Photo
     * de l'app, échec expliqué ici).
     */
    private void runCapture(Context context) {
        int[] ids = widgetIds(context);
        long now = System.currentTimeMillis();
        if (!WidgetLogic.shouldAcceptTap(now,
                prefs(context).getLong(PREF_LAST_CAPTURE_TAP, 0L), TAP_MIN_INTERVAL_MS)
                || !CAPTURING.compareAndSet(false, true)) {
            return;
        }
        prefs(context).edit().putLong(PREF_LAST_CAPTURE_TAP, now).apply();
        try {
            String serverUrl = PrinterProfiles.activeUrl(context);
            if (serverUrl == null) {
                setFeedback(context, I18n.t("Aucune imprimante configurée"));
                pushCached(context, ids, null);
                return;
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                    && context.checkSelfPermission(
                            Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            != PackageManager.PERMISSION_GRANTED) {
                setFeedback(context, WidgetLogic.captureFeedback(false, true));
                pushCached(context, ids, null);
                return;
            }
            setFeedback(context, I18n.t("Capture…"));
            pushCached(context, ids, null);
            long deadline = SystemClock.elapsedRealtime() + WidgetLogic.FETCH_BUDGET_MS;
            byte[] jpeg = fetchCameraBytes(serverUrl, deadline);
            boolean saved = false;
            if (jpeg != null) {
                try {
                    CameraMedia.saveImageToGallery(context, jpeg,
                            CameraMedia.photoFileName(System.currentTimeMillis()));
                    saved = true;
                } catch (Throwable ignored) {
                    saved = false;
                }
            }
            setFeedback(context, WidgetLogic.captureFeedback(saved, false));
            pushCached(context, ids, null);
        } finally {
            CAPTURING.set(false);
        }
    }

    private void setFeedback(Context context, String text) {
        prefs(context).edit()
                .putString(PREF_FEEDBACK, text)
                .putLong(PREF_FEEDBACK_UNTIL, System.currentTimeMillis() + 20_000L)
                .apply();
    }

    private void pushCached(Context context, int[] ids, String pendingAction) {
        if (ids.length == 0) {
            return;
        }
        Content content = cachedContent(context, PrinterProfiles.activeUrl(context));
        content.pendingAction = pendingAction;
        pushContent(context, ids, content);
    }

    private boolean postCommand(String serverUrl, String action, long deadline) {
        HttpURLConnection connection = null;
        try {
            int timeout = WidgetLogic.boundedTimeout(4_000,
                    deadline - SystemClock.elapsedRealtime());
            if (timeout == 0) {
                return false;
            }
            connection = (HttpURLConnection) new URL(
                    ServerConfig.commandUrl(serverUrl, action)).openConnection();
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(WidgetLogic.boundedTimeout(4_000,
                    deadline - SystemClock.elapsedRealtime()));
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.3");
            OutputStream output = connection.getOutputStream();
            output.write(new byte[0]);
            output.close();
            int code = connection.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Throwable e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    // ---------------------------------------------------------------- Vues

    /**
     * Vues adaptées à la taille : compact en 4×2, grand dès que le
     * widget est agrandi en hauteur (4×3 conseillé). Android 12+ :
     * RemoteViews responsive par taille, le lanceur choisit ;
     * avant : choix selon les options du widget.
     */
    private RemoteViews buildRemoteViews(Context context, int widgetId, Content content) {
        RemoteViews compact = buildLayoutViews(
                context, widgetId, content, R.layout.widget_camera);
        if (Build.VERSION.SDK_INT >= 31) {
            RemoteViews large = buildLayoutViews(
                    context, widgetId, content, R.layout.widget_camera_large);
            Map<SizeF, RemoteViews> bySize = new HashMap<SizeF, RemoteViews>();
            bySize.put(new SizeF(180f, 90f), compact);
            bySize.put(new SizeF(250f, WidgetLogic.LARGE_MIN_HEIGHT_DP), large);
            return new RemoteViews(bySize);
        }
        Bundle options = AppWidgetManager.getInstance(context)
                .getAppWidgetOptions(widgetId);
        int minHeight = options == null ? 0
                : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
        int maxHeight = options == null ? 0
                : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        return WidgetLogic.layoutVariant(minHeight, maxHeight)
                == WidgetLogic.LAYOUT_LARGE
                ? buildLayoutViews(context, widgetId, content,
                        R.layout.widget_camera_large)
                : compact;
    }

    private RemoteViews buildLayoutViews(Context context, int widgetId,
                                         Content content, int layoutId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layoutId);
        if (content.bitmap != null) {
            views.setImageViewBitmap(R.id.widget_image, content.bitmap);
        } else {
            views.setImageViewResource(R.id.widget_image, R.drawable.widget_placeholder);
        }
        views.setTextViewText(R.id.widget_tracking, content.tracking);
        if (content.percent >= 0) {
            views.setProgressBar(R.id.widget_progress, 100, content.percent, false);
            views.setViewVisibility(R.id.widget_progress, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.widget_progress, View.GONE);
        }
        String status = content.status;
        if (content.useFeedback) {
            SharedPreferences prefs = prefs(context);
            String feedback = prefs.getString(PREF_FEEDBACK, null);
            if (feedback != null
                    && System.currentTimeMillis() < prefs.getLong(PREF_FEEDBACK_UNTIL, 0L)) {
                status = feedback;
            }
        }
        views.setTextViewText(R.id.widget_status, status);
        boolean pauseEnabled = WidgetLogic.pauseButtonEnabled(
                content.state, content.pendingAction != null || COMMANDING.get());
        views.setTextViewText(R.id.widget_pause,
                WidgetLogic.pauseButtonLabel(content.state, content.pendingAction));
        views.setBoolean(R.id.widget_pause, "setEnabled", pauseEnabled);
        views.setFloat(R.id.widget_pause, "setAlpha", pauseEnabled ? 1f : 0.45f);
        views.setTextViewText(R.id.widget_capture,
                CAPTURING.get() ? "📷  Capture…" : "📷  Capture");
        views.setOnClickPendingIntent(R.id.widget_root, openCameraPendingIntent(context, widgetId));
        views.setOnClickPendingIntent(R.id.widget_image, openCameraPendingIntent(context, widgetId));
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshPendingIntent(context, widgetId));
        views.setOnClickPendingIntent(R.id.widget_pause, actionPendingIntent(
                context, widgetId, ACTION_PAUSE_TOGGLE, 5000));
        views.setOnClickPendingIntent(R.id.widget_capture, actionPendingIntent(
                context, widgetId, ACTION_CAPTURE, 6000));
        return views;
    }

    private PendingIntent openCameraPendingIntent(Context context, int widgetId) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("multiace://camera/" + widgetId));
        intent.putExtra(ServerConfig.EXTRA_OPEN_CAMERA, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 1000 + widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent refreshPendingIntent(Context context, int widgetId) {
        return actionPendingIntent(context, widgetId, ACTION_REFRESH, 2000);
    }

    private PendingIntent actionPendingIntent(Context context, int widgetId,
                                              String action, int requestBase) {
        Intent intent = new Intent(context, CameraWidgetProvider.class);
        intent.setAction(action);
        intent.setData(Uri.parse("multiace://" + action + "/" + widgetId));
        return PendingIntent.getBroadcast(context, requestBase + widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------- Réseau

    /** État Moonraker borné par le budget, estimated_time en cache. */
    private PrinterStatus fetchStatus(Context context, String serverUrl, long deadline) {
        try {
            String json = httpGetText(ServerConfig.objectsQueryUrl(serverUrl,
                    Arrays.asList("print_stats", "virtual_sdcard", "display_status")),
                    deadline);
            if (json == null) {
                return null;
            }
            PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
            status.receivedAtMillis = System.currentTimeMillis();
            applyEstimatedTime(context, serverUrl, status, deadline);
            return status;
        } catch (Throwable e) {
            return null;
        }
    }

    private void applyEstimatedTime(Context context, String serverUrl,
                                    PrinterStatus status, long deadline) {
        if (!status.isActiveJob() || status.filename.isEmpty()) {
            return;
        }
        SharedPreferences prefs = prefs(context);
        String key = serverUrl + "|" + status.filename;
        if (key.equals(prefs.getString(PREF_META_KEY, ""))) {
            float cached = prefs.getFloat(PREF_META_ESTIMATED, -1f);
            if (cached > 0) {
                status.estimatedTimeSeconds = cached;
                return;
            }
        }
        if (deadline - SystemClock.elapsedRealtime() < 1_500L) {
            return;
        }
        try {
            String json = httpGetText(
                    ServerConfig.fileMetadataUrl(serverUrl, status.filename), deadline);
            double estimated = PrinterStatus.parseEstimatedTimeJson(json);
            if (estimated > 0) {
                status.estimatedTimeSeconds = estimated;
                prefs.edit()
                        .putString(PREF_META_KEY, key)
                        .putFloat(PREF_META_ESTIMATED, (float) estimated)
                        .apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private String httpGetText(String url, long deadline) {
        HttpURLConnection connection = null;
        try {
            int connectTimeout = WidgetLogic.boundedTimeout(
                    WidgetLogic.CONNECT_TIMEOUT_MS,
                    deadline - SystemClock.elapsedRealtime());
            if (connectTimeout == 0) {
                return null;
            }
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(WidgetLogic.boundedTimeout(
                    WidgetLogic.READ_TIMEOUT_MS,
                    deadline - SystemClock.elapsedRealtime()));
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.3");
            connection.setRequestProperty("Accept", "application/json");
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache, no-store");
            connection.setRequestProperty("Pragma", "no-cache");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            byte[] data = readLimited(connection.getInputStream(), 512 * 1024);
            return data == null ? null : new String(data, "UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Chaîne caméra complète, bornée par le budget : snapshot,
     * puis monitor.jpg, puis première image du flux MJPEG.
     * Chaque étape seulement s'il reste du temps.
     */
    private Bitmap fetchCameraBitmap(String serverUrl, long deadline) {
        Bitmap bitmap = fetchSnapshot(ServerConfig.snapshotUrl(serverUrl), deadline);
        if (bitmap == null
                && WidgetLogic.shouldTryFallback(deadline - SystemClock.elapsedRealtime())) {
            bitmap = fetchSnapshot(
                    ServerConfig.snapshotFallbackUrl(serverUrl), deadline);
        }
        if (bitmap == null
                && WidgetLogic.shouldTryFallback(deadline - SystemClock.elapsedRealtime())) {
            byte[] jpeg = fetchMjpegFirstFrame(
                    ServerConfig.cameraMjpegUrl(serverUrl), deadline);
            bitmap = jpeg == null ? null : decodeDownsampled(jpeg);
        }
        return bitmap;
    }

    /** Même chaîne, en octets JPEG (bouton Capture). */
    private byte[] fetchCameraBytes(String serverUrl, long deadline) {
        byte[] jpeg = fetchSnapshotBytes(ServerConfig.snapshotUrl(serverUrl), deadline);
        if (jpeg == null
                && WidgetLogic.shouldTryFallback(deadline - SystemClock.elapsedRealtime())) {
            jpeg = fetchSnapshotBytes(
                    ServerConfig.snapshotFallbackUrl(serverUrl), deadline);
        }
        if (jpeg == null
                && WidgetLogic.shouldTryFallback(deadline - SystemClock.elapsedRealtime())) {
            jpeg = fetchMjpegFirstFrame(
                    ServerConfig.cameraMjpegUrl(serverUrl), deadline);
        }
        return jpeg;
    }

    /**
     * Première image du flux MJPEG : lecture bornée (budget +
     * taille) jusqu'à un JPEG complet, puis fermeture. Ne lit
     * jamais le flux en continu.
     */
    private byte[] fetchMjpegFirstFrame(String url, long deadlineElapsedMs) {
        HttpURLConnection connection = null;
        try {
            int connectTimeout = WidgetLogic.boundedTimeout(
                    WidgetLogic.CONNECT_TIMEOUT_MS,
                    deadlineElapsedMs - SystemClock.elapsedRealtime());
            if (connectTimeout == 0) {
                return null;
            }
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(WidgetLogic.boundedTimeout(
                    WidgetLogic.READ_TIMEOUT_MS,
                    deadlineElapsedMs - SystemClock.elapsedRealtime()));
            connection.setInstanceFollowRedirects(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.3");
            connection.setRequestProperty("Accept", "multipart/x-mixed-replace, image/*");
            connection.setRequestProperty("Cache-Control", "no-cache, no-store");
            connection.setRequestProperty("Pragma", "no-cache");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            while (SystemClock.elapsedRealtime() < deadlineElapsedMs
                    && output.size() <= MAX_DOWNLOAD_BYTES) {
                int read = input.read(buffer);
                if (read == -1) {
                    break;
                }
                output.write(buffer, 0, read);
                byte[] jpeg = WidgetLogic.extractFirstJpeg(output.toByteArray());
                if (jpeg != null) {
                    return jpeg;
                }
            }
            return WidgetLogic.extractFirstJpeg(output.toByteArray());
        } catch (Throwable e) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private Bitmap fetchSnapshot(String url, long deadlineElapsedMs) {
        byte[] data = fetchSnapshotBytes(url, deadlineElapsedMs);
        return data == null ? null : decodeDownsampled(data);
    }

    /** Octets JPEG frais bornés par le budget, ou null. */
    private byte[] fetchSnapshotBytes(String url, long deadlineElapsedMs) {
        HttpURLConnection connection = null;
        try {
            int connectTimeout = WidgetLogic.boundedTimeout(
                    WidgetLogic.CONNECT_TIMEOUT_MS,
                    deadlineElapsedMs - SystemClock.elapsedRealtime());
            if (connectTimeout == 0) {
                return null;
            }
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(WidgetLogic.boundedTimeout(
                    WidgetLogic.READ_TIMEOUT_MS,
                    deadlineElapsedMs - SystemClock.elapsedRealtime()));
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.3");
            connection.setRequestProperty("Accept", "image/*");
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache, no-store");
            connection.setRequestProperty("Pragma", "no-cache");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            byte[] data = readLimited(connection.getInputStream(), MAX_DOWNLOAD_BYTES);
            return WidgetLogic.looksLikeImage(data) ? data : null;
        } catch (Throwable e) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private byte[] readLimited(InputStream input, int maxBytes) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private Bitmap decodeDownsampled(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (!WidgetLogic.plausibleCameraSize(bounds.outWidth, bounds.outHeight)) {
            return null;
        }
        int sampleSize = WidgetLogic.sampleSize(bounds.outWidth, bounds.outHeight);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (decoded == null) {
            return null;
        }
        return scaleToFit(applyExifOrientation(
                decoded, WidgetLogic.jpegExifOrientation(data)));
    }

    /** Redresse l'image selon l'orientation EXIF (3/6/8 surtout). */
    private Bitmap applyExifOrientation(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case 2:
                matrix.setScale(-1f, 1f);
                break;
            case 3:
                matrix.setRotate(180f);
                break;
            case 4:
                matrix.setScale(1f, -1f);
                break;
            case 5:
                matrix.setRotate(90f);
                matrix.postScale(-1f, 1f);
                break;
            case 6:
                matrix.setRotate(90f);
                break;
            case 7:
                matrix.setRotate(270f);
                matrix.postScale(-1f, 1f);
                break;
            case 8:
                matrix.setRotate(270f);
                break;
            default:
                return bitmap;
        }
        try {
            Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                    bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (rotated != bitmap) {
                bitmap.recycle();
            }
            return rotated;
        } catch (Throwable e) {
            return bitmap;
        }
    }

    private Bitmap scaleToFit(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] target = WidgetLogic.scaledDimensions(width, height);
        if (target[0] == width && target[1] == height) {
            return bitmap;
        }
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, target[0], target[1], true);
        if (scaled != bitmap) {
            bitmap.recycle();
        }
        return scaled;
    }

    // ------------------------------------------------------ Dernière image

    private void saveCachedBitmap(Context context, Bitmap bitmap) {
        FileOutputStream output = null;
        try {
            File file = new File(context.getFilesDir(), CACHE_FILE);
            output = new FileOutputStream(file);
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output);
        } catch (Exception ignored) {
        } finally {
            if (output != null) {
                try {
                    output.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private Bitmap loadCachedBitmap(Context context, String serverUrl) {
        try {
            File file = new File(context.getFilesDir(), CACHE_FILE);
            if (!file.exists()) {
                return null;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            return bitmap == null ? null : scaleToFit(bitmap);
        } catch (Throwable e) {
            return null;
        }
    }
}
