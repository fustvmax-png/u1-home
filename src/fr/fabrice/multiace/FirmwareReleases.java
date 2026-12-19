package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Logique pure de l'alerte firmware (v5.0), testable hors Android :
 * parsing des releases GitHub du firmware étendu paxx12 et
 * détection des nouveautés.
 *
 * Deux familles, comme l'alerte demandée par Fabrice :
 *   - releases numérotées (stables et pré-versions), identifiées
 *     par leur tag ;
 *   - build de développement roulant « rolling/develop », écrasé à
 *     chaque push : identifié par une signature nom + date de mise
 *     à jour + fichiers publiés (nom et taille), donc tout
 *     changement est détecté même si le tag ne bouge pas.
 *
 * État connu sérialisé en texte simple (une ligne par release :
 * tag, signature, date) pour les SharedPreferences. Première
 * vérification (état vide) : on initialise sans notifier
 * l'existant.
 */
final class FirmwareReleases {

    static final String REPO = "paxx12-snapmaker-u1/SnapmakerU1-Extended-Firmware";
    static final String API_URL =
            "https://api.github.com/repos/" + REPO + "/releases?per_page=20";
    static final String RELEASES_PAGE_URL =
            "https://github.com/" + REPO + "/releases";

    enum Kind { STABLE, PRERELEASE, DEVELOP }

    static final class Release {
        String tag = "";
        String name = "";
        String htmlUrl = "";
        boolean prerelease;
        boolean draft;
        long publishedAtMillis = -1;
        long updatedAtMillis = -1;
        /** Signature des fichiers publiés (nom:taille triés). */
        String assetsSignature = "";

        Kind kind() {
            if (isDevelopTag(tag) || isDevelopTag(name)) {
                return Kind.DEVELOP;
            }
            return prerelease ? Kind.PRERELEASE : Kind.STABLE;
        }

        boolean isDevelop() {
            return kind() == Kind.DEVELOP;
        }

        /** Nom complet à afficher (build develop : nom complet). */
        String displayName() {
            if (!name.isEmpty()) {
                return name;
            }
            return tag;
        }

        String kindLabel() {
            switch (kind()) {
                case DEVELOP:
                    return I18n.t("Développement (rolling/develop)");
                case PRERELEASE:
                    return I18n.t("Pré-version");
                default:
                    return I18n.t("Version stable");
            }
        }

        /** Date de référence : publication, sinon mise à jour. */
        long dateMillis() {
            return publishedAtMillis > 0 ? publishedAtMillis : updatedAtMillis;
        }

        /**
         * Empreinte de nouveauté : pour une release numérotée le tag
         * suffit ; pour le build roulant, nom + date de mise à jour
         * + fichiers, car le tag peut rester identique d'un push à
         * l'autre.
         */
        String fingerprint() {
            if (isDevelop()) {
                return "dev|" + displayName() + "|" + updatedAtMillis
                        + "|" + assetsSignature;
            }
            return "rel|" + tag;
        }
    }

    /** Résultat d'une comparaison état connu / releases reçues. */
    static final class Diff {
        /** true si c'était la première vérification (rien à notifier). */
        boolean initial;
        /** Nouveautés, plus récente d'abord (ordre GitHub conservé). */
        final List<Release> newReleases = new ArrayList<>();
        /** Nouvel état à mémoriser. */
        String newState = "";
    }

    private FirmwareReleases() {
    }

    /** Tag/nom du build roulant : « rolling », « develop », etc. */
    static boolean isDevelopTag(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("rolling") || lower.contains("develop");
    }

