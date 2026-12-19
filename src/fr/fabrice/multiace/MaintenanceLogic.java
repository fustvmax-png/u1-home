package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.List;

/**
 * Logique pure de l'entretien (v5.0), testable hors Android :
 * rappels (seuil en heures d'impression ou en jours), état dû,
 * bouton « Fait », journal, sérialisation texte pour les
 * SharedPreferences (par profil d'imprimante côté Android).
 *
 * Les compteurs (heures cumulées, nombre d'impressions) viennent de
 * l'historique Moonraker quand il est joignable ; l'Android met en
 * cache les dernières valeurs connues pour les rappels en jours et
 * les notifications hors ligne.
 */
final class MaintenanceLogic {

    enum ThresholdType { HOURS, DAYS }

    static final class Reminder {
        String id = "";
        String name = "";
        ThresholdType type = ThresholdType.HOURS;
        /** Seuil : heures d'impression ou jours selon le type. */
        double threshold = 50;
        /** Heures cumulées au dernier « Fait » (rappels HOURS). */
        double hoursAtLastDone = 0;
        /** Date du dernier « Fait », epoch ms (rappels DAYS). */
        long lastDoneAtMillis = 0;
        /** Notification déjà envoyée pour ce cycle (anti-spam). */
        boolean notified;

        Reminder copy() {
            Reminder copy = new Reminder();
            copy.id = id;
            copy.name = name;
            copy.type = type;
            copy.threshold = threshold;
            copy.hoursAtLastDone = hoursAtLastDone;
            copy.lastDoneAtMillis = lastDoneAtMillis;
            copy.notified = notified;
            return copy;
        }
    }

    static final class JournalEntry {
        String reminderName = "";
        long doneAtMillis;
        double totalHoursAtDone = -1;
    }

    /** État complet d'un profil : rappels, journal, compteurs en cache. */
    static final class State {
        final List<Reminder> reminders = new ArrayList<>();
        final List<JournalEntry> journal = new ArrayList<>();
        /** Derniers compteurs connus (historique Moonraker). */
        double cachedTotalHours = -1;
        int cachedPrintCount = -1;
        long countersUpdatedAtMillis = 0;
        // v7.13 : compensation des entrées d'historique supprimées
        // DEPUIS L'APP. Les compteurs sont la somme de l'historique
        // Moonraker : sans compensation, supprimer une entrée
        // ferait baisser heures/impressions (demande Fabrice).
        double deletedHistorySeconds = 0;
        int deletedHistoryCount = 0;
        double deletedHistoryFilamentMm = 0;
        final java.util.Set<String> deletedHistoryUids =
                new java.util.HashSet<>();
        // Ajustement manuel (suppressions hors app / avant 7.13).
        double manualAdjustHours = 0;
        int manualAdjustCount = 0;
        double manualAdjustFilamentMm = 0;
    }

    static final int MAX_JOURNAL_ENTRIES = 100;
    static final double MIN_THRESHOLD = 1;
    static final double MAX_THRESHOLD = 100000;

    private MaintenanceLogic() {
    }

    /**
     * Rappels par défaut, seuils raisonnables et modifiables :
     * nettoyage plateau 20 h, vérification buses 50 h,
     * graissage axes 100 h. Le compteur démarre au total connu au
     * premier affichage (initialisation côté Android) pour ne pas
     * déclarer tout dû dès l'installation sur une machine rodée.
     */
    static State defaultState(long nowMillis) {
        State state = new State();
        state.reminders.add(reminder("plateau", I18n.t("Nettoyage du plateau"),
                ThresholdType.HOURS, 20, nowMillis));
        state.reminders.add(reminder("buses", I18n.t("Vérification des buses"),
                ThresholdType.HOURS, 50, nowMillis));
        state.reminders.add(reminder("axes", I18n.t("Graissage des axes"),
                ThresholdType.HOURS, 100, nowMillis));
        return state;
    }

