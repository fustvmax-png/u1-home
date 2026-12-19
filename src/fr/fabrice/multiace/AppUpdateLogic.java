package fr.fabrice.multiace;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Logique pure des mises à jour de l'application (v9.8) : lecture
 * de la dernière release GitHub publique
 * fustvmax-png/u1-home et comparaison de versions.
 * Aucun jeton, aucune donnée personnelle. Testable hors ligne.
 * Jamais de retour en arrière : seule une version strictement
 * plus récente est proposée.
 */
final class AppUpdateLogic {

    static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/fustvmax-png/u1-home"
                    + "/releases/latest";
    static final long CHECK_INTERVAL_MS = 60L * 60 * 1000;

    static final class Release {
        String tag = "";
        String name = "";
        String notes = "";
        String htmlUrl = "";
        String apkUrl = "";
        String apkName = "";
        long apkSize = -1;

        String versionLabel() {
            String v = tag.trim();
            if (v.startsWith("v") || v.startsWith("V")) {
                v = v.substring(1);
            }
            return v;
        }
    }

    private AppUpdateLogic() {
    }

    /** Vérification automatique au plus une fois par heure. */
    static boolean shouldCheck(long lastCheckMillis, long nowMillis) {
        if (lastCheckMillis <= 0) {
            return true;
        }
        return nowMillis - lastCheckMillis >= CHECK_INTERVAL_MS;
    }

    /**
     * Une mise à jour déjà connue (vue lors d'une vérification
     * précédente, pas encore installée) est reproposée à chaque
     * nouveau démarrage tant qu'elle reste plus récente, même
     * si l'utilisateur a touché « Plus tard » la fois d'avant.
     * Dans le même lancement, on ne la remontre pas en boucle :
     * {@code shownTagThisLaunch} est le tag déjà proposé depuis
     * l'ouverture actuelle de l'application.
     */
    static boolean shouldProposeKnown(String knownTag,
            String currentVersion, String shownTagThisLaunch) {
        if (!isNewer(knownTag, currentVersion)) {
            return false;
        }
        return knownTag == null
                || !knownTag.equals(shownTagThisLaunch);
    }

    /**
     * « v9.5 », « 9.5.1 » → {9,5} / {9,5,1}. Null si illisible
     * (texte libre, suffixe non numérique…). Un suffixe après
     * « - » ou « + » est ignoré pour la comparaison.
     */
    static int[] parseVersion(String text) {
        if (text == null) {
            return null;
        }
        String v = text.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        int cut = v.length();
        int dash = v.indexOf('-');
        if (dash >= 0) {
            cut = Math.min(cut, dash);
        }
        int plus = v.indexOf('+');
        if (plus >= 0) {
            cut = Math.min(cut, plus);
        }
        v = v.substring(0, cut).trim();
        if (v.isEmpty()) {
            return null;
        }
        String[] parts = v.split("\\.");
        if (parts.length == 0 || parts.length > 4) {
            return null;
        }
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty() || p.length() > 6) {
                return null;
            }
            for (int j = 0; j < p.length(); j++) {
                if (!Character.isDigit(p.charAt(j))) {
                    return null;
                }
            }
            out[i] = Integer.parseInt(p);
        }
        return out;
    }

    /** Comparaison numérique, parties manquantes = 0. */
    static int compareVersions(String a, String b) {
        int[] va = parseVersion(a);
        int[] vb = parseVersion(b);
        if (va == null || vb == null) {
            return 0;
        }
        int n = Math.max(va.length, vb.length);
        for (int i = 0; i < n; i++) {
            int x = i < va.length ? va[i] : 0;
            int y = i < vb.length ? vb[i] : 0;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        return 0;
    }

    /** Vrai seulement si le tag est strictement plus récent. */
    static boolean isNewer(String tag, String currentVersion) {
        if (parseVersion(tag) == null
                || parseVersion(currentVersion) == null) {
            return false;
        }
        return compareVersions(tag, currentVersion) > 0;
    }

    /**
     * Lit la réponse JSON de releases/latest. Null si brouillon,
     * pré-version, tag illisible ou forme inattendue. Depuis la
     * v10.2, deux APK sont publiés (…FR.apk / …EN.apk) : l'asset
     * retenu est celui de la langue active, sinon le premier
     * .apk en https (anciennes releases à un seul APK).
     */
    static Release parseRelease(String json) {
        Object parsed;
        try {
            parsed = MiniJson.parse(json);
        } catch (RuntimeException e) {
            return null;
        }
        if (!(parsed instanceof Map)) {
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) parsed;
        if (Boolean.TRUE.equals(map.get("draft"))
                || Boolean.TRUE.equals(map.get("prerelease"))) {
            return null;
        }
        Release release = new Release();
        release.tag = stringValue(map.get("tag_name"));
        if (parseVersion(release.tag) == null) {
            return null;
        }
        release.name = stringValue(map.get("name"));
        release.notes = cleanNotes(stringValue(map.get("body")));
        release.htmlUrl = httpsOrEmpty(stringValue(map.get("html_url")));
        Object assets = map.get("assets");
        if (assets instanceof List) {
            String wantedSuffix = I18n.isEnglish() ? "en.apk" : "fr.apk";
            Map<?, ?> fallback = null;
            Map<?, ?> chosen = null;
            for (Object item : (List<?>) assets) {
                if (!(item instanceof Map)) {
                    continue;
                }
                Map<?, ?> asset = (Map<?, ?>) item;
                String name = stringValue(asset.get("name"));
                String url = httpsOrEmpty(
                        stringValue(asset.get("browser_download_url")));
                if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")
                        || url.isEmpty()) {
                    continue;
                }
                if (fallback == null) {
                    fallback = asset;
                }
                if (name.toLowerCase(Locale.ROOT)
                        .endsWith(wantedSuffix)) {
                    chosen = asset;
                    break;
                }
            }
            Map<?, ?> asset = chosen != null ? chosen : fallback;
            if (asset != null) {
                release.apkName = safeApkName(
                        stringValue(asset.get("name")));
                release.apkUrl = httpsOrEmpty(stringValue(
                        asset.get("browser_download_url")));
                Object size = asset.get("size");
                if (size instanceof Number) {
                    release.apkSize = ((Number) size).longValue();
                }
            }
        }
        return release;
    }

    /** Nom de fichier sûr, sans chemin ni caractères bizarres. */
    static String safeApkName(String name) {
        String base = name == null ? "" : name.trim();
        int slash = Math.max(base.lastIndexOf('/'),
                base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '-'
                    || c == '_') {
                out.append(c);
            }
        }
        String cleaned = out.toString();
        if (!cleaned.toLowerCase(Locale.ROOT).endsWith(".apk")
                || cleaned.length() <= 4) {
            return I18n.t("U1Home-mise-a-jour.apk");
        }
        return cleaned;
    }

    static String cleanNotes(String body) {
        if (body == null) {
            return "";
        }
        String notes = body.replace("\r\n", "\n").trim();
        if (notes.length() > 1500) {
            notes = notes.substring(0, 1500).trim() + "…";
        }
        return notes;
    }

    private static String stringValue(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static String httpsOrEmpty(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        return trimmed.startsWith("https://") ? trimmed : "";
    }
}
