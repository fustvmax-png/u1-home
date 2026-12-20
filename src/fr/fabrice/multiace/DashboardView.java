package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.webkit.WebView;

import java.util.HashMap;
import java.util.Map;

/**
 * Tableau de bord natif (onglet Accueil), style sombre : en-tête d'état,
 * aperçu caméra WebRTC intégré, impression en cours, têtes T1-T4, températures, écran
 * miroir intégré et arrêt d'urgence. Alimenté par PrinterStatus
 * (Moonraker), rafraîchi par MainActivity quand l'onglet est visible.
 */
final class DashboardView extends LinearLayout {

    interface Listener {
        void onCameraTap();
        /** Bouton photo de la carte caméra (v5.0). */
        void onPhotoTap();
        /** pause, resume, cancel ou emergency (confirmations côté activité). */
        void onCommand(String action);
        /** Toucher sur une carte tête T1-T4 (v7.8, index 0-based). */
        void onToolheadTap(int head);
        /** Bouton Accueil « Imprimer un projet » (v10.6) : Trancher/MakerWorld. */
        void onPrintProjectTap();
    }

    private static final int COLOR_BG = Color.rgb(5, 6, 7);
    private static final int COLOR_CARD = Color.rgb(23, 26, 33);
    private static final int COLOR_CARD_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_RED = Color.rgb(220, 38, 38);
    private static final int COLOR_GREEN = Color.rgb(16, 185, 129);
    private static final int COLOR_WARNING = Color.rgb(255, 138, 61); // avertissement seulement

    private final TextView stateText;
    private final WebView cameraWebView;
    private final ImageView cameraImage;
    private final TextView cameraBadge;
    private final TextView cameraStreamBadge;
    private final TextView printTitle;
    private final TextView printFile;
    private final ImageView printThumbnail;
    private String printThumbnailFilename;
    private final TextView remainingText;
    private final TextView layerText;
    private final TextView finishText;
    private final TextView elapsedText;
    private final ProgressBar progressBar;
    private final TextView progressText;
    private final Button pauseButton;
    private final Button cancelButton;
    private final LinearLayout printButtons;
    private final TextView[] toolTemp = new TextView[4];
    private final TextView[] toolMaterial = new TextView[4];
    private final View[] toolBand = new View[4];
    private final View[] toolDot = new View[4];
    private final LinearLayout[] toolCard = new LinearLayout[4];
    private final TextView[] toolLabel = new TextView[4];
    private final ImageView[] toolImage = new ImageView[4];
    // Têtes en dessin (v7.10) : asset décodé une fois, bitmaps
    // recolorés mis en cache par couleur de tube, image remplacée
    // seulement quand la couleur change (pas de clignotement ni de
    // reconstruction à chaque cycle de rafraîchissement).
    private Bitmap toolheadBase;
    private final Map<Integer, Bitmap> toolheadCache =
            new HashMap<Integer, Bitmap>();
    private final int[] toolTubeColor = new int[4];
    // Anti-clignotement (v10.0) : signature d'affichage par tête et
    // fonds réutilisés (mutés seulement si la signature change,
    // jamais de nouveau fond posé à chaque cycle d'une seconde).
    private final String[] toolSignature = new String[4];
    private final GradientDrawable[] toolBandBg = new GradientDrawable[4];
    private final GradientDrawable[] toolDotBg = new GradientDrawable[4];
    private final GradientDrawable[] toolCardBg = new GradientDrawable[4];
    private final TextView nozzleTemp;
    private final TextView bedTemp;
    private final LinearLayout chamberRow;
    private final TextView chamberTemp;
    private final RemoteScreenView mirrorView;
    private final Button emergencyButton;
    private final LinearLayout quickControlsSlot;

    private final java.util.List<View> homeOnlyViews = new java.util.ArrayList<View>();
    private final java.util.List<View> printerOnlyViews = new java.util.ArrayList<View>();
    private Listener listener;
    private PrinterStatus lastStatus;
    private boolean online;
    private boolean commandInFlight;

