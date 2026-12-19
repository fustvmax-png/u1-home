package fr.fabrice.multiace;

import java.net.URI;
import java.util.Locale;

/**
 * Analyse et validation de l'adresse d'imprimante saisie par l'utilisateur.
 *
 * Aucune dépendance Android : cette classe est testable hors téléphone
 * (voir tests/AddressParserTest.java).
 *
 * Entrées acceptées, par exemple :
 *   192.168.1.50            (IP locale)
 *   100.64.0.10             (IP Tailscale)
 *   192.168.1.50:8080       (avec port)
 *   http://192.168.1.50
 *   https://imprimante.local
 *   snapmaker.local         (nom d'hôte)
 *   http://192.168.1.50/multiace/   (chemin explicite conservé)
 *
 * Le résultat est toujours une URL complète vers la page MultiACE,
 * sauf si l'utilisateur a fourni un chemin explicite non vide.
 */
final class AddressParser {

    static final String MULTIACE_PATH = "/multiace/";

    private AddressParser() {
    }

    /** URL normalisée, ou null si l'adresse saisie est invalide. */
    static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String input = raw.trim();
        if (input.isEmpty() || containsWhitespace(input)) {
            return null;
        }
        String url = input.contains("://") ? input : "http://" + input;
        final URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return null;
        }
        // Pas d'identifiants intégrés, pas de requête ni de fragment :
        // l'adresse d'une imprimante n'en a pas besoin.
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            return null;
        }
        String host = stripBrackets(uri.getHost());
        if (host == null || !isValidHost(host)) {
            return null;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            path = MULTIACE_PATH;
        } else if (!path.endsWith("/")) {
            path = path + "/";
        }
        StringBuilder out = new StringBuilder();
        out.append(scheme.toLowerCase(Locale.ROOT)).append("://");
        if (host.contains(":")) {
            out.append('[').append(host.toLowerCase(Locale.ROOT)).append(']');
        } else {
            out.append(host.toLowerCase(Locale.ROOT));
        }
        if (port != -1) {
            out.append(':').append(port);
        }
        out.append(path);
        return out.toString();
    }

    static boolean isValid(String raw) {
        return normalize(raw) != null;
    }

    /** Origine (schéma://hôte[:port]) d'une URL déjà normalisée, ou null. */
    static String originOf(String normalizedUrl) {
        if (normalizedUrl == null) {
            return null;
        }
        try {
            URI uri = new URI(normalizedUrl);
            String scheme = uri.getScheme();
            String host = stripBrackets(uri.getHost());
            if (scheme == null || host == null) {
                return null;
            }
            StringBuilder origin = new StringBuilder();
            origin.append(scheme.toLowerCase(Locale.ROOT)).append("://");
            if (host.contains(":")) {
                origin.append('[').append(host).append(']');
            } else {
                origin.append(host);
            }
            if (uri.getPort() != -1) {
                origin.append(':').append(uri.getPort());
            }
            return origin.toString();
        } catch (Exception e) {
            return null;
        }
    }

    static String hostOf(String normalizedUrl) {
        if (normalizedUrl == null) {
            return "";
        }
        try {
            String host = stripBrackets(new URI(normalizedUrl).getHost());
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** Forme courte à réafficher dans les Réglages : hôte[:port]. */
    static String displayAddress(String normalizedUrl) {
        String origin = originOf(normalizedUrl);
        if (origin == null) {
            return normalizedUrl == null ? "" : normalizedUrl;
        }
        int schemeEnd = origin.indexOf("://");
        String hostPort = schemeEnd >= 0 ? origin.substring(schemeEnd + 3) : origin;
        // Conserver https:// pour ne pas perdre le schéma en réenregistrant.
        if (origin.startsWith("https://")) {
            return origin;
        }
        return hostPort;
    }

    /** Certains parseurs URI conservent les crochets IPv6 dans l'hôte. */
    private static String stripBrackets(String host) {
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidHost(String host) {
        if (host.isEmpty() || host.length() > 253) {
            return false;
        }
        if (host.contains(":")) {
            // Adresse IPv6 (déjà validée syntaxiquement par URI).
            return host.matches("[0-9a-fA-F:]+");
        }
        if (isNumericDotted(host)) {
            return isValidIpv4(host);
        }
        // Nom d'hôte : étiquettes alphanumériques séparées par des points,
        // tiret autorisé à l'intérieur d'une étiquette.
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            return false;
        }
        String[] labels = host.split("\\.");
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")
                    || !label.matches("[A-Za-z0-9-]+")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNumericDotted(String host) {
        boolean hasDot = false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '.') {
                hasDot = true;
            } else if (!Character.isDigit(c)) {
                return false;
            }
        }
        return hasDot;
    }

    private static boolean isValidIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            // Refuser les zéros en tête ambigus (« 010 ») sauf « 0 » seul.
            if (part.length() > 1 && part.startsWith("0")) {
                return false;
            }
            final int value;
            try {
                value = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return false;
            }
            if (value < 0 || value > 255) {
                return false;
            }
        }
        return true;
    }
}