    static Reminder reminder(String id, String name, ThresholdType type,
                             double threshold, long nowMillis) {
        Reminder reminder = new Reminder();
        reminder.id = id == null ? "" : id;
        reminder.name = name == null ? "" : name.trim();
        reminder.type = type == null ? ThresholdType.HOURS : type;
        reminder.threshold = sanitizeThreshold(threshold);
        reminder.hoursAtLastDone = 0;
        reminder.lastDoneAtMillis = nowMillis;
        reminder.notified = false;
        return reminder;
    }

    static double sanitizeThreshold(double threshold) {
        if (Double.isNaN(threshold) || threshold < MIN_THRESHOLD) {
            return MIN_THRESHOLD;
        }
        return Math.min(threshold, MAX_THRESHOLD);
    }

    /**
     * Progression depuis le dernier « Fait », dans l'unité du seuil
     * (heures ou jours). -1 si le compteur nécessaire est inconnu
     * (heures jamais récupérées).
     */
    static double progressSinceDone(Reminder reminder, double totalHours,
                                    long nowMillis) {
        if (reminder.type == ThresholdType.DAYS) {
            if (reminder.lastDoneAtMillis <= 0) {
                return -1;
            }
            return Math.max(0, (nowMillis - reminder.lastDoneAtMillis)
                    / 86400000.0);
        }
        if (totalHours < 0 || Double.isNaN(totalHours)) {
            return -1;
        }
        return Math.max(0, totalHours - reminder.hoursAtLastDone);
    }

    /** Rappel dû ? Seuil atteint ou dépassé, compteur connu. */
    static boolean isDue(Reminder reminder, double totalHours, long nowMillis) {
        double progress = progressSinceDone(reminder, totalHours, nowMillis);
        return progress >= 0 && progress >= sanitizeThreshold(reminder.threshold);
    }

    /** Reste avant échéance (unité du seuil), 0 si dû, -1 si inconnu. */
    static double remaining(Reminder reminder, double totalHours, long nowMillis) {
        double progress = progressSinceDone(reminder, totalHours, nowMillis);
        if (progress < 0) {
            return -1;
        }
        return Math.max(0, sanitizeThreshold(reminder.threshold) - progress);
    }

    /**
     * « Fait » : remet le compteur du rappel à zéro (heures et date),
     * réarme la notification et journalise. Renvoie l'entrée créée.
     */
    static JournalEntry markDone(State state, Reminder reminder,
                                 double totalHours, long nowMillis) {
        if (totalHours >= 0 && !Double.isNaN(totalHours)) {
            reminder.hoursAtLastDone = totalHours;
        }
        reminder.lastDoneAtMillis = nowMillis;
        reminder.notified = false;
        JournalEntry entry = new JournalEntry();
        entry.reminderName = reminder.name;
        entry.doneAtMillis = nowMillis;
        entry.totalHoursAtDone = totalHours;
        state.journal.add(0, entry);
        while (state.journal.size() > MAX_JOURNAL_ENTRIES) {
            state.journal.remove(state.journal.size() - 1);
        }
        return entry;
    }

    /**
     * Rappels dus pas encore notifiés : à notifier une fois, puis
     * marquer notified (anti-spam). Le « Fait » réarme.
     */
    static List<Reminder> dueToNotify(State state, double totalHours,
                                      long nowMillis) {
        List<Reminder> due = new ArrayList<>();
        for (Reminder reminder : state.reminders) {
            if (!reminder.notified && isDue(reminder, totalHours, nowMillis)) {
                due.add(reminder);
            }
        }
        return due;
    }

    /**
     * Totaux depuis les durées d'historique (secondes) : heures
     * cumulées et nombre d'impressions comptées (durée > 0).
     * Renvoie {heures, nombre}.
     */
    static double[] totalsFromDurations(List<Double> durationSecondsList) {
        double totalSeconds = 0;
        int count = 0;
        if (durationSecondsList != null) {
            for (Double duration : durationSecondsList) {
                if (duration != null && duration > 0 && !Double.isNaN(duration)) {
                    totalSeconds += duration;
                    count++;
                }
            }
        }
        return new double[]{totalSeconds / 3600.0, count};
    }

