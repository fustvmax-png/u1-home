package fr.fabrice.multiace;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Entretien (v5.0), côté Android : état par profil d'imprimante
 * dans les SharedPreferences, compteurs depuis l'historique
 * Moonraker (GET /server/history/list, jusqu'à 500 impressions)
 * PLUS la compensation locale des entrées supprimées depuis
 * l'app (v7.13) : supprimer une entrée ne fait bouger aucun
 * compteur affiché,
 * notification unique quand un rappel devient dû.
 *
 * Première ouverture sur une machine déjà rodée : les compteurs
 * de départ des rappels en heures sont calés sur le total connu,
 * pour ne pas déclarer tout dû dès l'installation.
 */
final class MaintenanceStore {

    private static final String PREF_PREFIX = "maintenance_";
    private static final int HISTORY_LIMIT = 500;
    private static final int NOTIFICATION_ID_BASE = 5000;

    private MaintenanceStore() {
    }

    private static String prefKey(String profileId) {
        return PREF_PREFIX + (profileId == null ? "default" : profileId);
    }

    /** État du profil, créé avec les rappels par défaut si absent. */
    static synchronized MaintenanceLogic.State load(Context context,
                                                    String profileId) {
        String text = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(prefKey(profileId), null);
        if (text == null) {
            MaintenanceLogic.State state =
                    MaintenanceLogic.defaultState(System.currentTimeMillis());
            save(context, profileId, state);
            return state;
        }
        return MaintenanceLogic.deserialize(text);
    }

    static synchronized void save(Context context, String profileId,
                                  MaintenanceLogic.State state) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putString(prefKey(profileId),
                        MaintenanceLogic.serialize(state)).apply();
    }

    /** Écriture synchrone (suppression d'historique : atomique). */
    static synchronized void saveCommit(Context context, String profileId,
                                        MaintenanceLogic.State state) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putString(prefKey(profileId),
                        MaintenanceLogic.serialize(state)).commit();
    }

    /**
     * Après DELETE historique confirmé : conserve la contribution
     * de l'entrée dans l'accumulateur du profil, pour que les
     * compteurs affichés ne bougent pas. Idempotent par uid.
     * À n'appeler QUE si le DELETE a réussi.
     */
    static synchronized boolean recordDeletedHistory(
            Context context, String profileId, HistoryParser.Job job) {
        if (job == null) {
            return false;
        }
        MaintenanceLogic.State state = load(context, profileId);
        boolean added = MaintenanceLogic.recordDeletedHistory(state,
                job.jobId, job.durationSeconds(), job.filamentUsedMm);
        if (added) {
            saveCommit(context, profileId, state);
        }
        return added;
    }

    /**
     * Récupère les compteurs depuis l'historique Moonraker et met
     * l'état à jour (thread de fond). Renvoie true si l'historique
     * a répondu. Au premier compteur connu, cale les rappels en
     * heures jamais faits sur le total actuel.
     */
    static boolean refreshCounters(Context context,
                                   PrinterProfiles.Profile profile) {
        if (profile == null) {
            return false;
        }
        try {
            String url = ServerConfig.originOf(profile.url)
                    + "/server/history/list?limit=" + HISTORY_LIMIT
                    + "&order=desc";
            String json = httpGet(url);
            List<HistoryParser.Job> jobs = HistoryParser.parse(json);
            synchronized (MaintenanceStore.class) {
                MaintenanceLogic.State state = load(context, profile.id);
                // Entrées déjà supprimées depuis l'app encore
                // listées (course refresh/suppression) : exclues de
                // la somme brute, elles sont dans la compensation.
                List<Double> durations = new ArrayList<>();
                for (HistoryParser.Job job : jobs) {
                    if (job.jobId != null && state.deletedHistoryUids
                            .contains(job.jobId.trim())) {
                        continue;
                    }
                    durations.add(job.durationSeconds());
                }
                double[] totals = MaintenanceLogic.applyCompensation(
                        MaintenanceLogic.totalsFromDurations(durations),
                        state);
                boolean firstKnown = state.cachedTotalHours < 0;
                state.cachedTotalHours = totals[0];
                state.cachedPrintCount = (int) totals[1];
                state.countersUpdatedAtMillis = System.currentTimeMillis();
                if (firstKnown) {
                    for (MaintenanceLogic.Reminder reminder : state.reminders) {
                        if (reminder.type == MaintenanceLogic.ThresholdType.HOURS
                                && reminder.hoursAtLastDone == 0) {
                            reminder.hoursAtLastDone = totals[0];
                        }
                    }
                }
                save(context, profile.id, state);
            }
            checkDueNotifications(context);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Notifie (une fois par cycle) les rappels dus du profil actif,
     * d'après les compteurs en cache et les dates. Appelé à
     * l'ouverture, au réveil firmware et après rafraîchissement
     * des compteurs. Sans spam : le drapeau notified est mémorisé.
     */
    static void checkDueNotifications(Context context) {
        try {
            PrinterProfiles.Profile profile = PrinterProfiles.active(context);
            if (profile == null) {
                return;
            }
            List<MaintenanceLogic.Reminder> due;
            synchronized (MaintenanceStore.class) {
                MaintenanceLogic.State state = load(context, profile.id);
                due = MaintenanceLogic.dueToNotify(state,
                        state.cachedTotalHours, System.currentTimeMillis());
                if (due.isEmpty()) {
                    return;
                }
                for (MaintenanceLogic.Reminder reminder : due) {
                    reminder.notified = true;
                }
                save(context, profile.id, state);
            }
            PrintMonitorService.ensureChannels(context);
            Intent intent = new Intent(context, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(context,
                    NOTIFICATION_ID_BASE, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            StringBuilder text = new StringBuilder(profile.name);
            for (MaintenanceLogic.Reminder reminder : due) {
                text.append("\n• ").append(reminder.name)
                        .append(" (").append(
                                MaintenanceLogic.thresholdLabel(reminder))
                        .append(")");
            }
            text.append("\nPlus → Entretien, bouton « Fait » quand c'est fait.");
            Notification notification = new Notification.Builder(
                    context, PrintMonitorService.CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_nav_home)
                    .setContentTitle(due.size() == 1
                            ? "Entretien à faire" : "Entretiens à faire")
                    .setContentText(text.toString())
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(text.toString()))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            NotificationManager manager = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID_BASE, notification);
            }
        } catch (Exception ignored) {
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent", "SnapmakerHome-Android/5.0");
            connection.setRequestProperty("Accept", "application/json");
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
                if (total > 4 * 1024 * 1024) {
                    throw new IllegalStateException("Réponse trop grande");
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
