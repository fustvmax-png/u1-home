package fr.fabrice.multiace;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Affectations bobines planifiées d'un fichier envoyé en attente
 * (v10.2) : couleur/filament -> tête -> bobine ACE choisie sans
 * chargement immédiat. Conservées localement par imprimante et
 * nom de fichier, pour avertir au lancement ultérieur depuis
 * l'onglet Fichiers des bobines restant à charger.
 */
final class PlannedSpoolStore {

    private PlannedSpoolStore() {
    }

    private static String key(String serverUrl, String filename) {
        String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        return "planned_spools_" + origin.hashCode() + "_"
                + (filename == null ? "" : filename);
    }

    static void save(Context context, String serverUrl, String filename,
                     ColorAssignmentLogic.PlannedSpool[] planned,
                     int[] wantedHeads) {
        if (context == null || filename == null || filename.isEmpty()) {
            return;
        }
        StringBuilder text = new StringBuilder();
        int count = Math.max(planned == null ? 0 : planned.length,
                wantedHeads == null ? 0 : wantedHeads.length);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                text.append(';');
            }
            int head = wantedHeads != null && i < wantedHeads.length
                    ? wantedHeads[i] : i;
            text.append(head).append(':');
            if (planned != null && i < planned.length
                    && planned[i] != null) {
                text.append(planned[i].encode());
            }
        }
        SharedPreferences prefs = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE);
        if (text.length() == 0) {
            prefs.edit().remove(key(serverUrl, filename)).apply();
        } else {
            prefs.edit().putString(key(serverUrl, filename),
                    text.toString()).apply();
        }
    }

    static ColorAssignmentLogic.PlannedSpool[] load(
            Context context, String serverUrl, String filename) {
        if (context == null || filename == null) {
            return null;
        }
        String text = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(key(serverUrl, filename), "");
        return decode(text);
    }

    static int[] loadWantedHeads(Context context, String serverUrl,
                                 String filename) {
        if (context == null || filename == null) {
            return null;
        }
        String text = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(key(serverUrl, filename), "");
        return decodeWantedHeads(text);
    }

    /** Têtes voulues enregistrées (fichier en attente sans ACE). */
    static int[] decodeWantedHeads(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String[] rows = text.split(";", -1);
        int[] heads = new int[rows.length];
        boolean any = false;
        for (int i = 0; i < rows.length; i++) {
            int colon = rows[i].indexOf(':');
            heads[i] = i;
            if (colon > 0) {
                try {
                    heads[i] = Integer.parseInt(
                            rows[i].substring(0, colon));
                    any = true;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return any ? heads : null;
    }

    /** Décodage pur, testable hors ligne. */
    static ColorAssignmentLogic.PlannedSpool[] decode(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String[] rows = text.split(";", -1);
        ColorAssignmentLogic.PlannedSpool[] planned =
                new ColorAssignmentLogic.PlannedSpool[rows.length];
        boolean any = false;
        for (int i = 0; i < rows.length; i++) {
            int colon = rows[i].indexOf(':');
            if (colon < 0 || colon + 1 >= rows[i].length()) {
                continue;
            }
            planned[i] = ColorAssignmentLogic.PlannedSpool.decode(
                    rows[i].substring(colon + 1));
            any |= planned[i] != null;
        }
        return any ? planned : null;
    }

    static String encodeForTest(
            ColorAssignmentLogic.PlannedSpool[] planned,
            int[] wantedHeads) {
        StringBuilder text = new StringBuilder();
        int count = Math.max(planned == null ? 0 : planned.length,
                wantedHeads == null ? 0 : wantedHeads.length);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                text.append(';');
            }
            text.append(wantedHeads != null && i < wantedHeads.length
                    ? wantedHeads[i] : i).append(':');
            if (planned != null && i < planned.length
                    && planned[i] != null) {
                text.append(planned[i].encode());
            }
        }
        return text.toString();
    }
}
