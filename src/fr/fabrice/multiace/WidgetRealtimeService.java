package fr.fabrice.multiace;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Temps réel du widget caméra (v7.3), demande Fabrice : « Je
 * voudrai quel suis vraiment en t'en reel ».
 *
 * Un widget Android ne peut pas afficher de vidéo WebRTC
 * continue. Au plus près : tant que l'écran est allumé, ce
 * service de premier plan discret renouvelle l'image caméra et
 * le suivi d'impression toutes les quelques secondes (4 s par
 * défaut, 3 s / 5 s / 1 min au choix) — on voit la tête bouger
 * d'image en image. Le vrai direct fluide reste au tap sur
 * l'image (caméra WebRTC plein écran).
 *
 * Bornes honnêtes :
 * - démarré seulement si un widget caméra est posé, le réglage
 *   « Temps réel écran allumé » activé (défaut) et l'écran allumé ;
 * - écran éteint : plus aucune requête temps réel, retour à
 *   l'alarme 1 minute de la v7.2, reprise immédiate au
 *   déverrouillage (receiver dynamique) ;
 * - notification de service minimale et visible, jamais cachée ;
 * - récupérations single-flight bornées (budget 9 s), backoff
 *   après échecs réseau, reprise automatique ;
 * - aucun wake lock : le téléphone peut dormir écran éteint.
 * Type dataSync : Android 15 le plafonne à ~6 h par 24 h,
 * onTimeout() arrête alors proprement (relance à l'ouverture
 * de l'app ou au prochain réveil du widget).
 */
public class WidgetRealtimeService extends Service {

    static final String CHANNEL = "widget_realtime";
    private static final int NOTIFICATION_ID = 1002;
    /** Écran éteint : simple vérification périodique, sans réseau. */
    private static final long SCREEN_OFF_CHECK_MS = 30_000L;

    private volatile boolean running;
    private volatile Thread worker;
    private BroadcastReceiver screenReceiver;

    // ---------------------------------------------------------- Démarrage

    /** Temps réel activé dans les réglages ? (défaut oui, v7.3) */
    static boolean isEnabled(Context context) {
        return WidgetRefreshScheduler.realtimeEnabled(context);
    }

    /** Écran allumé (interactif) ? */
    static boolean screenOn(Context context) {
        PowerManager manager =
                (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return manager == null || manager.isInteractive();
    }

    /** Le service a-t-il une raison de tourner ? */
    static boolean shouldRun(Context context) {
        return WidgetLogic.shouldRunRealtime(isEnabled(context),
                CameraWidgetProvider.widgetIds(context).length);
    }

    /**
     * Démarre le service si widget posé + réglage activé + écran
     * allumé. Idempotent : déjà démarré, réveille la boucle
     * (changement de cadence, retour écran allumé). Renvoie false
     * sans planter si Android refuse le démarrage depuis
     * l'arrière-plan ; l'alarme 1 minute prend alors le relais
     * jusqu'à la prochaine ouverture de l'app.
     */
    static boolean startIfNeeded(Context context) {
        if (!shouldRun(context) || !screenOn(context)) {
            return false;
        }
        try {
            Intent intent = new Intent(context, WidgetRealtimeService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static void stop(Context context) {
        try {
            context.stopService(new Intent(context, WidgetRealtimeService.class));
        } catch (Throwable ignored) {
        }
    }

    /** Après changement de réglage : démarrer, réveiller ou arrêter. */
    static void refresh(Context context) {
        if (!shouldRun(context)) {
            stop(context);
            // Retour propre à la cadence arrière-plan 1 minute.
            CameraWidgetProvider.scheduleNextAlarm(context,
                    WidgetRefreshScheduler.cadenceMs(context));
            return;
        }
        startIfNeeded(context);
    }

    // ------------------------------------------------------------ Cycle

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel(this);
        registerScreenReceiver();
        startForegroundCompat(buildNotification());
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
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Throwable ignored) {
            }
            screenReceiver = null;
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

    /** Plafond dataSync Android 15 atteint : arrêt propre. */
    @Override
    public void onTimeout(int startId, int fgsType) {
        stopSelf();
    }

    private void registerScreenReceiver() {
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? null : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    // Écran éteint : le temps réel s'arrête, l'alarme
                    // 1 minute de la v7.2 reprend la main.
                    CameraWidgetProvider.scheduleNextAlarm(
                            WidgetRealtimeService.this,
                            WidgetRefreshScheduler.cadenceMs(
                                    WidgetRealtimeService.this));
                }
                // Écran allumé / déverrouillage : reprise immédiate.
                wakeWorker();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            registerReceiver(screenReceiver, filter);
        } catch (Throwable ignored) {
            screenReceiver = null;
        }
    }

    // ------------------------------------------------------------- Boucle

    private synchronized void startWorkerIfNeeded() {
        if (worker != null && worker.isAlive()) {
            return;
        }
        running = true;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "widget-realtime");
        worker.start();
    }

    private void wakeWorker() {
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void loop() {
        int failures = 0;
        while (running) {
            if (!shouldRun(this)) {
                stopSelf();
                return;
            }
            if (!screenOn(this)) {
                // Écran éteint : aucune requête, aucun réveil forcé.
                failures = 0;
                sleepInterruptibly(SCREEN_OFF_CHECK_MS);
                continue;
            }
            long startedAt = System.currentTimeMillis();
            boolean success;
            try {
                success = CameraWidgetProvider.realtimeTick(this);
            } catch (Throwable e) {
                success = false;
            }
            failures = success ? 0 : failures + 1;
            long elapsed = System.currentTimeMillis() - startedAt;
            long delay = WidgetLogic.realtimeDelayMs(success, failures,
                    WidgetRefreshScheduler.realtimeCadenceMs(this), elapsed);
            if (!running) {
                return;
            }
            sleepInterruptibly(delay);
        }
    }

    private void sleepInterruptibly(long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            // Réveil demandé (écran, réglage) : la boucle revérifie.
        }
    }

    // ------------------------------------------------------- Notification

    private static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL,
                "Widget caméra temps réel",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Image du widget caméra renouvelée toutes "
                + "les quelques secondes quand l'écran est allumé.");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 7000, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String cadence = WidgetLogic.realtimeCadenceLabel(
                WidgetRefreshScheduler.realtimeCadenceMs(this));
        Notification.Builder builder = Build.VERSION.SDK_INT
                >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Widget caméra temps réel")
                .setContentText("Image renouvelée toutes les " + cadence
                        + " écran allumé · touchez pour ouvrir Snapmaker Home")
                .setContentIntent(pending)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    private void startForegroundCompat(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable ignored) {
            // Sans premier plan, Android arrêtera le service :
            // l'alarme 1 minute reste le repli, jamais de crash.
        }
    }
}
