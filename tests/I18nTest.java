package fr.fabrice.multiace;

/** Tests langue v10.2 : Auto/FR/EN, dictionnaire, couverture. */
public final class I18nTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        // Résolution du mode.
        check("Auto + téléphone FR -> français",
                !I18n.resolveEnglish(I18n.MODE_AUTO, "fr"));
        check("Auto + téléphone EN -> anglais",
                I18n.resolveEnglish(I18n.MODE_AUTO, "en"));
        check("Auto + autre langue -> anglais",
                I18n.resolveEnglish(I18n.MODE_AUTO, "de"));
        check("Forcé FR sur téléphone EN -> français",
                !I18n.resolveEnglish(I18n.MODE_FR, "en"));
        check("Forcé EN sur téléphone FR -> anglais",
                I18n.resolveEnglish(I18n.MODE_EN, "fr"));

        // Français : inchangé.
        I18n.setEnglishForTest(false);
        check("FR Accueil inchangé", "Accueil".equals(I18n.t("Accueil")));
        check("FR phrase inchangée",
                "Plateau libre et propre ?".equals(
                        I18n.t("Plateau libre et propre ?")));
        check("FR null", I18n.t(null) == null);

        // Anglais : écrans principaux.
        I18n.setEnglishForTest(true);
        check("EN Accueil", "Home".equals(I18n.t("Accueil")));
        check("EN Fichiers", "Files".equals(I18n.t("Fichiers")));
        check("EN Trancher", "Slice".equals(I18n.t("Trancher")));
        check("EN Plus", "More".equals(I18n.t("Plus")));
        check("EN Réglages", "Settings".equals(I18n.t("Réglages")));
        check("EN Annuler", "Cancel".equals(I18n.t("Annuler")));
        check("EN plateau",
                I18n.t("Plateau libre et propre ?").contains("clear"));
        check("EN inconnu inchangé",
                "XYZ123".equals(I18n.t("XYZ123")));
        check("EN unités", "MB".equals(I18n.t("Mo")));
        check("EN couleurs", "White".equals(I18n.t("Blanc"))
                && "Dark blue".equals(I18n.t("Bleu foncé")));
        CharSequence[] colors = I18n.tArray(
                ToolheadFilamentLogic.COLOR_NAMES);
        check("EN tableau couleurs", colors.length > 0
                && "White".equals(colors[0].toString()));

        check("EN MakerWorld seulement + bouton projet + Mes bobines",
                "Print a project".equals(I18n.t("Imprimer un projet"))
                        && "My spools".equals(
                                I18n.t("Mes bobines"))
                        && "Quantity?".equals(I18n.t("Quantité ?"))
                        && "I downloaded it: import the file".equals(
                                I18n.t("J’ai téléchargé : importer le fichier"))
                        && I18n.t("Récupère un modèle MakerWorld, ou importe un fichier.")
                                .contains("MakerWorld"));

        // Mise à jour : asset FR ou EN selon la langue active.
        String json = "{\"tag_name\":\"v10.2\",\"name\":\"U1 Home v10.2\","
                + "\"body\":\"notes\",\"html_url\":"
                + "\"https://github.com/x/y/releases/tag/v10.2\","
                + "\"assets\":["
                + "{\"name\":\"U1Home102FR.apk\",\"size\":10,"
                + "\"browser_download_url\":\"https://example.com/fr.apk\"},"
                + "{\"name\":\"U1Home102EN.apk\",\"size\":11,"
                + "\"browser_download_url\":\"https://example.com/en.apk\"}]}";
        I18n.setEnglishForTest(true);
        check("update EN choisit EN.apk",
                "U1Home102EN.apk".equals(
                        AppUpdateLogic.parseRelease(json).apkName));
        I18n.setEnglishForTest(false);
        check("update FR choisit FR.apk",
                "U1Home102FR.apk".equals(
                        AppUpdateLogic.parseRelease(json).apkName));
        I18n.setEnglishForTest(true);

        // Couverture du dictionnaire.
        check("dictionnaire > 1200 entrées",
                I18n.dictionarySize() > 1200);
        check("locale EN", "en".equals(I18n.locale().getLanguage()));
        I18n.setEnglishForTest(false);
        check("locale FR", "fr".equals(I18n.locale().getLanguage()));

        System.out.println(checks + " vérifications, " + failures
                + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + label);
        }
    }
}
