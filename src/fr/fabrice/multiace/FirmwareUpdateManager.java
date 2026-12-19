package fr.fabrice.multiace;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Alerte firmware paxx12 dans l'application (v5.0) : surveille les
 * releases GitHub du firmware étendu (numérotées stables et
 * pré-versions + build roulant rolling/develop) via l'API publique
 * sans clé, état mémorisé localement, une notification regroupée
 * par vérification ayant trouvé des nouveautés.
 *
 * Cadence économe : vérification à l'ouverture si la dernière date
 * de plus de 6 h, réveil inexact toutes les ~12 h (AlarmManager,
 * reprogrammé au boot par les receivers widgets), bouton
 * « Vérifier maintenant » dans l'écran dédié. Première
 * vérification : initialisation silencieuse, l'existant n'est pas
 * notifié. Aucune installation ni téléchargement automatique :
 * la notification ouvre la page de la release.
 *
 * Activée par défaut (c'est la demande de Fabrice), désactivable
 * dans les Réglages ou l'écran Mises à jour firmware. La
 * notification exige l'autorisation Android 13+ ; sans elle,
 * l'état se met à jour quand même et l'écran montre les nouveautés.
 */
final class FirmwareUpdateManager {

    static final String PREF_ENABLED = "firmware_alerts_enabled";
    private static final String PREF_STATE = "firmware_known_state";
    private static final String PREF_LAST_CHECK = "firmware_last_check";
    private static final String PREF_LAST_ERROR = "firmware_last_error";
    private static final String PREF_LATEST_NUMBERED = "firmware_latest_numbered";
    private static final String PREF_LATEST_NUMBERED_DATE = "firmware_latest_numbered_date";
    private static final String PREF_LATEST_NUMBERED_URL = "firmware_latest_numbered_url";
    private static final String PREF_DEVELOP_NAME = "firmware_develop_name";
    private static final String PREF_DEVELOP_DATE = "firmware_develop_date";
    private static final String PREF_DEVELOP_URL = "firmware_develop_url";

    static final long MIN_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000;
    private static final long ALARM_INTERVAL_MS = 12L * 60 * 60 * 1000;
    private static final int NOTIFICATION_ID = 4001;
    private static final int ALARM_REQUEST = 4002;

    interface Callback {
        /** Appelé sur un thread de fond. */
        void onResult(boolean success, String message,
                      List<FirmwareReleases.Release> newReleases);
    }

    private static volatile boolean checking;

    private FirmwareUpdateManager() {
    }

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply();
        if (enabled) {
            scheduleAlarm(context);
            maybeCheck(context, true, null);
        } else {
            cancelAlarm(context);
        }
    }

    static long lastCheckMillis(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getLong(PREF_LAST_CHECK, 0);
    }

    static String lastError(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_LAST_ERROR, "");
    }

    static String latestNumberedName(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_LATEST_NUMBERED, "");
    }

    static long latestNumberedDate(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getLong(PREF_LATEST_NUMBERED_DATE, -1);
    }

    static String latestNumberedUrl(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_LATEST_NUMBERED_URL, "");
    }

    static String developName(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_DEVELOP_NAME, "");
    }

    static long developDate(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getLong(PREF_DEVELOP_DATE, -1);
    }

    static String developUrl(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_DEVELOP_URL, "");
    }

    static boolean hasCheckedOnce(Context context) {
        return lastCheckMillis(context) > 0;
    }

    /** Date Europe/Paris lisible : « 14 déc. 2026, 21:39 ». */
    static String formatDateParis(long millis) {
        if (millis <= 0) {
            return "date inconnue";
        }
        SimpleDateFormat format = new SimpleDateFormat(
                "d MMM yyyy, HH:mm", I18n.locale());
        format.setTimeZone(TimeZone.getTimeZone("Europe/Paris"));
        return format.format(new Date(millis));
    }

    // --------------------------------------------------------- Vérification

    /**
     * Vérifie si activé et échéance atteinte (ou forcé). Thread de
     * fond, single-flight. Callback optionnel (thread de fond).
     */
    static void maybeCheck(final Context context, boolean force,
                           final Callback callback) {
        final Context appContext = context.getApplicationContext();
        if (!isEnabled(appContext)) {
            if (callback != null) {
                callback.onResult(false, I18n.t("Alertes firmware désactivées."), null);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastCheckMillis(appContext) < MIN_CHECK_INTERVAL_MS) {
            if (callback != null) {
                callback.onResult(true, I18n.t("Déjà vérifié récemment."), null);
            }
            return;
        }
        synchronized (FirmwareUpdateManager.class) {
            if (checking) {
                if (callback != null) {
                    callback.onResult(false, I18n.t("Vérification déjà en cours."), null);
                }
                return;
            }
            checking = true;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    List<FirmwareReleases.Release> news = checkNow(appContext);
                    if (callback != null) {
                        callback.onResult(true, news.isEmpty()
                                ? I18n.t("Aucune nouveauté.")
                                : news.size() + I18n.t(" nouveauté(s)."), news);
                    }
                } catch (Exception e) {
                    if (callback != null) {
                        callback.onResult(false, friendlyError(e), null);
                    }
                } finally {
                    checking = false;
                }
            }
        }, "firmware-check").start();
    }

    /**
     * Vérification synchrone (thread de fond uniquement) : API
     * GitHub, comparaison, état mémorisé, notification regroupée.
     * Renvoie les nouveautés (vide à la première vérification).
     */
    static List<FirmwareReleases.Release> checkNow(Context context)
            throws Exception {
        String json;
        try {
            json = httpGet(FirmwareReleases.API_URL);
        } catch (Exception e) {
            saveError(context, friendlyError(e));
            throw e;
        }
        List<FirmwareReleases.Release> releases;
        try {
            releases = FirmwareReleases.parse(json);
        } catch (Exception e) {
            saveError(context, I18n.t("Réponse GitHub illisible."));
            throw e;
        }
        android.content.SharedPreferences prefs = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE);
        FirmwareReleases.Diff diff = FirmwareReleases.diff(
                prefs.getString(PREF_STATE, ""), releases);
        FirmwareReleases.Release numbered =
                FirmwareReleases.latestNumbered(releases);
        FirmwareReleases.Release develop =
                FirmwareReleases.developBuild(releases);
        android.content.SharedPreferences.Editor editor = prefs.edit()
                .putString(PREF_STATE, diff.newState)
                .putLong(PREF_LAST_CHECK, System.currentTimeMillis())
                .putString(PREF_LAST_ERROR, "");
        if (numbered != null) {
            editor.putString(PREF_LATEST_NUMBERED, numbered.displayName())
                    .putLong(PREF_LATEST_NUMBERED_DATE, numbered.dateMillis())
                    .putString(PREF_LATEST_NUMBERED_URL, numbered.htmlUrl);
        }
        if (develop != null) {
            editor.putString(PREF_DEVELOP_NAME, develop.displayName())
                    .putLong(PREF_DEVELOP_DATE, develop.dateMillis())
                    .putString(PREF_DEVELOP_URL, develop.htmlUrl);
        }
        editor.apply();
        if (!diff.newReleases.isEmpty()) {
            notifyNewReleases(context, diff.newReleases);
        }
        return diff.newReleases;
    }

    private static void saveError(Context context, String message) {
        // Horodater aussi l'échec : les vérifications automatiques
        // (ouverture, service, alarme) ne réessaient pas en boucle
        // hors-ligne ou en rate-limit ; « Vérifier maintenant »
        // reste possible à tout moment.
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_LAST_ERROR, message)
                .putLong(PREF_LAST_CHECK, System.currentTimeMillis())
                .apply();
    }

    static String friendlyError(Exception e) {
        String message = e == null ? "" : String.valueOf(e.getMessage());
        if (message.contains("403") || message.contains("429")) {
            return I18n.t("GitHub limite temporairement les requêtes ")
                    + I18n.t("(sans clé) : réessaie plus tard.");
        }
        if (message.contains("HTTP")) {
            return I18n.t("GitHub a répondu ") + message + I18n.t(" : réessaie plus tard.");
        }
        return I18n.t("Vérification impossible (pas de connexion ?) : ") + message;
    }

    // ---------------------------------------------------------- Notification

    /** Une seule notification regroupée, lien vers la plus récente. */
    private static void notifyNewReleases(
            Context context, List<FirmwareReleases.Release> news) {
        try {
            PrintMonitorService.ensureChannels(context);
            FirmwareReleases.Release first = news.get(0);
            String title = news.size() == 1
                    ? I18n.t("Nouveau firmware paxx12")
                    : news.size() + I18n.t(" nouveautés firmware paxx12");
            StringBuilder text = new StringBuilder();
            for (FirmwareReleases.Release release : news) {
                if (text.length() > 0) {
                    text.append("\n");
                }
                text.append(release.displayName())
                        .append(" · ").append(release.kindLabel())
                        .append(" · ").append(formatDateParis(release.dateMillis()));
            }
            boolean caution = false;
            for (FirmwareReleases.Release release : news) {
                if (release.kind() != FirmwareReleases.Kind.STABLE) {
                    caution = true;
                }
            }
            if (caution) {
                text.append(I18n.t("\nPré-version / développement : prudence, ")
                        + I18n.t("ne pas installer pendant une impression."));
            }
            String url = first.htmlUrl.isEmpty()
                    ? FirmwareReleases.RELEASES_PAGE_URL : first.htmlUrl;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            PendingIntent pending = PendingIntent.getActivity(context,
                    NOTIFICATION_ID, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new Notification.Builder(
                    context, PrintMonitorService.CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_nav_home)
                    .setContentTitle(title)
                    .setContentText(text.toString())
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(text.toString()))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            NotificationManager manager = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, notification);
            }
        } catch (Exception ignored) {
            // Permission refusée ou autre : l'écran montrera l'état.
        }
    }

    // ---------------------------------------------------------------- Alarme

    /** Réveil inexact ~12 h ; la vérification reste économe (6 h min). */
    static void scheduleAlarm(Context context) {
        if (!isEnabled(context)) {
            return;
        }
        try {
            AlarmManager alarm = (AlarmManager)
                    context.getSystemService(Context.ALARM_SERVICE);
            if (alarm == null) {
                return;
            }
            alarm.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + ALARM_INTERVAL_MS,
                    ALARM_INTERVAL_MS, alarmPendingIntent(context));
        } catch (Exception ignored) {
        }
    }

    static void cancelAlarm(Context context) {
        try {
            AlarmManager alarm = (AlarmManager)
                    context.getSystemService(Context.ALARM_SERVICE);
            if (alarm != null) {
                alarm.cancel(alarmPendingIntent(context));
            }
        } catch (Exception ignored) {
        }
    }

    private static PendingIntent alarmPendingIntent(Context context) {
        Intent intent = new Intent(context, FirmwareCheckReceiver.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, ALARM_REQUEST, intent, flags);
    }

    // ------------------------------------------------------------------ HTTP

    private static String httpGet(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/5.0");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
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
                if (total > 2 * 1024 * 1024) {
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
}
