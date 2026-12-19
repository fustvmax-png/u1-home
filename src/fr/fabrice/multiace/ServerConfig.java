package fr.fabrice.multiace;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

/**
 * Adresse de l'imprimante de l'utilisateur et adresses dérivées.
 *
 * Version partageable : aucune adresse n'est intégrée à l'application.
 * Chaque utilisateur saisit l'adresse de SA Snapmaker U1 au premier
 * lancement (IP locale, IP Tailscale ou nom d'hôte) ; elle est conservée
 * dans les SharedPreferences sous la même clé qu'en v1.1, donc une
 * adresse déjà enregistrée est conservée lors de la mise à jour.
 *
 * La caméra en direct ouvre directement le flux WebRTC générique
 * /webcam/webrtc de l'imprimante saisie, sans aucun identifiant propre
 * à une machine ni page de liens intermédiaire.
 */
final class ServerConfig {

    static final String PREFS = "multiace";
    static final String PREF_URL = "server_url";

    /** Extra d'intent : ouvrir l'application directement sur la caméra. */
    static final String EXTRA_OPEN_CAMERA = "fr.fabrice.multiace.extra.OPEN_CAMERA";

    private static final String CAMERA_PATH = "/webcam/webrtc";
    private static final String CAMERA_MJPEG_PATH = "/webcam/stream.mjpg";
    private static final String CAMERA_INDEX_PATH = "/webcam/";
    private static final String SNAPSHOT_PATH = "/webcam/snapshot.jpg";
    private static final String SNAPSHOT_FALLBACK_PATH = "/server/files/camera/monitor.jpg";
    private static final String SCREEN_SNAPSHOT_PATH = "/screen/snapshot";
    private static final String SCREEN_TOUCH_PATH = "/screen/touch";
    private static final String FIRMWARE_CONFIG_PATH = "/firmware-config";

    private ServerConfig() {
    }

    /**
     * URL MultiACE enregistrée, normalisée, ou null si l'utilisateur
     * n'a pas encore configuré d'adresse (premier lancement).
     */
    static String getServerUrl(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stored = prefs.getString(PREF_URL, null);
        return stored == null ? null : AddressParser.normalize(stored);
    }

    static boolean hasServerUrl(Context context) {
        return getServerUrl(context) != null;
    }