    /**
     * Enregistre la contribution d'une entrée supprimée depuis
     * l'app (APRÈS DELETE confirmé seulement). Miroir exact de
     * totalsFromDurations : durée <= 0 = ni heures ni impression
     * comptées avant, donc rien ajouté, compteurs inchangés.
     * Idempotent par uid : un retry ne double jamais.
     * Renvoie true si l'entrée vient d'être comptabilisée.
     */
    static boolean recordDeletedHistory(State state, String uid,
                                        double durationSeconds,
                                        double filamentMm) {
        if (state == null || uid == null || uid.trim().isEmpty()) {
            return false;
        }
        String clean = uid.trim();
        if (state.deletedHistoryUids.contains(clean)) {
            return false;
        }
        state.deletedHistoryUids.add(clean);
        if (durationSeconds > 0 && !Double.isNaN(durationSeconds)) {
            state.deletedHistorySeconds += durationSeconds;
            state.deletedHistoryCount += 1;
        }
        if (filamentMm > 0 && !Double.isNaN(filamentMm)) {
            state.deletedHistoryFilamentMm += filamentMm;
        }
        return true;
    }

    /** Totaux affichés = historique actuel + supprimées + manuel. */
    static double[] applyCompensation(double[] rawTotals, State state) {
        double hours = rawTotals == null ? 0 : rawTotals[0];
        double count = rawTotals == null || rawTotals.length < 2
                ? 0 : rawTotals[1];
        if (state != null) {
            hours += state.deletedHistorySeconds / 3600.0
                    + Math.max(0, state.manualAdjustHours);
            count += state.deletedHistoryCount
                    + Math.max(0, state.manualAdjustCount);
        }
        return new double[]{hours, count};
    }

    /** Filament total compensé (mm), même principe. */
    static double compensatedFilamentMm(double rawFilamentMm, State state) {
        double total = Math.max(0, rawFilamentMm);
        if (state != null) {
            total += state.deletedHistoryFilamentMm
                    + Math.max(0, state.manualAdjustFilamentMm);
        }
        return total;
    }

    /** Mention discrète compteurs conservés, vide si rien à dire. */
    static String countersKeptLabel(State state) {
        if (state == null) {
            return "";
        }
        StringBuilder label = new StringBuilder();
        if (!state.deletedHistoryUids.isEmpty()) {
            label.append(I18n.t("Compteurs conservés : "))
                    .append(state.deletedHistoryUids.size())
                    .append(state.deletedHistoryUids.size() > 1
                            ? I18n.t(" impressions supprimées incluses")
                            : I18n.t(" impression supprimée incluse"));
        }
        if (state.manualAdjustHours > 0 || state.manualAdjustCount > 0) {
            if (label.length() > 0) {
                label.append(" · ");
            }
            label.append("ajustement manuel +")
                    .append(formatHours(state.manualAdjustHours))
                    .append(" / +").append(state.manualAdjustCount)
                    .append(I18n.t(" impression(s)"));
        }
        return label.toString();
    }

    /** « 123,4 h » / « 45 h » (virgule française, 1 décimale si utile). */
    static String formatHours(double hours) {
        if (hours < 0 || Double.isNaN(hours)) {
            return "—";
        }
        if (hours < 10) {
            return String.format(I18n.locale(), "%.1f h", hours);
        }
        return Math.round(hours) + " h";
    }

    static String thresholdLabel(Reminder reminder) {
        double threshold = sanitizeThreshold(reminder.threshold);
        String value = threshold == Math.floor(threshold)
                ? String.valueOf((long) threshold)
                : String.format(I18n.locale(), "%.1f", threshold);
        return reminder.type == ThresholdType.DAYS
                ? I18n.t("tous les ") + value + I18n.t(" jours")
                : I18n.t("toutes les ") + value + I18n.t(" h d'impression");
    }


