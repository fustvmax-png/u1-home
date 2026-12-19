package fr.fabrice.multiace;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

/**
 * Planification de l'actualisation automatique des widgets (v7.2).
 *
 * Cause du bug 7.1 : une alarme RÉPÉTÉE inexacte de 5 minutes.
 * Android regroupe/étire les alarmes inexactes répétées, MIUI
 * encore plus, et chaque ouverture de l'app reprogrammait la
 * répétition en repoussant la première échéance de 5 minutes :
 * le widget ne suivait pas, Fabrice devait toucher ↻.
 *
 * Ici : une alarme UNIQUE à la fois, reprogrammée après chaque
 * récupération (succès ou échec), à la cadence choisie (60 s par
 * défaut). Exacte si Android l'autorise, sinon allowWhileIdle
 * (réveil même en veille légère). Aucune permission n'est exigée
 * pour le fonctionnement normal ; l'autorisation « Alarmes et
 * rappels » (Android 12+) ne fait que rendre l'échéance exacte,
 * proposée en une touche depuis les Réglages.
 */
final class WidgetRefreshScheduler {

    static final String PREF_CADENCE = "widget_auto_cadence_ms";
    static final String PREF_REALTIME_ENABLED = "widget_realtime_enabled";
    static final String PREF_REALTIME_CADENCE = "widget_realtime_cadence_ms";

    private WidgetRefreshScheduler() {
    }

    static long cadenceMs(Context context) {
        long stored = prefs(context).getLong(PREF_CADENCE, WidgetLogic.CADENCE_FAST_MS);
        return WidgetLogic.normalizeCadence(stored);
    }

    static void setCadenceMs(Context context, long cadenceMs) {
        prefs(context).edit()
                .putLong(PREF_CADENCE, WidgetLogic.normalizeCadence(cadenceMs))
                .apply();
    }

    /** Temps réel écran allumé activé ? Défaut oui (v7.3). */
    static boolean realtimeEnabled(Context context) {
        return prefs(context).getBoolean(PREF_REALTIME_ENABLED, true);
    }

    static void setRealtimeEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(PREF_REALTIME_ENABLED, enabled).apply();
    }

    static long realtimeCadenceMs(Context context) {
        long stored = prefs(context).getLong(PREF_REALTIME_CADENCE,
                WidgetLogic.REALTIME_DEFAULT_MS);
        return WidgetLogic.normalizeRealtimeCadence(stored);
    }

    static void setRealtimeCadenceMs(Context context, long cadenceMs) {
        prefs(context).edit()
                .putLong(PREF_REALTIME_CADENCE,
                        WidgetLogic.normalizeRealtimeCadence(cadenceMs))
                .apply();
    }

    /** Android autorise-t-il les alarmes exactes pour cette app ? */
    static boolean canScheduleExact(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        AlarmManager manager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        try {
            return manager != null && manager.canScheduleExactAlarms();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Programme l'unique prochaine échéance dans delayMs et mémorise
     * son instant (horloge elapsed) pour ne pas la repousser sans
     * raison lors des déclencheurs d'opportunité.
     */
    static void scheduleNext(Context context, PendingIntent pendingIntent,
                             String prefNextAt, long delayMs) {
        AlarmManager manager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        long triggerAt = SystemClock.elapsedRealtime() + Math.max(1_000L, delayMs);
        prefs(context).edit().putLong(prefNextAt, triggerAt).apply();
        try {
            if (WidgetLogic.alarmMode(Build.VERSION.SDK_INT,
                    canScheduleExact(context)) == WidgetLogic.ALARM_EXACT) {
                manager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent);
            } else {
                manager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent);
            }
        } catch (SecurityException e) {
            // Autorisation exacte retirée entre-temps : repli propre.
            try {
                manager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
            // Le prochain déclencheur d'opportunité reprogrammera.
        }
    }

    /**
     * Garantit une échéance proche sans repousser une alarme déjà
     * programmée dans la fenêtre normale (anti-repoussage v7.1).
     * desiredDelayMs = délai souhaité si rien n'est programmé.
     */
    static void ensureScheduled(Context context, PendingIntent pendingIntent,
                                String prefNextAt, long desiredDelayMs) {
        long now = SystemClock.elapsedRealtime();
        long nextAt = prefs(context).getLong(prefNextAt, 0L);
        long cadence = cadenceMs(context);
        if (nextAt > now && nextAt - now <= cadence + 60_000L) {
            return; // Échéance déjà en place : ne pas la repousser.
        }
        scheduleNext(context, pendingIntent, prefNextAt, desiredDelayMs);
    }

    static void cancel(Context context, PendingIntent pendingIntent, String prefNextAt) {
        AlarmManager manager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager != null) {
            try {
                manager.cancel(pendingIntent);
            } catch (Throwable ignored) {
            }
        }
        prefs(context).edit().remove(prefNextAt).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
    }
}
