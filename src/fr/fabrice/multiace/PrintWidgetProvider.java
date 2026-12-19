package fr.fabrice.multiace;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Widget d'écran d'accueil « Impression Snapmaker ».
 *
 * État, pourcentage, temps restant « comme l'écran » (estimated_time
 * des métadonnées Moonraker × (1 − progression display_status), via
 * PrinterStatus), heure de fin estimée et fichier, pour l'imprimante
 * active (PrinterProfiles). Actualisation automatique (v7.2, même
 * mécanisme que le widget caméra) : alarme unique reprogrammée
 * après chaque récupération, 60 s par défaut, déclencheurs
 * d'opportunité anti-rafale, ↻ en secours. Hors ligne, la
 * dernière information connue est conservée et datée.
 *
 * Manifeste (intégration parent) : receiver .PrintWidgetProvider,
 * exported=false, label @string/widget_print_label, actions
 * APPWIDGET_UPDATE / BOOT_COMPLETED / REFRESH_PRINT_WIDGET /
 * PERIODIC_PRINT_WIDGET, meta-data android.appwidget.provider
 * @xml/print_widget_info.
 */
public class PrintWidgetProvider extends AppWidgetProvider {

    static final String ACTION_REFRESH =
            "fr.fabrice.multiace.action.REFRESH_PRINT_WIDGET";
    private static final String ACTION_PERIODIC =
            "fr.fabrice.multiace.action.PERIODIC_PRINT_WIDGET";

    // Dernière information connue, pour l'affichage hors ligne.
    private static final String PREF_CACHE_PROFILE = "print_widget_cache_profile";
    private static final String PREF_CACHE_STATE = "print_widget_cache_state";
    private static final String PREF_CACHE_PERCENT = "print_widget_cache_percent";
    private static final String PREF_CACHE_DETAIL = "print_widget_cache_detail";
    private static final String PREF_CACHE_FILE = "print_widget_cache_file";
    private static final String PREF_CACHE_AT = "print_widget_cache_at";
    // Cache métadonnées fichier (estimated_time), par imprimante+fichier.
    private static final String PREF_META_KEY = "print_widget_meta_key";
    private static final String PREF_META_ESTIMATED = "print_widget_meta_estimated";

    private static final String PREF_LAST_ATTEMPT = "print_widget_last_attempt";
    private static final String PREF_FAILURES = "print_widget_failures";
    private static final String PREF_NEXT_ALARM = "print_widget_next_alarm";
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;

    /** Résultat différé de la diffusion en cours (goAsync), si applicable. */
    private PendingResult pendingResult;

    /** Une seule récupération à la fois (v7.1, comme le widget caméra). */
    private static final AtomicBoolean FETCHING = new AtomicBoolean(false);

    /** Contenu rendu du widget (une seule imprimante : l'active). */
    private static final class Content {
        String title = I18n.t("Impression Snapmaker");
        String state = "—";
        int percent = -1; // -1 : pas de barre ni de gros pourcentage
        String detail = "";
        String file = "";
        String updated = "";
        boolean online;
    }

