package fr.fabrice.multiace;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Écran « Mises à jour firmware » (v5.0, menu Plus) : état connu
 * (dernière release numérotée, build develop), vérification
 * manuelle, lien vers les releases, réglage des alertes.
 * Aucune installation ni téléchargement automatique.
 */
final class FirmwareView extends ScrollView {

    interface Listener {
        /** Demande l'autorisation notifications si besoin. */
        void onEnableAlerts();
    }

    private static final int COLOR_BG = Color.rgb(5, 6, 7);
    private static final int COLOR_CARD = Color.rgb(23, 26, 33);
    private static final int COLOR_CARD_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_BLUE = Color.rgb(47, 123, 255);
    private static final int COLOR_ORANGE = Color.rgb(255, 138, 61);
    private static final int COLOR_RED = Color.rgb(220, 38, 38);

    private final TextView numberedText;
    private final TextView developText;
    private final TextView statusText;
    private final Switch alertsSwitch;
    private final Button checkButton;
    private Listener listener;
    private boolean checking;

    FirmwareView(Context context) {
        super(context);
        setFillViewport(true);
        setBackgroundColor(COLOR_BG);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(24));
        addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText(I18n.t("Mises à jour firmware"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        TextView intro = mutedText(I18n.t("Surveillance des releases du firmware ")
                + I18n.t("étendu paxx12 sur GitHub : versions numérotées ")
                + I18n.t("(stables et pré-versions) et chaque changement du ")
                + I18n.t("build de développement rolling/develop. ")
                + I18n.t("Vérification à l'ouverture et environ toutes les ")
                + I18n.t("12 h, une notification par nouveauté. Rien n'est ")
                + I18n.t("installé ni téléchargé automatiquement."));
        intro.setPadding(0, dp(8), 0, dp(4));
        content.addView(intro);

        LinearLayout card = card();
        card.addView(sectionTitle(I18n.t("Dernière version numérotée")));
        numberedText = valueText();
        card.addView(numberedText);
        TextView developTitle = sectionTitle(I18n.t("Build de développement"));
        developTitle.setPadding(0, dp(14), 0, 0);
        card.addView(developTitle);
        developText = valueText();
        card.addView(developText);
        statusText = mutedText("");
        statusText.setTextSize(12);
        statusText.setPadding(0, dp(12), 0, 0);
        card.addView(statusText);
        addCard(content, card);

        checkButton = primaryButton(I18n.t("Vérifier maintenant"));
        checkButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                checkNow();
            }
        });
        LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        checkParams.topMargin = dp(12);
        content.addView(checkButton, checkParams);

        Button releasesButton = secondaryButton(I18n.t("Ouvrir les releases GitHub"));
        releasesButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                openUrl(FirmwareReleases.RELEASES_PAGE_URL);
            }
        });
        LinearLayout.LayoutParams releasesParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        releasesParams.topMargin = dp(8);
        content.addView(releasesButton, releasesParams);

        LinearLayout settingsCard = card();
        alertsSwitch = new Switch(context);
        alertsSwitch.setText(I18n.t("Alertes firmware"));
        alertsSwitch.setTextColor(COLOR_TEXT);
        alertsSwitch.setTextSize(15);
        alertsSwitch.setChecked(FirmwareUpdateManager.isEnabled(context));
        alertsSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        FirmwareUpdateManager.setEnabled(getContext(), checked);
                        if (checked && listener != null) {
                            listener.onEnableAlerts();
                        }
                        Toast.makeText(getContext(), checked
                                        ? I18n.t("Alertes firmware activées.")
                                        : I18n.t("Alertes firmware désactivées."),
                                Toast.LENGTH_LONG).show();
                        refresh();
                    }
                });
        settingsCard.addView(alertsSwitch);
        TextView caution = mutedText(I18n.t("Pré-versions et builds de ")
                + I18n.t("développement : prudence, lis les notes de la ")
                + I18n.t("release et n'installe jamais pendant une impression. ")
                + I18n.t("La notification demande l'autorisation Android ")
                + I18n.t("« Notifications » ; sans elle, les nouveautés ")
                + I18n.t("s'affichent quand même ici."));
        caution.setTextSize(12);
        caution.setPadding(0, dp(8), 0, 0);
        settingsCard.addView(caution);
        addCard(content, settingsCard);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void start() {
        alertsSwitch.setChecked(FirmwareUpdateManager.isEnabled(getContext()));
        refresh();
        // Première ouverture : initialise l'état sans notifier.
        FirmwareUpdateManager.maybeCheck(getContext(), false,
                new FirmwareUpdateManager.Callback() {
                    @Override public void onResult(boolean success,
                                                   String message,
                                                   List<FirmwareReleases.Release> news) {
                        postRefresh();
                    }
                });
    }

    void refresh() {
        Context context = getContext();
        String numbered = FirmwareUpdateManager.latestNumberedName(context);
        numberedText.setText(numbered.isEmpty()
                ? I18n.t("Pas encore vérifié.")
                : numbered + "\n" + FirmwareUpdateManager.formatDateParis(
                        FirmwareUpdateManager.latestNumberedDate(context))
                        + " (Europe/Paris)");
        String develop = FirmwareUpdateManager.developName(context);
        developText.setText(develop.isEmpty()
                ? I18n.t("Pas encore vérifié.")
                : develop + "\n" + FirmwareUpdateManager.formatDateParis(
                        FirmwareUpdateManager.developDate(context))
                        + " (Europe/Paris)");
        long lastCheck = FirmwareUpdateManager.lastCheckMillis(context);
        String error = FirmwareUpdateManager.lastError(context);
        StringBuilder status = new StringBuilder();
        if (lastCheck > 0) {
            status.append(I18n.t("Dernière vérification : "))
                    .append(FirmwareUpdateManager.formatDateParis(lastCheck));
        } else {
            status.append(I18n.t("Aucune vérification pour le moment : la ")
                    + I18n.t("première initialise l'état sans notifier ")
                    + I18n.t("les versions existantes."));
        }
        if (!error.isEmpty()) {
            status.append("\n").append(error);
            statusText.setTextColor(COLOR_RED);
        } else {
            statusText.setTextColor(COLOR_MUTED);
        }
        if (!FirmwareUpdateManager.isEnabled(context)) {
            status.append(I18n.t("\nAlertes désactivées."));
        }
        statusText.setText(status.toString());
        checkButton.setEnabled(!checking);
        checkButton.setText(checking ? I18n.t("Vérification…") : I18n.t("Vérifier maintenant"));
    }

    private void checkNow() {
        if (checking) {
            return;
        }
        if (!FirmwareUpdateManager.isEnabled(getContext())) {
            Toast.makeText(getContext(),
                    I18n.t("Active d'abord les alertes firmware ci-dessous."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        checking = true;
        refresh();
        FirmwareUpdateManager.maybeCheck(getContext(), true,
                new FirmwareUpdateManager.Callback() {
                    @Override public void onResult(final boolean success,
                                                   final String message,
                                                   List<FirmwareReleases.Release> news) {
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override public void run() {
                                checking = false;
                                Toast.makeText(getContext(), success
                                                ? I18n.t("Vérification terminée : ")
                                                        + message
                                                : message,
                                        Toast.LENGTH_LONG).show();
                                refresh();
                            }
                        });
                    }
                });
    }

    private void postRefresh() {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                refresh();
            }
        });
    }

    private void openUrl(String url) {
        try {
            getContext().startActivity(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(getContext(), I18n.t("Aucun navigateur pour ouvrir le lien."),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ Fabriques

    private TextView mutedText(String text) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextColor(COLOR_MUTED);
        view.setTextSize(13);
        return view;
    }

    private TextView valueText() {
        TextView view = new TextView(getContext());
        view.setTextColor(COLOR_TEXT);
        view.setTextSize(14);
        view.setPadding(0, dp(4), 0, 0);
        return view;
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), COLOR_CARD_BORDER);
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        return card;
    }

    private void addCard(LinearLayout content, View card) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        content.addView(card, params);
    }

    private Button primaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_BLUE);
        bg.setCornerRadius(dp(12));
        button.setBackground(bg);
        button.setPadding(dp(16), dp(12), dp(16), dp(12));
        return button;
    }

    private Button secondaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(31, 41, 55));
        bg.setCornerRadius(dp(12));
        button.setBackground(bg);
        button.setPadding(dp(16), dp(10), dp(16), dp(10));
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