    static void saveServerUrl(Context context, String normalizedUrl) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_URL, normalizedUrl).commit();
    }

    /** Origine (schéma://hôte[:port]) de l'adresse configurée. */
    static String originOf(String serverUrl) {
        String origin = AddressParser.originOf(serverUrl);
        return origin == null ? "" : origin;
    }

    /** Flux caméra WebRTC direct, sur l'imprimante saisie. */
    static String cameraLiveUrl(String serverUrl) {
        return originOf(serverUrl) + CAMERA_PATH;
    }

    /** Repli caméra : flux MJPEG direct. */
    static String cameraMjpegUrl(String serverUrl) {
        return originOf(serverUrl) + CAMERA_MJPEG_PATH;
    }

    /** Dernier repli caméra : page de liens du service caméra. */
    static String cameraIndexUrl(String serverUrl) {
        return originOf(serverUrl) + CAMERA_INDEX_PATH;
    }

    /** Page d'accueil de l'interface de l'imprimante. */
    static String printerHomeUrl(String serverUrl) {
        return originOf(serverUrl) + "/";
    }

    static String snapshotUrl(String serverUrl) {
        return originOf(serverUrl) + SNAPSHOT_PATH + "?t=" + System.currentTimeMillis();
    }

    static String snapshotFallbackUrl(String serverUrl) {
        return originOf(serverUrl) + SNAPSHOT_FALLBACK_PATH
                + "?t=" + System.currentTimeMillis();
    }

    /** Image de l'écran miroir (Remote Screen paxx12). */
    static String screenSnapshotUrl(String serverUrl) {
        return originOf(serverUrl) + SCREEN_SNAPSHOT_PATH;
    }

    /** Tactile de l'écran miroir, coordonnées pixels 480×320. */
    static String screenTouchUrl(String serverUrl, String action, int x, int y) {
        return originOf(serverUrl) + SCREEN_TOUCH_PATH
                + "?a=" + action + "&x=" + x + "&y=" + y;
    }

    /** Page de configuration du firmware (activation Remote Screen). */
    static String firmwareConfigUrl(String serverUrl) {
        return originOf(serverUrl) + FIRMWARE_CONFIG_PATH;
    }

    /** Liste des objets Moonraker disponibles sur la machine. */
    static String objectsListUrl(String serverUrl) {
        return originOf(serverUrl) + "/printer/objects/list";
    }

    /**
     * Requête d'état Moonraker limitée aux champs affichés (syntaxe
     * objet=champ1,champ2) : réponses légères, importantes sur un lien
     * lent (5G/Tailscale) interrogé chaque seconde.
     */
    static String objectsQueryUrl(String serverUrl, java.util.List<String> objects) {
        StringBuilder url = new StringBuilder(originOf(serverUrl))
                .append("/printer/objects/query?");
        for (int i = 0; i < objects.size(); i++) {
            if (i > 0) {
                url.append('&');
            }
            String name = objects.get(i);
            url.append(name.replace(" ", "%20"));
            String fields = fieldsFor(name);
            if (fields != null) {
                url.append('=').append(fields);
            }
        }
        return url.toString();
    }

    private static String fieldsFor(String objectName) {
        if ("print_stats".equals(objectName)) {
            return "state,filename,print_duration,total_duration,info";
        }
        if ("virtual_sdcard".equals(objectName)
                || "display_status".equals(objectName)) {
            return "progress";
        }
        if ("toolhead".equals(objectName)) {
            return "extruder";
        }
        if ("print_task_config".equals(objectName)) {
            // Filament par tête (couleur/matériau/état) de l'écran.
            return "filament_exist,filament_type,filament_sub_type,"
                    + "filament_vendor,filament_color_rgba,filament_official";
        }
        if ("heater_bed".equals(objectName)
                || PrinterStatus.isExtruderName(objectName)
                || objectName.startsWith("heater_generic")) {
            return "temperature,target";
        }
        if (objectName.startsWith("temperature_sensor")) {
            return "temperature";
        }
        return null;
    }

    /**
     * Métadonnées Moonraker du fichier (estimated_time du slicer,
     * pour le temps restant « comme l'écran »). Le nom peut contenir
     * un sous-dossier : on encode tout sauf les slashs.
     */
    static String fileMetadataUrl(String serverUrl, String filename) {
        return originOf(serverUrl) + "/server/files/metadata?filename="
                + Uri.encode(filename, "/");
    }

    /** État MultiACE (matériaux/couleurs par tête), si disponible. */
    static String multiaceStateUrl(String serverUrl) {
        return originOf(serverUrl) + "/multiace/api/state";
    }

    /** Commande Moonraker standard (pause, resume, cancel, emergency_stop). */
    static String commandUrl(String serverUrl, String command) {
        if ("emergency".equals(command)) {
            return originOf(serverUrl) + "/printer/emergency_stop";
        }
        return originOf(serverUrl) + "/printer/print/" + command;
    }

    static String hostOf(String url) {
        return AddressParser.hostOf(url);
    }

    static boolean isValidServerUrl(String url) {
        return AddressParser.isValid(url);
    }

    /** URL normalisée depuis la saisie utilisateur, ou null si invalide. */
    static String normalizeUrl(String raw) {
        return AddressParser.normalize(raw);
    }

    /** Forme courte (hôte[:port]) à réafficher dans les Réglages. */
    static String displayAddress(String serverUrl) {
        return AddressParser.displayAddress(serverUrl);
    }

    static boolean isSameHost(String serverUrl, Uri uri) {
        String host = uri == null ? null : uri.getHost();
        return host != null && host.equalsIgnoreCase(hostOf(serverUrl));
    }
}
