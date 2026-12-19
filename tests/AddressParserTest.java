package fr.fabrice.multiace;

/**
 * Tests hors ligne de la validation d'adresse (aucun Android requis).
 *
 * Lancer depuis la racine du projet :
 *   javac -d /tmp/multiace-test src/fr/fabrice/multiace/AddressParser.java \
 *       tests/AddressParserTest.java
 *   java -cp /tmp/multiace-test fr.fabrice.multiace.AddressParserTest
 */
public final class AddressParserTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        // --- Entrées valides -> URL normalisée attendue
        expect("192.168.1.50", "http://192.168.1.50/multiace/");
        expect("  192.168.1.50  ", "http://192.168.1.50/multiace/");
        expect("100.64.0.10", "http://100.64.0.10/multiace/");
        expect("10.0.0.5", "http://10.0.0.5/multiace/");
        expect("192.168.1.50:8080", "http://192.168.1.50:8080/multiace/");
        expect("http://192.168.1.50", "http://192.168.1.50/multiace/");
        expect("http://192.168.1.50/", "http://192.168.1.50/multiace/");
        expect("https://192.168.1.50", "https://192.168.1.50/multiace/");
        expect("https://imprimante.local:8443", "https://imprimante.local:8443/multiace/");
        expect("snapmaker.local", "http://snapmaker.local/multiace/");
        expect("mon-imprimante", "http://mon-imprimante/multiace/");
        expect("HTTP://Snapmaker.LOCAL", "http://snapmaker.local/multiace/");
        expect("http://192.168.1.50/multiace/", "http://192.168.1.50/multiace/");
        expect("http://192.168.1.50/multiace", "http://192.168.1.50/multiace/");
        expect("[fe80::1]", "http://[fe80::1]/multiace/");

        // --- Entrées invalides -> null
        expectInvalid(null);
        expectInvalid("");
        expectInvalid("   ");
        expectInvalid("999.1.1.1");
        expectInvalid("192.168.1");
        expectInvalid("192.168.1.1.1");
        expectInvalid("192.168.01.1");
        expectInvalid("192.168.1.50:0");
        expectInvalid("192.168.1.50:99999");
        expectInvalid("192.168.1.50:abc");
        expectInvalid("ftp://192.168.1.50");
        expectInvalid("http://");
        expectInvalid("http://192.168.1.50 avec espace");
        expectInvalid("192.168.1.50 /multiace/");
        expectInvalid("utilisateur:motdepasse@192.168.1.50");
        expectInvalid("http://192.168.1.50/?printer=abc");
        expectInvalid("-imprimante.local");
        expectInvalid("imprimante..local");
        expectInvalid(".imprimante.local");

        // --- Origine / affichage
        checkEquals("http://192.168.1.50:8080",
                AddressParser.originOf("http://192.168.1.50:8080/multiace/"));
        checkEquals("192.168.1.50:8080",
                AddressParser.displayAddress("http://192.168.1.50:8080/multiace/"));
        checkEquals("192.168.1.50",
                AddressParser.displayAddress("http://192.168.1.50/multiace/"));
        checkEquals("https://imprimante.local",
                AddressParser.displayAddress("https://imprimante.local/multiace/"));
        // Réenregistrer la forme affichée redonne la même URL.
        expect(AddressParser.displayAddress("http://192.168.1.50:8080/multiace/"),
                "http://192.168.1.50:8080/multiace/");
        expect(AddressParser.displayAddress("https://imprimante.local/multiace/"),
                "https://imprimante.local/multiace/");

        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
        System.out.println("TOUS LES TESTS PASSENT");
    }

    private static void expect(String input, String expected) {
        checks++;
        String actual = AddressParser.normalize(input);
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("ÉCHEC normalize(" + input + ") = " + actual
                    + ", attendu " + expected);
        }
    }

    private static void expectInvalid(String input) {
        checks++;
        String actual = AddressParser.normalize(input);
        if (actual != null) {
            failures++;
            System.out.println("ÉCHEC normalize(" + input + ") = " + actual
                    + ", attendu null");
        }
    }

    private static void checkEquals(String expected, String actual) {
        checks++;
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("ÉCHEC : " + actual + ", attendu " + expected);
        }
    }
}
