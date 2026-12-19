package fr.fabrice.multiace;

import java.util.Locale;

/**
 * Logique pure de la connexion Tailscale automatique (v4.1).
 *
 * Aucune dépendance Android : testable hors téléphone
 * (voir tests/TailscaleAutoConnectTest.java). La partie Android
 * (détection des interfaces, envoi de la commande à l'application
 * Tailscale) est dans TailscaleConnector.
 *
 * Une adresse est « Tailscale » si c'est une IPv4 du bloc CGNAT
 * 100.64.0.0/10 (100.64.x.x à 100.127.x.x, celui qu'attribue
 * Tailscale), un nom MagicDNS en *.ts.net, ou une IPv6 du préfixe
 * Tailscale fd7a:115c:a1e0::/48. Tout le reste (IP locale
 * 192.168.x.x, 10.x.x.x, nom .local…) ne déclenche rien.
 */
final class TailscaleAutoConnect {

    private TailscaleAutoConnect() {
    }

    /** Décision à prendre quand l'application passe au premier plan. */
    enum Decision {
        /** Rien à faire (réglage coupé, adresse locale, déjà connecté…). */
        NONE,
        /** Envoyer la commande de connexion à Tailscale. */
        CONNECT,
        /** Tailscale n'est pas installé : proposer le Play Store. */
        NOT_INSTALLED,
        /** Un autre VPN occupe le slot Android : ne pas le déloger. */
        OTHER_VPN
    }

    /**
     * Décision complète, dans l'ordre des garde-fous :
     * réglage activé, adresse Tailscale, pas déjà connecté, pas
     * d'autre VPN, Tailscale installé, une seule tentative par session.
     */
    static Decision decide(boolean settingEnabled, boolean tailscaleTarget,
                           boolean tailscaleActive, boolean otherVpnActive,
                           boolean tailscaleInstalled, boolean alreadyAttempted) {
        if (!settingEnabled || !tailscaleTarget || tailscaleActive) {
            return Decision.NONE;
        }
        if (otherVpnActive) {
            return Decision.OTHER_VPN;
        }
        if (!tailscaleInstalled) {
            return Decision.NOT_INSTALLED;
        }
        if (alreadyAttempted) {
            return Decision.NONE;
        }
        return Decision.CONNECT;
    }

    /**
     * Verrou « une seule tentative par lancement/session » : évite de
     * relancer la commande en boucle si la connexion échoue (compte
     * déconnecté, autorisation manquante…). Réarmé au prochain
     * lancement, au changement d'imprimante ou sur ↻ manuel.
     */
    static final class AttemptGate {
        private boolean attempted;

        /** True si la tentative est autorisée (et la consomme). */
        synchronized boolean tryAcquire() {
            if (attempted) {
                return false;
            }
            attempted = true;
            return true;
        }

        synchronized boolean hasAttempted() {
            return attempted;
        }

        synchronized void reset() {
            attempted = false;
        }
    }

    /** L'URL configurée vise-t-elle une adresse Tailscale ? */
    static boolean isTailscaleUrl(String serverUrl) {
        return serverUrl != null && isTailscaleHost(AddressParser.hostOf(serverUrl));
    }

    /** L'hôte (IP ou nom, sans port) est-il une adresse Tailscale ? */
    static boolean isTailscaleHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if (h.isEmpty()) {
            return false;
        }
        if (h.contains(":")) {
            return isTailscaleIpv6(h);
        }
        if (isIpv4(h)) {
            return isCgnatIpv4(h);
        }
        // Nom MagicDNS : machine.tailnet.ts.net
        return h.endsWith(".ts.net");
    }

    /** IPv4 dans 100.64.0.0/10 (second octet 64 à 127). */
    static boolean isCgnatIpv4(String ip) {
        int[] octets = parseIpv4(ip);
        return octets != null && octets[0] == 100
                && octets[1] >= 64 && octets[1] <= 127;
    }

    /** IPv6 du préfixe Tailscale fd7a:115c:a1e0::/48. */
    static boolean isTailscaleIpv6(String ip) {
        if (ip == null) {
            return false;
        }
        String h = ip.trim().toLowerCase(Locale.ROOT);
        // Formes compressées usuelles du préfixe.
        return h.startsWith("fd7a:115c:a1e0:")
                || h.equals("fd7a:115c:a1e0::")
                || h.startsWith("fd7a:115c:a1e0::");
    }

    private static boolean isIpv4(String host) {
        return parseIpv4(host) != null;
    }

    private static int[] parseIpv4(String ip) {
        if (ip == null) {
            return null;
        }
        String[] parts = ip.trim().split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            for (int j = 0; j < part.length(); j++) {
                if (!Character.isDigit(part.charAt(j))) {
                    return null;
                }
            }
            try {
                octets[i] = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return null;
            }
            if (octets[i] < 0 || octets[i] > 255) {
                return null;
            }
        }
        return octets;
    }
}