    // ------------------------------------- Persistance stable (10.2)
    // Bug signalé : compteurs/rappels remis à zéro à chaque mise
    // à jour. L'ancien état vivait sous maintenance_<idProfil> :
    // profil recréé, adresse changée (locale <-> Tailscale) ou
    // état créé sous maintenance_default avant le profil, et
    // tout repartait de zéro. Le nouvel état vit sous une clé
    // canonique par imprimante (hôte), reliée par alias à l'id
    // de profil et aux autres hôtes de la même machine ; les
    // anciennes clés sont migrées/fusionnées, jamais écrasées
    // par un état par défaut.

    /** Clé canonique stable pour un hôte d'imprimante. */
    static String stableKeyForHost(String host) {
        String clean = host == null ? "" : host.trim()
                .toLowerCase(java.util.Locale.ROOT);
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        if (clean.isEmpty()) {
            return "maintenance_v2_default";
        }
        StringBuilder out = new StringBuilder("maintenance_v2_host_");
        for (int i = 0; i < clean.length(); i++) {
            out.append(String.format(java.util.Locale.ROOT,
                    "%02x", (int) clean.charAt(i)));
        }
        return out.toString();
    }

    /** Richesse d'un état : journal, suppressions, compteurs. */
    static long stateScore(State state) {
        if (state == null) {
            return -1;
        }
        long score = state.journal.size() * 100000L
                + state.deletedHistoryUids.size() * 1000L
                + state.deletedHistoryCount * 100L
                + state.manualAdjustCount * 100L
                + (long) (state.deletedHistorySeconds / 3600.0) * 10L
                + (long) state.manualAdjustHours * 10L;
        if (state.cachedTotalHours >= 0) {
            score += 500 + (long) state.cachedTotalHours;
        }
        for (Reminder reminder : state.reminders) {
            if (reminder.hoursAtLastDone > 0) {
                score += 50;
            }
            if (reminder.lastDoneAtMillis > 0) {
                score += 5;
            }
        }
        return score;
    }

    /** État par défaut frais : rien à conserver dedans. */
    static boolean isFreshDefault(State state) {
        return state != null && state.journal.isEmpty()
                && state.deletedHistoryUids.isEmpty()
                && state.deletedHistoryCount == 0
                && state.manualAdjustCount == 0
                && state.manualAdjustHours == 0
                && state.cachedTotalHours < 0;
    }

