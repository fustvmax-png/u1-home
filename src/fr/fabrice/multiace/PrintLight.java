package fr.fabrice.multiace;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * Allumage de la lumière de chambre juste avant un lancement
 * d'impression depuis l'application (v9.7) : réglage
 * « Allumer la lumière à l'impression », activé par défaut,
 * désactivable dans Plus → Réglages.
 *
 * La lumière est découverte via GET /printer/objects/list (même
 * découverte que les contrôles rapides, QuickControlsLogic) puis
 * allumée par POST /printer/gcode/script (SET_LED / SET_PIN selon
 * le type découvert ; sur l'U1 : led cavity_led). Aucun nom n'est
 * codé en dur et aucune commande n'est envoyée si la machine
 * n'expose aucune lumière.
 *
 * Best effort strict : appelé sur le fil réseau de l'appelant,
 * juste avant POST /printer/print/start, avec des délais bornés ;
 * tout échec (réglage coupé, imprimante lente, pas de lumière)
 * est avalé pour ne jamais empêcher ni retarder durablement le
 * lancement confirmé par l'utilisateur.
 */
final class PrintLight {

    static final String PREF_ENABLED = "light_on_print_start";

    private PrintLight() {
    }

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(
                        ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(
                        ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply();
    }

    /**
     * Découvre puis allume la lumière principale. Bloquant : à
     * appeler uniquement depuis un fil d'arrière-plan, juste avant
     * l'envoi du lancement. Ne lève jamais.
     */
    static void turnOnBeforePrint(Context context, String origin) {
        try {
            if (context == null || origin == null || origin.isEmpty()
                    || !isEnabled(context)) {
                return;
            }
            String json = httpGetText(origin + "/printer/objects/list");
            List<String> commands = PrintLightLogic
                    .turnOnCommandsFromListJson(true, json);
            for (String command : commands) {
                postGcode(origin, command);
            }
        } catch (Exception ignored) {
            // La lumière ne bloque jamais l'impression.
        }
    }

    private static String httpGetText(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(4000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                if (output.size() > 512 * 1024) {
                    break;
                }
            }
            input.close();
            return new String(output.toByteArray(), "UTF-8");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static void postGcode(String origin, String script)
            throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    AceStateParser.gcodeScriptUrl(origin, script))
                    .openConnection();
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(5000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            OutputStream output = connection.getOutputStream();
            output.write(new byte[0]);
            output.close();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
