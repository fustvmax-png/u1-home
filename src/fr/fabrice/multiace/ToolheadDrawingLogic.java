package fr.fabrice.multiace;

/**
 * Logique pure (sans Android) des têtes d'outil en dessin de
 * l'Accueil (v7.10, maquette validée par Fabrice le 19/12/2026).
 *
 * L'asset res/drawable-nodpi/toolhead_dessin.webp est le dessin de
 * la vraie tête U1 dont le tube filament est magenta volontaire :
 * chaque pixel du tube est recoloré à la couleur réelle de la
 * bobine de la tête, en conservant l'ombrage du dessin. Aucun
 * magenta ne doit jamais rester visible : couleur inconnue ou
 * tête vide = tube neutre gris-bleu.
 */
final class ToolheadDrawingLogic {

    /** Tube neutre : couleur inconnue ou tête vide. */
    static final int NEUTRAL_TUBE = 0xFF78828E;
    /** Contour + libelle de la tete active : vert emeraude. */
    static final int ACTIVE_EMERALD = 0xFF10B981;
    /** Contour d'une carte inactive. */
    static final int INACTIVE_BORDER = 0xFF262A34;

    private ToolheadDrawingLogic() {
    }

    /**
     * Pixel du tube magenta de l'asset. Seuil large pour attraper
     * aussi les franges d'anticrénelage/compression : sur l'asset
     * livré, aucun pixel hors tube ne le satisfait (le ventilateur
     * et le levier jaunes ont un vert élevé, le corps blanc est
     * neutre), vérifié hors ligne sur l'image réelle.
     */
    static boolean isTubePixel(int r, int g, int b) {
        return r > 70 && r > g + 25 && b > g + 12;
    }

    /**
     * Recolore un pixel ARGB : hors tube, inchangé ; tube, couleur
     * cible modulée par la luminosité d'origine (reflet clair,
     * ombre plus foncée), jamais de magenta résiduel.
     */
    static int recolorPixel(int argb, int targetArgb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        if (!isTubePixel(r, g, b)) {
            return argb;
        }
        double scale = 0.30 + 0.70 * Math.max(r, b) / 255.0;
        int tr = clamp((int) Math.round(((targetArgb >> 16) & 0xFF) * scale));
        int tg = clamp((int) Math.round(((targetArgb >> 8) & 0xFF) * scale));
        int tb = clamp((int) Math.round((targetArgb & 0xFF) * scale));
        return 0xFF000000 | (tr << 16) | (tg << 8) | tb;
    }

    /**
     * Couleur du tube pour une tête : celle de la bobine quand elle
     * est connue et la tête chargée, neutre sinon (inconnue ou
     * vide). spoolColor vaut 0 quand la couleur est inconnue
     * (cascade v7.9 inchangée, côté PrinterStatus).
     */
    static int tubeColor(int spoolColor, boolean empty) {
        if (empty || spoolColor == 0) {
            return NEUTRAL_TUBE;
        }
        return spoolColor | 0xFF000000;
    }

    /** Contour de carte : emeraude pour la tete active, discret sinon. */
    static int cardStrokeColor(boolean active) {
        return active ? ACTIVE_EMERALD : INACTIVE_BORDER;
    }

    /**
     * Ligne sous la température, comme la maquette : « PLA · ACE »,
     * « PLA · Chargé », « Vide », « Couleur ? » (jamais un faux
     * matériau). L'état vient de ToolheadFilamentLogic.stateLabel.
     */
    static String materialLine(String material, String state, boolean empty) {
        if (empty) {
            return I18n.t("Vide");
        }
        String base = material == null || material.trim().isEmpty()
                ? I18n.t("Couleur ?") : material.trim();
        if (state == null || state.trim().isEmpty()
                || base.equals(state.trim())) {
            return base;
        }
        return base + " · " + state.trim();
    }

    /**
     * Signature d'affichage d'une carte tête (v10.0, anti-
     * clignotement) : tout ce qui se voit sur la carte. Même
     * signature = la vue n'est pas retouchée du tout (ni texte, ni
     * fond, ni bandeau, ni image), donc aucun flash au cycle de
     * rafraîchissement d'une seconde.
     */
    static String cardSignature(String temperature, String material,
                                int spoolColor, boolean empty,
                                boolean active) {
        return (temperature == null ? "" : temperature) + '|'
                + (material == null ? "" : material) + '|'
                + tubeColor(spoolColor, empty) + '|'
                + (empty ? "vide" : "charge") + '|'
                + (active ? "actif" : "repos");
    }

    /** True seulement si la carte doit être redessinée. */
    static boolean cardNeedsUpdate(String previousSignature,
                                   String newSignature) {
        return previousSignature == null
                || !previousSignature.equals(newSignature);
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : value > 255 ? 255 : value;
    }
}
