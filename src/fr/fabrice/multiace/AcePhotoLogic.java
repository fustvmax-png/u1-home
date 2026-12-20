package fr.fabrice.multiace;

import java.util.Locale;

/**
 * Géométrie et libellés de la photo ACE de l'onglet MultiACE.
 * Photo de base recadrée 1160x750 (res/drawable-nodpi/ace_photo.jpg) :
 * les 4 bobines y sont centrées aux fractions ci-dessous, mesurées
 * sur l'image validée. Sans dépendance Android : testé hors ligne.
 */
final class AcePhotoLogic {

    private AcePhotoLogic() {
    }

    static final float PHOTO_ASPECT = 750f / 1160f; // hauteur / largeur

    /** Centres horizontaux des 4 bobines (fraction de la largeur). */
    static final float[] SPOOL_CENTER_X = {0.211f, 0.405f, 0.621f, 0.799f};
    /** Bande verticale des bobines (fraction de la hauteur). */
    static final float SPOOL_TOP = 0.165f;
    static final float SPOOL_BOTTOM = 0.497f;
    /**
     * Emprise complète de chaque compartiment sur la photo, reflets
     * des bobines d'exemple compris. Le fond opaque dessiné dans
     * cette emprise empêche toute couleur d'exemple de transparaître
     * (cause du défaut v7.4 : voile semi-transparent mélangé à la
     * photo, vert sur rouge donnant brun, beige sur bleu donnant bleu).
     */
    static final float[] BAY_LEFT = {0.102f, 0.318f, 0.532f, 0.722f};
    static final float[] BAY_RIGHT = {0.312f, 0.518f, 0.716f, 0.900f};
    static final float BAY_TOP = 0.105f;
    static final float BAY_BOTTOM = 0.502f;
    /** Emprise complète de la bobine dessinée (flasques compris). */
    static final float[] SPOOL_LEFT = {0.132f, 0.345f, 0.552f, 0.730f};
    static final float[] SPOOL_RIGHT = {0.290f, 0.465f, 0.690f, 0.868f};
    /** Retrait horizontal du corps filament entre les flasques. */
    static final float FILAMENT_INSET = 0.014f;

    /** Rendu d'un emplacement : toujours opaque, jamais un voile. */
    static final int RENDER_KNOWN = 0;
    static final int RENDER_EMPTY = 1;
    static final int RENDER_UNKNOWN = 2;
    static final int RENDER_ALPHA = 255;
    static final int UNKNOWN_RGB = 0x8A8D91;
    static final int EMPTY_RGB = 0x11151C;

    static int renderKind(boolean empty, String color) {
        if (empty) {
            return RENDER_EMPTY;
        }
        return AceStateParser.normalizeColor(color).isEmpty()
                ? RENDER_UNKNOWN : RENDER_KNOWN;
    }

    /** Couleur RGB pleine à dessiner (sans canal alpha). */
    static int renderRgb(boolean empty, String color) {
        int kind = renderKind(empty, color);
        if (kind == RENDER_EMPTY) {
            return EMPTY_RGB;
        }
        if (kind == RENDER_UNKNOWN) {
            return UNKNOWN_RGB;
        }
        return Integer.parseInt(
                AceStateParser.normalizeColor(color).substring(1), 16);
    }

    /**
     * Zone tactile large d'un emplacement : tout le compartiment de
     * la bobine plus son étiquette dessous. Les frontières sont les
     * milieux entre centres voisins, donc aucun trou entre bobines.
     */
    static final float TOUCH_TOP = 0.06f;
    static final float TOUCH_BOTTOM = 0.60f;
    static final float TOUCH_LEFT = 0.06f;
    static final float TOUCH_RIGHT = 0.94f;
    private static final float[] TOUCH_BOUNDARY_X = {0.308f, 0.513f, 0.710f};

