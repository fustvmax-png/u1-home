package fr.fabrice.multiace;

import android.content.Context;

import java.util.Locale;
import java.util.Map;

/**
 * Langue de l'application (v10.2) : français / anglais.
 *
 * Le français reste la langue source : toutes les chaînes visibles
 * sont écrites en français dans le code et passent par {@link #t}
 * (fragments de phrases concaténées compris). En mode anglais, le
 * dictionnaire {@link I18nEn} traduit chaque fragment ; une chaîne
 * absente du dictionnaire est affichée telle quelle (jamais de
 * plantage, jamais de texte vide).
 *
 * Réglage Plus → Réglages → Langue : Auto (langue du téléphone,
 * anglais par défaut si ni français ni anglais), Français, English.
 * Le choix est conservé dans les préférences partagées, donc les
 * widgets, notifications et services suivent la même langue.
 */
public final class I18n {

    public static final String MODE_AUTO = "auto";
    public static final String MODE_FR = "fr";
    public static final String MODE_EN = "en";
    static final String PREF_LANGUAGE = "app_language";

    private static volatile boolean english;
    private static volatile String mode = MODE_AUTO;
    private static volatile Map<String, String> dictionary;

    private I18n() {
    }

    /**
     * À appeler au démarrage du processus (Application).
     * Sans choix enregistré, la langue par défaut vient du fichier
     * APK installé (meta-data u1home.default_language : fr pour
     * U1Home102FR.apk, en pour U1Home102EN.apk). Le réglage Langue
     * peut ensuite passer en Auto / Français / English, et ce choix
     * enregistré prime alors sur le fichier.
     */
    public static void init(Context context) {
        if (context != null) {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(
                            ServerConfig.PREFS, Context.MODE_PRIVATE);
            if (prefs.contains(PREF_LANGUAGE)) {
                mode = prefs.getString(PREF_LANGUAGE, MODE_AUTO);
            } else {
                mode = defaultModeFromApk(context);
            }
            if (mode == null) {
                mode = MODE_AUTO;
            }
        }
        english = resolveEnglish(mode, Locale.getDefault().getLanguage());
    }

    private static String defaultModeFromApk(Context context) {
        try {
            android.content.pm.ApplicationInfo info =
                    context.getPackageManager().getApplicationInfo(
                            context.getPackageName(),
                            android.content.pm.PackageManager
                                    .GET_META_DATA);
            if (info.metaData != null) {
                String value = info.metaData.getString(
                        "u1home.default_language");
                if (MODE_FR.equals(value) || MODE_EN.equals(value)) {
                    return value;
                }
            }
        } catch (Exception ignored) {
            // Repli Auto ci-dessous.
        }
        return MODE_AUTO;
    }

    /** Logique pure, testable hors Android. */
    static boolean resolveEnglish(String mode, String phoneLanguage) {
        if (MODE_EN.equals(mode)) {
            return true;
        }
        if (MODE_FR.equals(mode)) {
            return false;
        }
        // Auto : français si le téléphone est en français, sinon
        // anglais (langue la plus comprise pour les autres pays).
        return phoneLanguage == null
                || !"fr".equalsIgnoreCase(phoneLanguage);
    }

    public static String mode() {
        return mode;
    }

    public static boolean isEnglish() {
        return english;
    }

    /** Locale d'affichage (dates, nombres) selon la langue active. */
    public static Locale locale() {
        return english ? Locale.ENGLISH : Locale.FRANCE;
    }

    /** Enregistre le choix et l'applique immédiatement. */
    public static void setMode(Context context, String newMode) {
        mode = newMode == null ? MODE_AUTO : newMode;
        if (context != null) {
            context.getSharedPreferences(
                    ServerConfig.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(PREF_LANGUAGE, mode).apply();
        }
        english = resolveEnglish(mode, Locale.getDefault().getLanguage());
    }

    /** Traduit une chaîne (ou un fragment) si l'anglais est actif. */
    public static String t(String french) {
        if (!english || french == null || french.isEmpty()) {
            return french;
        }
        Map<String, String> map = dictionary;
        if (map == null) {
            map = I18nEn.build();
            dictionary = map;
        }
        String translated = map.get(french);
        return translated != null ? translated : french;
    }

    /** Traduit un tableau de libellés (copie, source inchangée). */
    public static CharSequence[] tArray(String[] french) {
        CharSequence[] out = new CharSequence[french.length];
        for (int i = 0; i < french.length; i++) {
            out[i] = t(french[i]);
        }
        return out;
    }

    /** Nombre d'entrées du dictionnaire (test de couverture). */
    static int dictionarySize() {
        Map<String, String> map = dictionary;
        if (map == null) {
            map = I18nEn.build();
            dictionary = map;
        }
        return map.size();
    }

    /** Force l'anglais pour les tests hors Android. */
    static void setEnglishForTest(boolean value) {
        english = value;
    }
}