    /**
     * Parse la réponse de l'API GitHub (tableau de releases).
     * Tolérant aux champs absents ; brouillons ignorés. Lève
     * IllegalArgumentException si la forme est inattendue.
     */
    static List<Release> parse(String json) {
        Object root = MiniJson.parse(json);
        if (!(root instanceof List)) {
            throw new IllegalArgumentException("releases: tableau attendu");
        }
        List<Release> releases = new ArrayList<>();
        for (Object entry : (List<?>) root) {
            if (!(entry instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) entry;
            Release release = new Release();
            release.tag = asString(map.get("tag_name"));
            release.name = asString(map.get("name"));
            release.htmlUrl = asString(map.get("html_url"));
            release.prerelease = Boolean.TRUE.equals(map.get("prerelease"));
            release.draft = Boolean.TRUE.equals(map.get("draft"));
            release.publishedAtMillis = parseIso8601(asString(map.get("published_at")));
            release.updatedAtMillis = parseIso8601(asString(map.get("updated_at")));
            if (release.updatedAtMillis <= 0) {
                release.updatedAtMillis = release.publishedAtMillis;
            }
            release.assetsSignature = assetsSignature(map.get("assets"));
            if (release.draft) {
                continue;
            }
            if (release.tag.isEmpty() && release.name.isEmpty()) {
                continue;
            }
            releases.add(release);
        }
        return releases;
    }

    private static String assetsSignature(Object assets) {
        if (!(assets instanceof List)) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Object entry : (List<?>) assets) {
            if (!(entry instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> asset = (Map<String, Object>) entry;
            String name = asString(asset.get("name"));
            Object size = asset.get("size");
            long sizeValue = size instanceof Number
                    ? ((Number) size).longValue() : -1;
            String updated = asString(asset.get("updated_at"));
            parts.add(name + ":" + sizeValue + ":" + updated);
        }
        java.util.Collections.sort(parts);
        StringBuilder signature = new StringBuilder();
        for (String part : parts) {
            if (signature.length() > 0) {
                signature.append(',');
            }
            signature.append(part);
        }
        return signature.toString();
    }

    /**
     * Compare les releases reçues à l'état mémorisé.
     * État vide/null = première vérification : initialisation
     * silencieuse, aucune nouveauté signalée.
     * Plusieurs nouveautés d'un coup sont toutes rendues (l'UI les
     * regroupe en une notification).
     */
    static Diff diff(String knownState, List<Release> releases) {
        Diff diff = new Diff();
        Set<String> known = parseState(knownState);
        diff.initial = known.isEmpty();
        Set<String> current = new LinkedHashSet<>();
        for (Release release : releases) {
            String fingerprint = release.fingerprint();
            current.add(fingerprint);
            if (!diff.initial && !known.contains(fingerprint)) {
                diff.newReleases.add(release);
            }
        }
        // On mémorise l'état courant complet : une release retirée
        // puis republiée à l'identique renotifiera, ce qui est voulu.
        StringBuilder state = new StringBuilder();
        for (String fingerprint : current) {
            if (state.length() > 0) {
                state.append('\n');
            }
            state.append(fingerprint);
        }
        diff.newState = state.toString();
        return diff;
    }

    static Set<String> parseState(String state) {
        Set<String> fingerprints = new LinkedHashSet<>();
        if (state == null) {
            return fingerprints;
        }
        for (String line : state.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                fingerprints.add(trimmed);
            }
        }
        return fingerprints;
    }

    /** Dernière release numérotée (hors develop), ou null. */
    static Release latestNumbered(List<Release> releases) {
        for (Release release : releases) {
            if (!release.isDevelop()) {
                return release;
            }
        }
        return null;
    }

    /** Build de développement courant, ou null s'il est absent. */
    static Release developBuild(List<Release> releases) {
        for (Release release : releases) {
            if (release.isDevelop()) {
                return release;
            }
        }
        return null;
    }

    /**
     * Date ISO 8601 GitHub (« 2026-12-14T20:39:00Z ») en epoch ms.
     * Parseur manuel (pas de java.time, minSdk 26 le permettrait
     * mais le pur testable hors Android préfère du simple).
     * -1 si illisible.
     */
    static long parseIso8601(String text) {
        if (text == null || text.length() < 19) {
            return -1;
        }
        try {
            int year = Integer.parseInt(text.substring(0, 4));
            int month = Integer.parseInt(text.substring(5, 7));
            int day = Integer.parseInt(text.substring(8, 10));
            int hour = Integer.parseInt(text.substring(11, 13));
            int minute = Integer.parseInt(text.substring(14, 16));
            int second = Integer.parseInt(text.substring(17, 19));
            if (month < 1 || month > 12 || day < 1 || day > 31
                    || hour > 23 || minute > 59 || second > 60) {
                return -1;
            }
            long days = daysFromCivil(year, month, day);
            long millis = (((days * 24 + hour) * 60 + minute) * 60 + second) * 1000L;
            // Décalage éventuel +hh:mm / -hh:mm après les secondes.
            String rest = text.substring(19);
            if (rest.startsWith("+") || rest.startsWith("-")) {
                int sign = rest.startsWith("+") ? 1 : -1;
                String offset = rest.substring(1).replace(":", "");
                if (offset.length() >= 4) {
                    int offsetHours = Integer.parseInt(offset.substring(0, 2));
                    int offsetMinutes = Integer.parseInt(offset.substring(2, 4));
                    millis -= sign * (offsetHours * 60L + offsetMinutes) * 60_000L;
                }
            }
            return millis;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Jours depuis 1970-01-01 (algorithme civil de H. Hinnant). */
    private static long daysFromCivil(int year, int month, int day) {
        int y = month <= 2 ? year - 1 : year;
        int era = (y >= 0 ? y : y - 399) / 400;
        int yoe = y - era * 400;
        int mp = month > 2 ? month - 3 : month + 9;
        int doy = (153 * mp + 2) / 5 + day - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097L + doe - 719468L;
    }

    private static String asString(Object value) {
        return value instanceof String ? ((String) value).trim() : "";
    }
}