    /** Emplacement touché (0..3) ou -1 si hors des bobines/étiquettes. */
    static int slotAt(float fractionX, float fractionY) {
        if (fractionY < TOUCH_TOP || fractionY > TOUCH_BOTTOM
                || fractionX < TOUCH_LEFT || fractionX > TOUCH_RIGHT) {
            return -1;
        }
        for (int i = 0; i < TOUCH_BOUNDARY_X.length; i++) {
            if (fractionX < TOUCH_BOUNDARY_X[i]) {
                return i;
            }
        }
        return 3;
    }

    /**
     * Séquence tactile complète, testable hors ligne. Cause du bug
     * v7.4 : la vue ne consommait pas ACTION_DOWN, Android ne lui
     * livrait donc jamais ACTION_UP et le panneau ne s'ouvrait pas.
     * La vue consomme désormais DOWN (surbrillance immédiate) puis
     * valide au UP sur le même emplacement.
     */
    static final class TouchTracker {
        private int downSlot = -1;

        /** Retourne l'emplacement à surligner, ou -1. */
        int onDown(float fractionX, float fractionY) {
            downSlot = slotAt(fractionX, fractionY);
            return downSlot;
        }

        /** Retourne l'emplacement à ouvrir, ou -1 si geste annulé. */
        int onUp(float fractionX, float fractionY) {
            int slot = slotAt(fractionX, fractionY);
            int result = slot >= 0 && slot == downSlot ? slot : -1;
            downSlot = -1;
            return result;
        }

        void onCancel() {
            downSlot = -1;
        }

        int pressedSlot() {
            return downSlot;
        }
    }

    /**
     * Étiquette sous une bobine : « T3 · PETG », « 2 · Vide »…
     * headFed = tête alimentée par l'emplacement, ou -1.
     */
    /**
     * « En action » = bobine de la tête active pendant une
     * impression en cours seulement. Une bobine chargée sur une
     * autre tête garde son badge T, sans « En action » ni cadre
     * emeraude fort (capture Fabrice : gris T1 et vert foncé T4
     * marqués en action alors que l'impression était verte seule).
     */
    static boolean inAction(int headFed, boolean printActive,
                            int activeHead) {
        return printActive && headFed >= 0 && headFed == activeHead;
    }

    /** Nom simple d'une bobine : marque + nom, sans PLA/En stock répétés. */
    static String spoolName(String brand, String subtype, String material) {
        String b = brand == null ? "" : brand.trim();
        String n = subtype == null ? "" : subtype.trim();
        if (!b.isEmpty() && !n.isEmpty()
                && !n.toLowerCase(java.util.Locale.ROOT)
                        .startsWith(b.toLowerCase(java.util.Locale.ROOT))) {
            return b + " " + n;
        }
        if (!n.isEmpty()) return n;
        if (!b.isEmpty()) return b;
        return material == null ? "" : material.trim();
    }

    static String spoolLabel(int displaySlot, String material,
                             boolean empty, int headFed) {
        return spoolLabel(displaySlot, material, empty, headFed, false);
    }

    static String spoolLabel(int displaySlot, String material,
                             boolean empty, int headFed,
                             boolean colorUnknown) {
        return spoolLabel(displaySlot, material, empty, headFed,
                colorUnknown, Double.NaN, Double.NaN);
    }

    /**
     * Quantité restante comme la page web, sans surcharger
     * l'étiquette : le pourcentage s'il est connu, sinon les
     * grammes, sinon rien (jamais de chiffre inventé).
     */
    static String quantityLabel(double remainingPercent,
                                double remainingGrams) {
        if (!Double.isNaN(remainingPercent) && remainingPercent >= 0) {
            return Math.round(Math.min(100.0, remainingPercent)) + " %";
        }
        if (!Double.isNaN(remainingGrams) && remainingGrams >= 0) {
            return Math.round(remainingGrams) + " g";
        }
        return "";
    }

