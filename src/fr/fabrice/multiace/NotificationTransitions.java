package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Détection pure des transitions d'impression à notifier, sans Android
 * ni réseau : le service lui donne des instantanés successifs
 * (état Moonraker print_stats + message display_status + exception),
 * elle rend les événements à notifier. Testée hors ligne
 * (tests/NotificationTransitionsTest.java).
 *
 * Règles anti-spam :
 *   - le premier instantané joignable sert de référence, sans événement
 *     (ne pas notifier une impression déjà terminée/en pause au
 *     démarrage du service) ;
 *   - un même état/message/exception répété ne renotifie jamais ;
 *     il faut qu'il disparaisse puis revienne pour renotifier ;
 *   - « injoignable » seulement après {@link #UNREACHABLE_THRESHOLD}
 *     échecs consécutifs ET si l'imprimante avait été joignable au
 *     moins une fois (imprimante éteinte au démarrage = silence) ;
 *     une seule notification par coupure, « revenue » seulement si la
 *     coupure avait été notifiée ;
 *   - une pause accompagnée d'un message filament ne produit que
 *     l'événement filament (le plus utile), pas les deux.
 */
final class NotificationTransitions {

    /** Échecs consécutifs avant de notifier « injoignable ». */
    static final int UNREACHABLE_THRESHOLD = 3;

    enum Type {
        COMPLETED,       // impression terminée
        PAUSED,          // mise en pause
        RESUMED,         // reprise après pause (même fichier)
        CANCELLED,       // impression annulée
        ERROR,           // print_stats.state = error
        EXCEPTION,       // exception Klipper / webhooks en erreur
        FILAMENT_MESSAGE,// message display_status lié au filament
        UNREACHABLE,     // imprimante devenue injoignable
        RECONNECTED      // imprimante revenue après coupure notifiée
    }

    /** Instantané d'un poll, ou échec de poll si reachable=false. */
    static final class Snapshot {
        final boolean reachable;
        /** print_stats.state (printing/paused/standby/complete/cancelled/error…). */
        final String state;
        final String filename;
        /** display_status.message (et/ou print_stats.message), "" si aucun. */
        final String message;
        /** Exception Klipper / message webhooks, "" si aucune. */
        final String exception;

        private Snapshot(boolean reachable, String state, String filename,
                         String message, String exception) {
            this.reachable = reachable;
            this.state = state == null ? "" : state.trim().toLowerCase(Locale.ROOT);
            this.filename = filename == null ? "" : filename;
            this.message = message == null ? "" : message.trim();
            this.exception = exception == null ? "" : exception.trim();
        }

        static Snapshot reachable(String state, String filename,
                                  String message, String exception) {
            return new Snapshot(true, state, filename, message, exception);
        }

        static Snapshot unreachable() {
            return new Snapshot(false, "", "", "", "");
        }
    }

    /** Événement à notifier. */
    static final class Event {
        final Type type;
        final String filename;
        /** Message/exception à l'origine de l'événement, "" sinon. */
        final String detail;

        Event(Type type, String filename, String detail) {
            this.type = type;
            this.filename = filename == null ? "" : filename;
            this.detail = detail == null ? "" : detail;
        }

        /** Clé d'anti-doublon / d'identité de notification. */
        String key() {
            return type.name() + "|" + filename + "|" + detail;
        }

        @Override
        public String toString() {
            return key();
        }
    }

    // Dernier instantané joignable vu (null tant qu'aucun).
    private Snapshot lastReachable;
    private boolean everReachable;
    private int consecutiveFailures;
    private boolean unreachableNotified;
    // Dernier message filament / exception notifiés, remis à "" dès
    // qu'ils disparaissent pour autoriser une renotification ultérieure.
    private String notifiedFilamentMessage = "";
    private String notifiedException = "";

    /** Oublie tout (changement d'imprimante active, redémarrage). */
    void reset() {
        lastReachable = null;
        everReachable = false;
        consecutiveFailures = 0;
        unreachableNotified = false;
        notifiedFilamentMessage = "";
        notifiedException = "";
    }

    /**
     * Instantané suivant -> événements à notifier maintenant
     * (liste vide le plus souvent). {@code nowMillis} est accepté pour
     * de futurs seuils temporels ; les seuils actuels sont en nombre
     * de polls, la cadence étant gérée par le service.
     */
    List<Event> onSnapshot(Snapshot snapshot, long nowMillis) {
        if (snapshot == null || !snapshot.reachable) {
            return onUnreachable();
        }
        List<Event> events = new ArrayList<>();
        boolean wasUnreachableNotified = unreachableNotified;
        consecutiveFailures = 0;
        unreachableNotified = false;
        everReachable = true;

        Snapshot previous = lastReachable;
        lastReachable = snapshot;
        if (previous == null) {
            // Référence initiale : mémoriser message/exception présents
            // sans les notifier, ils ne sont pas nouveaux.
            if (isFilamentMessage(snapshot.message)) {
                notifiedFilamentMessage = snapshot.message;
            }
            notifiedException = snapshot.exception;
            return Collections.emptyList();
        }

        if (wasUnreachableNotified) {
            events.add(new Event(Type.RECONNECTED, snapshot.filename, ""));
        }

        // --- Transitions d'état (comparées au dernier état joignable,
        //     donc une fin d'impression survenue pendant une coupure
        //     est quand même notifiée au retour).
        String from = previous.state;
        String to = snapshot.state;
        boolean filamentEvent = isFilamentMessage(snapshot.message)
                && !snapshot.message.equals(notifiedFilamentMessage);
        if (!from.equals(to)) {
            if ("complete".equals(to) && isActiveJobState(from)) {
                events.add(new Event(Type.COMPLETED, snapshot.filename, ""));
            } else if ("paused".equals(to) && "printing".equals(from)) {
                if (!filamentEvent) {
                    events.add(new Event(Type.PAUSED, snapshot.filename, ""));
                }
            } else if ("printing".equals(to) && "paused".equals(from)
                    && sameJob(previous, snapshot)) {
                events.add(new Event(Type.RESUMED, snapshot.filename, ""));
            } else if ("cancelled".equals(to) && isActiveJobState(from)) {
                events.add(new Event(Type.CANCELLED, snapshot.filename, ""));
            } else if ("error".equals(to)) {
                events.add(new Event(Type.ERROR, snapshot.filename,
                        snapshot.exception.isEmpty() ? snapshot.message : snapshot.exception));
            }
            // standby->printing (nouveau job), complete->standby,
            // printing->standby (ambigu) : rien à notifier.
        }

        // --- Message filament nouveau (changement de message).
        if (filamentEvent) {
            events.add(new Event(Type.FILAMENT_MESSAGE, snapshot.filename, snapshot.message));
            notifiedFilamentMessage = snapshot.message;
        } else if (!isFilamentMessage(snapshot.message)) {
            notifiedFilamentMessage = "";
        }

        // --- Exception nouvelle. Si l'état vient de passer en error
        //     avec la même exception en détail, ne pas doubler.
        if (!snapshot.exception.isEmpty()
                && !snapshot.exception.equals(notifiedException)) {
            boolean alreadyErrorDetail = false;
            for (Event event : events) {
                if (event.type == Type.ERROR
                        && snapshot.exception.equals(event.detail)) {
                    alreadyErrorDetail = true;
                }
            }
            if (!alreadyErrorDetail) {
                events.add(new Event(Type.EXCEPTION, snapshot.filename, snapshot.exception));
            }
            notifiedException = snapshot.exception;
        } else if (snapshot.exception.isEmpty()) {
            notifiedException = "";
        }

        return events;
    }

    private List<Event> onUnreachable() {
        consecutiveFailures++;
        if (everReachable && !unreachableNotified
                && consecutiveFailures >= UNREACHABLE_THRESHOLD) {
            unreachableNotified = true;
            String filename = lastReachable == null ? "" : lastReachable.filename;
            return Collections.singletonList(new Event(Type.UNREACHABLE, filename, ""));
        }
        return Collections.emptyList();
    }

    private static boolean isActiveJobState(String state) {
        return "printing".equals(state) || "paused".equals(state);
    }

    private static boolean sameJob(Snapshot a, Snapshot b) {
        return a.filename.isEmpty() || b.filename.isEmpty()
                || a.filename.equals(b.filename);
    }

    /**
     * Message display_status évoquant un souci de filament
     * (fin de bobine, capteur, changement M600, ACE…), FR + EN.
     */
    static boolean isFilamentMessage(String message) {
        if (message == null) {
            return false;
        }
        String text = message.toLowerCase(Locale.ROOT);
        return text.contains("filament")
                || text.contains("runout")
                || text.contains("run-out")
                || text.contains("run out")
                || text.contains("spool")
                || text.contains("bobine")
                || text.contains("m600")
                || text.contains("out of material")
                || text.contains("plus de matière")
                || text.contains("plus de matiere");
    }
}
