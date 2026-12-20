package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * Onglet Têtes/Bobines sans MultiACE (v12.0) : les 4 têtes
 * normales alignées avec image, couleur/matière/marque/quantité
 * déclarées, toucher une tête pour choisir sa bobine. Affiché
 * seulement quand /multiace/api/state répond 404 (absence
 * prouvée) ; avec MultiACE, l'onglet MultiACE habituel reste.
 */
final class NormalHeadsView extends LinearLayout {

    interface Listener {
        void onHeadTap(int head);
        void onChooseColor(int head);
        void onLoadHead(int head);
        void onUnloadHead(int head);
        void onOpenFirmwareConfig();
        void onOpenFluidd();
    }

    private static final int COLOR_BG = Color.rgb(16, 18, 22);
    private static final int COLOR_CARD = Color.rgb(23, 27, 33);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(184, 189, 199);
    private static final int COLOR_ACCENT = Color.rgb(16, 185, 129);
    private static final int COLOR_ACCENT_DARK = Color.rgb(6, 95, 70);

    private Listener listener;
    private final LinearLayout headsRow;
    private final LinearLayout details;
    private final TextView stateText;
    private PrinterStatus lastStatus;
    private String renderedSignature = "";
    private static Bitmap toolheadBase;
    private static final Map<Integer, Bitmap> CACHE =
            new HashMap<Integer, Bitmap>();

    NormalHeadsView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(COLOR_BG);
        setPadding(dp(14), dp(12), dp(14), dp(28));