    /**
     * Fusionne deux états de la même imprimante sans rien
     * réinitialiser : rappels par id (dernier « Fait » le plus
     * récent / heures les plus hautes gagnent), journal uni,
     * compteurs et compensations au maximum, uids unis.
     */
    static State mergeStates(State a, State b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        State out = new State();
        java.util.Map<String, Reminder> byId =
                new java.util.LinkedHashMap<>();
        for (State state : new State[] {a, b}) {
            for (Reminder reminder : state.reminders) {
                String key = reminder.id.isEmpty()
                        ? reminder.name : reminder.id;
                Reminder existing = byId.get(key);
                // Un rappel par défaut frais (jamais fait, 0 h)
                // créé à la mise à jour a une date récente mais
                // ne doit jamais écraser un vrai dernier « Fait ».
                boolean reminderDone = reminder.hoursAtLastDone > 0;
                boolean existingDone = existing != null
                        && existing.hoursAtLastDone > 0;
                if (existing == null
                        || (reminderDone && !existingDone)
                        || (reminderDone == existingDone
                                && (reminder.lastDoneAtMillis
                                        > existing.lastDoneAtMillis
                                        || (reminder.lastDoneAtMillis
                                                == existing
                                                        .lastDoneAtMillis
                                                && reminder
                                                        .hoursAtLastDone
                                                        > existing
                                                                .hoursAtLastDone)))) {
                    byId.put(key, reminder.copy());
                }
            }
        }
        out.reminders.addAll(byId.values());
        java.util.Set<String> seenJournal = new java.util.HashSet<>();
        List<JournalEntry> journal = new ArrayList<>();
        for (State state : new State[] {a, b}) {
            for (JournalEntry entry : state.journal) {
                String key = entry.reminderName + "|"
                        + entry.doneAtMillis;
                if (seenJournal.add(key)) {
                    JournalEntry copy = new JournalEntry();
                    copy.reminderName = entry.reminderName;
                    copy.doneAtMillis = entry.doneAtMillis;
                    copy.totalHoursAtDone = entry.totalHoursAtDone;
                    journal.add(copy);
                }
            }
        }
        java.util.Collections.sort(journal,
                new java.util.Comparator<JournalEntry>() {
                    @Override public int compare(JournalEntry x,
                                                 JournalEntry y) {
                        return Long.compare(y.doneAtMillis,
                                x.doneAtMillis);
                    }
                });
        while (journal.size() > MAX_JOURNAL_ENTRIES) {
            journal.remove(journal.size() - 1);
        }
        out.journal.addAll(journal);
        State fresher = a.countersUpdatedAtMillis
                >= b.countersUpdatedAtMillis ? a : b;
        out.cachedTotalHours = Math.max(a.cachedTotalHours,
                b.cachedTotalHours);
        out.cachedPrintCount = Math.max(a.cachedPrintCount,
                b.cachedPrintCount);
        out.countersUpdatedAtMillis = Math.max(
                a.countersUpdatedAtMillis, b.countersUpdatedAtMillis);
        if (fresher.cachedTotalHours >= 0
                && fresher.cachedTotalHours >= out.cachedTotalHours) {
            out.cachedPrintCount = Math.max(out.cachedPrintCount,
                    fresher.cachedPrintCount);
        }
        out.deletedHistorySeconds = Math.max(a.deletedHistorySeconds,
                b.deletedHistorySeconds);
        out.deletedHistoryCount = Math.max(a.deletedHistoryCount,
                b.deletedHistoryCount);
        out.deletedHistoryFilamentMm = Math.max(
                a.deletedHistoryFilamentMm, b.deletedHistoryFilamentMm);
        out.deletedHistoryUids.addAll(a.deletedHistoryUids);
        out.deletedHistoryUids.addAll(b.deletedHistoryUids);
        out.manualAdjustHours = Math.max(a.manualAdjustHours,
                b.manualAdjustHours);
        out.manualAdjustCount = Math.max(a.manualAdjustCount,
                b.manualAdjustCount);
        out.manualAdjustFilamentMm = Math.max(
                a.manualAdjustFilamentMm, b.manualAdjustFilamentMm);
        return out;
    }

    /**
     * Garantit des rappels sans réinitialiser un état existant :
     * état vide/corrompu mais compteurs connus -> rappels par
     * défaut calés sur le total connu, pas remis à zéro.
     */
    static State ensureReminders(State state, long nowMillis) {
        if (state == null) {
            return defaultState(nowMillis);
        }
        if (!state.reminders.isEmpty()) {
            return state;
        }
        State defaults = defaultState(nowMillis);
        for (Reminder reminder : defaults.reminders) {
            if (state.cachedTotalHours >= 0) {
                reminder.hoursAtLastDone = state.cachedTotalHours;
            }
            state.reminders.add(reminder);
        }
        return state;
    }

    // ------------------------------------------------------ Sérialisation
    // Format texte ligne par ligne, champs séparés par |, texte
    // échappé (%25, %7C, %0A) : simple, stable, sans dépendance.
    //   C|heuresCache|nombreCache|majMillis
    //   D|secondesSupprimees|nombreSupprime|filamentMmSupprime
    //   M|heuresManuelles|nombreManuel|filamentMmManuel
    //   U|uidSupprime (une ligne par uid, anti-double-comptage)
    //   R|id|nom|HOURS|seuil|heuresDernier|dateDernier|notifie
    //   J|nom|date|heuresTotales

