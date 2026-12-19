package fr.fabrice.multiace;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Tests hors ligne de la logique pure des profils (sérialisation,
 * migration depuis l'adresse unique, réconciliation). PrinterProfiles
 * référence Context dans ses signatures : android.jar est nécessaire
 * à la compilation et sur le classpath d'exécution, mais aucun code
 * Android n'est exécuté.
 *
 *   ANDROID_JAR=~/.multiace-toolchain/android-sdk/platforms/android-35/android.jar
 *   javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $ANDROID_JAR \
 *       -classpath $ANDROID_JAR -d /tmp/multiace-test \
 *       src/fr/fabrice/multiace/MiniJson.java \
 *       src/fr/fabrice/multiace/AddressParser.java \
 *       src/fr/fabrice/multiace/PrinterStatus.java \
 *       src/fr/fabrice/multiace/ServerConfig.java \
 *       src/fr/fabrice/multiace/PrinterProfiles.java \
 *       tests/PrinterProfilesTest.java
 *   java -cp /tmp/multiace-test:$ANDROID_JAR fr.fabrice.multiace.PrinterProfilesTest
 */
public final class PrinterProfilesTest {

    private static int checks = 0;
    private static int failures = 0;

    // Adresses fictives de test, aucune machine réelle.
    private static final String URL_A = "http://192.0.2.10/multiace/";
    private static final String URL_B = "http://192.0.2.20/multiace/";

    public static void main(String[] args) {
        serialization();
        migration();
        reconciliation();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void serialization() {
        List<PrinterProfiles.Profile> profiles = Arrays.asList(
                new PrinterProfiles.Profile("id-1", "Atelier", URL_A),
                new PrinterProfiles.Profile("id-2", "Bureau \"2\" \\ nord", URL_B));
        String json = PrinterProfiles.serialize(profiles);
        List<PrinterProfiles.Profile> back = PrinterProfiles.parse(json);
        check("aller-retour 2 profils", back.equals(profiles));

        // Caractères spéciaux : guillemets, antislash, retours, tabulation,
        // unicode, caractère de contrôle.
        PrinterProfiles.Profile tricky = new PrinterProfiles.Profile(
                "id\t\"x\"", "Ligne1\nLigne2\r\n\t€\u0001", URL_A);
        List<PrinterProfiles.Profile> trickyBack = PrinterProfiles.parse(
                PrinterProfiles.serialize(Collections.singletonList(tricky)));
        check("échappement complet", trickyBack.size() == 1
                && trickyBack.get(0).equals(tricky));

        check("liste vide", PrinterProfiles.parse(
                PrinterProfiles.serialize(Collections.<PrinterProfiles.Profile>emptyList()))
                .isEmpty());
        check("null -> vide", PrinterProfiles.parse(null).isEmpty());
        check("vide -> vide", PrinterProfiles.parse("  ").isEmpty());
        check("corrompu -> vide", PrinterProfiles.parse("{pas du json").isEmpty());
        check("tableau nu toléré", PrinterProfiles.parse(
                "[{\"id\":\"a\",\"name\":\"A\",\"url\":\"" + URL_A + "\"}]").size() == 1);
        check("entrées invalides écartées", PrinterProfiles.parse(
                "{\"version\":1,\"profiles\":["
                        + "{\"id\":\"\",\"name\":\"X\",\"url\":\"" + URL_A + "\"},"
                        + "{\"id\":\"a\",\"name\":\"A\",\"url\":\"\"},"
                        + "{\"id\":\"b\",\"name\":\"B\",\"url\":\"" + URL_B + "\"},"
                        + "{\"id\":\"b\",\"name\":\"Doublon\",\"url\":\"" + URL_A + "\"}"
                        + "]}").size() == 1);
    }

    private static void migration() {
        // Aucun profil stocké + adresse héritée : profil « Snapmaker U1 ».
        PrinterProfiles.Reconciled migrated =
                PrinterProfiles.reconcile(null, null, URL_A);
        check("migration crée 1 profil", migrated.profiles.size() == 1);
        check("migration nom", PrinterProfiles.MIGRATED_NAME.equals(
                migrated.profiles.get(0).name));
        check("migration url", URL_A.equals(migrated.profiles.get(0).url));
        check("migration actif", migrated.profiles.get(0).id.equals(migrated.activeId));
        check("migration à persister", migrated.changed);

        // Ni profil ni adresse : premier lancement, rien.
        PrinterProfiles.Reconciled empty = PrinterProfiles.reconcile(null, null, null);
        check("premier lancement vide", empty.profiles.isEmpty()
                && empty.activeId == null && !empty.changed);

        // JSON corrompu + adresse héritée : on repart de l'adresse.
        PrinterProfiles.Reconciled corrupt =
                PrinterProfiles.reconcile("{corrompu", "ancien-id", URL_B);
        check("corrompu + héritée -> migration", corrupt.profiles.size() == 1
                && URL_B.equals(corrupt.profiles.get(0).url) && corrupt.changed);
    }

    private static void reconciliation() {
        List<PrinterProfiles.Profile> two = Arrays.asList(
                new PrinterProfiles.Profile("a", "Atelier", URL_A),
                new PrinterProfiles.Profile("b", "Bureau", URL_B));
        String json = PrinterProfiles.serialize(two);

        // État cohérent : rien à changer.
        PrinterProfiles.Reconciled steady = PrinterProfiles.reconcile(json, "b", URL_B);
        check("état cohérent inchangé", !steady.changed
                && "b".equals(steady.activeId) && steady.profiles.equals(two));

        // Actif inconnu/absent : réparation sur le premier profil.
        PrinterProfiles.Reconciled repaired = PrinterProfiles.reconcile(json, "zzz", URL_A);
        check("actif inconnu réparé", repaired.changed && "a".equals(repaired.activeId));
        PrinterProfiles.Reconciled noActive = PrinterProfiles.reconcile(json, null, URL_A);
        check("actif absent réparé", noActive.changed && "a".equals(noActive.activeId));

        // Écriture directe de server_url (ancien code) vers l'adresse
        // d'un autre profil : bascule d'actif.
        PrinterProfiles.Reconciled switched = PrinterProfiles.reconcile(json, "a", URL_B);
        check("server_url externe -> bascule", switched.changed
                && "b".equals(switched.activeId) && switched.profiles.equals(two));

        // Écriture directe vers une adresse nouvelle : l'actif est mis à jour.
        String urlC = "http://192.0.2.30/multiace/";
        PrinterProfiles.Reconciled updated = PrinterProfiles.reconcile(json, "a", urlC);
        check("server_url externe -> maj actif", updated.changed
                && "a".equals(updated.activeId)
                && urlC.equals(updated.profiles.get(0).url)
                && URL_B.equals(updated.profiles.get(1).url));

        // server_url absent alors que des profils existent : l'actif
        // reste, load() resynchronisera server_url.
        PrinterProfiles.Reconciled noLegacy = PrinterProfiles.reconcile(json, "b", null);
        check("sans server_url actif conservé", "b".equals(noLegacy.activeId));

        // URL stockée non normalisée : normalisée à la lecture.
        String rawJson = "{\"version\":1,\"profiles\":[{\"id\":\"a\","
                + "\"name\":\"Atelier\",\"url\":\"192.0.2.10\"}]}";
        PrinterProfiles.Reconciled normalized =
                PrinterProfiles.reconcile(rawJson, "a", URL_A);
        check("url stockée normalisée", normalized.changed
                && URL_A.equals(normalized.profiles.get(0).url));

        // Profil à URL invalide écarté ; s'il ne reste rien et qu'une
        // adresse héritée existe, migration.
        String badJson = "{\"version\":1,\"profiles\":[{\"id\":\"a\","
                + "\"name\":\"Cassé\",\"url\":\"pas une adresse\"}]}";
        PrinterProfiles.Reconciled bad = PrinterProfiles.reconcile(badJson, "a", URL_B);
        check("url invalide écartée + migration", bad.profiles.size() == 1
                && URL_B.equals(bad.profiles.get(0).url));
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC " + name);
        }
    }
}