    /**
     * Tic local (250 ms) : progression, temps écoulé et restant avancent
     * en continu entre deux réponses Moonraker, sans trafic réseau.
     * Démarré/arrêté avec la visibilité de l'onglet Accueil.
     */
    private final Handler tickerHandler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            renderTimes(System.currentTimeMillis());
            tickerHandler.postDelayed(this, 250);
        }
    };
    private boolean tickerRunning;

    DashboardView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(COLOR_BG);
        setPadding(dp(14), dp(12), dp(14), dp(18));

        // En-tête : nom + état.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(context);
        name.setText("Snapmaker U1");
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(21);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        stateText = new TextView(context);
        stateText.setText("…");
        stateText.setTextColor(COLOR_MUTED);
        stateText.setTextSize(14);
        stateText.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(stateText);
        addView(header);

        // Aperçu caméra.
        FrameLayout cameraCard = new FrameLayout(context);
        cameraCard.setBackground(cardBackground());
        cameraCard.setContentDescription(I18n.t("Caméra, toucher pour le flux en direct"));
        // Aperçu = flux WebRTC intégré (demande Fabrice v3.2 : les
        // snapshots laggaient). L'ImageView ne sert plus que de repli
        // si le WebRTC échoue.
        cameraWebView = new WebView(context);
        cameraWebView.setBackgroundColor(Color.BLACK);
        cameraWebView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        cameraWebView.setVerticalScrollBarEnabled(false);
        cameraWebView.setHorizontalScrollBarEnabled(false);
        cameraWebView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        FrameLayout.LayoutParams cameraParams = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(205));
        cameraParams.setMargins(dp(6), dp(6), dp(6), dp(6));
        cameraCard.addView(cameraWebView, cameraParams);
        cameraImage = new ImageView(context);
        cameraImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cameraImage.setBackgroundColor(Color.BLACK);
        cameraImage.setVisibility(GONE);
        cameraCard.addView(cameraImage, cameraParams);
        cameraBadge = new TextView(context);
        cameraBadge.setText(I18n.t("● IMPRESSION"));
        cameraBadge.setTextColor(Color.WHITE);
        cameraBadge.setTextSize(11);
        cameraBadge.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(COLOR_RED);
        badgeBg.setCornerRadius(dp(10));
        cameraBadge.setBackground(badgeBg);
        cameraBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        cameraBadge.setVisibility(GONE);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        badgeParams.gravity = Gravity.TOP | Gravity.START;
        badgeParams.setMargins(dp(14), dp(14), 0, 0);
        cameraCard.addView(cameraBadge, badgeParams);
        // Indicateur discret de l'état du flux (v4.2) : WebRTC en
        // lecture, WebRTC en cours de connexion, ou aperçu snapshot
        // temporaire. En haut à droite, sans encombrer la carte.
        cameraStreamBadge = new TextView(context);
        cameraStreamBadge.setText("WebRTC…");
        cameraStreamBadge.setTextColor(COLOR_MUTED);
        cameraStreamBadge.setTextSize(11);
        cameraStreamBadge.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable streamBg = new GradientDrawable();
        streamBg.setColor(Color.argb(170, 10, 12, 16));
        streamBg.setCornerRadius(dp(10));
        cameraStreamBadge.setBackground(streamBg);
        cameraStreamBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        FrameLayout.LayoutParams streamParams = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        streamParams.gravity = Gravity.TOP | Gravity.END;
        streamParams.setMargins(0, dp(14), dp(14), 0);
        cameraCard.addView(cameraStreamBadge, streamParams);
        // Voile tactile transparent : la WebView ne doit pas capter
        // les touches (ni défilement ni contrôles du player), un tap
        // ouvre l'onglet Caméra plein écran.
        View cameraTapOverlay = new View(context);
        cameraTapOverlay.setClickable(true);
        cameraTapOverlay.setContentDescription(
                I18n.t("Caméra, toucher pour le flux en direct"));
        cameraTapOverlay.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onCameraTap();
                }
            }
        });
        cameraCard.addView(cameraTapOverlay, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        // Bouton photo (v5.0), au-dessus du voile, en bas à droite :
        // capture galerie + partage, sans bloquer le tap caméra.
        Button photoButton = new Button(context);
        photoButton.setText("Photo");
        photoButton.setAllCaps(false);
        photoButton.setTextColor(Color.WHITE);
        photoButton.setTextSize(12);
        photoButton.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable photoBg = new GradientDrawable();
        photoBg.setColor(Color.argb(190, 18, 38, 31));
        photoBg.setCornerRadius(dp(10));
        photoButton.setBackground(photoBg);
        photoButton.setPadding(dp(14), dp(6), dp(14), dp(6));
        photoButton.setContentDescription(I18n.t("Prendre une photo de la caméra"));
        photoButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onPhotoTap();
                }
            }
        });
        FrameLayout.LayoutParams photoParams = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        photoParams.gravity = Gravity.BOTTOM | Gravity.END;
        photoParams.setMargins(0, 0, dp(14), dp(14));
        cameraCard.addView(photoButton, photoParams);
        addCard(cameraCard);
        homeOnlyViews.add(cameraCard);

        // Temperatures au-dessus du bouton (v11.0) : buse, plateau, chambre.
        LinearLayout tempCard = card();
        tempCard.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout tempRow = new LinearLayout(context);
        tempRow.setOrientation(HORIZONTAL);
        nozzleTemp = tempCell(tempRow, R.drawable.ic_temp_nozzle, I18n.t("Buse"));
        bedTemp = tempCell(tempRow, R.drawable.ic_temp_bed, I18n.t("Plateau"));
        chamberRow = new LinearLayout(context);
        chamberRow.setOrientation(VERTICAL);
        chamberTemp = tempCell(tempRow, R.drawable.ic_temp_chamber, I18n.t("Chambre"));
        tempCard.addView(tempRow);
        addCard(tempCard);
        homeOnlyViews.add(tempCard);

        // Bouton principal Accueil (v10.7, sous les températures) : ouvre Trancher/MakerWorld.
        Button printProjectButton = new Button(context);
        printProjectButton.setText(I18n.t("Imprimer un projet"));
        printProjectButton.setAllCaps(false);
        printProjectButton.setTextColor(Color.rgb(4, 32, 22));
        printProjectButton.setTextSize(16);
        printProjectButton.setTypeface(Typeface.DEFAULT_BOLD);
        printProjectButton.setBackground(rounded(COLOR_EMERALD, 14));
        printProjectButton.setPadding(dp(16), dp(13), dp(16), dp(13));
        printProjectButton.setContentDescription(
                I18n.t("Imprimer un projet"));
        printProjectButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onPrintProjectTap();
                }
            }
        });
        LayoutParams printProjectParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        printProjectParams.topMargin = dp(12);
        addView(printProjectButton, printProjectParams);
        homeOnlyViews.add(printProjectButton);


        // Têtes d'outil T1-T4 en dessin, juste apres la camera
        // et avant l'impression (v10.6, bien visibles, une ligne).
        // (v7.10, maquette validée
        // par Fabrice) : vraie tête U1 dessinée, tube recoloré à la
        // couleur de la bobine, bandeau couleur, tête active
        // entourée emeraude. Toucher = panneau filament existant.
        View toolsTitle = sectionTitlePadded(I18n.t("Têtes d'outil"));
        addView(toolsTitle);
        homeOnlyViews.add(toolsTitle);
        // T1-T4 sur une seule ligne alignee (v10.6) : meme hauteur
        // d'image dessin (124 dp) que MultiACE, textes une ligne.
        LinearLayout toolsRow = new LinearLayout(context);
        toolsRow.setOrientation(HORIZONTAL);
        toolsRow.setGravity(Gravity.TOP);
        for (int i = 0; i < 4; i++) {
            LinearLayout tool = new LinearLayout(context);
            tool.setOrientation(VERTICAL);
            tool.setGravity(Gravity.CENTER);
            tool.setPadding(dp(5), dp(5), dp(5), dp(9));
            toolCardBg[i] = cardBackground();
            tool.setBackground(toolCardBg[i]);
            tool.setClickable(true);
            tool.setContentDescription(I18n.t("Tête T") + (i + 1)
                    + I18n.t(", toucher pour le filament"));
            final int headIndex = i;
            tool.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    if (listener != null) {
                        listener.onToolheadTap(headIndex);
                    }
                }
            });
            toolImage[i] = new ImageView(context);
            toolImage[i].setScaleType(ImageView.ScaleType.FIT_CENTER);
            toolImage[i].setAdjustViewBounds(false);
            toolImage[i].setClickable(false);
            final int radius = dp(12);
            toolImage[i].setClipToOutline(true);
            toolImage[i].setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(),
                            view.getHeight(), radius);
                }
            });
            tool.addView(toolImage[i], new LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(124)));
            // Bandeau couleur de la bobine chargée, bien visible.
            toolBand[i] = new View(context);
            GradientDrawable band = new GradientDrawable();
            band.setColor(Color.rgb(52, 57, 68));
            band.setCornerRadius(dp(4));
            toolBandBg[i] = band;
            toolBand[i].setBackground(band);
            LayoutParams bandParams = new LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(7));
            bandParams.topMargin = dp(6);
            bandParams.bottomMargin = dp(6);
            tool.addView(toolBand[i], bandParams);
            toolLabel[i] = new TextView(context);
            toolLabel[i].setText("T" + (i + 1));
            toolLabel[i].setTextColor(COLOR_MUTED);
            toolLabel[i].setTextSize(14);
            toolLabel[i].setTypeface(Typeface.DEFAULT_BOLD);
            toolLabel[i].setGravity(Gravity.CENTER);
            toolLabel[i].setSingleLine(true);
            toolLabel[i].setMinHeight(dp(20));
            tool.addView(toolLabel[i]);
            toolTemp[i] = new TextView(context);
            toolTemp[i].setText("—");
            toolTemp[i].setTextColor(COLOR_TEXT);
            toolTemp[i].setTextSize(16);
            toolTemp[i].setTypeface(Typeface.DEFAULT_BOLD);
            toolTemp[i].setGravity(Gravity.CENTER);
            toolTemp[i].setSingleLine(true);
            toolTemp[i].setMinHeight(dp(24));
            toolTemp[i].setPadding(0, dp(2), 0, dp(2));
            tool.addView(toolTemp[i]);
            LinearLayout materialRow = new LinearLayout(context);
            materialRow.setOrientation(HORIZONTAL);
            materialRow.setGravity(Gravity.CENTER);
            materialRow.setMinimumHeight(dp(18));
            toolDot[i] = new View(context);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(Color.TRANSPARENT);
            toolDotBg[i] = dot;
            toolDot[i].setBackground(dot);
            toolDot[i].setVisibility(GONE);
            materialRow.addView(toolDot[i], new LayoutParams(dp(12), dp(12)));
            toolMaterial[i] = new TextView(context);
            toolMaterial[i].setText(I18n.t("Couleur ?"));
            toolMaterial[i].setTextColor(COLOR_MUTED);
            toolMaterial[i].setTextSize(11);
            toolMaterial[i].setSingleLine(true);
            toolMaterial[i].setEllipsize(
                    android.text.TextUtils.TruncateAt.END);
            toolMaterial[i].setPadding(dp(4), 0, 0, 0);
            materialRow.addView(toolMaterial[i]);
            tool.addView(materialRow);
            toolCard[i] = tool;
            toolTubeColor[i] = 1; // sentinelle : aucune image posée
            setToolTube(i, ToolheadDrawingLogic.NEUTRAL_TUBE);
            LayoutParams toolParams = new LayoutParams(0,
                    LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                toolParams.leftMargin = dp(8);
            }
            toolsRow.addView(tool, toolParams);
        }
        addView(toolsRow);
        homeOnlyViews.add(toolsRow);

        // Impression en cours (v10.6 : bloc plus compact, apres
        // les tetes ; temps restant comme l'ecran, inchange).
        LinearLayout printCard = card();
        printCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        printTitle = sectionTitle(I18n.t("Impression"));
        printCard.addView(printTitle);
        printFile = new TextView(context);
        printFile.setTextColor(COLOR_TEXT);
        printFile.setTextSize(14);
        printFile.setTypeface(Typeface.DEFAULT_BOLD);
        printFile.setSingleLine(false);
        printFile.setPadding(0, dp(2), 0, dp(5));
        printCard.addView(printFile);
        printThumbnail = new ImageView(context);
        printThumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        printThumbnail.setBackgroundColor(Color.BLACK);
        printThumbnail.setVisibility(GONE);
        printThumbnail.setContentDescription(I18n.t("Image du projet en cours"));
        LayoutParams thumbParams = new LayoutParams(LayoutParams.MATCH_PARENT, dp(180));
        thumbParams.topMargin = dp(6); thumbParams.bottomMargin = dp(6);
        printCard.addView(printThumbnail, thumbParams);

        LinearLayout timesRow = new LinearLayout(context);
        timesRow.setOrientation(HORIZONTAL);
        remainingText = bigValue(timesRow, I18n.t("Temps restant"));
        layerText = bigValue(timesRow, I18n.t("Couche"));
        finishText = bigValue(timesRow, I18n.t("Fin estimée"));
        elapsedText = bigValue(timesRow, I18n.t("Écoulé"));
        printCard.addView(timesRow);

        LinearLayout progressRow = new LinearLayout(context);
        progressRow.setOrientation(HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setPadding(0, dp(7), 0, 0);
        progressBar = new ProgressBar(context, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgressTintList(
                android.content.res.ColorStateList.valueOf(COLOR_EMERALD));
        progressBar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(COLOR_CARD_BORDER));
        progressRow.addView(progressBar, new LayoutParams(0, dp(8), 1f));
        progressText = new TextView(context);
        progressText.setText("—");
        progressText.setTextColor(COLOR_TEXT);
        progressText.setTextSize(14);
        progressText.setTypeface(Typeface.DEFAULT_BOLD);
        progressText.setPadding(dp(10), 0, 0, 0);
        progressRow.addView(progressText);
        printCard.addView(progressRow);

        printButtons = new LinearLayout(context);
        printButtons.setOrientation(HORIZONTAL);
        printButtons.setPadding(0, dp(9), 0, 0);
        pauseButton = new Button(context);
        pauseButton.setText("Pause");
        pauseButton.setAllCaps(false);
        pauseButton.setTextColor(Color.rgb(4, 32, 22));
        pauseButton.setBackground(rounded(COLOR_EMERALD, 12));
        pauseButton.setMinHeight(dp(42));
        pauseButton.setPadding(dp(10), dp(7), dp(10), dp(7));
        pauseButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null && lastStatus != null) {
                    listener.onCommand(lastStatus.isPaused() ? "resume" : "pause");
                }
            }
        });
        printButtons.addView(pauseButton, new LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        cancelButton = new Button(context);
        cancelButton.setText(I18n.t("Annuler"));
        cancelButton.setAllCaps(false);
        cancelButton.setTextColor(Color.WHITE);
        cancelButton.setBackground(rounded(Color.rgb(90, 32, 32), 12));
        cancelButton.setMinHeight(dp(42));
        cancelButton.setPadding(dp(10), dp(7), dp(10), dp(7));
        cancelButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onCommand("cancel");
                }
            }
        });
        LayoutParams cancelParams = new LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f);
        cancelParams.leftMargin = dp(10);
        printButtons.addView(cancelButton, cancelParams);
        printCard.addView(printButtons);
        addCard(printCard);
        homeOnlyViews.add(printCard);

        // Écran miroir intégré (tactile fonctionnel, comme l'onglet Écran).
        View mirrorTitle = sectionTitlePadded(I18n.t("Écran de l'imprimante"));
        addView(mirrorTitle);
        printerOnlyViews.add(mirrorTitle);
        LinearLayout mirrorCard = card();
        mirrorCard.setPadding(dp(6), dp(6), dp(6), dp(2));
        mirrorView = new RemoteScreenView(context, true);
        mirrorCard.addView(mirrorView, new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(275)));
        addCard(mirrorCard);
        printerOnlyViews.add(mirrorCard);

        // Contrôles rapides (lumière, ventilateurs, températures),
        // injectés par MainActivity.
        View quickTitle = sectionTitlePadded(I18n.t("Contrôles rapides"));
        addView(quickTitle);
        homeOnlyViews.add(quickTitle);
        quickControlsSlot = new LinearLayout(context);
        homeOnlyViews.add(quickControlsSlot);
        quickControlsSlot.setOrientation(VERTICAL);
        addView(quickControlsSlot, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Arrêt d'urgence.
        emergencyButton = new Button(context);
        emergencyButton.setText(I18n.t("ARRÊT D'URGENCE"));
        emergencyButton.setAllCaps(false);
        emergencyButton.setTextColor(Color.WHITE);
        emergencyButton.setTextSize(16);
        emergencyButton.setTypeface(Typeface.DEFAULT_BOLD);
        emergencyButton.setBackground(rounded(COLOR_RED, 14));
        emergencyButton.setPadding(dp(16), dp(14), dp(16), dp(14));
        emergencyButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onCommand("emergency");
                }
            }
        });
        LayoutParams emergencyParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        emergencyParams.topMargin = dp(16);
        addView(emergencyButton, emergencyParams);
        homeOnlyViews.add(emergencyButton);
        setPrinterMode(false);
    }

    /** v11.4 : Accueil complet ; onglet Imprimante = écran distant seul. */
    void setPrinterMode(boolean printer) {
        for (View v : homeOnlyViews) v.setVisibility(printer ? GONE : VISIBLE);
        for (View v : printerOnlyViews) v.setVisibility(printer ? VISIBLE : GONE);
    }

    void setQuickControlsView(View view) {
        quickControlsSlot.removeAllViews();
        if (view != null) {
            quickControlsSlot.addView(view, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    RemoteScreenView mirrorView() {
        return mirrorView;
    }

    WebView cameraWebView() {
        return cameraWebView;
    }

    /** Bascule aperçu WebRTC / repli snapshot. */
    void setCameraFallbackVisible(boolean fallback) {
        cameraImage.setVisibility(fallback ? VISIBLE : GONE);
        cameraWebView.setVisibility(fallback ? GONE : VISIBLE);
    }

    /**
     * Indicateur d'état du flux caméra : libellé de la politique
     * (HomeCameraPolicy), vert quand le WebRTC joue, orange (avertissement) en
     * aperçu snapshot temporaire, gris pendant la connexion.
     */
    void setCameraStreamState(String label, boolean live, boolean fallback) {
        cameraStreamBadge.setText(label);
        cameraStreamBadge.setTextColor(live ? COLOR_GREEN
                : fallback ? COLOR_WARNING : COLOR_MUTED);
    }

    void setCameraBitmap(Bitmap bitmap) {
        if (bitmap != null) {
            cameraImage.setImageBitmap(bitmap);
        }
    }

    void setPrintThumbnail(String filename, Bitmap bitmap) {
        printThumbnailFilename = filename;
        if (bitmap == null) { printThumbnail.setVisibility(GONE); return; }
        printThumbnail.setImageBitmap(bitmap);
        printThumbnail.setVisibility(VISIBLE);
        printFile.setVisibility(GONE);
    }

    void setCommandInFlight(boolean inFlight) {
        commandInFlight = inFlight;
        refreshButtons();
    }

    /** Met à jour tout le tableau de bord. Appelé sur le thread UI. */
    void update(PrinterStatus status, boolean isOnline, String offlineDetail) {
        online = isOnline;
        if (status != null) {
            lastStatus = status;
        }
        if (!isOnline || lastStatus == null) {
            stateText.setText("Hors ligne");
            stateText.setTextColor(COLOR_RED);
            printTitle.setText(I18n.t("Imprimante injoignable"));
            printFile.setVisibility(VISIBLE);
            printThumbnail.setVisibility(GONE);
            printFile.setText(offlineDetail == null
                    ? I18n.t("Vérifie qu'elle est allumée et que le téléphone est sur ")
                    + I18n.t("le même Wi-Fi (ou Tailscale connecté).")
                    : offlineDetail);
            remainingText.setText("—");
            layerText.setText("—");
            finishText.setText("—");
            elapsedText.setText("—");
            progressBar.setProgress(0);
            progressText.setText("—");
            cameraBadge.setVisibility(GONE);
            nozzleTemp.setText("—"); bedTemp.setText("—"); chamberTemp.setText("—");
            refreshButtons();
            return;
        }

        PrinterStatus s = lastStatus;
        stateText.setText(s.stateLabel());
        stateText.setTextColor(s.isPrinting() ? COLOR_EMERALD
                : s.isPaused() ? COLOR_WARNING
                : "error".equals(s.state) ? COLOR_RED : COLOR_GREEN);
        cameraBadge.setVisibility(s.isPrinting() ? VISIBLE : GONE);

        if (s.isActiveJob()) {
            printTitle.setText(s.isPaused()
                    ? I18n.t("Impression en pause") : I18n.t("Impression en cours"));
            printFile.setVisibility(GONE);
            if (!s.filename.equals(printThumbnailFilename)) printThumbnail.setVisibility(GONE);
            layerText.setText(s.currentLayer >= 0
                    ? s.currentLayer + (s.totalLayer > 0 ? " / " + s.totalLayer : "")
                    : "—");
            renderTimes(System.currentTimeMillis());
            pauseButton.setText(s.isPaused() ? I18n.t("Reprendre") : "Pause");
        } else {
            printTitle.setText("complete".equals(s.state) ? I18n.t("Impression terminée")
                    : "cancelled".equals(s.state) ? I18n.t("Impression annulée")
                    : "error".equals(s.state) ? I18n.t("Erreur d'impression")
                    : I18n.t("Prête"));
            printFile.setVisibility(GONE);
            if (!s.filename.equals(printThumbnailFilename)) printThumbnail.setVisibility(GONE);
            layerText.setText(s.currentLayer >= 0 && s.totalLayer > 0
                    ? s.currentLayer + " / " + s.totalLayer : "—");
            renderTimes(System.currentTimeMillis());
        }

        for (int i = 0; i < 4; i++) {
            boolean active = s.isActiveJob() && i == s.activeToolhead;
            String temperature;
            String material;
            int dotColor;
            boolean empty;
            if (i < s.toolheads.size()) {
                PrinterStatus.Toolhead tool = s.toolheads.get(i);
                temperature = PrinterStatus.formatTemperature(
                        tool.temperature);
                empty = tool.loadedKnown && !tool.loaded && !tool.aceFed;
                dotColor = parseColor(tool.color);
                String state = ToolheadFilamentLogic.stateLabel(
                        tool.aceFed, tool.loadedKnown, tool.loaded,
                        tool.filamentSource);
                material = ToolheadDrawingLogic.materialLine(
                        tool.material, state, empty);
            } else {
                temperature = "\u2014";
                material = I18n.t("Couleur ?");
                dotColor = 0;
                empty = false;
            }
            // Rien de visible n'a changé : on ne touche pas la carte
            // (v10.0, fini le flash à chaque cycle d'une seconde).
            String signature = ToolheadDrawingLogic.cardSignature(
                    temperature, material, dotColor, empty, active);
            if (!ToolheadDrawingLogic.cardNeedsUpdate(
                    toolSignature[i], signature)) {
                continue;
            }
            toolSignature[i] = signature;
            setTextIfChanged(toolTemp[i], temperature);
            setTextIfChanged(toolMaterial[i], material);
            toolMaterial[i].setTextColor(COLOR_MUTED);
            boolean colored = dotColor != 0 && !empty;
            toolBandBg[i].setColor(colored ? dotColor
                    : Color.rgb(52, 57, 68));
            toolBandBg[i].setStroke(colored ? dp(1) : 0,
                    Color.rgb(120, 126, 138));
            if (colored) {
                toolDotBg[i].setColor(dotColor);
                toolDotBg[i].setStroke(dp(1), Color.rgb(160, 166, 178));
                toolDot[i].setVisibility(VISIBLE);
            } else {
                toolDot[i].setVisibility(GONE);
            }
            setToolTube(i, ToolheadDrawingLogic.tubeColor(
                    dotColor, empty));
            toolCardBg[i].setStroke(dp(active ? 2 : 1),
                    ToolheadDrawingLogic.cardStrokeColor(active));
            toolLabel[i].setTextColor(active ? COLOR_EMERALD : COLOR_MUTED);
        }

        if (s.activeToolhead >= 0 && s.activeToolhead < s.toolheads.size()) {
            PrinterStatus.Toolhead activeTool = s.toolheads.get(s.activeToolhead);
            nozzleTemp.setText(tempWithTarget(
                    activeTool.temperature, activeTool.target));
        } else {
            nozzleTemp.setText("—");
        }
        bedTemp.setText(tempWithTarget(s.bedTemperature, s.bedTarget));
        chamberTemp.setText(s.hasChamber ? tempWithTarget(
                s.chamberTemperature, s.chamberTarget) : "—");
        refreshButtons();
    }

    /** setText seulement si le texte change (pas de redraw inutile). */
    private static void setTextIfChanged(TextView view, String text) {
        CharSequence current = view.getText();
        if (current == null || !current.toString().equals(text)) {
            view.setText(text);
        }
    }

    /**
     * Pose le dessin de tête recoloré pour la couleur de tube
     * donnée, seulement si elle a changé pour cette tête. Les
     * bitmaps recolorés sont cachés par couleur : un cycle de
     * rafraîchissement sans changement ne reconstruit rien.
     */
    private void setToolTube(int head, int tubeColor) {
        if (toolTubeColor[head] == tubeColor) {
            return;
        }
        toolTubeColor[head] = tubeColor;
        Bitmap bitmap = toolheadCache.get(tubeColor);
        if (bitmap == null) {
            if (toolheadBase == null) {
                toolheadBase = BitmapFactory.decodeResource(
                        getResources(), R.drawable.toolhead_dessin);
            }
            if (toolheadBase == null) {
                return;
            }
            bitmap = toolheadBase.copy(Bitmap.Config.ARGB_8888, true);
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            for (int p = 0; p < pixels.length; p++) {
                pixels[p] = ToolheadDrawingLogic.recolorPixel(
                        pixels[p], tubeColor);
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            if (toolheadCache.size() >= 24) {
                toolheadCache.clear();
            }
            toolheadCache.put(tubeColor, bitmap);
        }
        toolImage[head].setImageBitmap(bitmap);
    }

    /** Démarre le tic local d'interpolation (onglet Accueil visible). */
    void startTicker() {
        if (!tickerRunning) {
            tickerRunning = true;
            tickerHandler.post(ticker);
        }
    }

    void stopTicker() {
        tickerRunning = false;
        tickerHandler.removeCallbacks(ticker);
    }

    /**
     * Temps et progression interpolés à l'instant donné : appelés à
     * chaque réponse Moonraker et 4×/s par le tic local, pour que les
     * secondes défilent et la barre avance sans attendre le réseau.
     */
    private void renderTimes(long nowMillis) {
        if (!online || lastStatus == null) {
            return;
        }
        PrinterStatus s = lastStatus;
        if (s.isActiveJob()) {
            remainingText.setText(PrinterStatus.formatDurationPrecise(
                    s.remainingSecondsAt(nowMillis)));
            finishText.setText(s.estimatedFinishClock(nowMillis));
            elapsedText.setText(PrinterStatus.formatDurationPrecise(
                    s.elapsedSecondsAt(nowMillis)));
            double progress = s.progressAt(nowMillis);
            progressBar.setProgress(progress < 0 ? 0
                    : (int) Math.round(progress * 1000.0));
            // Pourcentage entier au plancher, comme l'écran (26 %).
            progressText.setText(progress < 0 ? "—"
                    : (int) Math.floor(progress * 100.0 + 1e-9) + " %");
        } else {
            remainingText.setText("—");
            finishText.setText("—");
            elapsedText.setText(PrinterStatus.formatDurationPrecise(s.printDuration));
            int percent = "complete".equals(s.state) ? 100 : s.progressPercent();
            progressBar.setProgress(percent < 0 ? 0 : percent * 10);
            progressText.setText(percent < 0 ? "—" : percent + " %");
        }
    }

    private void refreshButtons() {
        boolean activeJob = online && lastStatus != null && lastStatus.isActiveJob();
        printButtons.setVisibility(activeJob ? VISIBLE : GONE);
        pauseButton.setEnabled(activeJob && !commandInFlight);
        cancelButton.setEnabled(activeJob && !commandInFlight);
        emergencyButton.setEnabled(online && !commandInFlight);
        emergencyButton.setAlpha(emergencyButton.isEnabled() ? 1f : 0.45f);
    }

    private static String tempWithTarget(double temperature, double target) {
        String text = PrinterStatus.formatTemperature(temperature);
        if (!Double.isNaN(target) && target > 0) {
            text += " / " + Math.round(target) + " °C";
        }
        return text;
    }

    private static int parseColor(String color) {
        if (color == null || !color.startsWith("#")) {
            return 0;
        }
        try {
            return Color.parseColor(color);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ Fabriques UI

    private TextView bigValue(LinearLayout row, String label) {
        LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(VERTICAL);
        TextView value = new TextView(getContext());
        value.setText("—");
        value.setTextColor(COLOR_TEXT);
        value.setTextSize(14);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setSingleLine(true);
        cell.addView(value);
        TextView caption = new TextView(getContext());
        caption.setText(label);
        caption.setTextColor(COLOR_MUTED);
        caption.setTextSize(10);
        caption.setSingleLine(true);
        cell.addView(caption);
        row.addView(cell, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        return value;
    }

    private TextView tempCell(LinearLayout row, int icon, String label) {
        LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(VERTICAL); cell.setGravity(Gravity.CENTER);
        ImageView image = new ImageView(getContext());
        image.setImageResource(icon); image.setContentDescription(label);
        cell.addView(image, new LayoutParams(dp(26), dp(26)));
        TextView name = new TextView(getContext());
        name.setText(label); name.setTextColor(COLOR_MUTED); name.setTextSize(12);
        name.setGravity(Gravity.CENTER); name.setSingleLine(true);
        cell.addView(name);
        TextView value = new TextView(getContext());
        value.setText("—"); value.setTextColor(COLOR_TEXT); value.setTextSize(17);
        value.setTypeface(Typeface.DEFAULT_BOLD); value.setGravity(Gravity.CENTER);
        value.setSingleLine(true);
        cell.addView(value);
        row.addView(cell, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        return value;
    }

    private TextView tempRow(LinearLayout card, String label) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setPadding(0, dp(7), 0, dp(2));
        TextView name = new TextView(getContext());
        name.setText(label);
        name.setTextColor(COLOR_MUTED);
        name.setTextSize(14);
        row.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView value = new TextView(getContext());
        value.setText("—");
        value.setTextColor(COLOR_TEXT);
        value.setTextSize(15);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(value);
        card.addView(row);
        return value;
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private TextView sectionTitlePadded(String text) {
        TextView title = sectionTitle(text);
        title.setPadding(dp(2), dp(16), dp(2), dp(8));
        return title;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setBackground(cardBackground());
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        return card;
    }

    private void addCard(View card) {
        LayoutParams params = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        addView(card, params);
    }

    private GradientDrawable cardBackground() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), COLOR_CARD_BORDER);
        return bg;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