    /** Quantité complète pour le panneau bobine : « 94 % · 942 g ». */
    static String quantityDetail(double remainingPercent,
                                 double remainingGrams) {
        StringBuilder sb = new StringBuilder();
        if (!Double.isNaN(remainingPercent) && remainingPercent >= 0) {
            sb.append(Math.round(Math.min(100.0, remainingPercent)))
                    .append(" %");
        }
        if (!Double.isNaN(remainingGrams) && remainingGrams >= 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(Math.round(remainingGrams)).append(" g");
        }
        return sb.toString();
    }

    static String spoolLabel(int displaySlot, String material,
                             boolean empty, int headFed,
                             boolean colorUnknown,
                             double remainingPercent,
                             double remainingGrams) {
        StringBuilder sb = new StringBuilder();
        if (headFed >= 0) {
            sb.append('T').append(headFed + 1);
        } else {
            sb.append(displaySlot);
        }
        if (empty) {
            sb.append(I18n.t(" · Vide"));
        } else {
            if (material != null && !material.isEmpty()) {
                sb.append(" · ").append(material);
            }
            // Stock visible (v10.6) : % ET grammes quand connus.
            String quantity = quantityDetail(remainingPercent,
                    remainingGrams);
            if (!quantity.isEmpty()) {
                sb.append(" · ").append(quantity);
            }
            if (colorUnknown) {
                sb.append(I18n.t(" · Couleur ?"));
            }
        }
        return sb.toString();
    }

    /**
     * Touche visible sous chaque bobine de la photo (v7.7, demande
     * de Fabrice : « ajouter les touche charge et décharger »,
     * comme les boutons Load de la page web). Une touche par
     * emplacement, selon l'état : Charger si une bobine est
     * présente, Décharger si elle alimente une tête, Vide grisé
     * sinon. Jamais de commande pour un emplacement vide/absent,
     * pendant un échange ou pendant une commande en cours.
     */
    static final int ACTION_LOAD = 0;
    static final int ACTION_UNLOAD = 1;
    static final int ACTION_NONE = 2;

    static final class SlotAction {
        final int kind;
        final String label;
        final boolean enabled;
        /** Raison affichée/annoncée si la touche est inactive. */
        final String reason;

        SlotAction(int kind, String label, boolean enabled, String reason) {
            this.kind = kind;
            this.label = label;
            this.enabled = enabled;
            this.reason = reason;
        }
    }

    static SlotAction slotAction(boolean slotReported, boolean empty,
                                 int headFed, boolean swapInProgress,
                                 boolean commandInFlight,
                                 boolean aceConnected) {
        if (!slotReported) {
            return new SlotAction(ACTION_NONE, "—", false,
                    I18n.t("Emplacement pas encore signalé par cet ACE."));
        }
        if (empty) {
            return new SlotAction(ACTION_NONE, I18n.t("Vide"), false,
                    I18n.t("Emplacement vide : rien à charger."));
        }
        boolean unload = headFed >= 0;
        String label = unload ? I18n.t("↑ Décharger") : I18n.t("↓ Charger");
        if (!aceConnected) {
            return new SlotAction(unload ? ACTION_UNLOAD : ACTION_LOAD,
                    label, false, I18n.t("ACE non connecté."));
        }
        if (swapInProgress) {
            return new SlotAction(unload ? ACTION_UNLOAD : ACTION_LOAD,
                    label, false, I18n.t("Échange en cours."));
        }
        if (commandInFlight) {
            return new SlotAction(unload ? ACTION_UNLOAD : ACTION_LOAD,
                    label, false, I18n.t("Commande déjà en cours."));
        }
        return new SlotAction(unload ? ACTION_UNLOAD : ACTION_LOAD,
                label, true, "");
    }

    /**
     * Anti-double-tap : un second toucher charger/décharger dans
     * la fenêtre est ignoré (le temps que la confirmation ou la
     * commande prenne le relais, commandInFlight ensuite).
     */
    static final long TAP_DEBOUNCE_MS = 1200;

    static boolean tapAccepted(long lastTapMs, long nowMs) {
        return lastTapMs <= 0 || nowMs - lastTapMs >= TAP_DEBOUNCE_MS;
    }