    // ---------------------------------------------------------- Cycle de vie

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        try {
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
        }
    }

    @Override
    public void onDisabled(Context context) {
        cancelPeriodicAlarm(context);
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        if (widgetIds(context).length == 0) {
            cancelPeriodicAlarm(context);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        fetchAndUpdate(context, new int[]{appWidgetId}, null, false, false);
    }

    /** Déclencheur d'opportunité, anti-rafale (v7.2). */
    static void requestAutoUpdate(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return;
        }
        new PrintWidgetProvider().fetchAndUpdate(
                context.getApplicationContext(), ids, null, false, false);
    }

    static void requestUpdate(Context context) {
        requestAutoUpdate(context);
    }

    /** Changement d'imprimante active : récupérer tout de suite. */
    static void requestForceUpdate(Context context) {
        int[] ids = widgetIds(context);
        if (ids.length == 0) {
            return;
        }
        new PrintWidgetProvider().fetchAndUpdate(
                context.getApplicationContext(), ids, null, false, true);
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
                new ComponentName(context, PrintWidgetProvider.class));
    }

    // ---------------------------------------------------------------- Alarme

    private static PendingIntent periodicPendingIntent(Context context) {
        Intent intent = new Intent(context, PrintWidgetProvider.class);
        intent.setAction(ACTION_PERIODIC);
        return PendingIntent.getBroadcast(context, 4000, intent,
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
                                final PendingResult result, boolean manual,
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
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean success = false;
                try {
                    success = updateWidgets(appContext, appWidgetIds);
                } catch (Throwable ignored) {
                    // Le widget conserve son contenu précédent.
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
        }, "print-widget-update").start();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
    }

    private boolean updateWidgets(Context context, int[] appWidgetIds) {
        Content content = fetchContent(context);
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        for (int widgetId : appWidgetIds) {
            manager.updateAppWidget(widgetId, buildRemoteViews(context, widgetId, content));
        }
        return content.online;
    }

    private Content fetchContent(Context context) {
        PrinterProfiles.Profile profile = PrinterProfiles.active(context);
        if (profile == null) {
            Content content = new Content();
            content.state = I18n.t("Aucune imprimante configurée");
            content.detail = I18n.t("Ouvrez U1 Home pour configurer l'adresse");
            return content;
        }
        try {
            String json = httpGetText(ServerConfig.objectsQueryUrl(profile.url,
                    Arrays.asList("print_stats", "virtual_sdcard", "display_status")));
            PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
            status.receivedAtMillis = System.currentTimeMillis();
            applyEstimatedTime(context, profile, status);
            Content content = contentFromStatus(profile, status);
            content.online = true;
            saveCache(context, content);
            return content;
        } catch (Exception e) {
            return offlineContent(context, profile);
        }
    }

    private Content contentFromStatus(PrinterProfiles.Profile profile, PrinterStatus status) {
        Content content = new Content();
        content.title = profile.name;
        content.state = stateText(status);
        content.percent = status.isActiveJob() ? status.progressPercent() : -1;
        if (status.isActiveJob()) {
            double remaining = status.remainingSeconds();
            if (remaining >= 0) {
                content.detail = I18n.t("Restant ") + PrinterStatus.formatDuration(remaining)
                        + I18n.t(" · fin ") + status.estimatedFinishClock(status.receivedAtMillis);
            } else {
                content.detail = I18n.t("Temps restant inconnu");
            }
            content.file = PrintMonitorService.baseName(status.filename);
        } else if ("complete".equals(status.state)) {
            content.file = PrintMonitorService.baseName(status.filename);
        }
        content.updated = I18n.t("Mis à jour à ") + clock(status.receivedAtMillis);
        return content;
    }

    /** Libellé d'état sans le pourcentage (affiché en gros à côté). */
    private static String stateText(PrinterStatus status) {
        if (status.isPrinting()) {
            return I18n.t("Impression en cours");
        }
        if (status.isPaused()) {
            return I18n.t("En pause");
        }
        if ("standby".equals(status.state)) {
            return I18n.t("Libre");
        }
        if ("complete".equals(status.state)) {
            return I18n.t("Terminée");
        }
        if ("cancelled".equals(status.state)) {
            return I18n.t("Annulée");
        }
        if ("error".equals(status.state)) {
            return I18n.t("Erreur");
        }
        return status.state == null || status.state.isEmpty() ? I18n.t("État inconnu") : status.state;
    }

    /** Hors ligne : dernière information connue datée, sinon message clair. */
    private Content offlineContent(Context context, PrinterProfiles.Profile profile) {
        SharedPreferences prefs =
                context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
        Content content = new Content();
        content.title = profile.name;
        long cachedAt = prefs.getLong(PREF_CACHE_AT, 0L);
        String cachedProfile = prefs.getString(PREF_CACHE_PROFILE, "");
        if (cachedAt > 0 && profile.name.equals(cachedProfile)) {
            content.state = prefs.getString(PREF_CACHE_STATE, "—");
            content.percent = prefs.getInt(PREF_CACHE_PERCENT, -1);
            content.detail = prefs.getString(PREF_CACHE_DETAIL, "");
            content.file = prefs.getString(PREF_CACHE_FILE, "");
            content.updated = I18n.t("Hors ligne · dernière info à ") + clock(cachedAt);
        } else {
            content.state = "Hors ligne";
            content.detail = I18n.t("Même Wi-Fi ou Tailscale, imprimante allumée");
            content.updated = I18n.t("Touchez ↻ pour réessayer");
        }
        return content;
    }

    private void saveCache(Context context, Content content) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE).edit()
                .putString(PREF_CACHE_PROFILE, content.title)
                .putString(PREF_CACHE_STATE, content.state)
                .putInt(PREF_CACHE_PERCENT, content.percent)
                .putString(PREF_CACHE_DETAIL, content.detail)
                .putString(PREF_CACHE_FILE, content.file)
                .putLong(PREF_CACHE_AT, System.currentTimeMillis())
                .apply();
    }

    /**
     * estimated_time du fichier (métadonnées Moonraker), en cache par
     * imprimante+fichier pour ne pas le redemander toutes les 5 min.
     */
    private void applyEstimatedTime(Context context, PrinterProfiles.Profile profile,
                                    PrinterStatus status) {
        if (!status.isActiveJob() || status.filename.isEmpty()) {
            return;
        }
        SharedPreferences prefs =
                context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
        String key = profile.url + "|" + status.filename;
        if (key.equals(prefs.getString(PREF_META_KEY, ""))) {
            float cached = prefs.getFloat(PREF_META_ESTIMATED, -1f);
            if (cached > 0) {
                status.estimatedTimeSeconds = cached;
                return;
            }
        }
        try {
            String json = httpGetText(
                    ServerConfig.fileMetadataUrl(profile.url, status.filename));
            double estimated = PrinterStatus.parseEstimatedTimeJson(json);
            if (estimated > 0) {
                status.estimatedTimeSeconds = estimated;
                prefs.edit()
                        .putString(PREF_META_KEY, key)
                        .putFloat(PREF_META_ESTIMATED, (float) estimated)
                        .apply();
            }
        } catch (Exception ignored) {
            // Sans estimation slicer, PrinterStatus replie sur la progression.
        }
    }

    // ---------------------------------------------------------------- Vues

    private RemoteViews buildRemoteViews(Context context, int widgetId, Content content) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_print);
        views.setTextViewText(R.id.widget_print_title, content.title);
        views.setTextViewText(R.id.widget_print_state, content.state);
        if (content.percent >= 0) {
            views.setTextViewText(R.id.widget_print_percent, content.percent + " %");
            views.setViewVisibility(R.id.widget_print_percent, View.VISIBLE);
            views.setProgressBar(R.id.widget_print_progress, 100, content.percent, false);
            views.setViewVisibility(R.id.widget_print_progress, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.widget_print_percent, View.GONE);
            views.setViewVisibility(R.id.widget_print_progress, View.GONE);
        }
        views.setTextViewText(R.id.widget_print_detail, content.detail);
        views.setViewVisibility(R.id.widget_print_detail,
                content.detail.isEmpty() ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.widget_print_file, content.file);
        views.setViewVisibility(R.id.widget_print_file,
                content.file.isEmpty() ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.widget_print_updated, content.updated);
        views.setOnClickPendingIntent(R.id.widget_print_root, openAppPendingIntent(context, widgetId));
        views.setOnClickPendingIntent(R.id.widget_print_refresh, refreshPendingIntent(context, widgetId));
        return views;
    }

    /** Tap sur le widget : ouvrir l'application. */
    private PendingIntent openAppPendingIntent(Context context, int widgetId) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("multiace://print/" + widgetId));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 4100 + widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent refreshPendingIntent(Context context, int widgetId) {
        Intent intent = new Intent(context, PrintWidgetProvider.class);
        intent.setAction(ACTION_REFRESH);
        intent.setData(Uri.parse("multiace://refresh-print/" + widgetId));
        return PendingIntent.getBroadcast(context, 4200 + widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------- Réseau

    private String httpGetText(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(WidgetLogic.CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(WidgetLogic.READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.3");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-cache");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new IllegalStateException(I18n.t("Réponse trop grande"));
                }
                output.write(buffer, 0, read);
            }
            input.close();
            return new String(output.toByteArray(), "UTF-8");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String clock(long millis) {
        return new SimpleDateFormat("HH:mm:ss", I18n.locale()).format(new Date(millis));
    }
}
