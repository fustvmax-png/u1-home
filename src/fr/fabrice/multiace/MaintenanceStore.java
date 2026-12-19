package fr.fabrice.multiace;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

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

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Clé canonique stable de l'imprimante : alias par id de
     * profil d'abord, puis par hôte, sinon clé d'hôte. Les alias
     * sont persistés (commit) pour qu'un profil recréé ou une
     * adresse changée (locale <-> Tailscale) retrouve le même
     * état après une mise à jour, sans remise à zéro.
     */
    private static String canonicalKey(Context context,
                                       PrinterProfiles.Profile profile) {
        SharedPreferences prefs = prefs(context);
        String profileId = profile == null ? null : profile.id;
        String host = profile == null ? ""
                : AddressParser.hostOf(profile.url);
        String byProfile = profileId == null || profileId.isEmpty()
                ? null : prefs.getString(
                        "maintenance_alias_profile_" + profileId, null);
        String byHost = host.isEmpty() ? null : prefs.getString(
                "maintenance_alias_host_"
                        + MaintenanceLogic.stableKeyForHost(host), null);
        String canonical = byProfile != null ? byProfile
                : byHost != null ? byHost
                : MaintenanceLogic.stableKeyForHost(host);
        SharedPreferences.Editor editor = prefs.edit();
        boolean dirty = false;
        if (profileId != null && !profileId.isEmpty()
                && !canonical.equals(byProfile)) {
            editor.putString(
                    "maintenance_alias_profile_" + profileId, canonical);
            dirty = true;
        }
        if (!host.isEmpty() && !canonical.equals(byHost)) {
            editor.putString("maintenance_alias_host_"
                    + MaintenanceLogic.stableKeyForHost(host), canonical);
            dirty = true;
        }
        if (dirty) {
            editor.commit();
        }
        return canonical;
    }

    private static PrinterProfiles.Profile profileById(
            Context context, String profileId) {
        if (profileId != null) {
            for (PrinterProfiles.Profile profile
                    : PrinterProfiles.load(context)) {
                if (profileId.equals(profile.id)) {
                    return profile;
                }
            }
        }
        return PrinterProfiles.active(context);
    }

    /**
     * État de l'imprimante, migré depuis les anciennes clés
     * (maintenance_<idProfil>, maintenance_default, orphelines
     * si un seul profil) et fusionné sans rien réinitialiser.
     * Un état par défaut frais ne remplace jamais un état riche
     * retrouvé sous une ancienne clé.
     */
    static synchronized MaintenanceLogic.State load(
            Context context, PrinterProfiles.Profile profile) {
        SharedPreferences prefs = prefs(context);
        String canonical = canonicalKey(context, profile);
        String canonicalText = prefs.getString(canonical, null);
        MaintenanceLogic.State state = canonicalText == null
                ? null : MaintenanceLogic.deserialize(canonicalText);

        List<String> legacyKeys = new ArrayList<>();
        if (profile != null && profile.id != null
                && !profile.id.isEmpty()) {
            legacyKeys.add(prefKey(profile.id));
        }
        legacyKeys.add(prefKey(null));
        // Clés orphelines d'anciens profils : adoptées seulement
        // s'il n'y a qu'un profil, pour ne pas voler l'état
        // d'une autre imprimante encore configurée.
        if (PrinterProfiles.load(context).size() <= 1) {
            java.util.Set<String> currentIds = new java.util.HashSet<>();
            for (PrinterProfiles.Profile current
                    : PrinterProfiles.load(context)) {
                currentIds.add(prefKey(current.id));
            }
            for (String key : prefs.getAll().keySet()) {
                if (key.startsWith(PREF_PREFIX)
                        && !key.startsWith("maintenance_v2_")
                        && !key.startsWith("maintenance_alias_")
                        && !currentIds.contains(key)
                        && !legacyKeys.contains(key)) {
                    legacyKeys.add(key);
                }
            }
        }
        boolean migrated = false;
        for (String legacyKey : legacyKeys) {
            if (legacyKey.equals(canonical)) {
                continue;
            }
            String text = prefs.getString(legacyKey, null);
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            MaintenanceLogic.State legacy =
                    MaintenanceLogic.deserialize(text);
            if (state == null
                    || MaintenanceLogic.isFreshDefault(state)) {
                if (state == null
                        || MaintenanceLogic.stateScore(legacy)
                                > MaintenanceLogic.stateScore(state)) {
                    state = legacy;
                    migrated = true;
                }
            } else if (!MaintenanceLogic.isFreshDefault(legacy)) {
                MaintenanceLogic.State merged =
                        MaintenanceLogic.mergeStates(state, legacy);
                if (MaintenanceLogic.stateScore(merged)
                        > MaintenanceLogic.stateScore(state)) {
                    state = merged;
                    migrated = true;
                }
            }
        }
        if (state == null) {
            state = MaintenanceLogic.defaultState(
                    System.currentTimeMillis());
            migrated = true;
        }
        state = MaintenanceLogic.ensureReminders(
                state, System.currentTimeMillis());
        if (migrated || canonicalText == null) {
            writeState(context, profile, canonical, state);
        }
        return state;
    }

    /** Compatibilité : retrouve le profil par id, sinon l'actif. */
    static synchronized MaintenanceLogic.State load(Context context,
                                                    String profileId) {
        return load(context, profileById(context, profileId));
    }

    private static void writeState(Context context,
                                   PrinterProfiles.Profile profile,
                                   String canonical,
                                   MaintenanceLogic.State state) {
        // Commit synchrone : un « Fait » ou un ajustement ne doit
        // pas se perdre si l'app est mise à jour juste après.
        // Miroir sous l'ancienne clé du profil pour un retour à
        // une version précédente.
        SharedPreferences.Editor editor = prefs(context).edit()
                .putString(canonical,
                        MaintenanceLogic.serialize(state));
        if (profile != null && profile.id != null
                && !profile.id.isEmpty()) {
            editor.putString(prefKey(profile.id),
                    MaintenanceLogic.serialize(state));
        }
        editor.commit();
    }

    static synchronized void save(Context context,
                                  PrinterProfiles.Profile profile,
                                  MaintenanceLogic.State state) {
        writeState(context, profile,
                canonicalKey(context, profile), state);
    }

    static synchronized void save(Context context, String profileId,
                                  MaintenanceLogic.State state) {
        save(context, profileById(context, profileId), state);
    }

    /** Écriture synchrone (suppression d'historique : atomique). */
    static synchronized void saveCommit(
            Context context, PrinterProfiles.Profile profile,
            MaintenanceLogic.State state) {
        save(context, profile, state);
    }

    static synchronized void saveCommit(Context context,
                                        String profileId,
                                        MaintenanceLogic.State state) {
        save(context, profileById(context, profileId), state);
    }

    /**
     * Après DELETE historique confirmé : conserve la contribution
     * de l'entrée dans l'accumulateur du profil, pour que les
     * compteurs affichés ne bougent pas. Idempotent par uid.
     * À n'appeler QUE si le DELETE a réussi.
     */
    static synchronized boolean recordDeletedHistory(
            Context context, PrinterProfiles.Profile profile,
            HistoryParser.Job job) {
        if (job == null) {
            return false;
        }
        MaintenanceLogic.State state = load(context, profile);
        boolean added = MaintenanceLogic.recordDeletedHistory(state,
                job.jobId, job.durationSeconds(), job.filamentUsedMm);
        if (added) {
            saveCommit(context, profile, state);
        }
        return added;
    }

    static synchronized boolean recordDeletedHistory(
            Context context, String profileId, HistoryParser.Job job) {
        return recordDeletedHistory(
                context, profileById(context, profileId), job);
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
                MaintenanceLogic.State state = load(context, profile);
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
                save(context, profile, state);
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
                MaintenanceLogic.State state = load(context, profile);
                due = MaintenanceLogic.dueToNotify(state,
                        state.cachedTotalHours, System.currentTimeMillis());
                if (due.isEmpty()) {
                    return;
                }
                for (MaintenanceLogic.Reminder reminder : due) {
                    reminder.notified = true;
                }
                save(context, profile, state);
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
            text.append(I18n.t("\nPlus → Entretien, bouton « Fait » quand c'est fait."));
            Notification notification = new Notification.Builder(
                    context, PrintMonitorService.CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_nav_home)
                    .setContentTitle(due.size() == 1
                            ? I18n.t("Entretien à faire") : I18n.t("Entretiens à faire"))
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
            connection.setRequestProperty("User-Agent", "U1Home-Android/5.0");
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