    /** Commande séchage documentée (ENGINE_API) : durée en minutes. */
    static String dryStartCommand(int ace, int tempC, int durationMinutes) {
        checkAce(ace);
        if (tempC < 30 || tempC > 70) {
            throw new IllegalArgumentException(
                    I18n.t("Température de séchage hors limites : ") + tempC);
        }
        if (durationMinutes < 30 || durationMinutes > 720) {
            throw new IllegalArgumentException(
                    I18n.t("Durée de séchage hors limites : ") + durationMinutes);
        }
        return "ACE_DRY ACE=" + ace + " TEMP=" + tempC
                + " DURATION=" + durationMinutes;
    }

    static String dryStopCommand(int ace) {
        checkAce(ace);
        return "ACE_STOP_DRYING ACE=" + ace;
    }

    private static void checkAce(int ace) {
        if (ace < 0 || ace > 3) {
            throw new IllegalArgumentException("Indice ACE hors limites : " + ace);
        }
    }

    /**
     * Corps JSON de l'override d'étiquette, contrat exact du source
     * public decay71/multiACE (multiace/web/backend/main.py, modèle
     * SlotOverride ; appel de la page web dans frontend/app.js) :
     * POST /multiace/api/slot-override
     * {"ace":n,"slot":n,"material":"…","brand":"…","subtype":"…",
     *  "color":"#rrggbb"} — indices 0-based. Le serveur REMPLACE
     * tout l'override : un champ omis devient "" et efface l'autre
     * moitié de l'identité. On envoie donc toujours les six champs,
     * en reprenant marque et sous-type actuels pour les préserver.
     * Étiquette seule : aucun mouvement, la liaison bobine
     * (spool_binding) et la quantité vivent ailleurs et survivent.
     * Après le POST, la page web envoie la macro
     * MULTIACE_REFRESH_OVERRIDES pour que le moteur Klipper relise
     * l'étiquette ; l'application fait de même.
     */
    static String slotOverrideJson(int ace, int slot, String material,
                                   String brand, String subtype,
                                   String colorHex) {
        checkAce(ace);
        if (slot < 0 || slot > 3) {
            throw new IllegalArgumentException(
                    "Indice emplacement hors limites : " + slot);
        }
        String color = AceStateParser.normalizeColor(colorHex);
        return "{\"ace\":" + ace + ",\"slot\":" + slot
                + ",\"material\":\"" + jsonEscape(trim(material)) + "\""
                + ",\"brand\":\"" + jsonEscape(trim(brand)) + "\""
                + ",\"subtype\":\"" + jsonEscape(trim(subtype)) + "\""
                + ",\"color\":\""
                + (color.isEmpty() ? "" : color.toLowerCase(Locale.ROOT))
                + "\"}";
    }

    private static String trim(String text) {
        return text == null ? "" : text.trim();
    }

    /** Macro de relecture des étiquettes, comme la page web. */
    static final String REFRESH_OVERRIDES_COMMAND =
            "MULTIACE_REFRESH_OVERRIDES";

    /**
     * Quantité d'une bobine liée : ACE_SPOOL_SET ID=n WEIGHT=g
     * (ace_spool.py cmd_ACE_SPOOL_SET ; la page web l'envoie depuis
     * son dialogue poids, 0..10000 g). Sans bobine liée, pas de
     * quantité modifiable.
     */
    static String spoolWeightCommand(String spoolId, int grams) {
        if (spoolId == null || !spoolId.trim().matches("[0-9]+")
                || Long.parseLong(spoolId.trim()) < 1) {
            throw new IllegalArgumentException(
                    I18n.t("Aucune bobine liée à cet emplacement."));
        }
        if (grams < 0 || grams > 10000) {
            throw new IllegalArgumentException(
                    I18n.t("Quantité hors limites : 0 à 10000 g."));
        }
        return "ACE_SPOOL_SET ID=" + Long.parseLong(spoolId.trim())
                + " WEIGHT=" + grams;
    }

