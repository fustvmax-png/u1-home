package fr.fabrice.multiace;

/**
 * Tests hors ligne de la connexion Tailscale automatique (v4.1) :
 * détection d'adresse Tailscale, décision de déclenchement et
 * verrou « une seule tentative par session ». Aucune dépendance
 * Android dans la logique testée.
 *
 *   javac -encoding UTF-8 -d /tmp/multiace-test \
 *       src/fr/fabrice/multiace/AddressParser.java \
 *       src/fr/fabrice/multiace/TailscaleAutoConnect.java \
 *       tests/TailscaleAutoConnectTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.TailscaleAutoConnectTest
 */
public final class TailscaleAutoConnectTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        detection();
        decision();
        gate();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void detection() {
        // Bloc CGNAT Tailscale 100.64.0.0/10 : bornes incluses.
        check("100.64.0.1 Tailscale", TailscaleAutoConnect.isTailscaleHost("100.64.0.1"));
        check("100.100.1.2 Tailscale", TailscaleAutoConnect.isTailscaleHost("100.100.1.2"));
        check("100.127.255.254 Tailscale",
                TailscaleAutoConnect.isTailscaleHost("100.127.255.254"));
        check("100.63.255.255 hors plage",
                !TailscaleAutoConnect.isTailscaleHost("100.63.255.255"));
        check("100.128.0.1 hors plage",
                !TailscaleAutoConnect.isTailscaleHost("100.128.0.1"));
        check("100.0.0.1 hors plage",
                !TailscaleAutoConnect.isTailscaleHost("100.0.0.1"));

        // Adresses locales : ne rien déclencher.
        check("192.168.1.50 locale", !TailscaleAutoConnect.isTailscaleHost("192.168.1.50"));
        check("10.0.0.5 locale", !TailscaleAutoConnect.isTailscaleHost("10.0.0.5"));
        check("172.16.0.5 locale", !TailscaleAutoConnect.isTailscaleHost("172.16.0.5"));
        check("8.8.8.8 publique", !TailscaleAutoConnect.isTailscaleHost("8.8.8.8"));
        check("snapmaker.local", !TailscaleAutoConnect.isTailscaleHost("snapmaker.local"));
        check("imprimante maison", !TailscaleAutoConnect.isTailscaleHost("imprimante"));

        // MagicDNS.
        check("u1.tail1234.ts.net",
                TailscaleAutoConnect.isTailscaleHost("u1.tail1234.ts.net"));
        check("U1.TAIL1234.TS.NET majuscules",
                TailscaleAutoConnect.isTailscaleHost("U1.TAIL1234.TS.NET"));
        check("ts.net nu refusé", !TailscaleAutoConnect.isTailscaleHost("ts.net"));
        check("faux-ts.net refusé", !TailscaleAutoConnect.isTailscaleHost("faux-ts.net"));
        check("ts.net.evil.com refusé",
                !TailscaleAutoConnect.isTailscaleHost("u1.ts.net.evil.com"));

        // IPv6 Tailscale.
        check("fd7a:115c:a1e0::1",
                TailscaleAutoConnect.isTailscaleHost("fd7a:115c:a1e0::1"));
        check("[fd7a:115c:a1e0::1] crochets",
                TailscaleAutoConnect.isTailscaleHost("[fd7a:115c:a1e0::1]"));
        check("fe80::1 lien local", !TailscaleAutoConnect.isTailscaleHost("fe80::1"));
        check("fd00::1 autre ULA", !TailscaleAutoConnect.isTailscaleHost("fd00::1"));

        // Entrées invalides.
        check("null", !TailscaleAutoConnect.isTailscaleHost(null));
        check("vide", !TailscaleAutoConnect.isTailscaleHost(""));
        check("100.64.0 incomplet", !TailscaleAutoConnect.isTailscaleHost("100.64.0"));
        check("100.64.0.999 invalide",
                !TailscaleAutoConnect.isTailscaleHost("100.64.0.999"));
        check("100.64.0.1.5 invalide",
                !TailscaleAutoConnect.isTailscaleHost("100.64.0.1.5"));

        // URL configurées complètes.
        check("URL Tailscale", TailscaleAutoConnect.isTailscaleUrl(
                "http://100.64.0.10/multiace/"));
        check("URL Tailscale port", TailscaleAutoConnect.isTailscaleUrl(
                "http://100.64.0.10:8080/multiace/"));
        check("URL MagicDNS", TailscaleAutoConnect.isTailscaleUrl(
                "http://u1.tail1234.ts.net/multiace/"));
        check("URL locale", !TailscaleAutoConnect.isTailscaleUrl(
                "http://192.168.1.50/multiace/"));
        check("URL null", !TailscaleAutoConnect.isTailscaleUrl(null));
    }

    private static void decision() {
        // Cas nominal : tout est réuni.
        check("connecter", TailscaleAutoConnect.decide(
                true, true, false, false, true, false)
                == TailscaleAutoConnect.Decision.CONNECT);
        // Garde-fous, un par un.
        check("réglage coupé", TailscaleAutoConnect.decide(
                false, true, false, false, true, false)
                == TailscaleAutoConnect.Decision.NONE);
        check("adresse locale", TailscaleAutoConnect.decide(
                true, false, false, false, true, false)
                == TailscaleAutoConnect.Decision.NONE);
        check("déjà connecté", TailscaleAutoConnect.decide(
                true, true, true, false, true, false)
                == TailscaleAutoConnect.Decision.NONE);
        check("autre VPN", TailscaleAutoConnect.decide(
                true, true, false, true, true, false)
                == TailscaleAutoConnect.Decision.OTHER_VPN);
        check("non installé", TailscaleAutoConnect.decide(
                true, true, false, false, false, false)
                == TailscaleAutoConnect.Decision.NOT_INSTALLED);
        check("déjà tenté cette session", TailscaleAutoConnect.decide(
                true, true, false, false, true, true)
                == TailscaleAutoConnect.Decision.NONE);
        // Priorités : déjà connecté prime sur tout ; autre VPN prime
        // sur non installé (message le plus utile d'abord).
        check("connecté prime", TailscaleAutoConnect.decide(
                true, true, true, true, false, false)
                == TailscaleAutoConnect.Decision.NONE);
        check("autre VPN prime sur absent", TailscaleAutoConnect.decide(
                true, true, false, true, false, false)
                == TailscaleAutoConnect.Decision.OTHER_VPN);
    }

    private static void gate() {
        TailscaleAutoConnect.AttemptGate gate =
                new TailscaleAutoConnect.AttemptGate();
        check("première tentative autorisée", gate.tryAcquire());
        check("tentative consommée", gate.hasAttempted());
        check("deuxième tentative refusée", !gate.tryAcquire());
        check("toujours refusée", !gate.tryAcquire());
        gate.reset();
        check("réarmé après reset", !gate.hasAttempted());
        check("tentative après reset", gate.tryAcquire());
    }

    private static void check(String label, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
