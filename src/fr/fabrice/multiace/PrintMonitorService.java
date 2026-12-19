package fr.fabrice.multiace;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Service de premier plan qui surveille l'impression de l'imprimante
 * active (PrinterProfiles) et notifie les transitions : terminée,
 * pause, reprise, annulée, erreur, exception, message filament,
 * injoignable/revenue. La logique de transitions (anti-spam,
 * anti-doublons) est dans NotificationTransitions, testée hors ligne.
 *
 * Activation : préférence {@link #PREF_NOTIFICATIONS} dans
 * ServerConfig.PREFS (« multiace »), lue à chaque démarrage ; le
 * service s'arrête de lui-même si elle est désactivée. Démarrage via
 * {@link #startIfEnabled(Context)} (à appeler app au premier plan ou
 * au boot : Android 12+ refuse un démarrage de service de premier
 * plan depuis l'arrière-plan hors exemptions), arrêt via
 * {@link #stop(Context)}.
 *
 * Manifeste (intégration parent) :
 *   permissions FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC,
 *   POST_NOTIFICATIONS, et
 *   &lt;service android:name=".PrintMonitorService" android:exported="false"
 *       android:foregroundServiceType="dataSync" /&gt;
 * Note Android 15 : le type dataSync est plafonné à 6 h par 24 h ;
 * onTimeout() arrête alors proprement le service, relancé au prochain
 * startIfEnabled (ouverture de l'app). La permission
 * POST_NOTIFICATIONS est supposée demandée par l'UI ; si elle est
 * refusée, le service tourne quand même sans planter (notifications
 * simplement non affichées par le système).
 *
 * Polling économe et adaptatif, single-flight : ~30 s en impression
 * ou pause, ~2 min au repos, backoff 1/2/5 min si injoignable.
 * Aucun wake lock : en sommeil profond les polls glissent, ce qui
 * suffit pour des notifications d'événements.
 */
public class PrintMonitorService extends Service {

    /** Clé publique : notifications activées (booléen, défaut false). */
    public static final String PREF_NOTIFICATIONS = "notifications_enabled";

    /** Extra posé sur l'intent d'ouverture depuis une notification. */
    static final String EXTRA_FROM_NOTIFICATION =
            "fr.fabrice.multiace.extra.FROM_NOTIFICATION";

    static final String CHANNEL_MONITOR = "print_monitor";
    static final String CHANNEL_EVENTS = "print_events";

    private static final int NOTIFICATION_ID_MONITOR = 1001;
    private static final int NOTIFICATION_ID_EVENT_BASE = 2000;

    private static final long POLL_ACTIVE_MS = 30_000L;
    private static final long POLL_IDLE_MS = 120_000L;
    private static final long POLL_NO_PROFILE_MS = 300_000L;
    private static final long[] POLL_UNREACHABLE_MS = {60_000L, 120_000L, 300_000L};

    private final NotificationTransitions transitions = new NotificationTransitions();
    private WidgetTriggers.Handle widgetTriggers;

    private volatile boolean running;
    private volatile Thread worker;
    private volatile HttpURLConnection currentConnection;

    // État du poll, confiné au thread worker.
    private String watchedProfileKey = "";
    private PrinterStatus lastStatus;
    private String metadataFilename = "";
    private double metadataEstimatedSeconds = -1;
    private long metadataRetryAtMillis;
    private String lastMonitorText = "";

    // ---------------------------------------------------------- Démarrage

    /** Notifications activées dans les préférences ? */
    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_NOTIFICATIONS, false);
    }

    /**
     * Le service doit tourner si les notifications OU le timelapse
     * automatique (v5.0) sont activés.
     */
    static boolean shouldRun(Context context) {
        return isEnabled(context) || TimelapseManager.isEnabled(context);
    }

    /**
     * Écrit la préférence et démarre/arrête le service en conséquence.
     * Renvoie true si le service est (ou reste) démarré.
     */
    static boolean setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_NOTIFICATIONS, enabled).apply();
        if (!enabled && !TimelapseManager.isEnabled(context)) {
            stop(context);
            return false;
        }
        return startIfEnabled(context);
    }

    /**
     * Démarre le service si la préférence est activée. Idempotent :
     * déjà démarré, cela force un poll immédiat (utile après un
     * changement de profil actif). Renvoie false sans planter si la
     * préférence est désactivée ou si Android refuse le démarrage
     * depuis l'arrière-plan.
     */
    static boolean startIfEnabled(Context context) {
        if (!shouldRun(context)) {
            return false;
        }
        try {
            Intent intent = new Intent(context, PrintMonitorService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            return true;
        } catch (Exception e) {
            // ForegroundServiceStartNotAllowedException (API 31+) etc.
            return false;
        }
    }

    /** Arrête le service (ne touche pas à la préférence). */
    static void stop(Context context) {
        try {
            context.stopService(new Intent(context, PrintMonitorService.class));
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ Cycle

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels(this);
        // Écran allumé / déverrouillage / réseau : les widgets
        // suivent aussi quand le service tourne (v7.2).
        widgetTriggers = WidgetTriggers.register(this);
        // Premier plan immédiatement (délai système de quelques
        // secondes), texte affiné dès le premier poll.
        startForegroundCompat(buildMonitorNotification(
                I18n.t("Surveillance de l'impression"), I18n.t("Connexion à l'imprimante…")));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!shouldRun(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startWorkerIfNeeded();
        wakeWorker();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (widgetTriggers != null) {
            widgetTriggers.close();
            widgetTriggers = null;
        }
        HttpURLConnection connection = currentConnection;
        if (connection != null) {
            connection.disconnect();
        }
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /**
     * Plafond dataSync Android 15 (6 h / 24 h) atteint : arrêt propre,
     * relance au prochain startIfEnabled. Jamais appelé avant API 35.
     */
    @Override
    public void onTimeout(int startId, int fgsType) {
        stopSelf();
    }

    // ------------------------------------------------------------- Worker

    private synchronized void startWorkerIfNeeded() {
        if (worker != null && worker.isAlive()) {
            return;
        }
        running = true;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                pollLoop();
            }
        }, "print-monitor");
        worker.start();
    }

    private void wakeWorker() {
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void pollLoop() {
        int consecutiveFailures = 0;
        while (running) {
            long delayMs;
            try {
                delayMs = pollOnce();
                consecutiveFailures = delayMs < 0 ? consecutiveFailures + 1 : 0;
                if (delayMs < 0) {
                    int index = Math.min(consecutiveFailures - 1,
                            POLL_UNREACHABLE_MS.length - 1);
                    delayMs = POLL_UNREACHABLE_MS[index];
                }
            } catch (Exception e) {
                delayMs = POLL_IDLE_MS;
            }
            if (!running) {
                break;
            }
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                // Réveil demandé (startIfEnabled) : poll immédiat,
                // sauf si on est en train de s'arrêter.
                if (!running) {
                    break;
                }
            }
        }
    }

    /**
     * Un poll complet. Renvoie le délai avant le suivant, ou -1 si
     * l'imprimante est injoignable (backoff géré par l'appelant).
     */
    private long pollOnce() {
        if (!shouldRun(this)) {
            stopSelf();
            return POLL_IDLE_MS;
        }
        PrinterProfiles.Profile profile = PrinterProfiles.active(this);
        if (profile == null) {
            transitions.reset();
            watchedProfileKey = "";
            lastStatus = null;
            updateMonitorNotification(I18n.t("Surveillance de l'impression"),
                    I18n.t("Aucune imprimante configurée"));
            return POLL_NO_PROFILE_MS;
        }
        String profileKey = profile.id + "|" + profile.url;
        if (!profileKey.equals(watchedProfileKey)) {
            // Changement d'imprimante active : nouvelle référence,
            // pas d'événements hérités de l'ancienne.
            watchedProfileKey = profileKey;
            transitions.reset();
            lastStatus = null;
            metadataFilename = "";
            metadataEstimatedSeconds = -1;
            metadataRetryAtMillis = 0;
        }

        String json;
        try {
            json = httpGetText(statusQueryUrl(profile.url));
        } catch (Exception e) {
            if (!running) {
                return POLL_IDLE_MS;
            }
            emit(profile, transitions.onSnapshot(
                    NotificationTransitions.Snapshot.unreachable(),
                    System.currentTimeMillis()), null);
            updateMonitorNotification(profile.name,
                    I18n.t("Injoignable · nouvel essai dans quelques minutes"));
            CameraWidgetProvider.requestAutoUpdate(this);
            PrintWidgetProvider.requestAutoUpdate(this);
            return -1;
        }

        PrinterStatus status;
        NotificationTransitions.Snapshot snapshot;
        try {
            status = PrinterStatus.fromMoonrakerJson(json);
            snapshot = snapshotFromJson(json, status);
        } catch (Exception e) {
            // Réponse illisible : traiter comme injoignable, sans planter.
            emit(profile, transitions.onSnapshot(
                    NotificationTransitions.Snapshot.unreachable(),
                    System.currentTimeMillis()), null);
            return -1;
        }
        status.receivedAtMillis = System.currentTimeMillis();
        applyEstimatedTime(profile.url, status);
        status.anchorRemainingFrom(lastStatus, status.receivedAtMillis);
        lastStatus = status;

        // Timelapse (v5.0) : capture/assemblage selon l'état, échecs
        // ignorés, jamais d'empilement (poll single-flight).
        TimelapseManager.onStatus(this, profile, status);
        // Piggyback widgets (v7.2) : à chaque poll, proposer une
        // actualisation ; l'anti-rafale évite toute requête en
        // double si l'image vient d'être récupérée.
        CameraWidgetProvider.requestAutoUpdate(this);
        PrintWidgetProvider.requestAutoUpdate(this);
        // Vérifications économes en piggyback (throttlées en interne).
        FirmwareUpdateManager.maybeCheck(this, false, null);
        MaintenanceStore.checkDueNotifications(this);
        emit(profile, transitions.onSnapshot(snapshot, status.receivedAtMillis), status);
        updateMonitorNotification(profile.name, monitorText(status));
        return status.isActiveJob() ? POLL_ACTIVE_MS : POLL_IDLE_MS;
    }

    /**
     * Requête d'état limitée, avec display_status.message (absent de
     * ServerConfig.objectsQueryUrl) et webhooks pour les exceptions.
     * Tous ces objets sont standard Klipper/Moonraker.
     */
    private static String statusQueryUrl(String serverUrl) {
        return ServerConfig.originOf(serverUrl)
                + "/printer/objects/query"
                + "?print_stats=state,filename,print_duration,total_duration,info,message"
                + "&display_status=progress,message"
                + "&virtual_sdcard=progress"
                + "&webhooks=state,state_message";
    }

    /** Extrait message + exception, tolérant aux champs absents. */
    private static NotificationTransitions.Snapshot snapshotFromJson(
            String json, PrinterStatus status) {
        String message = "";
        String exception = "";
        try {
            Map<String, Object> root = PrinterStatus.asMap(MiniJson.parse(json));
            Map<String, Object> result =
                    PrinterStatus.asMap(root == null ? null : root.get("result"));
            Map<String, Object> objects =
                    PrinterStatus.asMap(result == null ? null : result.get("status"));
            if (objects != null) {
                Map<String, Object> display =
                        PrinterStatus.asMap(objects.get("display_status"));
                if (display != null) {
                    message = PrinterStatus.asString(display.get("message"), "");
                }
                Map<String, Object> printStats =
                        PrinterStatus.asMap(objects.get("print_stats"));
                if (message.isEmpty() && printStats != null) {
                    message = PrinterStatus.asString(printStats.get("message"), "");
                }
                if (printStats != null) {
                    exception = PrinterStatus.asString(printStats.get("exception"), "");
                }
                Map<String, Object> webhooks =
                        PrinterStatus.asMap(objects.get("webhooks"));
                if (webhooks != null) {
                    String webhooksState =
                            PrinterStatus.asString(webhooks.get("state"), "");
                    if (exception.isEmpty() && !"ready".equals(webhooksState)
                            && !webhooksState.isEmpty()) {
                        exception = PrinterStatus.asString(
                                webhooks.get("state_message"), webhooksState);
                    }
                }
            }
        } catch (Exception ignored) {
            // Message/exception illisibles : l'état seul suffit.
        }
        return NotificationTransitions.Snapshot.reachable(
                status.state, status.filename, message, exception);
    }

    /** estimated_time slicer du fichier, en cache par fichier (comme l'UI). */
    private void applyEstimatedTime(String serverUrl, PrinterStatus status) {
        if (!status.isActiveJob() || status.filename.isEmpty()) {
            return;
        }
        if (status.filename.equals(metadataFilename) && metadataEstimatedSeconds > 0) {
            status.estimatedTimeSeconds = metadataEstimatedSeconds;
            return;
        }
        long now = System.currentTimeMillis();
        if (status.filename.equals(metadataFilename) && now < metadataRetryAtMillis) {
            return;
        }
        try {
            String json = httpGetText(ServerConfig.fileMetadataUrl(serverUrl, status.filename));
            double estimated = PrinterStatus.parseEstimatedTimeJson(json);
            metadataFilename = status.filename;
            metadataEstimatedSeconds = estimated;
            metadataRetryAtMillis = estimated > 0 ? 0 : now + 60_000L;
            if (estimated > 0) {
                status.estimatedTimeSeconds = estimated;
            }
        } catch (Exception ignored) {
            metadataFilename = status.filename;
            metadataEstimatedSeconds = -1;
            metadataRetryAtMillis = now + 60_000L;
        }
    }

    // -------------------------------------------------------- Notifications

    private String monitorText(PrinterStatus status) {
        StringBuilder text = new StringBuilder(status.stateLabel());
        if (status.isActiveJob()) {
            double remaining = status.remainingSeconds();
            if (remaining >= 0) {
                text.append(I18n.t(" · restant ")).append(PrinterStatus.formatDuration(remaining))
                        .append(I18n.t(" · fin ")).append(
                                status.estimatedFinishClock(status.receivedAtMillis));
            }
            if (!status.filename.isEmpty()) {
                text.append(" · ").append(baseName(status.filename));
            }
            if (TimelapseManager.isEnabled(this)) {
                text.append(" · timelapse");
            }
        }
        return text.toString();
    }

    private void emit(PrinterProfiles.Profile profile,
                      List<NotificationTransitions.Event> events,
                      PrinterStatus status) {
        if (!isEnabled(this)) {
            // Service démarré pour le seul timelapse : pas de
            // notifications d'événements d'impression.
            return;
        }
        for (NotificationTransitions.Event event : events) {
            String title;
            String text;
            switch (event.type) {
                case COMPLETED:
                    title = I18n.t("Impression terminée");
                    text = joinNonEmpty(profile.name, baseName(event.filename));
                    break;
                case PAUSED:
                    title = I18n.t("Impression en pause");
                    text = joinNonEmpty(profile.name, baseName(event.filename));
                    break;
                case RESUMED:
                    title = I18n.t("Impression reprise");
                    text = joinNonEmpty(profile.name, baseName(event.filename));
                    break;
                case CANCELLED:
                    title = I18n.t("Impression annulée");
                    text = joinNonEmpty(profile.name, baseName(event.filename));
                    break;
                case ERROR:
                    title = I18n.t("Erreur d'impression");
                    text = joinNonEmpty(profile.name,
                            event.detail.isEmpty() ? baseName(event.filename) : event.detail);
                    break;
                case EXCEPTION:
                    title = I18n.t("Exception de l'imprimante");
                    text = joinNonEmpty(profile.name, event.detail);
                    break;
                case FILAMENT_MESSAGE:
                    title = "Filament : intervention requise";
                    text = joinNonEmpty(profile.name, event.detail);
                    break;
                case UNREACHABLE:
                    title = I18n.t("Imprimante injoignable");
                    text = joinNonEmpty(profile.name,
                            I18n.t("Même Wi-Fi ou Tailscale, imprimante allumée ?"));
                    break;
                case RECONNECTED:
                    title = I18n.t("Imprimante revenue");
                    text = status == null ? profile.name
                            : joinNonEmpty(profile.name, status.stateLabel());
                    break;
                default:
                    continue;
            }
            notifyEvent(event, title, text);
        }
    }

    private void notifyEvent(NotificationTransitions.Event event, String title, String text) {
        Notification notification = new Notification.Builder(this, CHANNEL_EVENTS)
                .setSmallIcon(R.drawable.ic_nav_home)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openAppPendingIntent(NOTIFICATION_ID_EVENT_BASE
                        + Math.abs(event.key().hashCode() % 1000)))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build();
        // Même événement répété = même id = remplacement, pas d'empilement.
        int id = NOTIFICATION_ID_EVENT_BASE + Math.abs(event.key().hashCode() % 1000);
        notifyQuietly(id, notification);
    }

    private void updateMonitorNotification(String title, String text) {
        String combined = title + "\n" + text;
        if (combined.equals(lastMonitorText)) {
            return;
        }
        lastMonitorText = combined;
        notifyQuietly(NOTIFICATION_ID_MONITOR, buildMonitorNotification(title, text));
    }

    /** Notification persistante discrète (canal basse importance). */
    private Notification buildMonitorNotification(String title, String text) {
        return new Notification.Builder(this, CHANNEL_MONITOR)
                .setSmallIcon(R.drawable.ic_nav_home)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openAppPendingIntent(NOTIFICATION_ID_MONITOR))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    private PendingIntent openAppPendingIntent(int requestCode) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra(EXTRA_FROM_NOTIFICATION, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void notifyQuietly(int id, Notification notification) {
        try {
            NotificationManager manager =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(id, notification);
            }
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS refusée : ne pas planter.
        } catch (Exception ignored) {
        }
    }

    private void startForegroundCompat(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID_MONITOR, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID_MONITOR, notification);
            }
        } catch (Exception e) {
            // Type non déclaré au manifeste, permission refusée… :
            // tenter la forme simple, sinon s'arrêter proprement.
            try {
                startForeground(NOTIFICATION_ID_MONITOR, notification);
            } catch (Exception ignored) {
                stopSelf();
            }
        }
    }

    static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel monitor = new NotificationChannel(
                CHANNEL_MONITOR, I18n.t("U1 Home — surveillance"),
                NotificationManager.IMPORTANCE_LOW);
        monitor.setDescription(
                I18n.t("État discret de l'impression surveillée, sans son."));
        monitor.setShowBadge(false);
        NotificationChannel events = new NotificationChannel(
                CHANNEL_EVENTS, I18n.t("U1 Home — événements"),
                NotificationManager.IMPORTANCE_DEFAULT);
        events.setDescription(
                I18n.t("Impression terminée, pause, erreur, filament, coupure…"));
        manager.createNotificationChannels(Arrays.asList(monitor, events));
    }

    // --------------------------------------------------------------- Divers

    private String httpGetText(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            currentConnection = connection;
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            connection.setRequestProperty("Accept", "application/json");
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
                if (total > 512 * 1024) {
                    throw new IllegalStateException(I18n.t("Réponse trop grande"));
                }
                output.write(buffer, 0, read);
            }
            input.close();
            return new String(output.toByteArray(), "UTF-8");
        } finally {
            if (currentConnection == connection) {
                currentConnection = null;
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    static String baseName(String filename) {
        if (filename == null) {
            return "";
        }
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        return slash >= 0 ? filename.substring(slash + 1) : filename;
    }

    private static String joinNonEmpty(String first, String second) {
        if (first == null || first.isEmpty()) {
            return second == null ? "" : second;
        }
        if (second == null || second.isEmpty()) {
            return first;
        }
        return first + " · " + second;
    }
}