    // --------------------------------------- Panneau bobine (toucher)

    static final int PANEL_LOAD = 0;
    static final int PANEL_UNLOAD = 1;
    static final int PANEL_COLOR = 2;
    static final int PANEL_MATERIAL = 3;
    static final int PANEL_QUANTITY = 4;

    /** Une action du panneau bobine, dans l'ordre d'affichage. */
    static final class PanelAction {
        final int kind;
        final String label;
        final boolean enabled;
        final String reason;   // pourquoi désactivée, "" si active

        PanelAction(int kind, String label, boolean enabled,
                    String reason) {
            this.kind = kind;
            this.label = label;
            this.enabled = enabled;
            this.reason = reason;
        }
    }

    /**
     * Panneau au toucher d'une bobine, ordre demandé : Charger,
     * Décharger, puis Modifier la bobine (couleur, matériau,
     * quantité si une bobine est liée). Les actions impossibles
     * restent visibles, grisées, avec la raison.
     */
    static java.util.List<PanelAction> panelActions(boolean empty,
            int fedHead, boolean swapInProgress, boolean aceConnected,
            boolean spoolBound) {
        java.util.List<PanelAction> out =
                new java.util.ArrayList<PanelAction>();
        String loadReason = empty ? I18n.t("emplacement vide")
                : fedHead >= 0 ? I18n.t("déjà chargée sur T") + (fedHead + 1)
                : swapInProgress ? I18n.t("échange en cours")
                : !aceConnected ? I18n.t("ACE déconnecté") : "";
        out.add(new PanelAction(PANEL_LOAD, I18n.t("↓ Charger"),
                loadReason.isEmpty(), loadReason));
        String unloadReason = fedHead < 0 ? I18n.t("pas chargée")
                : swapInProgress ? I18n.t("échange en cours")
                : !aceConnected ? I18n.t("ACE déconnecté") : "";
        out.add(new PanelAction(PANEL_UNLOAD,
                fedHead >= 0 ? I18n.t("↑ Décharger T") + (fedHead + 1)
                        : I18n.t("↑ Décharger"),
                unloadReason.isEmpty(), unloadReason));
        String editReason = empty ? I18n.t("emplacement vide") : "";
        out.add(new PanelAction(PANEL_COLOR, I18n.t("Modifier la couleur"),
                editReason.isEmpty(), editReason));
        out.add(new PanelAction(PANEL_MATERIAL, I18n.t("Modifier le matériau"),
                editReason.isEmpty(), editReason));
        String qtyReason = empty ? I18n.t("emplacement vide")
                : !spoolBound ? I18n.t("aucune bobine liée") : "";
        out.add(new PanelAction(PANEL_QUANTITY, I18n.t("Modifier la quantité"),
                qtyReason.isEmpty(), qtyReason));
        return out;
    }

    static String jsonEscape(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format(Locale.ROOT, "\\u%04xI18n.t(", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Couleurs courantes proposées : nom FR + hex. */
    static final String[][] COLOR_CHOICES = {
            {"Blanc", "#FFFFFF"}, {"Noir", "#1A1A1A"},
            {"Gris", "#8A8D91"}, {"Rouge", "#E53935"},
            {"Orange", "#FB8C00"}, {"Jaune", "#FDD835"},
            {"Vert", "#43A047"}, {"Bleu", "#1E88E5"},
            {"Violet", "#8E24AA"}, {"Rose", "#EC407A"},
            {"Marron", "#6D4C41"}, {"Beige", "#D7B899"},
            {"Transparent", "#CFD8DC"}, {"Or", "#C9A227"},
            {"Argent", "#B0BEC5"},
    };

    static final String[] MATERIAL_CHOICES = {
            "PLA", "PLA+", "PETG", "ABS", "ASA", "TPU", "PA", "PC",
            "PLA-CF", "PETG-CF", "HIPS", "PVA",
    };
}
