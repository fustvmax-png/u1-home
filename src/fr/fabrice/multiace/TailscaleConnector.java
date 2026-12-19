package fr.fabrice.multiace;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;

import java.net.InetAddress;

/**
 * Partie Android de la connexion Tailscale automatique (v4.1).
 *
 * L'application Android officielle Tailscale expose une commande
 * externe de connexion, sans ouvrir son interface :
 *   action  com.tailscale.ipn.CONNECT_VPN
 *   package com.tailscale.ipn
 *   récepteur com.tailscale.ipn.IPNReceiver (broadcast explicite)
 *   activité d'automatisation com.tailscale.ipn.AutomationActivity
 *            (même action, en repli si le broadcast reste sans effet)
 *
 * Conditions : Tailscale installé, connecté au compte et autorisé
 * comme VPN au moins une fois (sinon Android exige l'écran
 * d'autorisation, impossible à contourner). On n'envoie jamais
 * de commande de déconnexion.
 *
 * Détection d'un Tailscale actif : une interface réseau portant une
 * adresse du bloc 100.64.0.0/10 (ou IPv6 fd7a:115c:a1e0::/48).
 * Un réseau TRANSPORT_VPN sans adresse Tailscale = autre VPN.
 */
final class TailscaleConnector {

    static final String TAILSCALE_PACKAGE = "com.tailscale.ipn";
    static final String ACTION_CONNECT_VPN = "com.tailscale.ipn.CONNECT_VPN";
    private static final String RECEIVER_CLASS = "com.tailscale.ipn.IPNReceiver";
    private static final String AUTOMATION_CLASS =
            "com.tailscale.ipn.AutomationActivity";

    private static final String PREF_AUTO_CONNECT = "tailscale_auto_connect";

    private TailscaleConnector() {
    }

    /** Réglage « Connexion Tailscale automatique » (activé par défaut). */
    static boolean isAutoConnectEnabled(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE);
        return prefs.getBoolean(PREF_AUTO_CONNECT, true);
    }

    static void setAutoConnectEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_AUTO_CONNECT, enabled).apply();
    }

    static boolean isInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(TAILSCALE_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Une interface Tailscale (adresse 100.64.0.0/10) est-elle active ? */
    static boolean isTailscaleActive(Context context) {
        return scanNetworks(context)[0];
    }

    /** Un autre VPN (sans adresse Tailscale) est-il actif ? */
    static boolean isOtherVpnActive(Context context) {
        return scanNetworks(context)[1];
    }

    /**
     * Parcourt les réseaux : [0] = adresse Tailscale présente,
     * [1] = VPN actif sans adresse Tailscale. ACCESS_NETWORK_STATE
     * est déjà déclarée ; aucun droit supplémentaire.
     */
    private static boolean[] scanNetworks(Context context) {
        boolean tailscale = false;
        boolean otherVpn = false;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return new boolean[]{false, false};
            }
            Network[] networks = cm.getAllNetworks();
            if (networks == null) {
                return new boolean[]{false, false};
            }
            for (Network network : networks) {
                boolean networkIsTailscale = false;
                LinkProperties properties = cm.getLinkProperties(network);
                if (properties != null) {
                    for (LinkAddress linkAddress : properties.getLinkAddresses()) {
                        InetAddress address = linkAddress.getAddress();
                        if (address != null && TailscaleAutoConnect
                                .isTailscaleHost(address.getHostAddress())) {
                            networkIsTailscale = true;
                            break;
                        }
                    }
                }
                if (networkIsTailscale) {
                    tailscale = true;
                    continue;
                }
                NetworkCapabilities capabilities =
                        cm.getNetworkCapabilities(network);
                if (capabilities != null && capabilities.hasTransport(
                        NetworkCapabilities.TRANSPORT_VPN)) {
                    otherVpn = true;
                }
            }
        } catch (Exception ignored) {
            // Détection impossible : on ne bloque rien, la tentative
            // de connexion décidera (et son échec sera expliqué).
        }
        // Si Tailscale est actif, ce n'est pas « un autre VPN ».
        return new boolean[]{tailscale, otherVpn && !tailscale};
    }

    /**
     * Envoie la commande de connexion en broadcast explicite, sans
     * ouvrir l'interface Tailscale. True si l'envoi n'a pas échoué
     * (l'effet réel se vérifie en regardant l'interface apparaître).
     */
    static boolean sendConnectBroadcast(Context context) {
        try {
            Intent intent = new Intent(ACTION_CONNECT_VPN);
            intent.setComponent(new ComponentName(
                    TAILSCALE_PACKAGE, RECEIVER_CLASS));
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            context.sendBroadcast(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Repli : activité d'automatisation Tailscale, même action.
     * Peut faire apparaître brièvement Tailscale ; seulement si le
     * broadcast est resté sans effet après quelques secondes.
     */
    static boolean startAutomationActivity(Context context) {
        try {
            Intent intent = new Intent(ACTION_CONNECT_VPN);
            intent.setComponent(new ComponentName(
                    TAILSCALE_PACKAGE, AUTOMATION_CLASS));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Bouton « Ouvrir Tailscale » : l'application si elle est là,
     * sinon sa fiche Play Store (market://, repli navigateur).
     * True si quelque chose a pu être ouvert.
     */
    static boolean openTailscale(Context context) {
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(TAILSCALE_PACKAGE);
        if (launch != null) {
            try {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
                return true;
            } catch (Exception ignored) {
                // Tomber sur le Play Store ci-dessous.
            }
        }
        try {
            Intent market = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + TAILSCALE_PACKAGE));
            market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(market);
            return true;
        } catch (Exception ignored) {
            try {
                Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(
                        "https://play.google.com/store/apps/details?id="
                                + TAILSCALE_PACKAGE));
                web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(web);
                return true;
            } catch (Exception ignoredAgain) {
                return false;
            }
        }
    }
}