        TextView title = new TextView(context);
        title.setText(I18n.t("Têtes et bobines"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        addView(title);

        TextView subtitle = new TextView(context);
        subtitle.setText(I18n.t("Pas de MultiACE détecté : têtes "
                + "d'impression normales. Touche une tête pour choisir "
                + "sa bobine, la couleur et la matière sont envoyées "
                + "à l'imprimante."));
        subtitle.setTextColor(COLOR_MUTED);
        subtitle.setTextSize(13);
        subtitle.setPadding(0, dp(4), 0, dp(12));
        addView(subtitle);

        headsRow = new LinearLayout(context);
        headsRow.setOrientation(HORIZONTAL);
        addView(headsRow, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        stateText = new TextView(context);
        stateText.setTextColor(COLOR_MUTED);
        stateText.setTextSize(13);
        stateText.setPadding(0, dp(12), 0, 0);
        addView(stateText);

        details = new LinearLayout(context);
        details.setOrientation(VERTICAL);
        addView(details, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        addView(linkButton(I18n.t("Ouvrir firmware-config"),
                new OnClickListener() {
                    @Override public void onClick(View v) {
                        if (listener != null) listener.onOpenFirmwareConfig();
                    }
                }), linkParams());
        addView(linkButton(I18n.t("Ouvrir Fluidd"),
                new OnClickListener() {
                    @Override public void onClick(View v) {
                        if (listener != null) listener.onOpenFluidd();
                    }
                }), linkParams());
        render();
    }

    private Button linkButton(String text, OnClickListener click) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT);
        button.setTextSize(15);
        button.setBackground(rounded(Color.rgb(35, 41, 52), 12));
        button.setPadding(dp(16), dp(13), dp(16), dp(13));
        button.setOnClickListener(click);
        return button;
    }

    private LayoutParams linkParams() {
        LayoutParams params = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        return params;
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void update(PrinterStatus status) {
        if (status != null) lastStatus = status;
        render();
    }

    private void render() {
        StringBuilder sig = new StringBuilder();
        if (lastStatus != null) {
            sig.append(lastStatus.state);
            for (int i = 0; i < Math.min(4, lastStatus.toolheads.size()); i++) {
                PrinterStatus.Toolhead t = lastStatus.toolheads.get(i);
                sig.append('|').append(t.color).append(t.material)
                        .append(t.vendor).append(t.subtype)
                        .append(t.declaredGrams).append(t.loaded)
                        .append(t.official)
                        .append(Math.round(t.temperature));
            }
            sig.append(lastStatus.activeToolhead);
        }
        if (sig.toString().equals(renderedSignature)) return;
        renderedSignature = sig.toString();

        headsRow.removeAllViews();
        details.removeAllViews();
        boolean printing = lastStatus != null && lastStatus.isActiveJob();
        stateText.setText(lastStatus == null
                ? I18n.t("Lecture de l'imprimante…")
                : printing
                ? I18n.t("Impression en cours : choix de bobine "
                        + "enregistré dans l'application, envoi à "
                        + "l'imprimante hors impression.")
                : "");

        for (int head = 0; head < 4; head++) {
            final int h = head;
            PrinterStatus.Toolhead tool = lastStatus != null
                    && head < lastStatus.toolheads.size()
                    ? lastStatus.toolheads.get(head) : null;
            String color = tool == null ? "" : tool.color;

            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setBackground(rounded(COLOR_CARD, 14));
            card.setPadding(dp(4), dp(8), dp(4), dp(8));
            card.setClickable(true);
            card.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    if (listener != null) listener.onHeadTap(h);
                }
            });
            ImageView image = new ImageView(getContext());
            Bitmap bitmap = toolheadBitmap(parseColor(color));
            if (bitmap != null) image.setImageBitmap(bitmap);
            card.addView(image, new LayoutParams(dp(64), dp(88)));
            View bar = new View(getContext());
            bar.setBackground(rounded(parseColor(color), 4));
            LayoutParams barParams = new LayoutParams(dp(52), dp(7));
            barParams.topMargin = dp(6);
            card.addView(bar, barParams);
            TextView label = new TextView(getContext());
            label.setText("T" + (head + 1));
            label.setTextColor(lastStatus != null
                    && lastStatus.activeToolhead == head && printing
                    ? COLOR_ACCENT : COLOR_TEXT);
            label.setTextSize(15);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(5), 0, 0);
            card.addView(label);
            TextView loaded = new TextView(getContext());
            loaded.setText(tool == null || !tool.loadedKnown
                    ? I18n.t("État inconnu")
                    : tool.loaded ? I18n.t("Chargé") : I18n.t("Vide"));
            loaded.setTextColor(COLOR_MUTED);
            loaded.setTextSize(12);
            loaded.setGravity(Gravity.CENTER);
            card.addView(loaded);
            LayoutParams cardParams = new LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f);
            if (head > 0) cardParams.leftMargin = dp(8);
            headsRow.addView(card, cardParams);

            details.addView(detailRow(head, tool, printing));
        }
    }

    private View detailRow(final int head, PrinterStatus.Toolhead tool,
                           boolean printing) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(VERTICAL);
        row.setBackground(rounded(COLOR_CARD, 14));
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LayoutParams params = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(10);
        row.setLayoutParams(params);

        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(top, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        View dot = new View(getContext());
        dot.setBackground(rounded(tool == null
                ? Color.rgb(70, 76, 88) : parseColor(tool.color), 18));
        top.addView(dot, new LayoutParams(dp(36), dp(36)));

        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        TextView name = new TextView(getContext());
        name.setText("T" + (head + 1) + " · " + spoolName(tool));
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(15);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(name);
        TextView sub = new TextView(getContext());
        sub.setText(spoolDetail(tool));
        sub.setTextColor(COLOR_MUTED);
        sub.setTextSize(13);
        texts.addView(sub);
        top.addView(texts, new LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout actions = new LinearLayout(getContext());
        actions.setOrientation(HORIZONTAL);
        LayoutParams actionsParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(10);
        row.addView(actions, actionsParams);
        actions.addView(actionButton(I18n.t("Choisir couleur"), true,
                !printing, new OnClickListener() {
                    @Override public void onClick(View v) {
                        if (listener != null) listener.onChooseColor(head);
                    }
                }), actionParams(0));
        actions.addView(actionButton(I18n.t("Charger"), false,
                !printing, new OnClickListener() {
                    @Override public void onClick(View v) {
                        if (listener != null) listener.onLoadHead(head);
                    }
                }), actionParams(8));
        actions.addView(actionButton(I18n.t("Décharger"), false,
                !printing, new OnClickListener() {
                    @Override public void onClick(View v) {
                        if (listener != null) listener.onUnloadHead(head);
                    }
                }), actionParams(8));
        return row;
    }

    private Button actionButton(String text, boolean primary,
                                boolean enabled, OnClickListener click) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(enabled ? Color.WHITE : COLOR_MUTED);
        button.setTextSize(13);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(rounded(primary && enabled
                ? COLOR_ACCENT_DARK : Color.rgb(35, 41, 52), 12));
        button.setPadding(dp(4), dp(10), dp(4), dp(10));
        button.setEnabled(enabled);
        button.setOnClickListener(click);
        return button;
    }

    private LayoutParams actionParams(int leftMarginDp) {
        LayoutParams params = new LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f);
        params.leftMargin = dp(leftMarginDp);
        return params;
    }

    private String spoolName(PrinterStatus.Toolhead tool) {
        if (tool == null || (tool.material.isEmpty()
                && tool.color.isEmpty())) {
            return I18n.t("Bobine non déclarée");
        }
        StringBuilder out = new StringBuilder();
        if (!tool.vendor.isEmpty()) out.append(tool.vendor).append(' ');
        if (!tool.material.isEmpty()) out.append(tool.material);
        if (!tool.subtype.isEmpty()
                && !"Basic".equals(tool.subtype)) {
            out.append(' ').append(tool.subtype);
        }
        if (!tool.color.isEmpty()) {
            if (out.length() > 0) out.append(" · ");
            out.append(tool.color);
        }
        return out.toString();
    }

    private String spoolDetail(PrinterStatus.Toolhead tool) {
        if (tool == null) return I18n.t("État inconnu");
        StringBuilder out = new StringBuilder();
        if (tool.official) {
            out.append(I18n.t("Bobine RFID reconnue"));
        } else if (tool.loadedKnown) {
            out.append(tool.loaded ? I18n.t("Chargé")
                    : I18n.t("Vide"));
        } else {
            out.append(I18n.t("État chargé/vide inconnu"));
        }
        if (tool.declaredGrams >= 0) {
            out.append(" · ").append(tool.declaredGrams).append(" g");
        }
        if (!Double.isNaN(tool.temperature)) {
            out.append(" · ").append(Math.round(tool.temperature))
                    .append(" °C");
        }
        return out.toString();
    }

    private int parseColor(String color) {
        String normalized = ToolheadFilamentLogic.normalizeColor(color);
        if (normalized.isEmpty()) return Color.rgb(70, 76, 88);
        try {
            return Color.parseColor(normalized);
        } catch (Exception e) {
            return Color.rgb(70, 76, 88);
        }
    }

    private Bitmap toolheadBitmap(int tubeColor) {
        Bitmap bitmap = CACHE.get(tubeColor);
        if (bitmap != null) return bitmap;
        if (toolheadBase == null) {
            toolheadBase = BitmapFactory.decodeResource(
                    getResources(), R.drawable.toolhead_dessin);
        }
        if (toolheadBase == null) return null;
        bitmap = toolheadBase.copy(Bitmap.Config.ARGB_8888, true);
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = ToolheadDrawingLogic.recolorPixel(
                    pixels[i], tubeColor);
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        if (CACHE.size() >= 24) CACHE.clear();
        CACHE.put(tubeColor, bitmap);
        return bitmap;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value
                * getResources().getDisplayMetrics().density);
    }
}
