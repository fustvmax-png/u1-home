package fr.fabrice.multiace;

import java.util.List;

/**
 * Tests hors ligne des transitions à notifier (terminée, pause,
 * reprise, annulée, erreur, exception, filament, injoignable sans
 * spam, anti-doublons).
 *
 *   javac -encoding UTF-8 -d /tmp/multiace-test \
 *       src/fr/fabrice/multiace/NotificationTransitions.java \
 *       tests/NotificationTransitionsTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.NotificationTransitionsTest
 */
public final class NotificationTransitionsTest {

    private static int checks = 0;
    private static int failures = 0;
    private static long now = 1_000_000L;

    public static void main(String[] args) {
        baselineAndCompletion();
        pauseResume();
        cancelledAndError();
        exceptionAndFilament();
        unreachableWithoutSpam();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static List<NotificationTransitions.Event> feed(
            NotificationTransitions transitions, String state) {
        return feed(transitions, state, "piece.gcode", "", "");
    }

    private static List<NotificationTransitions.Event> feed(
            NotificationTransitions transitions, String state,
            String filename, String message, String exception) {
        now += 30_000L;
        return transitions.onSnapshot(NotificationTransitions.Snapshot.reachable(
                state, filename, message, exception), now);
    }

    private static List<NotificationTransitions.Event> fail(
            NotificationTransitions transitions) {
        now += 60_000L;
        return transitions.onSnapshot(
                NotificationTransitions.Snapshot.unreachable(), now);
    }

    private static boolean has(List<NotificationTransitions.Event> events,
                               NotificationTransitions.Type type) {
        for (NotificationTransitions.Event event : events) {
            if (event.type == type) {
                return true;
            }
        }
        return false;
    }

    private static void baselineAndCompletion() {
        NotificationTransitions t = new NotificationTransitions();
        // Premier instantané : référence, aucun événement, même terminé.
        check("référence printing silencieuse", feed(t, "printing").isEmpty());
        check("printing répété silencieux", feed(t, "printing").isEmpty());
        List<NotificationTransitions.Event> done = feed(t, "complete");
        check("terminée notifiée", done.size() == 1
                && has(done, NotificationTransitions.Type.COMPLETED)
                && "piece.gcode".equals(done.get(0).filename));
        check("complete répété pas de doublon", feed(t, "complete").isEmpty());
        check("complete -> standby silencieux", feed(t, "standby").isEmpty());
        check("standby -> printing silencieux (nouveau job)",
                feed(t, "printing", "autre.gcode", "", "").isEmpty());
        check("deuxième impression terminée notifiée",
                has(feed(t, "complete", "autre.gcode", "", ""),
                        NotificationTransitions.Type.COMPLETED));

        // Service démarré alors que l'impression est déjà terminée :
        // pas de notification rétroactive.
        NotificationTransitions late = new NotificationTransitions();
        check("référence complete silencieuse", feed(late, "complete").isEmpty());
        check("complete puis standby silencieux", feed(late, "standby").isEmpty());
    }

    private static void pauseResume() {
        NotificationTransitions t = new NotificationTransitions();
        feed(t, "printing");
        check("pause notifiée", has(feed(t, "paused"),
                NotificationTransitions.Type.PAUSED));
        check("pause répétée pas de doublon", feed(t, "paused").isEmpty());
        check("reprise notifiée", has(feed(t, "printing"),
                NotificationTransitions.Type.RESUMED));
        check("printing répété après reprise silencieux",
                feed(t, "printing").isEmpty());

        // Pause d'un autre fichier puis printing : pas une « reprise ».
        NotificationTransitions other = new NotificationTransitions();
        feed(other, "paused", "a.gcode", "", "");
        check("paused(a) -> printing(b) pas une reprise",
                feed(other, "printing", "b.gcode", "", "").isEmpty());
    }

    private static void cancelledAndError() {
        NotificationTransitions t = new NotificationTransitions();
        feed(t, "printing");
        check("annulée notifiée", has(feed(t, "cancelled"),
                NotificationTransitions.Type.CANCELLED));
        check("cancelled répété pas de doublon", feed(t, "cancelled").isEmpty());

        NotificationTransitions pausedCancel = new NotificationTransitions();
        feed(pausedCancel, "paused");
        check("annulée depuis pause notifiée",
                has(feed(pausedCancel, "cancelled"),
                        NotificationTransitions.Type.CANCELLED));

        NotificationTransitions err = new NotificationTransitions();
        feed(err, "printing");
        List<NotificationTransitions.Event> error = feed(
                err, "error", "piece.gcode", "", "Heater fault");
        check("erreur notifiée une fois (pas d'exception doublée)",
                error.size() == 1 && has(error, NotificationTransitions.Type.ERROR)
                        && "Heater fault".equals(error.get(0).detail));
        check("error répété pas de doublon",
                feed(err, "error", "piece.gcode", "", "Heater fault").isEmpty());
    }

    private static void exceptionAndFilament() {
        NotificationTransitions t = new NotificationTransitions();
        feed(t, "printing");
        List<NotificationTransitions.Event> exc = feed(
                t, "printing", "piece.gcode", "", "Move out of range");
        check("exception notifiée", exc.size() == 1
                && has(exc, NotificationTransitions.Type.EXCEPTION));
        check("exception répétée pas de doublon",
                feed(t, "printing", "piece.gcode", "", "Move out of range").isEmpty());
        feed(t, "printing"); // exception disparue
        check("exception revenue renotifiée",
                has(feed(t, "printing", "piece.gcode", "", "Move out of range"),
                        NotificationTransitions.Type.EXCEPTION));

        // Message filament pendant l'impression, puis pause filament :
        // un seul événement filament, pas de PAUSED en plus.
        NotificationTransitions f = new NotificationTransitions();
        feed(f, "printing");
        List<NotificationTransitions.Event> filament = feed(f, "paused",
                "piece.gcode", "Filament runout on T2", "");
        check("pause filament = événement filament seul", filament.size() == 1
                && has(filament, NotificationTransitions.Type.FILAMENT_MESSAGE));
        check("message filament répété pas de doublon",
                feed(f, "paused", "piece.gcode", "Filament runout on T2", "").isEmpty());
        check("reprise après filament notifiée", has(feed(f, "printing"),
                NotificationTransitions.Type.RESUMED));
        check("nouveau message filament renotifié",
                has(feed(f, "paused", "piece.gcode",
                                "Plus de filament, changer la bobine", ""),
                        NotificationTransitions.Type.FILAMENT_MESSAGE));

        // Message générique : pas un événement filament.
        NotificationTransitions generic = new NotificationTransitions();
        feed(generic, "printing");
        check("message générique silencieux",
                feed(generic, "printing", "piece.gcode", "Chauffe du plateau", "")
                        .isEmpty());
        check("détection filament FR/EN",
                NotificationTransitions.isFilamentMessage("Change filament (M600)")
                        && NotificationTransitions.isFilamentMessage("Spool empty")
                        && !NotificationTransitions.isFilamentMessage("Impression…"));
    }

    private static void unreachableWithoutSpam() {
        // Jamais joignable (imprimante éteinte au démarrage) : silence.
        NotificationTransitions off = new NotificationTransitions();
        boolean anyEvent = false;
        for (int i = 0; i < 10; i++) {
            anyEvent |= !fail(off).isEmpty();
        }
        check("jamais joignable = silence", !anyEvent);
        check("première connexion après coupure silencieuse",
                feed(off, "standby").isEmpty());

        // Coupure brève sous le seuil : rien, et pas de « revenue ».
        NotificationTransitions brief = new NotificationTransitions();
        feed(brief, "printing");
        check("1 échec silencieux", fail(brief).isEmpty());
        check("2 échecs silencieux", fail(brief).isEmpty());
        check("retour avant seuil silencieux", feed(brief, "printing").isEmpty());

        // Coupure longue : une seule notification, puis « revenue »,
        // et la fin d'impression survenue pendant la coupure est dite.
        NotificationTransitions cut = new NotificationTransitions();
        feed(cut, "printing");
        fail(cut);
        fail(cut);
        check("seuil atteint = injoignable notifiée",
                has(fail(cut), NotificationTransitions.Type.UNREACHABLE));
        check("injoignable pas répétée", fail(cut).isEmpty() && fail(cut).isEmpty());
        List<NotificationTransitions.Event> back = feed(cut, "complete");
        check("revenue + terminée pendant coupure", back.size() == 2
                && has(back, NotificationTransitions.Type.RECONNECTED)
                && has(back, NotificationTransitions.Type.COMPLETED));
        check("après retour, plus rien", feed(cut, "complete").isEmpty());

        // Nouvelle coupure après retour : renotifiée (une fois).
        fail(cut);
        fail(cut);
        check("seconde coupure renotifiée",
                has(fail(cut), NotificationTransitions.Type.UNREACHABLE));
        check("revenue renotifiée",
                has(feed(cut, "standby"), NotificationTransitions.Type.RECONNECTED));
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
