package fr.fabrice.multiace;

import java.util.Arrays;
import java.util.List;

/** Tests hors ligne de la logique d'entretien (v5.0). */
public final class MaintenanceLogicTest {

    private static int checks = 0;
    private static int failures = 0;
    private static final long DAY = 86400000L;

    public static void main(String[] args) {
        defaults();
        hoursThreshold();
        daysThreshold();
        markDoneAndJournal();
        notifyOnce();
        totals();
        serialization();
        deletedHistoryCompensation();
        stablePersistence();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void defaults() {
        MaintenanceLogic.State state = MaintenanceLogic.defaultState(1000);
        check("3 rappels par défaut", state.reminders.size() == 3);
        check("plateau 20 h", state.reminders.get(0).threshold == 20);
        check("buses 50 h", state.reminders.get(1).threshold == 50);
        check("axes 100 h", state.reminders.get(2).threshold == 100);
        check("journal vide", state.journal.isEmpty());
        check("compteurs inconnus", state.cachedTotalHours < 0);
    }

    private static void hoursThreshold() {
        MaintenanceLogic.Reminder reminder = MaintenanceLogic.reminder(
                "x", "Test", MaintenanceLogic.ThresholdType.HOURS, 20, 0);
        reminder.hoursAtLastDone = 100;
        check("pas dû à 115 h", !MaintenanceLogic.isDue(reminder, 115, 0));
        check("dû à 120 h", MaintenanceLogic.isDue(reminder, 120, 0));
        check("dû au-delà", MaintenanceLogic.isDue(reminder, 250, 0));
        check("reste 5 h", MaintenanceLogic.remaining(reminder, 115, 0) == 5);
        check("reste 0 si dû", MaintenanceLogic.remaining(reminder, 130, 0) == 0);
        check("compteur inconnu : pas dû",
                !MaintenanceLogic.isDue(reminder, -1, 0));
        check("compteur inconnu : reste -1",
                MaintenanceLogic.remaining(reminder, -1, 0) == -1);
        check("seuil borné bas",
                MaintenanceLogic.sanitizeThreshold(0) == 1);
        check("seuil NaN borné",
                MaintenanceLogic.sanitizeThreshold(Double.NaN) == 1);
    }

    private static void daysThreshold() {
        long start = 1_000_000_000_000L;
        MaintenanceLogic.Reminder reminder = MaintenanceLogic.reminder(
                "y", "Mensuel", MaintenanceLogic.ThresholdType.DAYS, 30, start);
        check("pas dû à 29 jours",
                !MaintenanceLogic.isDue(reminder, -1, start + 29 * DAY));
        check("dû à 30 jours",
                MaintenanceLogic.isDue(reminder, -1, start + 30 * DAY));
        check("reste ~1 jour",
                Math.abs(MaintenanceLogic.remaining(
                        reminder, -1, start + 29 * DAY) - 1) < 0.01);
        check("libellé jours",
                MaintenanceLogic.thresholdLabel(reminder).contains("30 jours"));
        check("libellé heures", MaintenanceLogic.thresholdLabel(
                MaintenanceLogic.reminder("z", "H",
                        MaintenanceLogic.ThresholdType.HOURS, 20, 0))
                .contains("20 h"));
    }

    private static void markDoneAndJournal() {
        MaintenanceLogic.State state = MaintenanceLogic.defaultState(0);
        MaintenanceLogic.Reminder plateau = state.reminders.get(0);
        plateau.hoursAtLastDone = 0;
        check("dû avant Fait", MaintenanceLogic.isDue(plateau, 25, 5000));
        MaintenanceLogic.JournalEntry entry =
                MaintenanceLogic.markDone(state, plateau, 25, 5000);
        check("plus dû après Fait", !MaintenanceLogic.isDue(plateau, 25, 6000));
        check("compteur remis au total", plateau.hoursAtLastDone == 25);
        check("journal 1 entrée", state.journal.size() == 1);
        check("entrée nom/date/heures",
                entry.reminderName.contains("plateau")
                        && entry.doneAtMillis == 5000
                        && entry.totalHoursAtDone == 25);
        check("dû à nouveau après 20 h de plus",
                MaintenanceLogic.isDue(plateau, 45, 7000));
    }

    private static void notifyOnce() {
        MaintenanceLogic.State state = MaintenanceLogic.defaultState(0);
        List<MaintenanceLogic.Reminder> due =
                MaintenanceLogic.dueToNotify(state, 200, 1000);
        check("3 dus à 200 h", due.size() == 3);
        for (MaintenanceLogic.Reminder reminder : due) {
            reminder.notified = true;
        }
        check("plus rien à notifier (anti-spam)",
                MaintenanceLogic.dueToNotify(state, 200, 2000).isEmpty());
        MaintenanceLogic.markDone(state, state.reminders.get(0), 200, 3000);
        check("Fait réarme mais pas dû tout de suite",
                MaintenanceLogic.dueToNotify(state, 200, 4000).isEmpty());
        check("réarmé et dû plus tard",
                MaintenanceLogic.dueToNotify(state, 225, 5000).size() == 1);
    }

    private static void totals() {
        double[] totals = MaintenanceLogic.totalsFromDurations(
                Arrays.asList(3600.0, 7200.0, -1.0, 0.0, 1800.0));
        check("heures cumulées", totals[0] == 3.5);
        check("nombre compté", totals[1] == 3);
        check("liste vide", MaintenanceLogic.totalsFromDurations(
                Arrays.<Double>asList())[0] == 0);
        check("format heures", MaintenanceLogic.formatHours(123.4).equals("123 h"));
        check("format petites heures",
                MaintenanceLogic.formatHours(3.5).contains("3,5"));
        check("format inconnu", MaintenanceLogic.formatHours(-1).equals("—"));
    }

    private static void serialization() {
        MaintenanceLogic.State state = MaintenanceLogic.defaultState(12345);
        state.cachedTotalHours = 321.5;
        state.cachedPrintCount = 87;
        state.countersUpdatedAtMillis = 999;
        state.reminders.add(MaintenanceLogic.reminder("perso",
                "Filtre | carbone % test", MaintenanceLogic.ThresholdType.DAYS,
                90, 12345));
        MaintenanceLogic.markDone(state, state.reminders.get(0), 321.5, 54321);
        String text = MaintenanceLogic.serialize(state);
        MaintenanceLogic.State back = MaintenanceLogic.deserialize(text);
        check("rappels relus", back.reminders.size() == 4);
        check("nom avec caractères spéciaux",
                "Filtre | carbone % test".equals(back.reminders.get(3).name));
        check("type jours relu",
                back.reminders.get(3).type == MaintenanceLogic.ThresholdType.DAYS);
        check("compteurs relus", back.cachedTotalHours == 321.5
                && back.cachedPrintCount == 87
                && back.countersUpdatedAtMillis == 999);
        check("journal relu", back.journal.size() == 1
                && back.journal.get(0).doneAtMillis == 54321);
        check("heures dernier Fait relues",
                back.reminders.get(0).hoursAtLastDone == 321.5);
        check("texte vide -> état vide",
                MaintenanceLogic.deserialize("").reminders.isEmpty());
        check("ligne corrompue ignorée",
                MaintenanceLogic.deserialize("nimporte\nR|a|Nom|HOURS|10|0|0|0")
                        .reminders.size() == 1);
    }

    /** v7.13 : supprimer une entrée ne fait bouger aucun compteur. */
    private static void deletedHistoryCompensation() {
        // Historique avant : entrée 2 h 29 / 36,6 m + autre 1 h.
        double deletedSeconds = 2 * 3600 + 29 * 60;
        MaintenanceLogic.State state = MaintenanceLogic.defaultState(0);
        double[] before = MaintenanceLogic.applyCompensation(
                MaintenanceLogic.totalsFromDurations(
                        Arrays.asList(deletedSeconds, 3600.0)), state);
        double filamentBefore = MaintenanceLogic.compensatedFilamentMm(
                36600 + 10000, state);
        // DELETE confirmé -> contribution conservée.
        check("suppression comptabilisée",
                MaintenanceLogic.recordDeletedHistory(
                        state, "000041", deletedSeconds, 36600));
        // Après : historique Moonraker sans l'entrée + compensation.
        double[] after = MaintenanceLogic.applyCompensation(
                MaintenanceLogic.totalsFromDurations(
                        Arrays.asList(3600.0)), state);
        check("heures inchangées après suppression",
                Math.abs(before[0] - after[0]) < 1e-9);
        check("nombre inchangé après suppression", before[1] == after[1]);
        check("filament inchangé après suppression",
                Math.abs(filamentBefore - MaintenanceLogic
                        .compensatedFilamentMm(10000, state)) < 1e-9);
        // Retry / double suppression même uid : jamais double.
        check("double suppression refusée",
                !MaintenanceLogic.recordDeletedHistory(
                        state, "000041", deletedSeconds, 36600));
        double[] afterRetry = MaintenanceLogic.applyCompensation(
                MaintenanceLogic.totalsFromDurations(
                        Arrays.asList(3600.0)), state);
        check("pas de double comptage", afterRetry[0] == after[0]
                && afterRetry[1] == after[1]);
        // Échec DELETE = record jamais appelé (côté vue) ; uid vide
        // ou durée nulle : rien ne bouge non plus.
        check("uid vide refusé", !MaintenanceLogic.recordDeletedHistory(
                state, "", 3600, 1000));
        MaintenanceLogic.State zero = MaintenanceLogic.defaultState(0);
        MaintenanceLogic.recordDeletedHistory(zero, "x", -1, -1);
        check("durée inconnue : compteurs inchangés",
                MaintenanceLogic.applyCompensation(
                        new double[]{5, 3}, zero)[0] == 5
                        && MaintenanceLogic.applyCompensation(
                                new double[]{5, 3}, zero)[1] == 3);
        // Entretien : progression identique avant/après.
        MaintenanceLogic.Reminder reminder = state.reminders.get(0);
        reminder.hoursAtLastDone = 0;
        check("entretien inchangé",
                MaintenanceLogic.progressSinceDone(reminder, before[0], 0)
                        == MaintenanceLogic.progressSinceDone(
                                reminder, after[0], 0));
        // Profils séparés : autre état non affecté.
        MaintenanceLogic.State other = MaintenanceLogic.defaultState(0);
        check("autre profil intact",
                MaintenanceLogic.applyCompensation(
                        new double[]{1, 1}, other)[0] == 1);
        // Ajustement manuel + sérialisation/migration.
        state.manualAdjustHours = 12.5;
        state.manualAdjustCount = 5;
        check("manuel ajouté", Math.abs(MaintenanceLogic
                .applyCompensation(new double[]{0, 0}, state)[0]
                - (deletedSeconds / 3600.0 + 12.5)) < 1e-9);
        check("libellé compteurs conservés",
                MaintenanceLogic.countersKeptLabel(state)
                        .contains("1 impression supprimée incluse"));
        MaintenanceLogic.State back = MaintenanceLogic.deserialize(
                MaintenanceLogic.serialize(state));
        check("compensation relue", back.deletedHistoryCount == 1
                && back.deletedHistorySeconds == deletedSeconds
                && back.deletedHistoryFilamentMm == 36600
                && back.deletedHistoryUids.contains("000041")
                && back.manualAdjustHours == 12.5
                && back.manualAdjustCount == 5);
        check("uid relu anti-double", !MaintenanceLogic
                .recordDeletedHistory(back, "000041", deletedSeconds, 36600));
        // Migration ancien format (sans D/M/U) : zéro propre.
        MaintenanceLogic.State old = MaintenanceLogic.deserialize(
                "C|10.0|4|999\nR|a|Nom|HOURS|20|0|0|0");
        check("migration ancien format", old.cachedTotalHours == 10
                && old.deletedHistoryCount == 0
                && old.deletedHistoryUids.isEmpty()
                && old.manualAdjustHours == 0);
    }


    /**
     * 10.2 : compteurs/rappels remis à zéro à chaque mise à
     * jour. Clé stable par hôte, migration/fusion des anciennes
     * clés, jamais de réinitialisation du dernier « Fait ».
     */
    private static void stablePersistence() {
        check("clé stable même hôte",
                MaintenanceLogic.stableKeyForHost("192.168.1.50")
                        .equals(MaintenanceLogic
                                .stableKeyForHost(" 192.168.1.50 ")));
        check("clé stable casse hôte",
                MaintenanceLogic.stableKeyForHost("Imprimante.LOCAL")
                        .equals(MaintenanceLogic
                                .stableKeyForHost("imprimante.local")));
        check("clés différentes hôtes différents",
                !MaintenanceLogic.stableKeyForHost("192.168.1.50")
                        .equals(MaintenanceLogic
                                .stableKeyForHost("100.64.0.10")));
        check("hôte vide clé défaut",
                "maintenance_v2_default".equals(
                        MaintenanceLogic.stableKeyForHost("")));

        // Ancien état riche (ancienne clé) contre défaut frais
        // créé après mise à jour : le riche gagne.
        MaintenanceLogic.State rich = MaintenanceLogic.defaultState(1000);
        rich.cachedTotalHours = 321.5;
        rich.cachedPrintCount = 87;
        rich.countersUpdatedAtMillis = 5000;
        MaintenanceLogic.markDone(rich, rich.reminders.get(0),
                300, 4000);
        MaintenanceLogic.recordDeletedHistory(rich, "uid1", 7200, 1000);
        rich.manualAdjustHours = 12.5;
        rich.manualAdjustCount = 5;
        MaintenanceLogic.State fresh =
                MaintenanceLogic.defaultState(9999);
        check("défaut frais détecté",
                MaintenanceLogic.isFreshDefault(fresh));
        check("état riche pas frais",
                !MaintenanceLogic.isFreshDefault(rich));
        check("riche plus lourd que frais",
                MaintenanceLogic.stateScore(rich)
                        > MaintenanceLogic.stateScore(fresh));

        // Fusion : dernier Fait, journal, compteurs, manuel et
        // suppressions survivent des deux côtés.
        MaintenanceLogic.State newer = MaintenanceLogic.defaultState(2000);
        newer.cachedTotalHours = 330;
        newer.cachedPrintCount = 90;
        newer.countersUpdatedAtMillis = 6000;
        MaintenanceLogic.markDone(newer, newer.reminders.get(1),
                325, 5500);
        MaintenanceLogic.State merged =
                MaintenanceLogic.mergeStates(fresh, rich);
        merged = MaintenanceLogic.mergeStates(merged, newer);
        check("fusion garde journal complet",
                merged.journal.size() == 2);
        check("fusion garde dernier Fait plateau",
                merged.reminders.get(0).hoursAtLastDone == 300
                        && merged.reminders.get(0).lastDoneAtMillis
                                == 4000);
        check("fusion garde dernier Fait buses",
                merged.reminders.get(1).hoursAtLastDone == 325);
        check("fusion compteurs au maximum",
                merged.cachedTotalHours == 330
                        && merged.cachedPrintCount == 90);
        check("fusion garde manuel et suppressions",
                merged.manualAdjustHours == 12.5
                        && merged.manualAdjustCount == 5
                        && merged.deletedHistoryUids.contains("uid1"));
        check("fusion idempotente",
                MaintenanceLogic.mergeStates(merged, rich)
                        .journal.size() == 2);
        check("progression non réinitialisée après fusion",
                MaintenanceLogic.progressSinceDone(
                        merged.reminders.get(0), 330, 7000) == 30);

        // État corrompu/vide mais compteurs connus : rappels
        // recréés calés sur le total, pas remis à zéro.
        MaintenanceLogic.State broken = MaintenanceLogic.deserialize(
                "C|321.5|87|999");
        broken = MaintenanceLogic.ensureReminders(broken, 12345);
        check("rappels recréés si absents",
                broken.reminders.size() == 3);
        check("rappels calés sur total connu",
                broken.reminders.get(0).hoursAtLastDone == 321.5);
        MaintenanceLogic.State intact =
                MaintenanceLogic.ensureReminders(rich, 99999);
        check("état intact non réinitialisé",
                intact.reminders.get(0).hoursAtLastDone == 300
                        && intact.journal.size() == 1);
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