    static String serialize(State state) {
        StringBuilder out = new StringBuilder();
        out.append("C|").append(state.cachedTotalHours)
                .append('|').append(state.cachedPrintCount)
                .append('|').append(state.countersUpdatedAtMillis);
        out.append("\nD|").append(state.deletedHistorySeconds)
                .append('|').append(state.deletedHistoryCount)
                .append('|').append(state.deletedHistoryFilamentMm);
        out.append("\nM|").append(state.manualAdjustHours)
                .append('|').append(state.manualAdjustCount)
                .append('|').append(state.manualAdjustFilamentMm);
        for (String uid : state.deletedHistoryUids) {
            out.append("\nU|").append(escape(uid));
        }
        for (Reminder reminder : state.reminders) {
            out.append("\nR|").append(escape(reminder.id))
                    .append('|').append(escape(reminder.name))
                    .append('|').append(reminder.type.name())
                    .append('|').append(reminder.threshold)
                    .append('|').append(reminder.hoursAtLastDone)
                    .append('|').append(reminder.lastDoneAtMillis)
                    .append('|').append(reminder.notified ? "1" : "0");
        }
        for (JournalEntry entry : state.journal) {
            out.append("\nJ|").append(escape(entry.reminderName))
                    .append('|').append(entry.doneAtMillis)
                    .append('|').append(entry.totalHoursAtDone);
        }
        return out.toString();
    }

    /** Parse tolérant : lignes illisibles ignorées, jamais d'exception. */
    static State deserialize(String text) {
        State state = new State();
        if (text == null || text.trim().isEmpty()) {
            return state;
        }
        for (String line : text.split("\n")) {
            String[] fields = line.split("\\|", -1);
            try {
                if ("C".equals(fields[0]) && fields.length >= 4) {
                    state.cachedTotalHours = Double.parseDouble(fields[1]);
                    state.cachedPrintCount = Integer.parseInt(fields[2]);
                    state.countersUpdatedAtMillis = Long.parseLong(fields[3]);
                } else if ("D".equals(fields[0]) && fields.length >= 4) {
                    state.deletedHistorySeconds =
                            Math.max(0, Double.parseDouble(fields[1]));
                    state.deletedHistoryCount =
                            Math.max(0, Integer.parseInt(fields[2]));
                    state.deletedHistoryFilamentMm =
                            Math.max(0, Double.parseDouble(fields[3]));
                } else if ("M".equals(fields[0]) && fields.length >= 4) {
                    state.manualAdjustHours =
                            Math.max(0, Double.parseDouble(fields[1]));
                    state.manualAdjustCount =
                            Math.max(0, Integer.parseInt(fields[2]));
                    state.manualAdjustFilamentMm =
                            Math.max(0, Double.parseDouble(fields[3]));
                } else if ("U".equals(fields[0]) && fields.length >= 2) {
                    String uid = unescape(fields[1]).trim();
                    if (!uid.isEmpty()) {
                        state.deletedHistoryUids.add(uid);
                    }
                } else if ("R".equals(fields[0]) && fields.length >= 8) {
                    Reminder reminder = new Reminder();
                    reminder.id = unescape(fields[1]);
                    reminder.name = unescape(fields[2]);
                    reminder.type = "DAYS".equals(fields[3])
                            ? ThresholdType.DAYS : ThresholdType.HOURS;
                    reminder.threshold =
                            sanitizeThreshold(Double.parseDouble(fields[4]));
                    reminder.hoursAtLastDone = Double.parseDouble(fields[5]);
                    reminder.lastDoneAtMillis = Long.parseLong(fields[6]);
                    reminder.notified = "1".equals(fields[7]);
                    if (!reminder.name.isEmpty()) {
                        state.reminders.add(reminder);
                    }
                } else if ("J".equals(fields[0]) && fields.length >= 4) {
                    JournalEntry entry = new JournalEntry();
                    entry.reminderName = unescape(fields[1]);
                    entry.doneAtMillis = Long.parseLong(fields[2]);
                    entry.totalHoursAtDone = Double.parseDouble(fields[3]);
                    state.journal.add(entry);
                }
            } catch (Exception ignored) {
                // Ligne corrompue : on garde le reste.
            }
        }
        return state;
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("%", "%25").replace("|", "%7C")
                .replace("\n", "%0A").replace("\r", "%0D");
    }

    private static String unescape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("%0A", "\n").replace("%0D", "\r")
                .replace("%7C", "|").replace("%25", "%");
    }
}
