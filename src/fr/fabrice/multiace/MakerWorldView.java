package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Écran Trancher (MakerWorld → U1), en 3 étapes :
 * 1 Récupérer (page officielle MakerWorld, import, partage),
 * 2 Convertir (profil auteur gardé, machine U1, mapping couleurs),
 * 3 Trancher et imprimer (slicer U1 compagnon, retour G-code,
 * envoi Moonraker confirmé).
 *
 * Aucune API non officielle, aucun mot de passe saisi ni stocké
 * par l'application : la connexion se fait sur la page officielle,
 * dans la WebView, par l'utilisateur lui-même.
 */
final class MakerWorldView extends ScrollView {

    interface Listener {
        void onOpenMakerWorld(String url);
        /** Importer le dernier .3mf/.stl téléchargé (générique). */
        void onImportLatestDownload();
        void onImportFile(boolean gcode);
        void onOpenWebMultiAce();
        void onPrintStarted(String filename);
        /** Déclaration locale sans ACE à conserver par profil. */
        void onDeclaredSaved(int head, String color, String material);
    }

    static final String SLICER_PACKAGE = "com.u1.slicer.orca";
    static final String SLICER_INSTALL_URL =
            "https://github.com/taylormadearmy/u1-slicer-for-android/releases";
    private static final long MAX_MODEL_BYTES = 150L * 1024 * 1024;
    private static final long MAX_GCODE_BYTES = 300L * 1024 * 1024;

    private static final int COLOR_BG = Color.rgb(5, 6, 7);
    private static final int COLOR_CARD = Color.rgb(23, 26, 33);
    private static final int COLOR_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_WARNING = Color.rgb(255, 138, 61); // avertissement seulement
    private static final int COLOR_GREEN = Color.rgb(16, 185, 129);
    private static final int COLOR_RED = Color.rgb(255, 107, 107);

    private final LinearLayout content;
    private final EditText linkInput;
    private final TextView sourceHelp;
    private final Button openSourceButton;
    private final Button importDownloadButton;
    private final LinearLayout libraryBox;
    private final TextView statusText;
    private final LinearLayout detailBox;
    private LinearLayout step1Card;
    private LinearLayout libraryCard;
    private LinearLayout step2Card;
    private LinearLayout step3Card;
    private TextView flowStepsText;
    private TextView flowActionText;
    private Button changeModelButton;
    private int flowStage = SlicerFlowLogic.STAGE_DOWNLOAD;
    private String autoConvertPath = "";
    private File pendingArrivedFile;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();

    private Listener listener;
    private String serverUrl;
    private String aceStateJson;
    private PrinterStatus printerStatus;
    private final String[] declaredColors = {"", "", "", ""};
    private final String[] declaredMaterials = {"", "", "", ""};
    private File selected;
    private ThreeMfConverter.Summary selectedSummary;
    private int loadingPercent = -1;
    private boolean detailedReady = true;
    private TextView loadingText;

    /** Cache résumé+miniatures par fichier (clé chemin+taille+date). */
    private static final class CachedAnalysis {
        ThreeMfConverter.Summary summary;
        Bitmap projectThumbnail;
        final Map<Integer, Bitmap> plateThumbnails = new HashMap<>();
    }
    private static final Map<String, CachedAnalysis> ANALYSIS_CACHE =
            new LinkedHashMap<String, CachedAnalysis>(8, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, CachedAnalysis> eldest) {
                    return size() > 4;
                }
            };
    private static String cacheKey(File file) {
        return file.getAbsolutePath() + "|" + file.length() + "|"
                + file.lastModified();
    }
    private MakerWorldLogic.GcodeSummary selectedGcode;
    private int[] filamentToHead;
    private int[] gcodeBaselineHeads;
    /** Bobines ACE choisies sans chargement (préparation, v10.2). */
    private ColorAssignmentLogic.PlannedSpool[] plannedModelSpools;
    private ColorAssignmentLogic.PlannedSpool[] plannedGcodeSpools;
    /** Plan à transférer au fichier converti/tranché suivant. */
    private ColorAssignmentLogic.PlannedSpool[] pendingPlannedTransfer;
    private boolean busy;
    private boolean aceCommandInFlight;
    private SlicerLogic.Overrides sliceOverrides;
    private ProgressBar sliceProgressBar;
    private TextView sliceProgressText;
    private Button sliceHereButton;
    private Button sliceCancelButton;
    private String lastSliceDiagnostic = "";
    private GcodePreviewLogic.Preview selectedPreview;
    private Bitmap selectedThumbnail;
    /** Miniature plateau du projet source 3MF (image du projet). */
    private Bitmap selectedProjectThumbnail;
    private Bitmap recoloredThumbnailCache;
    /** Miniatures par plateau (0-based), projets multi-plateaux. */
    private final Map<Integer, Bitmap> plateThumbnails =
            new HashMap<>();
    /** Plateau choisi : -1 = tous, sinon index 0-based. */
    private int selectedPlate = 0;
    private final Map<Integer, double[]> placementOffsets =
            new HashMap<>();
    private boolean placementDirty;
    private String placementSelectedName = "";
    private String recoloredThumbnailKey = "";
    private final Map<String, int[]> inferredPaletteCache =
            new HashMap<>();
    private String lastUploadDiagnostic = "";
    private ProgressBar uploadProgressBar;
    private PrintOptions.Holder printOptionsHolder;
    private TextView uploadProgressText;
    private boolean previewPlaying;
    private final Runnable previewPlayStep = new Runnable() {
        @Override public void run() {
            if (!previewPlaying || selectedPreview == null
                    || previewSeek == null) {
                return;
            }
            int next = previewSeek.getProgress() + 1;
            if (next >= selectedPreview.layerCount()) {
                previewPlaying = false;
                if (previewPlayButton != null) {
                    previewPlayButton.setText(I18n.t("▶ Lire les couches"));
                }
                return;
            }
            previewSeek.setProgress(next);
            mainHandler.postDelayed(this, 90);
        }
    };
    private SeekBar previewSeek;
    private Button previewPlayButton;
    /** Têtes voulues par filament du G-code tranché (v9.7). */
    private int[] gcodeWantedHeads;
    private boolean[] gcodeUsedSlots;
    private int previewLayerIndex = -1;
    private boolean previewRequested;
    private boolean previewLoading;
    private Bitmap toolheadBase;
    private final Map<Integer, Bitmap> toolheadCache = new HashMap<>();

    MakerWorldView(Context context) {
        super(context);
        setFillViewport(true);
        setBackgroundColor(COLOR_BG);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(28));
        addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText("MakerWorld → U1");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);
        TextView intro = muted(I18n.t("Récupère un modèle MakerWorld, ")
                + I18n.t("convertis-le pour ta U1, tranche-le sur le ")
                + I18n.t("téléphone et imprime depuis l’application."));
        intro.setPadding(0, dp(4), 0, dp(6));
        content.addView(intro);
        content.addView(flowBannerCard());

        // ---- Étape 1 : Récupérer
        LinearLayout step1 = card();
        step1Card = step1;
        step1.addView(sectionTitle(I18n.t("1 · Récupérer le modèle")));
        sourceHelp = muted(I18n.t("Colle le lien du modèle MakerWorld, puis ")
                + I18n.t("« Ouvrir MakerWorld » : tu te connectes toi-même sur la ")
                + I18n.t("page officielle (l’application ne voit ni ne garde ton ")
                + I18n.t("mot de passe), tu choisis le profil de l’auteur et tu ")
                + I18n.t("touches Télécharger. Le fichier .3mf arrivera tout seul ")
                + I18n.t("dans la bibliothèque ci-dessous. Un compte MakerWorld est ")
                + I18n.t("demandé par le site pour télécharger un profil."));
        sourceHelp.setPadding(0, dp(10), 0, 0);
        step1.addView(sourceHelp);
        linkInput = new EditText(context);
        linkInput.setHint("https://makerworld.com/fr/models/…");
        linkInput.setTextColor(COLOR_TEXT);
        linkInput.setHintTextColor(COLOR_MUTED);
        linkInput.setSingleLine(true);
        LinearLayout.LayoutParams linkParams = matchWrap();
        linkParams.topMargin = dp(10);
        step1.addView(linkInput, linkParams);
        openSourceButton = primaryButton(I18n.t("Ouvrir MakerWorld"));
        openSourceButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { openMakerWorld(); }
        });
        step1.addView(openSourceButton, topMargin(matchWrap(), 10));
        // Import generique du dernier telechargement (navigateur,
        // partage...) : garde sans mention d'un autre site.
        importDownloadButton = secondaryButton(
                I18n.t("J’ai téléchargé : importer le fichier"));
        importDownloadButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onImportLatestDownload();
                }
            }
        });
        step1.addView(importDownloadButton, topMargin(matchWrap(), 8));
        Button importButton = secondaryButton(
                I18n.t("Importer un fichier .3mf ou .stl du téléphone"));
        importButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onImportFile(false);
                }
            }
        });
        step1.addView(importButton, topMargin(matchWrap(), 8));
        step1.addView(paddedMuted(I18n.t("Tu peux aussi partager un .3mf ou ")
                + I18n.t("un .stl depuis ton navigateur vers U1 Home.")));
        addCard(step1);

        // ---- Bibliothèque
        LinearLayout library = card();
        libraryCard = library;
        library.addView(sectionTitle(I18n.t("Bibliothèque de l’application")));
        libraryBox = new LinearLayout(context);
        libraryBox.setOrientation(LinearLayout.VERTICAL);
        library.addView(libraryBox);
        addCard(library);

        // ---- Étapes 2 et 3 : détail du fichier choisi
        detailBox = new LinearLayout(context);
        detailBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(detailBox);

        statusText = muted("");
        statusText.setPadding(dp(2), dp(10), dp(2), 0);
        content.addView(statusText);
        applyFlowStage(false);
    }

    /** Bandeau simple : une étape à la fois, sans fenêtre à fermer. */
    private LinearLayout flowBannerCard() {
        LinearLayout banner = card();
        flowStepsText = new TextView(getContext());
        flowStepsText.setTextColor(COLOR_TEXT);
        flowStepsText.setTextSize(15);
        flowStepsText.setTypeface(Typeface.DEFAULT_BOLD);
        banner.addView(flowStepsText);
        flowActionText = muted("");
        flowActionText.setPadding(0, dp(5), 0, 0);
        banner.addView(flowActionText);
        changeModelButton = secondaryButton(
                I18n.t("Changer de modèle"));
        changeModelButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (busy || SlicerEngine.isSlicing()) return;
                autoConvertPath = "";
                flowStage = SlicerFlowLogic.STAGE_DOWNLOAD;
                applyFlowStage(true);
                setStatus("");
            }
        });
        banner.addView(changeModelButton, topMargin(matchWrap(), 8));
        return banner;
    }

    private void applyFlowStage(boolean scrollTop) {
        if (step1Card != null) {
            step1Card.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? View.VISIBLE : View.GONE);
        }
        if (libraryCard != null) {
            libraryCard.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? View.VISIBLE : View.GONE);
        }
        if (detailBox != null) {
            detailBox.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? View.GONE : View.VISIBLE);
        }
        if (step2Card != null) {
            step2Card.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_CONVERT
                    ? View.VISIBLE : View.GONE);
        }
        if (step3Card != null) {
            step3Card.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_SLICE
                    ? View.VISIBLE : View.GONE);
        }
        if (flowStepsText != null) {
            flowStepsText.setText(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? I18n.t("● 1 Télécharger   ○ 2 Convertir   ○ 3 Trancher")
                    : flowStage == SlicerFlowLogic.STAGE_CONVERT
                    ? I18n.t("✓ 1 Télécharger   ● 2 Convertir   ○ 3 Trancher")
                    : I18n.t("✓ 1 Télécharger   ✓ 2 Convertir   ● 3 Trancher"));
        }
        if (flowActionText != null) {
            flowActionText.setText(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? I18n.t("Télécharge ou importe un modèle : la conversion partira toute seule.")
                    : flowStage == SlicerFlowLogic.STAGE_CONVERT
                    ? I18n.t("Conversion automatique pour la U1, puis passage direct au trancheur.")
                    : I18n.t("Choisis le plateau, les couleurs et les bobines, puis touche Trancher ici."));
        }
        if (changeModelButton != null) {
            changeModelButton.setVisibility(flowStage
                    == SlicerFlowLogic.STAGE_DOWNLOAD
                    ? View.GONE : View.VISIBLE);
            changeModelButton.setEnabled(!busy
                    && !SlicerEngine.isSlicing());
        }
        if (scrollTop) {
            post(new Runnable() {
                @Override public void run() { smoothScrollTo(0, 0); }
            });
        }
    }

    private void setFlowStage(int stage, boolean scrollTop) {
        flowStage = stage;
        applyFlowStage(scrollTop);
    }

    /**
     * Enchaînement automatique après lecture complète : convertir
     * un .3mf source, sinon montrer directement le trancheur ou
     * l'envoi. Jamais de tranchage/impression sans le toucher de
     * l'utilisateur, pour garder plateau/couleurs/bobines à lui.
     */
    private void advanceFlowAfterRead(boolean hasError) {
        if (selected == null) return;
        int action = SlicerFlowLogic.nextAction(selected.getName(),
                detailedReady,
                selectedSummary != null && selectedSummary.ok,
                hasError);
        if (action == SlicerFlowLogic.ACTION_AUTO_CONVERT) {
            String path = selected.getAbsolutePath();
            setFlowStage(SlicerFlowLogic.STAGE_CONVERT, true);
            if (!path.equals(autoConvertPath)) {
                autoConvertPath = path;
                setStatus(I18n.t("Modèle reçu. Conversion automatique pour la U1…"));
                convertSelected();
            }
            return;
        }
        if (action == SlicerFlowLogic.ACTION_SHOW_SLICER
                || action == SlicerFlowLogic.ACTION_SHOW_SEND) {
            autoConvertPath = "";
            setFlowStage(SlicerFlowLogic.STAGE_SLICE, true);
            if (action == SlicerFlowLogic.ACTION_SHOW_SLICER) {
                setStatus(I18n.t("Prêt à trancher : choisis le plateau, les couleurs et les bobines."));
            }
            return;
        }
        if (action == SlicerFlowLogic.ACTION_SHOW_ERROR) {
            autoConvertPath = "";
            setFlowStage(SlicerFlowLogic.STAGE_CONVERT, true);
        }
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setServerUrl(String serverUrl) {
        this.serverUrl = serverUrl;
    }

    /** État MultiACE déjà lu par l’Accueil, pour proposer les bobines. */
    /** Bobines déclarées localement (sans ACE), par profil. */
    void setDeclaredFilaments(String[] colors, String[] materials) {
        for (int i = 0; i < 4; i++) {
            declaredColors[i] = colors != null && i < colors.length
                    && colors[i] != null ? colors[i] : "";
            declaredMaterials[i] = materials != null
                    && i < materials.length && materials[i] != null
                    ? materials[i] : "";
        }
    }

    void setAceStateJson(String json) {
        boolean firstState = this.aceStateJson == null && json != null;
        this.aceStateJson = json;
        if (firstState && selected != null) {
            // Les bobines réelles par tête viennent d'arriver :
            // rafraîchir l'affectation des couleurs (v9.7).
            renderDetailKeepingScroll();
        }
    }

    static File libraryDir(Context context) {
        File dir = new File(context.getFilesDir(), "makerworld");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    void start() {
        PrintOptions.refresh(getContext(), printOptionsHolder);
        if (selected == null) {
            flowStage = SlicerFlowLogic.STAGE_DOWNLOAD;
        }
        refreshLibrary(null);
        applyFlowStage(false);
        refreshSpoolSourcesAsync(false);
    }

    /** Après import/partage/téléchargement : sélectionner le fichier. */
    void onFileArrived(File file) {
        // La fenêtre MakerWorld est déjà fermée par MainActivity :
        // on enchaîne directement lecture -> conversion -> trancheur.
        autoConvertPath = "";
        setFlowStage(SlicerFlowLogic.STAGE_CONVERT, true);
        setStatus(I18n.t("Modèle reçu : ") + file.getName()
                + I18n.t(". Lecture puis conversion automatique…"));
        refreshLibrary(file);
    }

    // ---------------------------------------------------------- Étape 1

    private void openMakerWorld() {
        String raw = linkInput.getText() == null
                ? "" : linkInput.getText().toString();
        String url = MakerWorldLogic.normalizeMakerWorldUrl(raw);
        if (url == null) {
            if (raw.trim().isEmpty()) {
                url = "https://makerworld.com/";
            } else {
                Toast.makeText(getContext(),
                        I18n.t("Ce lien n’est pas un lien MakerWorld. Colle un lien ")
                                + I18n.t("makerworld.com, ou laisse le champ vide ")
                                + I18n.t("pour ouvrir la page d’accueil."),
                        Toast.LENGTH_LONG).show();
                return;
            }
        }
        if (listener != null) {
            listener.onOpenMakerWorld(url);
        }
    }

    // ------------------------------------------------------- Bibliothèque

    private void refreshLibrary(File select) {
        libraryBox.removeAllViews();
        File[] files = libraryDir(getContext()).listFiles();
        List<File> models = new ArrayList<>();
        if (files != null) {
            for (File file : files) {
                String name = file.getName().toLowerCase(Locale.ROOT);
                if (file.isFile() && (name.endsWith(".3mf")
                        || name.endsWith(".stl")
                        || name.endsWith(".gcode"))) {
                    models.add(file);
                }
            }
        }
        models.sort(new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        if (models.isEmpty()) {
            libraryBox.addView(paddedMuted(I18n.t("Aucun modèle pour l’instant. ")
                    + I18n.t("Récupère un modèle MakerWorld, ou importe un fichier.")));
        }
        for (final File file : models) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            LinearLayout texts = new LinearLayout(getContext());
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(getContext());
            boolean isSelected = selected != null
                    && file.getAbsolutePath().equals(selected.getAbsolutePath());
            name.setText((isSelected ? "● " : "") + file.getName());
            name.setTextColor(isSelected ? COLOR_EMERALD : COLOR_TEXT);
            name.setTextSize(14);
            name.setTypeface(isSelected
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            texts.addView(name);
            TextView meta = muted(formatDate(file.lastModified()) + " · "
                    + MakerWorldLogic.formatSize(file.length()));
            meta.setTextSize(12);
            texts.addView(meta);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f));
            Button delete = smallButton(I18n.t("Supprimer"));
            delete.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    confirmDelete(file);
                }
            });
            row.addView(delete);
            row.setClickable(true);
            row.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { selectFile(file); }
            });
            libraryBox.addView(row);
        }
        if (select != null && select.isFile()) {
            selectFile(select);
        } else if (selected != null && !selected.isFile()) {
            flowStage = SlicerFlowLogic.STAGE_DOWNLOAD;
            selected = null;
            selectedSummary = null;
            selectedGcode = null;
            renderDetail();
        }
    }

    private void confirmDelete(final File file) {
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Supprimer ce fichier ?"))
                .setMessage(file.getName() + I18n.t("\n\nSeule la copie dans ")
                        + I18n.t("l’application part. Rien n’est touché sur ")
                        + I18n.t("l’imprimante ni sur MakerWorld."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Supprimer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                if (file.delete()) {
                                    if (selected != null && file.getAbsolutePath()
                                            .equals(selected.getAbsolutePath())) {
                                        selected = null;
                                        selectedSummary = null;
                                        selectedGcode = null;
                                        flowStage = SlicerFlowLogic.STAGE_DOWNLOAD;
                                        renderDetail();
                                    }
                                    refreshLibrary(null);
                                } else {
                                    Toast.makeText(getContext(),
                                            "Suppression impossible.",
                                            Toast.LENGTH_LONG).show();
                                }
                            }
                        })
                .show();
    }

    private void selectFile(final File file) {
        if (busy) {
            // Dernier modèle reçu pendant lecture/conversion :
            // il sera pris dès que le travail en cours finit.
            pendingArrivedFile = file;
            setStatus(I18n.t("Modèle reçu : ") + file.getName()
                    + I18n.t(". Lecture puis conversion automatique…"));
            return;
        }
        selected = file;
        setFlowStage(SlicerFlowLogic.STAGE_CONVERT, false);
        selectedSummary = null;
        selectedGcode = null;
        selectedPreview = null;
        selectedThumbnail = null;
        selectedProjectThumbnail = null;
        plateThumbnails.clear();
        selectedPlate = 0;
        placementOffsets.clear();
        placementDirty = false;
        placementSelectedName = "";
        recoloredThumbnailCache = null;
        recoloredThumbnailKey = "";
        inferredPaletteCache.clear();
        previewPlaying = false;
        filamentToHead = null;
        plannedModelSpools = null;
        plannedGcodeSpools = null;
        gcodeWantedHeads = null;
        gcodeUsedSlots = null;
        previewLayerIndex = -1;
        previewRequested = false;
        previewLoading = false;
        sliceOverrides = null;
        loadingPercent = 0;
        detailedReady = false;
        // Cache : rouvrir le même fichier (inchangé) est instantané,
        // sans rescanner géométrie ni miniatures.
        String lowerName = file.getName().toLowerCase(Locale.ROOT);
        if (!lowerName.endsWith(".gcode") && !lowerName.endsWith(".stl")) {
            CachedAnalysis cached;
            synchronized (ANALYSIS_CACHE) {
                cached = ANALYSIS_CACHE.get(cacheKey(file));
            }
            if (cached != null) {
                selectedSummary = cached.summary;
                selectedProjectThumbnail = cached.projectThumbnail;
                plateThumbnails.clear();
                plateThumbnails.putAll(cached.plateThumbnails);
                if (cached.summary != null && cached.summary.ok) {
                    filamentToHead = defaultMapping(cached.summary);
                    plannedModelSpools = plannedForCount(
                            pendingPlannedTransfer,
                            cached.summary.filaments.size(), false);
                }
                pendingPlannedTransfer = null;
                loadingPercent = -1;
                detailedReady = true;
                refreshLibrary(null);
                renderDetail();
                setStatus("");
                advanceFlowAfterRead(false);
                return;
            }
        }
        refreshLibrary(null);
        renderDetail();
        setStatus(I18n.t("Lecture de ") + file.getName() + "… 0 %");
        busy = true;
        network.execute(new Runnable() {
            @Override public void run() {
                final String name = file.getName().toLowerCase(Locale.ROOT);
                ThreeMfConverter.Summary summary = null;
                MakerWorldLogic.GcodeSummary gcode = null;
                GcodePreviewLogic.Preview preview = null;
                Bitmap thumbnail = null;
                Bitmap projectThumbnail = null;
                final Map<Integer, Bitmap> loadedPlateThumbs =
                        new HashMap<>();
                String error = null;
                try {
                    if (name.endsWith(".gcode")) {
                        if (file.length() > MAX_GCODE_BYTES) {
                            error = I18n.t("G-code trop gros pour être lu ici (")
                                    + MakerWorldLogic.formatSize(file.length())
                                    + ").";
                        } else {
                            // Choix impression d'abord : tête+queue
                            // seulement, jamais relecture complète
                            // ni réécriture miniature ici (crash/OOM
                            // après tranchage sur gros G-code).
                            String metaText = readHead(file, 512 * 1024)
                                    + "\n" + readTail(file, 512 * 1024);
                            gcode = MakerWorldLogic.analyzeGcode(metaText);
                            preview = GcodePreviewLogic
                                    .parseMetadata(metaText);
                            thumbnail = GcodeThumbnailRenderer
                                    .existingThumbnail(file);
                        }
                    } else if (name.endsWith(".stl")) {
                        summary = stlSummary();
                    } else if (file.length() > MAX_MODEL_BYTES) {
                        error = I18n.t("Modèle trop gros pour être converti sur le ")
                                + I18n.t("téléphone (")
                                + MakerWorldLogic.formatSize(file.length())
                                + ").";
                    } else {
                        // Chemin rapide d'abord (anciennes versions) :
                        // configs + miniatures seulement, géométrie
                        // lourde non décompressée, affichage immédiat.
                        // Analyse couleurs/plateaux complète ensuite,
                        // en arrière-plan, seulement si nécessaire.
                        ThreeMfConverter.Analysis fast =
                                ThreeMfConverter.analyzeFast(file);
                        if (fast.summary != null && fast.summary.ok) {
                            final ThreeMfConverter.Summary fastSummary =
                                    fast.summary;
                            final Map<Integer, Bitmap> fastThumbs =
                                    new HashMap<>();
                            for (Map.Entry<Integer, byte[]> e
                                    : fast.platePngs.entrySet()) {
                                Bitmap b = decodeBounded(
                                        e.getValue(), 400);
                                if (b != null) {
                                    fastThumbs.put(e.getKey(), b);
                                }
                            }
                            byte[] fp = fast.platePngs.get(0);
                            if (fp == null
                                    && !fast.platePngs.isEmpty()) {
                                fp = fast.platePngs.values()
                                        .iterator().next();
                            }
                            final Bitmap fastProject = fp == null
                                    ? null : decodeBounded(fp, 600);
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (selected == null
                                            || !file.getAbsolutePath()
                                                    .equals(selected
                                                            .getAbsolutePath())
                                            || detailedReady) {
                                        return;
                                    }
                                    selectedSummary = fastSummary;
                                    selectedProjectThumbnail =
                                            fastProject;
                                    plateThumbnails.clear();
                                    plateThumbnails.putAll(fastThumbs);
                                    filamentToHead =
                                            defaultMapping(fastSummary);
                                    renderDetail();
                                }
                            });
                        }
                        // Une seule passe ZIP : résumé + miniatures
                        // plateaux, progression % en arrière-plan
                        // (avant : 3 décompressions complètes).
                        ThreeMfConverter.Analysis analysis =
                                ThreeMfConverter.analyzeDetailed(file,
                                new ThreeMfConverter.ProgressListener() {
                                    @Override public void onProgress(
                                            final int percent) {
                                        mainHandler.post(new Runnable() {
                                            @Override public void run() {
                                                if (selected == null
                                                        || !file.getAbsolutePath()
                                                                .equals(selected
                                                                        .getAbsolutePath())) {
                                                    return;
                                                }
                                                loadingPercent = percent;
                                                setStatus(I18n.t("Lecture de ")
                                                        + file.getName()
                                                        + "… " + percent
                                                        + " %");
                                                if (loadingText != null) {
                                                    loadingText.setText(
                                                            I18n.t("Lecture du fichier…")
                                                                    + " " + percent
                                                                    + " %");
                                                }
                                            }
                                        });
                                    }
                                });
                        summary = analysis.summary;
                        for (Map.Entry<Integer, byte[]> entry
                                : analysis.platePngs.entrySet()) {
                            Bitmap plateThumb = decodeBounded(
                                    entry.getValue(), 400);
                            if (plateThumb != null) {
                                loadedPlateThumbs.put(
                                        entry.getKey(), plateThumb);
                            }
                        }
                        byte[] platePng = analysis.platePngs.get(0);
                        if (platePng == null
                                && !analysis.platePngs.isEmpty()) {
                            platePng = analysis.platePngs.values()
                                    .iterator().next();
                        }
                        if (platePng != null) {
                            projectThumbnail = decodeBounded(
                                    platePng, 600);
                        }
                    }
                } catch (Throwable e) {
                    error = I18n.t("Lecture impossible, fichier conservé : ")
                            + file.getName();
                }
                final ThreeMfConverter.Summary resultSummary = summary;
                final MakerWorldLogic.GcodeSummary resultGcode = gcode;
                final GcodePreviewLogic.Preview resultPreview = preview;
                final Bitmap resultThumbnail = thumbnail;
                final Bitmap resultProjectThumbnail = projectThumbnail;
                final String resultError = error;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (selected == null || !file.getAbsolutePath()
                                .equals(selected.getAbsolutePath())) {
                            return;
                        }
                        selectedSummary = resultSummary;
                        selectedGcode = resultGcode;
                        selectedPreview = resultPreview;
                        selectedThumbnail = resultThumbnail;
                        selectedProjectThumbnail =
                                resultProjectThumbnail;
                        plateThumbnails.clear();
                        plateThumbnails.putAll(loadedPlateThumbs);
                        loadingPercent = -1;
                        detailedReady = true;
                        if (resultSummary != null && resultSummary.ok) {
                            CachedAnalysis cached = new CachedAnalysis();
                            cached.summary = resultSummary;
                            cached.projectThumbnail =
                                    resultProjectThumbnail;
                            cached.plateThumbnails.putAll(
                                    loadedPlateThumbs);
                            synchronized (ANALYSIS_CACHE) {
                                ANALYSIS_CACHE.put(cacheKey(file), cached);
                            }
                        }
                        if (resultSummary != null && resultSummary.ok) {
                            filamentToHead = defaultMapping(resultSummary);
                            plannedModelSpools = plannedForCount(
                                    pendingPlannedTransfer,
                                    resultSummary.filaments.size(), false);
                        }
                        if (resultGcode != null) {
                            initGcodeAssignment(resultGcode,
                                    resultPreview);
                            plannedGcodeSpools = plannedForCount(
                                    pendingPlannedTransfer,
                                    gcodeWantedHeads == null ? 0
                                            : gcodeWantedHeads.length,
                                    false);
                            if (plannedGcodeSpools == null) {
                                plannedGcodeSpools = PlannedSpoolStore.load(
                                        getContext(), serverUrl,
                                        file.getName());
                            }
                        }
                        pendingPlannedTransfer = null;
                        setStatus(resultError == null ? "" : resultError);
                        renderDetail();
                        advanceFlowAfterRead(resultError != null);
                        File pending = pendingArrivedFile;
                        pendingArrivedFile = null;
                        if (pending != null && pending.isFile()
                                && !pending.getAbsolutePath().equals(
                                        file.getAbsolutePath())) {
                            autoConvertPath = "";
                            refreshLibrary(pending);
                        }
                    }
                });
            }
        });
    }

    /** Têtes par défaut, comptées par plateau choisi. */
    private int[] defaultMapping(ThreeMfConverter.Summary summary) {
        return MultiColorLogic.defaultHeads(summary, selectedPlate);
    }

    private boolean perPlateMode(ThreeMfConverter.Summary summary) {
        return summary != null && (summary.plates.size() > 1
                || summary.filaments.size() > 4);
    }

    /** Au changement de plateau, têtes du plateau (bobines gardées). */
    private void applyPlateDefaultHeads(int plateIndex) {
        if (selectedSummary == null || filamentToHead == null) return;
        int[] filaments = MultiColorLogic.plateFilaments(
                selectedSummary, plateIndex);
        for (int rank = 0; rank < filaments.length; rank++) {
            int filament = filaments[rank];
            if (filament < filamentToHead.length
                    && plannedAt(false, filament) == null) {
                filamentToHead[filament] = rank % 4;
            }
        }
    }

    // ----------------------------------------------------- Étapes 2 et 3

    private void renderDetail() {
        detailBox.removeAllViews();
        step2Card = null;
        step3Card = null;
        if (selected == null) {
            applyFlowStage(false);
            return;
        }
        String name = selected.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".gcode")) {
            renderGcodeDetail();
        } else {
            renderModelDetail();
        }
        applyFlowStage(false);
    }

    private void renderModelDetail() {
        LinearLayout step2 = card();
        step2Card = step2;
        step3Card = null;
        step2.addView(sectionTitle(I18n.t("2 · Convertir pour la U1")));
        TextView fileName = new TextView(getContext());
        fileName.setText(selected.getName());
        fileName.setTextColor(COLOR_TEXT);
        fileName.setTextSize(15);
        fileName.setTypeface(Typeface.DEFAULT_BOLD);
        fileName.setPadding(0, dp(4), 0, 0);
        step2.addView(fileName);
        if (selectedSummary == null) {
            loadingText = paddedMuted(I18n.t("Lecture du fichier…")
                    + (loadingPercent >= 0
                            ? " " + loadingPercent + " %" : ""));
            step2.addView(loadingText);
            detailBox.addView(step2);
            return;
        }
        if (!selectedSummary.ok) {
            TextView error = paddedMuted(I18n.t("Ce fichier ne peut pas être ")
                    + "converti : " + selectedSummary.error);
            error.setTextColor(COLOR_RED);
            step2.addView(error);
            detailBox.addView(step2);
            return;
        }
        TextView summary = muted(selectedSummary.summaryText());
        summary.setTextSize(13);
        summary.setPadding(0, dp(6), 0, 0);
        step2.addView(summary);

        // Couleurs avant impression : un seul bloc, à l'étape 3
        // juste avant de trancher (pas de doublon étapes 2/3).
        // Si le choix change après conversion, « Trancher ici »
        // reconvertit automatiquement avec ces têtes.
        final boolean alreadyConverted = selected.getName()
                .toLowerCase(Locale.ROOT).endsWith("-u1.3mf");
        Button convert = primaryButton(alreadyConverted
                ? I18n.t("Reconvertir pour la U1") : I18n.t("Convertir pour la U1"));
        convert.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { convertSelected(); }
        });
        step2.addView(convert, topMargin(matchWrap(), 12));
        detailBox.addView(step2);

        LinearLayout step3 = card();
        step3Card = step3;
        step3.addView(sectionTitle(I18n.t("3 · Trancher et imprimer")));
        if (!detailedReady && !selected.getName()
                .toLowerCase(Locale.ROOT).endsWith(".stl")) {
            // Couleurs/plateaux/placement seulement quand l'analyse
            // complète (arrière-plan, en cache) est prête.
            loadingText = paddedMuted(I18n.t("Lecture du fichier…")
                    + (loadingPercent >= 0
                            ? " " + loadingPercent + " %" : ""));
            step3.addView(loadingText);
            detailBox.addView(step3);
            return;
        }
        final boolean isStl = selected.getName().toLowerCase(Locale.ROOT)
                .endsWith(".stl");
        step3.addView(muted(alreadyConverted || isStl
                ? I18n.t("Tranche directement ici, dans U1 Home, avec le ")
                        + I18n.t("moteur Snapmaker Orca embarqué. Les réglages ")
                        + I18n.t("ci-dessous partent du profil de l’auteur : ")
                        + I18n.t("touche pour changer.")
                : I18n.t("La conversion automatique se termine, puis le trancheur s’ouvre ici.")));
        if (selectedSummary.plates.size() > 1) {
            step3.addView(plateSelectorBlock());
        }
        if (!isStl && !selectedSummary.placements.isEmpty()) {
            step3.addView(placementBlock());
        }
        if (!selectedSummary.filaments.isEmpty()) {
            step3.addView(modelAssignmentBlock(true));
        }
        if (sliceOverrides == null) {
            sliceOverrides = SlicerLogic.defaultsFromSummary(
                    selectedSummary);
        }
        step3.addView(sliceSettingsRow());
        // Options visibles dès l'étape Trancher (v11.8), pas
        // seulement dans la confirmation : choix mémorisés.
        printOptionsHolder = PrintOptions.inlineView(getContext());
        step3.addView(printOptionsHolder.view,
                topMargin(matchWrap(), 12));
        sliceHereButton = primaryButton(I18n.t("Trancher ici"));
        sliceHereButton.setEnabled((alreadyConverted || isStl)
                && !SlicerEngine.isSlicing());
        sliceHereButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { sliceHere(); }
        });
        step3.addView(sliceHereButton, topMargin(matchWrap(), 10));
        sliceProgressBar = new ProgressBar(getContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        sliceProgressBar.setMax(100);
        sliceProgressBar.setProgress(0);
        sliceProgressBar.setVisibility(SlicerEngine.isSlicing()
                ? View.VISIBLE : View.GONE);
        step3.addView(sliceProgressBar, topMargin(matchWrap(), 10));
        sliceProgressText = muted("");
        step3.addView(sliceProgressText);
        sliceCancelButton = secondaryButton(I18n.t("Annuler le tranchage"));
        sliceCancelButton.setVisibility(SlicerEngine.isSlicing()
                ? View.VISIBLE : View.GONE);
        sliceCancelButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                SlicerEngine.cancel();
                setStatus(I18n.t("Annulation du tranchage…"));
            }
        });
        step3.addView(sliceCancelButton, topMargin(matchWrap(), 8));
        if (!SlicerEngine.isAvailable()) {
            TextView warn = paddedMuted(I18n.t("Le moteur embarqué ne démarre ")
                    + I18n.t("pas sur ce téléphone (arm64 requis). Utilise le ")
                    + "slicer externe ci-dessous.");
            warn.setTextColor(COLOR_WARNING);
            step3.addView(warn);
        }
        Button external = secondaryButton(
                I18n.t("Trancher avec le slicer externe (repli)"));
        external.setEnabled(alreadyConverted || isStl);
        external.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { sendToSlicer(); }
        });
        step3.addView(external, topMargin(matchWrap(), 8));
        Button importGcode = secondaryButton(
                I18n.t("Importer le G-code tranché (.gcode)"));
        importGcode.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onImportFile(true);
                }
            }
        });
        step3.addView(importGcode, topMargin(matchWrap(), 8));
        if (alreadyConverted) {
            Button reconvert = secondaryButton(
                    I18n.t("Reconvertir pour la U1"));
            reconvert.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    setFlowStage(SlicerFlowLogic.STAGE_CONVERT, true);
                    convertSelected();
                }
            });
            step3.addView(reconvert, topMargin(matchWrap(), 8));
        }
        if (!lastSliceDiagnostic.isEmpty()) {
            Button diagnostic = secondaryButton(
                    I18n.t("Copier le diagnostic du dernier tranchage"));
            diagnostic.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    ClipboardManager clipboard = (ClipboardManager)
                            getContext().getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                                I18n.t("Diagnostic slicer"), lastSliceDiagnostic));
                        Toast.makeText(getContext(),
                                I18n.t("Diagnostic copié : colle-le dans ton ")
                                        + I18n.t("message si ça bloque."),
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            step3.addView(diagnostic, topMargin(matchWrap(), 8));
        }
        detailBox.addView(step3);
    }

    /** Réglages essentiels, hérités de l’auteur, modifiables au toucher. */
    private View sliceSettingsRow() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, 0);
        final float[] layers = {0.08f, 0.12f, 0.16f, 0.2f, 0.24f, 0.28f};
        final Button layer = smallButton(layerLabel());
        layer.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                int index = 3;
                for (int i = 0; i < layers.length; i++) {
                    if (Math.abs(sliceOverrides.layerHeight - layers[i])
                            < 0.001f) {
                        index = i;
                    }
                }
                sliceOverrides.layerHeight =
                        layers[(index + 1) % layers.length];
                layer.setText(layerLabel());
            }
        });
        final int[] infills = {0, 10, 15, 20, 30, 50, 80, 100};
        final Button infill = smallButton(infillLabel());
        infill.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                int index = 2;
                for (int i = 0; i < infills.length; i++) {
                    if (sliceOverrides.infillPercent == infills[i]) {
                        index = i;
                    }
                }
                sliceOverrides.infillPercent =
                        infills[(index + 1) % infills.length];
                infill.setText(infillLabel());
            }
        });
        final Button walls = smallButton(wallsLabel());
        walls.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                int current = sliceOverrides.wallLoops > 0
                        ? sliceOverrides.wallLoops : 2;
                sliceOverrides.wallLoops = current >= 6 ? 1 : current + 1;
                walls.setText(wallsLabel());
            }
        });
        final Button supports = smallButton(supportsLabel());
        supports.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                sliceOverrides.supports =
                        sliceOverrides.supports == 1 ? 0 : 1;
                supports.setText(supportsLabel());
            }
        });
        LinearLayout row1 = new LinearLayout(getContext());
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(layer, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams infillParams = new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f);
        infillParams.leftMargin = dp(8);
        row1.addView(infill, infillParams);
        box.addView(row1);
        LinearLayout row2 = new LinearLayout(getContext());
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(walls, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams supportsParams =
                new LinearLayout.LayoutParams(
                        0, LayoutParams.WRAP_CONTENT, 1f);
        supportsParams.leftMargin = dp(8);
        row2.addView(supports, supportsParams);
        box.addView(row2);
        final Button fast = smallButton(fastLabel());
        fast.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                sliceOverrides.fast = !sliceOverrides.fast;
                fast.setText(fastLabel());
            }
        });
        LinearLayout row3 = new LinearLayout(getContext());
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(8), 0, 0);
        row3.addView(fast, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row3);
        return box;
    }

    private String layerLabel() {
        return sliceOverrides.layerHeight > 0
                ? I18n.t("Couche ") + String.format(Locale.ROOT, "%.2f",
                        sliceOverrides.layerHeight) + " mm"
                : I18n.t("Couche : auteur");
    }

    private String infillLabel() {
        return sliceOverrides.infillPercent >= 0
                ? I18n.t("Remplissage ") + sliceOverrides.infillPercent + " %"
                : I18n.t("Remplissage : auteur");
    }

    private String wallsLabel() {
        return sliceOverrides.wallLoops > 0
                ? I18n.t("Parois ") + sliceOverrides.wallLoops
                : I18n.t("Parois : auteur");
    }

    private String fastLabel() {
        return sliceOverrides.fast
                ? I18n.t("Tranchage rapide : oui")
                : I18n.t("Tranchage rapide : non");
    }

    private String supportsLabel() {
        return sliceOverrides.supports == 1 ? I18n.t("Supports : oui")
                : sliceOverrides.supports == 0 ? I18n.t("Supports : non")
                : I18n.t("Supports : auteur");
    }

    private ThreeMfConverter.Summary stlSummary() {
        ThreeMfConverter.Summary summary = new ThreeMfConverter.Summary();
        summary.ok = true;
        summary.sourcePrinter = I18n.t("Fichier STL");
        summary.processName = "0.20mm Standard @Snapmaker U1";
        ThreeMfConverter.Filament filament = new ThreeMfConverter.Filament();
        filament.index = 1;
        filament.color = "#FFFFFF";
        filament.type = "PLA";
        filament.nozzleTemp = "220";
        filament.bedTemp = "60";
        summary.filaments.add(filament);
        summary.layerHeight = "0.2";
        summary.wallLoops = "2";
        summary.infill = "15%";
        summary.supports = "non";
        return summary;
    }

    private String elapsedLabel(long startedAt) {
        long seconds = Math.max(0,
                (System.currentTimeMillis() - startedAt) / 1000);
        return String.format(Locale.ROOT, "%d:%02d",
                seconds / 60, seconds % 60);
    }

    /** Tranchage embarqué, en arrière-plan, avec progression. */
    private void sliceHere() {
        if (!detailedReady) {
            setStatus(I18n.t("Lecture du fichier…"));
            return;
        }
        if (selected == null || SlicerEngine.isSlicing()) {
            return;
        }
        final File model = selected;
        final ThreeMfConverter.Summary summary = selectedSummary;
        final boolean isStl = model.getName().toLowerCase(Locale.ROOT)
                .endsWith(".stl");
        final boolean converted = model.getName()
                .toLowerCase(Locale.ROOT).endsWith("-u1.3mf");
        // STL : géométrie sur T1, pas de choix de tête. Modèle
        // converti avec têtes modifiées : reconversion d'abord
        // (l'affectation géométrique vit dans le .3mf), puis
        // tranchage en identité. Jamais de températures déplacées
        // sans la géométrie.
        final boolean mappingChanged = summary != null
                && ColorAssignmentLogic.mappingChanged(
                        ColorAssignmentLogic.identityMapping(
                                summary.filaments.size()),
                        filamentToHead);
        final boolean perPlate = !isStl && perPlateMode(summary);
        final boolean reconvertFirst = converted && summary != null
                && !perPlate && (mappingChanged || placementDirty);
        final double[][] offsets = placementOffsetsArray();
        final int[] mapping = isStl
                ? ColorAssignmentLogic.identityMapping(1)
                : filamentToHead == null ? null : filamentToHead.clone();
        final SlicerLogic.Overrides overrides = sliceOverrides;
        final long sliceStartedAt = System.currentTimeMillis();
        final int plateChoice = selectedPlate;
        final int plateTotal = summary == null ? 1
                : Math.max(1, summary.plates.size());
        final ColorAssignmentLogic.PlannedSpool[] plannedClone =
                plannedModelSpools == null ? null
                        : plannedModelSpools.clone();
        if (perPlate) {
            java.util.List<Integer> checkPlates = new ArrayList<>();
            if (plateTotal <= 1) checkPlates.add(0);
            else if (plateChoice < 0) {
                for (int i = 0; i < plateTotal; i++) checkPlates.add(i);
            } else checkPlates.add(Math.min(plateChoice, plateTotal - 1));
            for (int plate : checkPlates) {
                MultiColorLogic.Plan plan = MultiColorLogic.plan(
                        summary, plate, mapping, plannedClone);
                if (plan.virtual()
                        && !plan.slotsWithoutSpool().isEmpty()) {
                    setStatus(I18n.t("Plateau ") + (plate + 1)
                            + I18n.t(" : choisis une bobine ACE ")
                            + I18n.t("pour chaque couleur."));
                    return;
                }
            }
        }
        if (sliceHereButton != null) {
            sliceHereButton.setEnabled(false);
        }
        if (sliceProgressBar != null) {
            sliceProgressBar.setVisibility(View.VISIBLE);
            sliceProgressBar.setProgress(0);
        }
        if (sliceCancelButton != null) {
            sliceCancelButton.setVisibility(View.VISIBLE);
        }
        setFlowStage(SlicerFlowLogic.STAGE_SLICE, false);
        setStatus(I18n.t("Tranchage dans l’application… laisse l’application ")
                + I18n.t("ouverte, ça peut prendre un moment selon le modèle."));
        network.execute(new Runnable() {
            @Override public void run() {
                ThreeMfConverter.Summary sliceSummary = summary;
                int[] sliceMapping = mapping;
                String reconvertError = null;
                if (reconvertFirst) {
                    try {
                        ThreeMfConverter.Result result =
                                ThreeMfConverter.convert(model, model,
                                        mappingChanged ? mapping : null,
                                        offsets);
                        if (!result.ok) {
                            reconvertError = I18n.t("Reconversion avec les ")
                                    + I18n.t("nouvelles têtes impossible : ")
                                    + result.error;
                        } else {
                            sliceSummary = result.summary;
                            sliceMapping = ColorAssignmentLogic
                                    .identityMapping(
                                            sliceSummary.filaments.size());
                            // Resynchroniser l'écran : le fichier
                            // porte maintenant ces têtes, un second
                            // tranchage ne doit pas ré-appliquer
                            // le mapping.
                            final ThreeMfConverter.Summary synced =
                                    sliceSummary;
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (selected != null && model
                                            .getAbsolutePath().equals(
                                                    selected
                                                            .getAbsolutePath())) {
                                        selectedSummary = synced;
                                        placementOffsets.clear();
                                        placementDirty = false;
                                        filamentToHead = ColorAssignmentLogic
                                                .identityMapping(synced
                                                        .filaments.size());
                                    }
                                }
                            });
                        }
                    } catch (Exception e) {
                        reconvertError = I18n.t("Reconversion avec les ")
                                + I18n.t("nouvelles têtes impossible : ")
                                + e.getMessage();
                    }
                }
                if (reconvertError != null) {
                    final String error = reconvertError;
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            setStatus(error);
                            renderDetailKeepingScroll();
                        }
                    });
                    return;
                }
                // Plateau choisi, ou tous les plateaux un par
                // un (un G-code par plateau).
                java.util.List<Integer> platesToSlice =
                        new ArrayList<>();
                if (isStl || plateTotal <= 1) {
                    platesToSlice.add(-1);
                } else if (plateChoice < 0) {
                    for (int i = 0; i < plateTotal; i++) {
                        platesToSlice.add(i);
                    }
                } else {
                    platesToSlice.add(Math.min(
                            plateChoice, plateTotal - 1));
                }
                SlicerEngine.Outcome firstOutcome = null;
                final ColorAssignmentLogic.PlannedSpool[][]
                        firstPlatePlanned =
                        new ColorAssignmentLogic.PlannedSpool[1][];
                StringBuilder plateErrors = new StringBuilder();
                StringBuilder plateFiles = new StringBuilder();
                for (int platePos = 0;
                        platePos < platesToSlice.size(); platePos++) {
                    final int plateIndex = platesToSlice.get(platePos);
                    final int platePosFinal = platePos;
                    final int plateCountFinal = platesToSlice.size();
                    File plateModel = model;
                    ThreeMfConverter.Summary plateSummary = sliceSummary;
                    int[] plateMapping = sliceMapping;
                    MultiColorLogic.Plan platePlan = null;
                    String platePrepError = null;
                    if (perPlate) {
                        platePlan = MultiColorLogic.plan(sliceSummary,
                                plateIndex < 0 ? 0 : plateIndex,
                                mapping, plannedClone);
                        File plateDir = new File(
                                getContext().getCacheDir(), "slicer-plate");
                        if (!plateDir.exists()) plateDir.mkdirs();
                        plateModel = new File(plateDir, model.getName());
                        ThreeMfConverter.Result prep =
                                ThreeMfConverter.convertFileToSlots(
                                        model, plateModel,
                                        platePlan.converterMapping(
                                                sliceSummary.filaments.size()),
                                        offsets, platePlan.slotFilament);
                        if (!prep.ok) {
                            platePrepError = prep.error;
                        } else {
                            plateSummary = prep.summary;
                            plateMapping = ColorAssignmentLogic
                                    .identityMapping(platePlan.slotCount());
                        }
                    }
                    SlicerEngine.Outcome plateOutcome;
                    if (platePrepError != null) {
                        plateOutcome = new SlicerEngine.Outcome();
                        plateOutcome.error = I18n.t("Préparation du plateau ")
                                + I18n.t("impossible : ") + platePrepError;
                    } else {
                        plateOutcome = SlicerEngine.slice(
                            getContext(), plateModel, plateSummary,
                            plateMapping, overrides,
                            new SlicerEngine.Progress() {
                                @Override public void onProgress(
                                        final int percentage,
                                        final String stage) {
                                    final int overall =
                                            (platePosFinal * 100
                                                    + percentage)
                                                    / plateCountFinal;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (sliceProgressBar != null) {
                                                sliceProgressBar
                                                        .setProgress(overall);
                                            }
                                            if (sliceProgressText != null) {
                                                sliceProgressText.setText(
                                                        overall + " % · "
                                                                + (plateIndex >= 0
                                                                        ? I18n.t("Plateau ")
                                                                                + (plateIndex + 1)
                                                                                + " · "
                                                                        : "")
                                                                + stage
                                                                + " · "
                                                                + elapsedLabel(
                                                                        sliceStartedAt));
                                            }
                                        }
                                    });
                                }
                            }, plateIndex,
                            plateTotal > 1 && plateIndex >= 0
                                    ? "-plateau" + (plateIndex + 1)
                                    : "", platePlan);
                    }
                    if (platePos == 0 && platePlan != null) {
                        firstPlatePlanned[0] = platePlan.plannedBySlot();
                    }
                    if (firstOutcome == null) {
                        firstOutcome = plateOutcome;
                    }
                    if (plateOutcome.ok
                            && plateOutcome.gcodeFile != null) {
                        if (plateFiles.length() > 0) {
                            plateFiles.append(", ");
                        }
                        plateFiles.append(
                                plateOutcome.gcodeFile.getName());
                        if (firstOutcome != plateOutcome
                                && !firstOutcome.ok) {
                            firstOutcome = plateOutcome;
                        }
                    } else {
                        if (plateErrors.length() > 0) {
                            plateErrors.append("\n");
                        }
                        if (plateIndex >= 0) {
                            plateErrors.append(I18n.t("Plateau "))
                                    .append(plateIndex + 1)
                                    .append(" : ");
                        }
                        plateErrors.append(plateOutcome.error);
                        if (plateOutcome.cancelled) {
                            break;
                        }
                    }
                }
                final SlicerEngine.Outcome outcome = firstOutcome;
                final String allPlateFiles = plateFiles.toString();
                final String allPlateErrors = plateErrors.toString();
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        lastSliceDiagnostic = outcome.diagnostic;
                        if (sliceProgressBar != null) {
                            sliceProgressBar.setVisibility(View.GONE);
                        }
                        if (sliceCancelButton != null) {
                            sliceCancelButton.setVisibility(View.GONE);
                        }
                        if (outcome.ok && outcome.gcodeFile != null) {
                            StringBuilder message = new StringBuilder(
                                    I18n.t("Tranché ici : "))
                                    .append(outcome.gcodeFile.getName());
                            String duration = SlicerLogic.formatDuration(
                                    outcome.estimatedTimeSeconds);
                            if (!duration.isEmpty()) {
                                message.append(" · environ ")
                                        .append(duration);
                            }
                            if (outcome.estimatedFilamentGrams > 0) {
                                message.append(" · ")
                                        .append(String.format(Locale.ROOT,
                                                "%.0f g",
                                                outcome
                                                        .estimatedFilamentGrams));
                            }
                            if (!outcome.filamentPerHead.isEmpty()) {
                                message.append(" (")
                                        .append(outcome.filamentPerHead)
                                        .append(")");
                            }
                            if (outcome.totalLayers > 0) {
                                message.append(" · ")
                                        .append(outcome.totalLayers)
                                        .append(I18n.t(" couches"));
                            }
                            if (!allPlateFiles.isEmpty()
                                    && allPlateFiles.contains(",")) {
                                message.append(I18n.t("\nFichiers : "))
                                        .append(allPlateFiles);
                            }
                            if (!allPlateErrors.isEmpty()) {
                                message.append("\n")
                                        .append(allPlateErrors);
                            }
                            message.append(I18n.t(". Vérifie, puis envoie à ")
                                    + I18n.t("l’imprimante ci-dessous."));
                            setStatus(message.toString());
                            setFlowStage(
                                    SlicerFlowLogic.STAGE_SLICE, true);
                            pendingPlannedTransfer =
                                    firstPlatePlanned[0] != null
                                            ? firstPlatePlanned[0]
                                            : ColorAssignmentLogic
                                                    .plannedBySlot(
                                                            plannedModelSpools,
                                                            mapping);
                            refreshLibrary(outcome.gcodeFile);
                        } else {
                            setStatus(outcome.error);
                            renderDetail();
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------- Affectation des couleurs

    private interface HeadChangeListener {
        void onHead(int newHead);
        /** Bobine ACE choisie sans chargement immédiat. */
        void onPlanned(ColorAssignmentLogic.PlannedSpool planned);
        void onClearPlanned();
    }


    // ---------------- Image du projet / bobines sélectionnées

    private static Bitmap decodeBounded(byte[] data, int maxPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= maxPx
                || bounds.outHeight / (sample * 2) >= maxPx) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(
                data, 0, data.length, options);
    }

    /** Couleurs choisies par filament du modèle (bobine > tête). */
    private int[] modelChosenPalette() {
        if (selectedSummary == null) {
            return new int[0];
        }
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        int count = selectedSummary.filaments.size();
        int[] palette = new int[count];
        for (int i = 0; i < count; i++) {
            if (!filamentUsedOnSelectedPlate(i)) {
                palette[i] = -1;
                continue;
            }
            int head = filamentToHead != null
                    && i < filamentToHead.length
                    ? filamentToHead[i] : Math.min(i, 3);
            String chosen = ColorAssignmentLogic.chosenColor(
                    plannedAt(false, i), heads[head]);
            palette[i] = chosen.isEmpty()
                    ? projectPalette()[i]
                    : ProjectImageLogic.parseRgb(chosen);
        }
        return palette;
    }

    private int[] projectPalette() {
        if (selectedSummary == null) {
            return new int[0];
        }
        // Palette du plateau choisi seulement : une couleur d'un
        // autre plateau ne doit pas capter les pixels de cette
        // miniature (jaune resté jaune / blanc non recoloré).
        // Filaments déclarés blancs/doublons : vraies couleurs
        // déduites des zones de la miniature du plateau.
        int[] declared = new int[selectedSummary.filaments.size()];
        boolean[] active = new boolean[declared.length];
        for (int i = 0; i < declared.length; i++) {
            active[i] = filamentUsedOnSelectedPlate(i);
            declared[i] = ProjectImageLogic.parseRgb(
                    selectedSummary.filaments.get(i).color);
        }
        return inferredPalette(selectedPlateThumbnail(),
                declared, active);
    }

    /** Palette effective d'un plateau (pastilles du sélecteur). */
    private int[] plateSourcePalette(
            ThreeMfConverter.PlateInfo plate) {
        int[] declared = new int[selectedSummary.filaments.size()];
        boolean[] active = new boolean[declared.length];
        for (int i = 0; i < declared.length; i++) {
            ThreeMfConverter.Filament filament =
                    selectedSummary.filaments.get(i);
            declared[i] = ProjectImageLogic.parseRgb(filament.color);
            active[i] = false;
            for (int f : MultiColorLogic.plateFilaments(
                    selectedSummary, plate.index)) {
                if (f == i) active[i] = true;
            }
        }
        Bitmap thumb = plateThumbnails.get(plate.index);
        if (thumb == null && plate.index == 0) {
            thumb = selectedProjectThumbnail;
        }
        return inferredPalette(thumb, declared, active);
    }

    private int[] inferredPalette(Bitmap thumb, int[] declared,
                                  boolean[] active) {
        if (thumb == null) {
            int[] palette = declared.clone();
            for (int i = 0; i < palette.length; i++) {
                if (active != null && i < active.length
                        && !active[i]) {
                    palette[i] = -1;
                }
            }
            return palette;
        }
        String key = System.identityHashCode(thumb) + ":"
                + Arrays.toString(declared) + ":"
                + Arrays.toString(active);
        int[] cached = inferredPaletteCache.get(key);
        if (cached != null) {
            return cached.clone();
        }
        int width = thumb.getWidth();
        int height = thumb.getHeight();
        int[] pixels = new int[width * height];
        thumb.getPixels(pixels, 0, width, 0, 0, width, height);
        int[] palette = ProjectImageLogic.inferPalette(
                pixels, declared, active);
        inferredPaletteCache.put(key, palette.clone());
        return palette;
    }

    /** Couleurs choisies par filament du G-code tranché. */
    private int[] gcodeChosenPalette() {
        if (gcodeWantedHeads == null) {
            return new int[0];
        }
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        int[] palette = new int[gcodeWantedHeads.length];
        for (int i = 0; i < palette.length; i++) {
            int head = gcodeWantedHeads[i];
            String chosen = head >= 0 && head < heads.length
                    ? ColorAssignmentLogic.chosenColor(
                            plannedAt(true, i), heads[head]) : "";
            boolean used = gcodeUsedSlots == null
                    || i >= gcodeUsedSlots.length || gcodeUsedSlots[i];
            int[] sourcePalette = gcodeSourcePalette();
            palette[i] = !used ? -1 : chosen.isEmpty()
                    ? (i < sourcePalette.length
                            ? sourcePalette[i] : -1)
                    : ProjectImageLogic.parseRgb(chosen);
        }
        return palette;
    }

    private int[] gcodeSourcePalette() {
        if (selectedPreview == null) {
            return new int[0];
        }
        int[] declared = ProjectImageLogic.parsePalette(
                selectedPreview.filamentColors);
        // Les slots de remplissage (ex. T2/T3 blancs entre T1 et
        // T4 utilisés) ne doivent pas capter les pixels rouges de
        // la miniature et les recolorer en blanc. Blancs/doublons
        // utilisés : vraies couleurs déduites de la miniature.
        boolean[] active = new boolean[declared.length];
        for (int i = 0; i < declared.length; i++) {
            active[i] = gcodeUsedSlots == null
                    || i >= gcodeUsedSlots.length
                    || gcodeUsedSlots[i];
        }
        return inferredPalette(selectedThumbnail, declared, active);
    }

    /** Miniature recolorée (cache par palette), ou null. */
    private Bitmap recoloredThumbnail(Bitmap source,
                                      int[] sourcePalette,
                                      int[] chosenPalette) {
        if (source == null) {
            return null;
        }
        StringBuilder key = new StringBuilder()
                .append(System.identityHashCode(source));
        for (int color : sourcePalette) {
            key.append(',').append(color);
        }
        key.append('>');
        for (int color : chosenPalette) {
            key.append(',').append(color);
        }
        if (key.toString().equals(recoloredThumbnailKey)
                && recoloredThumbnailCache != null) {
            return recoloredThumbnailCache;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        ProjectImageLogic.recolorPixels(
                pixels, sourcePalette, chosenPalette);
        Bitmap recolored = Bitmap.createBitmap(
                pixels, width, height, Bitmap.Config.ARGB_8888);
        recoloredThumbnailCache = recolored;
        recoloredThumbnailKey = key.toString();
        return recolored;
    }

    /**
     * Image du projet (miniature source) à côté de l'aperçu
     * recoloré selon les bobines sélectionnées. Recalculé à
     * chaque rendu, donc à chaque choix de bobine/tête.
     */
    private View projectImagePair(Bitmap projectImage,
                                  int[] sourcePalette,
                                  int[] chosenPalette) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(4));
        if (projectImage == null) {
            box.addView(muted(I18n.t("Pas d'image du projet dans ")
                    + I18n.t("ce fichier (miniature absente).")));
            return box;
        }
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(projectImageColumn(
                I18n.t("Image du projet"), projectImage),
                new LinearLayout.LayoutParams(
                        0, LayoutParams.WRAP_CONTENT, 1f));
        Bitmap recolored = recoloredThumbnail(
                projectImage, sourcePalette, chosenPalette);
        LinearLayout.LayoutParams secondParams =
                new LinearLayout.LayoutParams(
                        0, LayoutParams.WRAP_CONTENT, 1f);
        secondParams.leftMargin = dp(8);
        row.addView(projectImageColumn(
                I18n.t("Avec tes bobines"), recolored), secondParams);
        box.addView(row);
        if (!ProjectImageLogic.paletteChanged(
                sourcePalette, chosenPalette)) {
            box.addView(muted(I18n.t("Choisis d'autres bobines : ")
                    + I18n.t("l'image de droite se recolorera ")
                    + I18n.t("avec leurs couleurs.")));
        } else {
            box.addView(muted(I18n.t("Aperçu recoloré selon les ")
                    + I18n.t("bobines sélectionnées ")
                    + I18n.t("(rendu approché).")));
        }
        return box;
    }

    private View projectImageColumn(String title, Bitmap image) {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView label = muted(title);
        label.setTextColor(COLOR_TEXT);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        column.addView(label);
        ImageView view = new ImageView(getContext());
        view.setImageBitmap(image);
        view.setContentDescription(title);
        view.setAdjustViewBounds(true);
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, dp(170));
        params.topMargin = dp(4);
        column.addView(view, params);
        return column;
    }

    /** Bobine réelle de chaque tête, d'après l'état MultiACE lu. */
    private ColorAssignmentLogic.HeadSpool[] headSpools() {
        AceStateParser.State state = aceStateJson == null
                ? null : AceStateParser.parse(aceStateJson);
        return ColorAssignmentLogic.resolveHeadsAll(state, printerStatus,
                declaredColors, declaredMaterials);
    }

    private boolean aceDetected() {
        return aceStateJson != null && ColorAssignmentLogic.hasAce(
                AceStateParser.parse(aceStateJson));
    }

    private AceStateParser.State aceState() {
        return aceStateJson == null
                ? null : AceStateParser.parse(aceStateJson);
    }

    /**
     * Plan indexé par filament. byTargetHead : le transfert après
     * conversion/tranchage réindexe par tête cible (le filament du
     * fichier converti/tranché numéro n part sur la tête n).
     */
    private ColorAssignmentLogic.PlannedSpool[] plannedForCount(
            ColorAssignmentLogic.PlannedSpool[] source, int count,
            boolean byTargetHead) {
        if (source == null || count <= 0) {
            return null;
        }
        ColorAssignmentLogic.PlannedSpool[] out =
                new ColorAssignmentLogic.PlannedSpool[count];
        boolean any = false;
        for (int i = 0; i < source.length; i++) {
            ColorAssignmentLogic.PlannedSpool planned = source[i];
            if (planned == null) {
                continue;
            }
            int index = byTargetHead ? planned.targetHead : i;
            if (index >= 0 && index < count && out[index] == null) {
                out[index] = planned;
                any = true;
            }
        }
        return any ? out : null;
    }

    private ColorAssignmentLogic.PlannedSpool[] ensurePlanned(
            boolean gcode, int count) {
        ColorAssignmentLogic.PlannedSpool[] current = gcode
                ? plannedGcodeSpools : plannedModelSpools;
        if (current == null || current.length < count) {
            ColorAssignmentLogic.PlannedSpool[] grown =
                    new ColorAssignmentLogic.PlannedSpool[count];
            if (current != null) {
                System.arraycopy(current, 0, grown, 0,
                        Math.min(current.length, count));
            }
            current = grown;
            if (gcode) {
                plannedGcodeSpools = current;
            } else {
                plannedModelSpools = current;
            }
        }
        return current;
    }

    private ColorAssignmentLogic.PlannedSpool plannedAt(
            boolean gcode, int index) {
        ColorAssignmentLogic.PlannedSpool[] planned = gcode
                ? plannedGcodeSpools : plannedModelSpools;
        return planned != null && index >= 0 && index < planned.length
                ? planned[index] : null;
    }

    private void setPlanned(boolean gcode, int index, int count,
                            ColorAssignmentLogic.PlannedSpool planned) {
        if (index < 0) {
            return;
        }
        ensurePlanned(gcode, Math.max(count, index + 1))[index] = planned;
    }

    private void renderDetailKeepingScroll() {
        final int scrollY = getScrollY();
        if (previewSeek != null) {
            previewLayerIndex = previewSeek.getProgress();
        }
        renderDetail();
        post(new Runnable() {
            @Override public void run() {
                scrollTo(0, scrollY);
            }
        });
    }

    /**
     * Bloc « Couleurs avant impression » du modèle (étapes 2 et 3,
     * même mapping partagé) : pastille du modèle → tête T1-T4 au
     * toucher (dessin de tête, tube à la couleur de la bobine
     * réelle) → bobine ACE présente sur cette tête, avec
     * avertissement si absente ou matière différente.
     */

    /** Plateau courant ou null (tous / mono-plateau). */
    private ThreeMfConverter.PlateInfo currentPlate() {
        if (selectedSummary == null || selectedPlate < 0
                || selectedPlate >= selectedSummary.plates.size()) {
            return null;
        }
        return selectedSummary.plates.get(selectedPlate);
    }

    /** Ce filament est-il utilisé sur le plateau choisi ? */
    private boolean filamentUsedOnSelectedPlate(int filamentIndex) {
        if (selectedSummary == null || filamentIndex < 0
                || filamentIndex >= selectedSummary.filaments.size()) {
            return true;
        }
        for (int filament : MultiColorLogic.plateFilaments(
                selectedSummary, selectedPlate)) {
            if (filament == filamentIndex) return true;
        }
        return false;
    }

    private Bitmap selectedPlateThumbnail() {
        if (selectedPlate < 0) {
            // Tous les plateaux : aucune image unique fidèle,
            // ne pas montrer le plateau 1 par défaut.
            return selectedSummary != null
                    && selectedSummary.plates.size() <= 1
                    ? selectedProjectThumbnail : null;
        }
        Bitmap thumb = plateThumbnails.get(selectedPlate);
        if (thumb != null) {
            return thumb;
        }
        return selectedPlate == 0 ? selectedProjectThumbnail : null;
    }

    private double[][] placementOffsetsArray() {
        if (selectedSummary == null
                || selectedSummary.placements.isEmpty()) {
            return null;
        }
        int max = 0;
        for (ThreeMfConverter.ObjectPlacement object
                : selectedSummary.placements) {
            max = Math.max(max, object.itemIndex);
        }
        double[][] offsets = new double[max + 1][];
        for (Map.Entry<Integer, double[]> entry
                : placementOffsets.entrySet()) {
            if (entry.getKey() >= 0
                    && entry.getKey() < offsets.length) {
                offsets[entry.getKey()] = entry.getValue().clone();
            }
        }
        return offsets;
    }

    /** Replacement des objets, vue dessus plateau 270. */
    private View placementBlock() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = sectionTitle(
                I18n.t("Placer les objets sur le plateau"));
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        int plate = selectedPlate < 0 ? 0 : selectedPlate;
        final java.util.List<ThreeMfConverter.ObjectPlacement>
                objects = new ArrayList<>();
        for (ThreeMfConverter.ObjectPlacement object
                : selectedSummary.placements) {
            if (selectedSummary.plates.size() <= 1
                    || object.plateIndex == plate) {
                objects.add(object);
            }
        }
        box.addView(muted(I18n.t("Vue dessus du plateau 270 x 270. ")
                + I18n.t("Touche un objet et glisse-le. ")
                + (selectedPlate < 0
                        ? I18n.t("Plateau 1 affiché : choisis un plateau ")
                                + I18n.t("pour placer ses objets.")
                        : I18n.t("Le déplacement sera appliqué ")
                                + I18n.t("à la reconversion avant tranchage."))));
        final TextView status = muted(placementSelectedName.isEmpty()
                ? I18n.t("Aucun objet sélectionné.")
                : placementSelectedName);
        PlacementView view = new PlacementView(getContext());
        view.setObjects(objects, placementOffsets,
                new PlacementView.Listener() {
                    @Override public void onMove(int itemIndex,
                            double dx, double dy) {
                        placementOffsets.put(itemIndex,
                                new double[] {dx, dy});
                        placementDirty = true;
                        status.setText(placementStatus(objects));
                    }
                    @Override public void onSelect(int itemIndex) {
                        for (ThreeMfConverter.ObjectPlacement object
                                : objects) {
                            if (object.itemIndex == itemIndex) {
                                placementSelectedName = object.name;
                            }
                        }
                        status.setText(placementStatus(objects));
                    }
                });
        box.addView(view, topMargin(matchWrap(), 8));
        status.setText(placementStatus(objects));
        box.addView(status);
        Button reset = secondaryButton(
                I18n.t("Remettre les objets à leur place"));
        reset.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                placementOffsets.clear();
                placementDirty = false;
                placementSelectedName = "";
                renderDetailKeepingScroll();
            }
        });
        box.addView(reset, topMargin(matchWrap(), 8));
        return box;
    }

    private String placementStatus(
            java.util.List<ThreeMfConverter.ObjectPlacement> objects) {
        boolean collision = false;
        boolean outside = false;
        for (ThreeMfConverter.ObjectPlacement object : objects) {
            double[] o = placementOffsets.get(object.itemIndex);
            double dx = o == null ? 0 : o[0];
            double dy = o == null ? 0 : o[1];
            outside |= PlacementLogic.outside(object.minX + dx,
                    object.minY + dy, object.maxX + dx,
                    object.maxY + dy);
            for (ThreeMfConverter.ObjectPlacement other : objects) {
                if (other.itemIndex <= object.itemIndex) {
                    continue;
                }
                double[] oo = placementOffsets.get(other.itemIndex);
                collision |= PlacementLogic.overlaps(
                        object.minX + dx, object.minY + dy,
                        object.maxX + dx, object.maxY + dy,
                        other.minX + (oo == null ? 0 : oo[0]),
                        other.minY + (oo == null ? 0 : oo[1]),
                        other.maxX + (oo == null ? 0 : oo[0]),
                        other.maxY + (oo == null ? 0 : oo[1]));
            }
        }
        StringBuilder text = new StringBuilder();
        if (!placementSelectedName.isEmpty()) {
            text.append(placementSelectedName).append(" · ");
        }
        if (collision) {
            text.append(I18n.t("⚠ Objets en collision : ")
                    + I18n.t("éloigne-les avant de trancher."));
        } else if (outside) {
            text.append(I18n.t("⚠ Objet hors plateau 270 x 270."));
        } else if (placementDirty) {
            text.append(I18n.t("Placement modifié : appliqué ")
                    + I18n.t("à la reconversion avant tranchage."));
        } else {
            text.append(I18n.t("Placement d'origine."));
        }
        return text.toString();
    }

    /**
     * Choix du plateau à trancher (multi-plateaux) : miniature,
     * nom, objets et couleurs utilisées par plateau, ou tous
     * les plateaux (tranchés un par un, un G-code par plateau).
     */
    private View plateSelectorBlock() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = sectionTitle(
                I18n.t("Plateau à trancher"));
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        box.addView(muted(I18n.t("Ce projet a ")
                + selectedSummary.plates.size()
                + I18n.t(" plateaux. Choisis-en un, ou tous : ")
                + I18n.t("les couleurs ci-dessous sont celles ")
                + I18n.t("du plateau choisi.")));
        for (ThreeMfConverter.PlateInfo plate
                : selectedSummary.plates) {
            box.addView(plateRow(plate), topMargin(matchWrap(), 8));
        }
        // Tous les plateaux
        LinearLayout allRow = plateRowBase(selectedPlate < 0);
        TextView allText = new TextView(getContext());
        allText.setText(I18n.t("Tous les plateaux")
                + I18n.t(" (un G-code par plateau)"));
        allText.setTextColor(COLOR_TEXT);
        allText.setTextSize(14);
        allText.setTypeface(Typeface.DEFAULT_BOLD);
        allRow.addView(allText);
        allRow.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                selectedPlate = -1;
                renderDetailKeepingScroll();
            }
        });
        box.addView(allRow, topMargin(matchWrap(), 8));
        return box;
    }

    private LinearLayout plateRowBase(boolean selected) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 38, 31));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(selected ? 2 : 1),
                selected ? COLOR_EMERALD : COLOR_BORDER);
        row.setBackground(bg);
        return row;
    }

    private View plateRow(
            final ThreeMfConverter.PlateInfo plate) {
        LinearLayout row = plateRowBase(
                selectedPlate == plate.index);
        Bitmap thumb = plateThumbnails.get(plate.index);
        if (thumb != null) {
            ImageView image = new ImageView(getContext());
            image.setImageBitmap(thumb);
            image.setContentDescription(
                    I18n.t("Plateau ") + (plate.index + 1));
            row.addView(image,
                    new LinearLayout.LayoutParams(dp(64), dp(64)));
        }
        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, 0, 0);
        TextView name = new TextView(getContext());
        name.setText(I18n.t("Plateau ") + (plate.index + 1)
                + (plate.name.isEmpty() ? "" : " · " + plate.name));
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(14);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(name);
        if (!plate.objectNames.isEmpty()) {
            TextView objects = muted(joinNames(plate.objectNames));
            objects.setTextSize(12);
            texts.addView(objects);
        }
        // Couleurs utilisées sur ce plateau, en pastilles.
        LinearLayout chips = new LinearLayout(getContext());
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, dp(4), 0, 0);
        int[] platePalette = plateSourcePalette(plate);
        for (int i = 0; i < selectedSummary.filaments.size(); i++) {
            if (i >= platePalette.length || platePalette[i] < 0) {
                continue;
            }
            View chip = new View(getContext());
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setColor(0xFF000000 | platePalette[i]);
            chipBg.setCornerRadius(dp(5));
            chipBg.setStroke(dp(1), COLOR_BORDER);
            chip.setBackground(chipBg);
            LinearLayout.LayoutParams chipParams =
                    new LinearLayout.LayoutParams(dp(22), dp(22));
            chipParams.rightMargin = dp(5);
            chips.addView(chip, chipParams);
        }
        texts.addView(chips);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                selectedPlate = plate.index;
                applyPlateDefaultHeads(plate.index);
                renderDetailKeepingScroll();
            }
        });
        return row;
    }

    private static String joinNames(List<String> names) {
        StringBuilder text = new StringBuilder();
        for (String name : names) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(name);
        }
        return text.toString();
    }

    private View modelAssignmentBlock(boolean step3) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = sectionTitle(I18n.t("Couleurs avant impression"));
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        final boolean isStl = selected.getName().toLowerCase(Locale.ROOT)
                .endsWith(".stl");
        final boolean converted = selected.getName()
                .toLowerCase(Locale.ROOT).endsWith("-u1.3mf");
        box.addView(muted(isStl
                ? I18n.t("STL : une couleur, sur T1. Choisis ta bobine.")
                : I18n.t("Couleurs du plateau choisi. ")
                        + I18n.t("Choisis ta bobine pour chacune.")));
        int[] effectivePalette = projectPalette();
        box.addView(projectImagePair(selectedPlateThumbnail(),
                effectivePalette, modelChosenPalette()));
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        List<AceStateParser.Slot> spools = occupiedSpools();
        for (int i = 0; i < selectedSummary.filaments.size(); i++) {
            if (!filamentUsedOnSelectedPlate(i)) {
                continue;
            }
            final int index = i;
            final ThreeMfConverter.Filament filament =
                    selectedSummary.filaments.get(i);
            final String effectiveColor = index
                    < effectivePalette.length
                    && effectivePalette[index] >= 0
                    ? ProjectImageLogic.hexOf(
                            effectivePalette[index])
                    : filament.color;
            StringBuilder label = new StringBuilder(I18n.t("Couleur "))
                    .append(index + 1);
            if (!effectiveColor.isEmpty()) {
                label.append(" · ").append(
                        ProjectImageLogic.displayHex(effectiveColor));
            }
            if (!filament.type.isEmpty()) {
                label.append(" · ").append(filament.type);
            }
            if (!filament.nozzleTemp.isEmpty()) {
                label.append(" · ").append(filament.nozzleTemp)
                        .append(" °C");
            }
            final int head = filamentToHead != null
                    && index < filamentToHead.length
                    ? filamentToHead[index] : Math.min(index, 3);
            String proposed = "";
            final HeadChangeListener headListener =
                    new HeadChangeListener() {
                        @Override public void onHead(int newHead) {
                            filamentToHead[index] = newHead;
                            renderDetailKeepingScroll();
                        }
                        @Override public void onPlanned(
                                ColorAssignmentLogic.PlannedSpool planned) {
                            setPlanned(false, index,
                                    selectedSummary.filaments.size(),
                                    planned);
                            if (planned != null) {
                                filamentToHead[index] = planned.targetHead;
                            }
                            renderDetailKeepingScroll();
                        }
                        @Override public void onClearPlanned() {
                            setPlanned(false, index,
                                    selectedSummary.filaments.size(), null);
                        }
                    };
            final String rowLabel = label.toString();
            final ColorAssignmentLogic.PlannedSpool planned =
                    plannedAt(false, index);
            box.addView(assignmentRow(rowLabel, effectiveColor,
                    filament.type, head, heads[head], !isStl, proposed,
                    planned, headListener, new Runnable() {
                        @Override public void run() {
                            showSpoolPicker(rowLabel, effectiveColor,
                                    filament.type, head, isStl,
                                    headListener);
                        }
                    }, planned == null ? null : new Runnable() {
                        @Override public void run() {
                            loadPlannedNow(planned, rowLabel,
                                    filament.type, headListener);
                        }
                    }));
        }
        int plateColorCount = MultiColorLogic.plateFilaments(
                selectedSummary, selectedPlate).length;
        if (selectedPlate >= 0 && plateColorCount > 4) {
            TextView warn = paddedMuted(
                    I18n.t("Choisis une bobine ACE pour chaque couleur."));
            warn.setTextColor(COLOR_WARNING);
            box.addView(warn);
        }
        if (converted && !perPlateMode(selectedSummary)
                && ColorAssignmentLogic.mappingChanged(
                ColorAssignmentLogic.identityMapping(
                        selectedSummary.filaments.size()),
                filamentToHead)) {
            TextView note = paddedMuted(I18n.t("Têtes modifiées après ")
                    + I18n.t("conversion : « Trancher ici » reconvertira ")
                    + I18n.t("d'abord le modèle avec ces têtes, puis ")
                    + I18n.t("tranchera. Pour le slicer externe, reconvertis ")
                    + I18n.t("d'abord (étape 2)."));
            note.setTextColor(COLOR_WARNING);
            box.addView(note);
        }
        return box;
    }

    /** Filaments du G-code : têtes figées, virtuelles si en-tête. */
    private void initGcodeAssignment(MakerWorldLogic.GcodeSummary gcode,
                                     GcodePreviewLogic.Preview preview) {
        int count = gcode == null ? 0 : gcode.filamentCount;
        MultiColorLogic.Header header = preview == null ? null
                : preview.multiColor;
        if (header != null) count = Math.max(count, header.virtualCount);
        if (preview != null) {
            count = Math.max(count, preview.filamentColors.size());
            count = Math.max(count, preview.filamentTypes.size());
            for (int i = 0; i < preview.toolsUsed.length; i++) {
                if (preview.toolsUsed[i]) count = Math.max(count, i + 1);
            }
        }
        count = Math.min(MultiColorLogic.MAX_VIRTUAL, count);
        gcodeBaselineHeads = new int[count];
        for (int i = 0; i < count; i++) {
            gcodeBaselineHeads[i] = header != null
                    && i < header.slotHeads.length
                    ? Math.max(0, Math.min(3, header.slotHeads[i]))
                    : Math.min(i, 3);
        }
        gcodeWantedHeads = gcodeBaselineHeads.clone();
        gcodeUsedSlots = new boolean[count];
        for (int i = 0; i < count; i++) {
            gcodeUsedSlots[i] = preview == null
                    || i >= preview.toolsUsed.length
                    || preview.toolsUsed[i]
                    || !anyToolUsed(preview)
                    || (header != null && i < header.virtualCount);
        }
    }

    private boolean anyToolUsed(GcodePreviewLogic.Preview preview) {
        for (boolean used : preview.toolsUsed) {
            if (used) {
                return true;
            }
        }
        return false;
    }

    /** Vrai si l'affectation voulue diffère du G-code tranché. */
    private boolean gcodeAssignmentChanged() {
        return gcodeWantedHeads != null && gcodeBaselineHeads != null
                && ColorAssignmentLogic.mappingChanged(
                        gcodeBaselineHeads, gcodeWantedHeads);
    }

    /**
     * Bloc affectation du projet déjà tranché, comme l'application
     * officielle : chaque filament du G-code → tête T1-T4 → bobine
     * ACE réelle. Un changement après tranchage n'est jamais
     * appliqué en réécrivant le G-code (macros et températures par
     * extrudeur) : il impose de re-trancher, et l'envoi est bloqué
     * en attendant.
     */
    private View gcodeAssignmentBlock() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = sectionTitle(I18n.t("Couleurs avant impression"));
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        if (gcodeWantedHeads == null || gcodeWantedHeads.length == 0) {
            box.addView(muted(I18n.t("Filaments du G-code non lisibles : ")
                    + I18n.t("vérifie les bobines sur les têtes avant ")
                    + "d'imprimer."));
            return box;
        }
        box.addView(muted(I18n.t("Couleurs du fichier. ")
                + I18n.t("Choisis ta bobine pour chacune.")));
        int[] effectivePalette = gcodeSourcePalette();
        box.addView(projectImagePair(selectedThumbnail,
                effectivePalette, gcodeChosenPalette()));
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        for (int i = 0; i < gcodeWantedHeads.length; i++) {
            if (gcodeUsedSlots != null && i < gcodeUsedSlots.length
                    && !gcodeUsedSlots[i]) {
                continue;
            }
            final int slot = i;
            final String color = slot < effectivePalette.length
                    && effectivePalette[slot] >= 0
                    ? ProjectImageLogic.hexOf(
                            effectivePalette[slot])
                    : selectedPreview != null
                    && slot < selectedPreview.filamentColors.size()
                    ? selectedPreview.filamentColors.get(slot) : "";
            final String type = selectedPreview != null
                    && slot < selectedPreview.filamentTypes.size()
                    ? selectedPreview.filamentTypes.get(slot) : "";
            StringBuilder label = new StringBuilder("Filament ")
                    .append(slot + 1).append(I18n.t(" du G-code"));
            if (!color.isEmpty()) {
                label.append(" · ").append(
                        ProjectImageLogic.displayHex(color));
            }
            if (!type.isEmpty()) {
                label.append(" · ").append(type);
            }
            label.append(I18n.t(" · tranché pour T")).append((gcodeBaselineHeads != null && slot < gcodeBaselineHeads.length ? gcodeBaselineHeads[slot] : Math.min(slot,3)) + 1);
            final int head = gcodeWantedHeads[slot];
            final HeadChangeListener headListener =
                    new HeadChangeListener() {
                        @Override public void onHead(int newHead) {
                            gcodeWantedHeads[slot] = newHead;
                            renderDetailKeepingScroll();
                        }
                        @Override public void onPlanned(
                                ColorAssignmentLogic.PlannedSpool planned) {
                            setPlanned(true, slot,
                                    gcodeWantedHeads.length, planned);
                            if (planned != null) {
                                gcodeWantedHeads[slot] = planned.targetHead;
                            }
                            renderDetailKeepingScroll();
                        }
                        @Override public void onClearPlanned() {
                            setPlanned(true, slot,
                                    gcodeWantedHeads.length, null);
                        }
                    };
            final String rowLabel = label.toString();
            final ColorAssignmentLogic.PlannedSpool planned =
                    plannedAt(true, slot);
            box.addView(assignmentRow(rowLabel, color, type,
                    head, heads[head], true, "", planned, headListener,
                    new Runnable() {
                        @Override public void run() {
                            showSpoolPicker(rowLabel, color, type,
                                    head, false, headListener);
                        }
                    }, planned == null ? null : new Runnable() {
                        @Override public void run() {
                            loadPlannedNow(planned, rowLabel, type,
                                    headListener);
                        }
                    }));
        }
        if (gcodeAssignmentChanged()) {
            TextView banner = paddedMuted(I18n.t("⚠ Affectation modifiée ")
                    + I18n.t("après tranchage : le G-code contient les ")
                    + I18n.t("températures et macros de chaque tête, on ne ")
                    + I18n.t("peut pas le réécrire sans risque. Re-tranche le ")
                    + I18n.t("modèle avec ces têtes (étape 2/3 du modèle), ")
                    + I18n.t("ou reviens aux têtes du G-code ci-dessous. ")
                    + I18n.t("Envoi bloqué en attendant."));
            banner.setTextColor(COLOR_RED);
            box.addView(banner);
            Button reset = secondaryButton(
                    I18n.t("Revenir aux têtes du G-code"));
            reset.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    gcodeWantedHeads = gcodeBaselineHeads.clone();
                    if (plannedGcodeSpools != null) {
                        for (int i = 0; i < plannedGcodeSpools.length; i++) {
                            if (plannedGcodeSpools[i] != null
                                    && plannedGcodeSpools[i].targetHead
                                            != gcodeBaselineHeads[i]) {
                                plannedGcodeSpools[i] = null;
                            }
                        }
                    }
                    renderDetailKeepingScroll();
                }
            });
            box.addView(reset, topMargin(matchWrap(), 8));
        }
        return box;
    }

    /**
     * Une ligne : pastille modèle → tête (dessin) → bobine réelle.
     * Le bouton T1-T4 cycle les têtes (inchangé) ; « Bobine ACE »
     * (et le toucher de la ligne) ouvre la liste des bobines
     * disponibles dans les ACE (v10.2, demande Fabrice).
     */
    private View assignmentRow(String label, String modelColor,
                               String modelType, final int head,
                               ColorAssignmentLogic.HeadSpool spool,
                               boolean headEditable, String proposed,
                               final ColorAssignmentLogic.PlannedSpool planned,
                               final HeadChangeListener listener,
                               final Runnable onPickSpool,
                               final Runnable onLoadNow) {
        LinearLayout wrapper = new LinearLayout(getContext());
        wrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));

        View chip = new View(getContext());
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(parseColor(modelColor));
        chipBg.setCornerRadius(dp(6));
        chipBg.setStroke(dp(1), COLOR_BORDER);
        chip.setBackground(chipBg);
        chip.setContentDescription(I18n.t("Couleur du modèle ") + modelColor);
        row.addView(chip, new LinearLayout.LayoutParams(dp(26), dp(26)));

        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(8), 0);
        TextView labelText = new TextView(getContext());
        labelText.setText(label);
        labelText.setTextColor(COLOR_TEXT);
        labelText.setTextSize(13);
        texts.addView(labelText);
        TextView spoolText = muted(ColorAssignmentLogic.spoolLine(spool));
        spoolText.setTextSize(12);
        texts.addView(spoolText);
        if (planned != null) {
            TextView plannedText = muted(
                    ColorAssignmentLogic.plannedLine(planned, aceState()));
            plannedText.setTextSize(12);
            plannedText.setTextColor(planned.needsLoad(aceState())
                    ? COLOR_TEXT : COLOR_GREEN);
            texts.addView(plannedText);
        }
        String warning = planned != null
                ? ColorAssignmentLogic.plannedWarningText(
                        modelType, planned, aceState())
                : ColorAssignmentLogic.warningText(modelType, spool);
        if (!warning.isEmpty()) {
            TextView warnText = muted(warning);
            warnText.setTextSize(12);
            warnText.setTextColor(planned == null
                    && ColorAssignmentLogic.warningFor(modelType, spool)
                    == ColorAssignmentLogic.Warning.UNKNOWN
                    ? COLOR_MUTED : COLOR_WARNING);
            texts.addView(warnText);
        }
        if (proposed != null && !proposed.isEmpty()) {
            TextView proposedText = muted(proposed
                    + I18n.t(" — touche « Bobine ACE » pour la choisir."));
            proposedText.setTextSize(12);
            texts.addView(proposedText);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));

        // À la place du bouton numéro de tête : la couleur choisie
        // en gros (pastille + nom/code), tête en petit secondaire.
        // Toucher ouvre le choix bobine/tête.
        LinearLayout chosen = new LinearLayout(getContext());
        chosen.setOrientation(LinearLayout.VERTICAL);
        chosen.setGravity(Gravity.CENTER);
        chosen.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable chosenBg = new GradientDrawable();
        chosenBg.setColor(Color.rgb(18, 38, 31));
        chosenBg.setCornerRadius(dp(10));
        chosenBg.setStroke(dp(1), COLOR_BORDER);
        chosen.setBackground(chosenBg);
        String chosenColor =
                ColorAssignmentLogic.chosenColor(planned, spool);
        View bigChip = new View(getContext());
        GradientDrawable bigBg = new GradientDrawable();
        bigBg.setColor(chosenColor.isEmpty()
                ? Color.rgb(55, 60, 70) : parseColor(chosenColor));
        bigBg.setCornerRadius(dp(8));
        bigBg.setStroke(dp(1), COLOR_BORDER);
        bigChip.setBackground(bigBg);
        chosen.addView(bigChip,
                new LinearLayout.LayoutParams(dp(64), dp(36)));
        TextView chosenLabel = new TextView(getContext());
        chosenLabel.setText(ColorAssignmentLogic
                .chosenColorLabel(planned, spool));
        chosenLabel.setTextColor(COLOR_TEXT);
        chosenLabel.setTextSize(11);
        chosenLabel.setGravity(Gravity.CENTER);
        chosenLabel.setPadding(0, dp(4), 0, 0);
        chosen.addView(chosenLabel);
        TextView headSmall = new TextView(getContext());
        headSmall.setText("T" + (head + 1));
        headSmall.setTextColor(COLOR_MUTED);
        headSmall.setTextSize(10);
        headSmall.setGravity(Gravity.CENTER);
        chosen.addView(headSmall);
        chosen.setContentDescription(I18n.t("Couleur choisie ")
                + ColorAssignmentLogic.chosenColorLabel(planned, spool)
                + " · T" + (head + 1)
                + I18n.t(", toucher pour choisir une bobine"));
        if (onPickSpool != null) {
            chosen.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    onPickSpool.run();
                }
            });
        } else if (headEditable) {
            chosen.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    listener.onClearPlanned();
                    listener.onHead(ColorAssignmentLogic.nextHead(head));
                }
            });
        }
        LinearLayout.LayoutParams chosenParams =
                new LinearLayout.LayoutParams(dp(92),
                        LayoutParams.WRAP_CONTENT);
        chosenParams.leftMargin = dp(6);
        row.addView(chosen, chosenParams);
        wrapper.addView(row);

        if (onPickSpool != null) {
            OnClickListener pick = new OnClickListener() {
                @Override public void onClick(View v) {
                    onPickSpool.run();
                }
            };
            chip.setOnClickListener(pick);
            texts.setOnClickListener(pick);
            Button spoolButton = secondaryButton(aceDetected()
                    ? I18n.t("Bobine ACE")
                    : I18n.t("Bobine déclarée"));
            spoolButton.setTextSize(13);
            spoolButton.setContentDescription(
                    I18n.t("Choisir une bobine pour ") + label);
            spoolButton.setOnClickListener(pick);
            LinearLayout.LayoutParams spoolParams = matchWrap();
            spoolParams.leftMargin = dp(36);
            spoolParams.bottomMargin = dp(6);
            wrapper.addView(spoolButton, spoolParams);
            if (planned != null && planned.needsLoad(aceState())
                    && onLoadNow != null
                    && (printerStatus == null
                            || printerStatus.state == null
                            || printerStatus.state.isEmpty()
                            || !printerStatus.isActiveJob())) {
                Button loadNow = secondaryButton(
                        I18n.t("Charger maintenant"));
                loadNow.setTextSize(13);
                loadNow.setContentDescription(I18n.t(
                        "Charger maintenant la bobine choisie sur T")
                        + (planned.targetHead + 1));
                loadNow.setOnClickListener(new OnClickListener() {
                    @Override public void onClick(View v) {
                        onLoadNow.run();
                    }
                });
                LinearLayout.LayoutParams loadParams = matchWrap();
                loadParams.leftMargin = dp(36);
                loadParams.bottomMargin = dp(6);
                wrapper.addView(loadNow, loadParams);
            }
        }
        return wrapper;
    }

    // ---------------- Sélecteur de bobines (ACE / sans ACE) ----

    private void toast(String message) {
        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }

    /**
     * Relit les sources bobines : état MultiACE (0, 1 ou plusieurs
     * ACE détectés dynamiquement) + print_task_config (têtes sans
     * ACE). Échec = on garde le dernier état connu, sans inventer.
     */
    private void refreshSpoolSourcesAsync(final boolean rerender) {
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                String aceJson = null;
                PrinterStatus printer = null;
                try {
                    aceJson = fetchAceJson(url);
                } catch (Exception ignored) {
                    // Sans ACE ou MultiACE absent : voie déclarée.
                }
                try {
                    printer = fetchPrinterStatus(url);
                } catch (Exception ignored) {
                    // Dernier état connu conservé.
                }
                final String freshAce = aceJson;
                final PrinterStatus freshPrinter = printer;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        boolean changed = false;
                        if (freshAce != null
                                && AceStateParser.parse(freshAce)
                                        .hasData()) {
                            aceStateJson = freshAce;
                            changed = true;
                        }
                        if (freshPrinter != null) {
                            printerStatus = freshPrinter;
                            changed = true;
                        }
                        if (changed && !busy && !aceCommandInFlight
                                && (rerender || selected != null)) {
                            renderDetailKeepingScroll();
                        }
                    }
                });
            }
        }, "u1home-spool-sources").start();
    }

    private String fetchAceJson(String url) throws Exception {
        return httpGetText(AceStateParser.cacheBusted(
                ServerConfig.multiaceStateUrl(url),
                System.currentTimeMillis()));
    }

    private PrinterStatus fetchPrinterStatus(String url)
            throws Exception {
        String json = httpGetText(ServerConfig.originOf(url)
                + "/printer/objects/query?print_stats=state"
                + "&print_task_config"
                + "&extruder&extruder1&extruder2&extruder3");
        PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
        if (aceStateJson != null) {
            status.mergeAceStateJson(aceStateJson);
        }
        return status;
    }

    private String fetchPrintState(String url) {
        try {
            String json = httpGetText(ServerConfig.originOf(url)
                    + "/printer/objects/query?print_stats=state");
            return AceStateParser.parsePrintState(json);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Ouvre le choix des bobines disponibles pour une couleur :
     * tous les emplacements de tous les ACE détectés, plus les
     * têtes sans ACE (déclarées / lues sur l'imprimante).
     */
    private void showSpoolPicker(final String modelLabel,
                                 final String modelColor,
                                 final String modelType,
                                 final int chosenHead,
                                 final boolean fixedHeadOnly,
                                 final HeadChangeListener listener) {
        if (aceCommandInFlight) {
            toast(I18n.t("Commande bobine déjà en cours, attends sa fin."));
            return;
        }
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            // Hors ligne : dernier état connu + déclarées locales.
            showSpoolPickerDialog(modelLabel, modelColor, modelType,
                    chosenHead, fixedHeadOnly, listener);
            return;
        }
        setStatus(I18n.t("Lecture des bobines disponibles…"));
        new Thread(new Runnable() {
            @Override public void run() {
                String aceJson = null;
                PrinterStatus printer = null;
                try {
                    aceJson = fetchAceJson(url);
                } catch (Exception ignored) {
                }
                try {
                    printer = fetchPrinterStatus(url);
                } catch (Exception ignored) {
                }
                final String freshAce = aceJson;
                final PrinterStatus freshPrinter = printer;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (freshAce != null
                                && AceStateParser.parse(freshAce)
                                        .hasData()) {
                            aceStateJson = freshAce;
                        }
                        if (freshPrinter != null) {
                            printerStatus = freshPrinter;
                        }
                        setStatus("");
                        showSpoolPickerDialog(modelLabel, modelColor,
                                modelType, chosenHead, fixedHeadOnly,
                                listener);
                    }
                });
            }
        }, "u1home-spool-picker").start();
    }

    private void showSpoolPickerDialog(final String modelLabel,
                                       final String modelColor,
                                       final String modelType,
                                       final int chosenHead,
                                       final boolean fixedHeadOnly,
                                       final HeadChangeListener listener) {
        AceStateParser.State state = aceStateJson == null
                ? null : AceStateParser.parse(aceStateJson);
        List<ColorAssignmentLogic.AvailableSpool> aceSpools =
                ColorAssignmentLogic.availableSpools(state, chosenHead);
        List<ColorAssignmentLogic.ManualSpool> manualSpools =
                ColorAssignmentLogic.manualSpools(state, printerStatus,
                        declaredColors, declaredMaterials);

        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView subtitle = muted(modelLabel
                + I18n.t(" · tête choisie T") + (chosenHead + 1));
        box.addView(subtitle);
        box.addView(muted(I18n.t("Choisir une bobine libre l'affecte ")
                + I18n.t("sans la charger : tu pourras préparer et ")
                + I18n.t("envoyer le fichier en attente, même pendant ")
                + I18n.t("une impression. Elle sera chargée ") + I18n.t("automatiquement au lancement.")));

        final AlertDialog[] holder = new AlertDialog[1];
        if (!aceSpools.isEmpty()) {
            int count = ColorAssignmentLogic.aceCount(state);
            TextView header = sectionTitle(count > 1
                    ? I18n.t("Bobines ACE (") + count
                            + I18n.t(" ACE détectés)")
                    : I18n.t("Bobines ACE"));
            header.setPadding(0, dp(12), 0, dp(4));
            box.addView(header);
            for (final ColorAssignmentLogic.AvailableSpool choice
                    : aceSpools) {
                box.addView(aceSpoolRow(state, choice, modelType,
                        fixedHeadOnly, new Runnable() {
                            @Override public void run() {
                                if (holder[0] != null) {
                                    holder[0].dismiss();
                                }
                                chooseAceSpool(choice, modelLabel,
                                        modelType, chosenHead,
                                        fixedHeadOnly, listener);
                            }
                        }));
            }
        }

        boolean anyManual = false;
        for (ColorAssignmentLogic.ManualSpool spool : manualSpools) {
            if (!spool.aceFed) {
                anyManual = true;
            }
        }
        if (anyManual) {
            TextView header = sectionTitle(aceSpools.isEmpty()
                    ? I18n.t("Bobines déclarées (sans ACE)")
                    : I18n.t("Têtes sans ACE / déclarées"));
            header.setPadding(0, dp(12), 0, dp(4));
            box.addView(header);
            box.addView(muted(I18n.t("Touche une tête pour l'affecter ")
                    + I18n.t("à cette couleur, ou Déclarer pour ")
                    + I18n.t("renseigner sa couleur et sa matière.")));
            for (final ColorAssignmentLogic.ManualSpool spool
                    : manualSpools) {
                if (spool.aceFed) {
                    continue;
                }
                box.addView(manualSpoolRow(spool, fixedHeadOnly,
                        new Runnable() {
                            @Override public void run() {
                                if (holder[0] != null) {
                                    holder[0].dismiss();
                                }
                                chooseManualSpool(spool, fixedHeadOnly,
                                        listener);
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                if (holder[0] != null) {
                                    holder[0].dismiss();
                                }
                                declareManualSpool(spool.head,
                                        fixedHeadOnly, listener);
                            }
                        }));
            }
        }
        if (aceSpools.isEmpty() && !anyManual) {
            box.addView(paddedMuted(I18n.t("Aucune bobine lisible : ")
                    + I18n.t("vérifie la connexion à l'imprimante, ")
                    + I18n.t("puis réessaie.")));
        }

        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(box);
        holder[0] = new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Choisir une bobine"))
                .setView(scroll)
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private View spoolChip(String color, boolean enabled) {
        View chip = new View(getContext());
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(enabled ? parseColor(color) : Color.rgb(55, 60, 70));
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), COLOR_BORDER);
        chip.setBackground(bg);
        chip.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(26)));
        return chip;
    }

    private View aceSpoolRow(AceStateParser.State state,
                             final ColorAssignmentLogic.AvailableSpool choice,
                             String modelType, boolean fixedHeadOnly,
                             final Runnable onChoose) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 38, 31));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), COLOR_BORDER);
        row.setBackground(bg);
        boolean fixedMismatch = fixedHeadOnly && choice.targetHead != 0;
        boolean enabled = choice.selectable() && !fixedMismatch;
        row.addView(spoolChip(choice.slot.color, enabled));
        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, 0, 0);
        TextView label = new TextView(getContext());
        label.setText(ColorAssignmentLogic.availableSpoolLabel(
                state, choice));
        label.setTextColor(enabled ? COLOR_TEXT : COLOR_MUTED);
        label.setTextSize(14);
        texts.addView(label);
        String detail = "";
        if (choice.slot.isEmpty() || !choice.slot.isOccupied()) {
            detail = I18n.t("Emplacement vide");
        } else if (fixedMismatch) {
            detail = I18n.t("STL imprimé sur T1 : cette bobine irait sur T")
                    + (choice.targetHead + 1);
        } else if (choice.alreadyLoaded()) {
            detail = I18n.t("Déjà chargée : toucher affecte cette couleur à T")
                    + (choice.fedHead + 1);
        } else if (enabled) {
            detail = I18n.t("Toucher pour choisir sans charger · ")
                    + I18n.t("chargement automatique sur T")
                    + (choice.targetHead + 1)
                    + I18n.t(" au lancement");
        }
        if (enabled && modelType != null && !modelType.isEmpty()
                && !choice.slot.material.isEmpty()
                && !ColorAssignmentLogic.materialsMatch(
                        modelType, choice.slot.material)) {
            detail += I18n.t(" · ⚠ matière différente du modèle (")
                    + modelType + ")";
        }
        if (!detail.isEmpty()) {
            TextView detailText = muted(detail);
            detailText.setTextSize(12);
            texts.addView(detailText);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1f : 0.55f);
        if (enabled) {
            row.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    onChoose.run();
                }
            });
        }
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(6);
        row.setLayoutParams(params);
        return row;
    }

    private View manualSpoolRow(
            final ColorAssignmentLogic.ManualSpool spool,
            boolean fixedHeadOnly, final Runnable onChoose,
            final Runnable onDeclare) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 38, 31));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), COLOR_BORDER);
        row.setBackground(bg);
        boolean fixedMismatch = fixedHeadOnly && spool.head != 0;
        boolean hasSpool = !spool.material.isEmpty()
                || !spool.color.isEmpty();
        row.addView(spoolChip(spool.color, hasSpool && !fixedMismatch));
        TextView label = new TextView(getContext());
        label.setText(ColorAssignmentLogic.manualSpoolLabel(spool)
                + (fixedMismatch
                        ? I18n.t(" · STL sur T1 seulement") : ""));
        label.setTextColor(fixedMismatch ? COLOR_MUTED : COLOR_TEXT);
        label.setTextSize(14);
        label.setPadding(dp(10), 0, dp(8), 0);
        row.addView(label, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        Button declare = smallButton(I18n.t("Déclarer"));
        declare.setEnabled(!spool.official);
        declare.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                onDeclare.run();
            }
        });
        row.addView(declare);
        row.setAlpha(fixedMismatch ? 0.55f : 1f);
        if (!fixedMismatch) {
            row.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    onChoose.run();
                }
            });
        }
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(6);
        row.setLayoutParams(params);
        return row;
    }

    private void chooseManualSpool(
            ColorAssignmentLogic.ManualSpool spool,
            boolean fixedHeadOnly, HeadChangeListener listener) {
        if (spool.material.isEmpty() && spool.color.isEmpty()) {
            declareManualSpool(spool.head, fixedHeadOnly, listener);
            return;
        }
        listener.onClearPlanned();
        listener.onHead(spool.head);
        toast(I18n.t("Couleur affectée à T") + (spool.head + 1)
                + " · " + ColorAssignmentLogic.manualSpoolLabel(spool));
    }

    private void chooseAceSpool(
            final ColorAssignmentLogic.AvailableSpool choice,
            final String modelLabel, final String modelType,
            final int chosenHead, final boolean fixedHeadOnly,
            final HeadChangeListener listener) {
        // Sélection = affectation planifiée seulement. Aucune
        // commande ACE ici, donc possible pendant une impression
        // pour préparer/envoyer un fichier en attente.
        ColorAssignmentLogic.PlannedSpool planned =
                ColorAssignmentLogic.PlannedSpool.fromChoice(choice);
        if (planned == null) {
            return;
        }
        listener.onPlanned(planned);
        if (choice.alreadyLoaded()) {
            toast(I18n.t("Couleur affectée à T") + (choice.fedHead + 1)
                    + I18n.t(" (bobine déjà chargée)."));
        } else {
            toast(I18n.t("Bobine choisie pour T")
                    + (planned.targetHead + 1)
                    + I18n.t(", sans chargement : elle sera ")
                    + I18n.t("chargée automatiquement au lancement."));
        }
    }

    /**
     * Chargement physique séparé, seulement hors impression :
     * revérifie l'état, demande confirmation, puis ACE_LOAD_HEAD.
     */
    private void loadPlannedNow(
            final ColorAssignmentLogic.PlannedSpool planned,
            final String modelLabel, final String modelType,
            final HeadChangeListener listener) {
        if (planned == null || aceCommandInFlight) {
            if (aceCommandInFlight) {
                toast(I18n.t("Commande bobine déjà en cours, attends sa fin."));
            }
            return;
        }
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            toast(I18n.t("Adresse de l'imprimante non configurée."));
            return;
        }
        AceStateParser.State state = aceState();
        if (state != null && state.swapInProgress) {
            toast(I18n.t("Échange en cours : commandes désactivées."));
            return;
        }
        setStatus(I18n.t("Vérification avant chargement…"));
        new Thread(new Runnable() {
            @Override public void run() {
                final String printState = fetchPrintState(url);
                String freshAce = null;
                try {
                    freshAce = fetchAceJson(url);
                } catch (Exception ignored) {
                }
                final String freshAceJson = freshAce;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        setStatus("");
                        if (freshAceJson != null
                                && AceStateParser.parse(freshAceJson)
                                        .hasData()) {
                            aceStateJson = freshAceJson;
                        }
                        if (AceStateParser.isPrintActive(printState)) {
                            toast(I18n.t("Impression en cours")
                                    + ("paused".equals(printState)
                                            ? I18n.t(" (en pause)") : "")
                                    + I18n.t(" : chargement refusé pour ne ")
                                    + I18n.t("pas ruiner l'impression."));
                            renderDetailKeepingScroll();
                            return;
                        }
                        if (printState.isEmpty()) {
                            toast(I18n.t("État d'impression inconnu ")
                                    + I18n.t("(imprimante injoignable ?) : ")
                                    + I18n.t("chargement refusé par sécurité."));
                            return;
                        }
                        ColorAssignmentLogic.AvailableSpool choice =
                                currentChoiceFor(planned);
                        if (choice == null || !choice.slot.isOccupied()) {
                            toast(I18n.t("Cette bobine n'est plus ")
                                    + I18n.t("disponible dans l'ACE."));
                            renderDetailKeepingScroll();
                            return;
                        }
                        if (choice.alreadyLoaded()) {
                            planned.loadedAtSelection = true;
                            listener.onPlanned(planned);
                            toast(I18n.t("Bobine déjà chargée sur T")
                                    + (choice.fedHead + 1) + ".");
                            return;
                        }
                        if (!choice.selectable()
                                || choice.targetHead != planned.targetHead) {
                            toast(I18n.t("Cette bobine ne peut plus ")
                                    + I18n.t("être chargée sur T")
                                    + (planned.targetHead + 1) + ".");
                            return;
                        }
                        confirmLoadAceSpool(choice, modelLabel,
                                modelType, listener, planned);
                    }
                });
            }
        }, "u1home-ace-load-check").start();
    }

    private ColorAssignmentLogic.AvailableSpool currentChoiceFor(
            ColorAssignmentLogic.PlannedSpool planned) {
        for (ColorAssignmentLogic.AvailableSpool choice
                : ColorAssignmentLogic.availableSpools(
                        aceState(), planned.targetHead)) {
            if (choice.slot.aceIndex == planned.aceIndex
                    && choice.slot.slotIndex == planned.slotIndex) {
                return choice;
            }
        }
        return null;
    }

    private void confirmLoadAceSpool(
            final ColorAssignmentLogic.AvailableSpool choice,
            String modelLabel, String modelType,
            final HeadChangeListener listener,
            final ColorAssignmentLogic.PlannedSpool planned) {
        AceStateParser.State state = aceStateJson == null
                ? null : AceStateParser.parse(aceStateJson);
        StringBuilder message = new StringBuilder(
                ColorAssignmentLogic.availableSpoolLabel(state, choice));
        message.append(I18n.t("\n\nCharger cette bobine sur T"))
                .append(choice.targetHead + 1)
                .append(I18n.t(" pour « ")).append(modelLabel)
                .append(I18n.t(" » ?\n\nLa tête va chauffer et le "))
                .append(I18n.t("filament sera alimenté. Après le "))
                .append(I18n.t("chargement, cette couleur sera affectée à T"))
                .append(choice.targetHead + 1).append('.');
        if (modelType != null && !modelType.isEmpty()
                && !choice.slot.material.isEmpty()
                && !ColorAssignmentLogic.materialsMatch(
                        modelType, choice.slot.material)) {
            message.append(I18n.t("\n\n⚠ Matière différente : le modèle "))
                    .append(I18n.t("demande ")).append(modelType)
                    .append(I18n.t(", la bobine est en "))
                    .append(choice.slot.material).append('.');
        }
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Charger la bobine ACE ?"))
                .setMessage(message.toString())
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Oui, charger"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                executeLoadAceSpool(choice, listener,
                                        planned);
                            }
                        })
                .show();
    }

    private void executeLoadAceSpool(
            final ColorAssignmentLogic.AvailableSpool choice,
            final HeadChangeListener listener,
            final ColorAssignmentLogic.PlannedSpool planned) {
        final String url = serverUrl;
        if (url == null || aceCommandInFlight) {
            return;
        }
        aceCommandInFlight = true;
        setStatus(I18n.t("Chargement de la bobine sur T")
                + (choice.targetHead + 1) + "…");
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome = null;
                boolean assign = false;
                try {
                    // Revérification complète juste avant l'envoi.
                    String printState = fetchPrintState(url);
                    if (AceStateParser.isPrintActive(printState)) {
                        outcome = I18n.t("Impression en cours : ")
                                + I18n.t("chargement refusé.");
                    } else if (printState.isEmpty()) {
                        outcome = I18n.t("État d'impression inconnu : ")
                                + I18n.t("chargement refusé par sécurité.");
                    } else {
                        String freshJson = fetchAceJson(url);
                        AceStateParser.State fresh =
                                AceStateParser.parse(freshJson);
                        if (fresh.hasData()) {
                            aceStateJson = freshJson;
                        }
                        List<ColorAssignmentLogic.AvailableSpool> freshChoices =
                                ColorAssignmentLogic.availableSpools(
                                        fresh, choice.targetHead);
                        ColorAssignmentLogic.AvailableSpool current = null;
                        for (ColorAssignmentLogic.AvailableSpool item
                                : freshChoices) {
                            if (item.slot.aceIndex == choice.slot.aceIndex
                                    && item.slot.slotIndex
                                            == choice.slot.slotIndex) {
                                current = item;
                            }
                        }
                        if (fresh.swapInProgress) {
                            outcome = I18n.t("Échange en cours : ")
                                    + I18n.t("commandes désactivées.");
                        } else if (current == null
                                || !current.slot.isOccupied()) {
                            outcome = I18n.t("Cette bobine n'est plus ")
                                    + I18n.t("disponible dans l'ACE.");
                        } else if (current.alreadyLoaded()) {
                            choice.targetHead = current.fedHead;
                            assign = true;
                            outcome = I18n.t("Bobine déjà chargée sur T")
                                    + (current.fedHead + 1) + ".";
                        } else if (!current.selectable()
                                || current.targetHead != choice.targetHead) {
                            outcome = I18n.t("Cette bobine ne peut plus ")
                                    + I18n.t("être chargée sur T")
                                    + (choice.targetHead + 1) + ".";
                        } else {
                            String script = AceStateParser.loadCommand(
                                    choice.targetHead,
                                    choice.slot.aceIndex,
                                    choice.slot.slotIndex);
                            postGcodeScriptLong(url, script);
                            assign = true;
                            outcome = I18n.t("Bobine chargée sur T")
                                    + (choice.targetHead + 1)
                                    + I18n.t(", couleur affectée.");
                            try {
                                String afterJson = fetchAceJson(url);
                                if (AceStateParser.parse(afterJson)
                                        .hasData()) {
                                    aceStateJson = afterJson;
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    }
                } catch (Exception e) {
                    String detail = String.valueOf(e.getMessage());
                    outcome = I18n.t("Chargement refusé ou sans réponse")
                            + (detail.isEmpty() || "null".equals(detail)
                                    ? I18n.t(". Vérifie l'état MultiACE ")
                                            + I18n.t("avant de réessayer.")
                                    : " : " + MoonrakerUpload
                                            .stripAddresses(detail));
                    try {
                        String afterJson = fetchAceJson(url);
                        if (AceStateParser.parse(afterJson).hasData()) {
                            aceStateJson = afterJson;
                        }
                    } catch (Exception ignored) {
                    }
                }
                final String message = outcome;
                final boolean doAssign = assign;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        aceCommandInFlight = false;
                        setStatus(message);
                        toast(message);
                        if (doAssign) {
                            if (planned != null) {
                                planned.loadedAtSelection = true;
                                listener.onPlanned(planned);
                            } else {
                                listener.onHead(choice.targetHead);
                            }
                        } else {
                            renderDetailKeepingScroll();
                        }
                        refreshSpoolSourcesAsync(true);
                    }
                });
            }
        }, "u1home-ace-load").start();
    }

    private void declareManualSpool(final int head,
                                    final boolean fixedHeadOnly,
                                    final HeadChangeListener listener) {
        String[] items = new String[ToolheadFilamentLogic.MATERIALS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = ToolheadFilamentLogic.MATERIALS[i] + "  (~"
                    + ToolheadFilamentLogic.MATERIAL_TEMPS[i] + " °C)";
        }
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Matériau de la bobine T") + (head + 1))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                int which) {
                        declareManualColor(head,
                                ToolheadFilamentLogic.MATERIALS[which],
                                fixedHeadOnly, listener);
                    }
                })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void declareManualColor(final int head,
                                    final String material,
                                    final boolean fixedHeadOnly,
                                    final HeadChangeListener listener) {
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Couleur de la bobine"))
                .setItems(I18n.tArray(ToolheadFilamentLogic.COLOR_NAMES),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface d, int which) {
                                executeDeclareManual(head, material,
                                        ToolheadFilamentLogic
                                                .COLOR_HEX[which],
                                        fixedHeadOnly, listener);
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void executeDeclareManual(final int head,
                                      final String material,
                                      final String color,
                                      final boolean fixedHeadOnly,
                                      final HeadChangeListener listener) {
        declaredMaterials[head] = material;
        declaredColors[head] = color;
        if (MakerWorldView.this.listener != null) {
            // Sauvegarde locale par profil, via MainActivity.
            MakerWorldView.this.listener.onDeclaredSaved(
                    head, color, material);
        }
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            finishDeclareManual(head, fixedHeadOnly, listener,
                    I18n.t("Couleur et matériau enregistrés dans ")
                            + I18n.t("l'application seulement."));
            return;
        }
        if (aceCommandInFlight) {
            finishDeclareManual(head, fixedHeadOnly, listener,
                    I18n.t("Couleur et matériau enregistrés dans ")
                            + I18n.t("l'application seulement ")
                            + I18n.t("(commande déjà en cours)."));
            return;
        }
        aceCommandInFlight = true;
        setStatus(I18n.t("Déclaration de la bobine T") + (head + 1) + "…");
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    String printState = fetchPrintState(url);
                    PrinterStatus fresh = fetchPrinterStatus(url);
                    printerStatus = fresh;
                    boolean official = head < fresh.toolheads.size()
                            && fresh.toolheads.get(head).official;
                    boolean aceFed = head < fresh.toolheads.size()
                            && fresh.toolheads.get(head).aceFed;
                    if (official || aceFed
                            || AceStateParser.isPrintActive(printState)
                            || printState.isEmpty()) {
                        outcome = I18n.t("Couleur et matériau enregistrés ")
                                + I18n.t("dans l'application seulement ")
                                + I18n.t("(imprimante non modifiée : ")
                                + (official
                                        ? I18n.t("bobine RFID reconnue")
                                        : aceFed
                                        ? I18n.t("tête alimentée par un ACE")
                                        : printState.isEmpty()
                                        ? I18n.t("état inconnu")
                                        : I18n.t("impression en cours"))
                                + ").";
                    } else {
                        String script = ToolheadFilamentLogic
                                .declareScript(head, material, color);
                        if (script == null) {
                            outcome = I18n.t("Déclaration impossible : ")
                                    + I18n.t("matériau ou couleur invalide.");
                        } else {
                            postGcodeScriptLong(url, script);
                            outcome = "T" + (head + 1)
                                    + I18n.t(" : couleur et matériau ")
                                    + I18n.t("enregistrés sur l'imprimante.");
                        }
                    }
                } catch (Exception e) {
                    outcome = I18n.t("Couleur et matériau enregistrés ")
                            + I18n.t("dans l'application seulement ")
                            + I18n.t("(imprimante injoignable).");
                }
                final String message = outcome;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        aceCommandInFlight = false;
                        finishDeclareManual(head, fixedHeadOnly,
                                listener, message);
                        refreshSpoolSourcesAsync(true);
                    }
                });
            }
        }, "u1home-declare-spool").start();
    }

    private void finishDeclareManual(int head, boolean fixedHeadOnly,
                                     HeadChangeListener listener,
                                     String message) {
        setStatus(message);
        toast(message);
        if (!fixedHeadOnly || head == 0) {
            listener.onClearPlanned();
            listener.onHead(head);
        } else {
            toast(I18n.t("STL imprimé sur T1 : affectation inchangée."));
            renderDetailKeepingScroll();
        }
    }

    /** POST G-code, réponse longue (chauffage + alimentation ACE). */
    private void postGcodeScriptLong(String url, String script)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
                AceStateParser.gcodeScriptUrl(
                        ServerConfig.originOf(url), script))
                .openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(300000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("User-Agent", "U1Home-Android/10.3");
        try {
            OutputStream out = connection.getOutputStream();
            out.write(new byte[0]);
            out.close();
            int code = connection.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String body = "";
            if (in != null) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while ((read = in.read(chunk)) != -1) {
                    buffer.write(chunk, 0, read);
                    if (buffer.size() > 256 * 1024) {
                        break;
                    }
                }
                in.close();
                body = buffer.toString("UTF-8");
            }
            if (code < 200 || code >= 300) {
                String detail = AceStateParser.errorMessage(body);
                throw new IllegalStateException("HTTP " + code
                        + (detail.isEmpty() ? "" : " — " + detail));
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Dessin de tête de l'Accueil (toolhead_dessin), tube recoloré
     * à la couleur de la bobine réelle de la tête, neutre si
     * absente ou inconnue. Bitmaps cachés par couleur.
     */
    private ImageView headDrawing(ColorAssignmentLogic.HeadSpool spool) {
        ImageView image = new ImageView(getContext());
        int tube = ToolheadDrawingLogic.tubeColor(
                spool != null && spool.present && !spool.color.isEmpty()
                        ? parseColor(spool.color) : 0,
                spool == null || !spool.present);
        Bitmap bitmap = toolheadCache.get(tube);
        if (bitmap == null) {
            if (toolheadBase == null) {
                toolheadBase = BitmapFactory.decodeResource(
                        getResources(), R.drawable.toolhead_dessin);
            }
            if (toolheadBase != null) {
                bitmap = toolheadBase.copy(Bitmap.Config.ARGB_8888, true);
                int width = bitmap.getWidth();
                int height = bitmap.getHeight();
                int[] pixels = new int[width * height];
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
                for (int p = 0; p < pixels.length; p++) {
                    pixels[p] = ToolheadDrawingLogic.recolorPixel(
                            pixels[p], tube);
                }
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
                if (toolheadCache.size() >= 24) {
                    toolheadCache.clear();
                }
                toolheadCache.put(tube, bitmap);
            }
        }
        if (bitmap != null) {
            image.setImageBitmap(bitmap);
        }
        image.setContentDescription(I18n.t("Tête T")
                + ((spool == null ? 0 : spool.head) + 1));
        image.setLayoutParams(new LinearLayout.LayoutParams(
                dp(40), dp(40)));
        return image;
    }

    private List<AceStateParser.Slot> occupiedSpools() {
        List<AceStateParser.Slot> spools = new ArrayList<>();
        if (aceStateJson == null) {
            return spools;
        }
        AceStateParser.State state = AceStateParser.parse(aceStateJson);
        for (AceStateParser.AceUnit ace : state.aces) {
            for (AceStateParser.Slot slot : ace.slots) {
                if (slot.isOccupied()) {
                    spools.add(slot);
                }
            }
        }
        if (spools.isEmpty()) {
            for (AceStateParser.Slot slot : state.liveSlots) {
                if (slot.isOccupied()) {
                    spools.add(slot);
                }
            }
        }
        return spools;
    }

    private String proposedSpool(ThreeMfConverter.Filament filament,
                                 List<AceStateParser.Slot> spools) {
        if (spools.isEmpty()) {
            return "";
        }
        List<String> colors = new ArrayList<>();
        List<String> materials = new ArrayList<>();
        for (AceStateParser.Slot slot : spools) {
            colors.add(slot.color);
            materials.add(slot.material);
        }
        int nearest = MakerWorldLogic.nearestSpoolIndex(
                filament.color, filament.type, colors, materials);
        if (nearest < 0) {
            return "";
        }
        AceStateParser.Slot slot = spools.get(nearest);
        StringBuilder text = new StringBuilder(I18n.t("Bobine proposée : "));
        if (slot.aceIndex >= 0 && slot.slotIndex >= 0) {
            text.append("ACE ").append(slot.aceIndex + 1)
                    .append(" · emplacement ").append(slot.slotIndex + 1)
                    .append(" · ");
        }
        if (!slot.material.isEmpty()) {
            text.append(slot.material).append(" ");
        }
        text.append(slot.color);
        return text.toString().trim();
    }

    private void convertSelected() {
        if (!detailedReady) {
            setStatus(I18n.t("Lecture du fichier…")
                    + (loadingPercent >= 0
                            ? " " + loadingPercent + " %" : ""));
            return;
        }
        if (busy || selected == null) {
            return;
        }
        busy = true;
        setFlowStage(SlicerFlowLogic.STAGE_CONVERT, true);
        setStatus(I18n.t("Conversion automatique pour la U1…"));
        final File source = selected;
        final boolean preserveAll = perPlateMode(selectedSummary);
        final int[] mapping = preserveAll || filamentToHead == null
                ? null : filamentToHead.clone();
        final double[][] offsets = placementOffsetsArray();
        network.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                File output = null;
                ThreeMfConverter.Result result = null;
                try {
                    output = new File(libraryDir(getContext()),
                            MakerWorldLogic.convertedName(source.getName()));
                    result = ThreeMfConverter.convert(source, output,
                            mapping, offsets);
                    if (!result.ok) {
                        error = result.error;
                        output = null;
                    }
                } catch (Exception e) {
                    error = I18n.t("Conversion impossible : ") + e.getMessage();
                }
                final File converted = output;
                final String resultError = error;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        File pending = pendingArrivedFile;
                        pendingArrivedFile = null;
                        if (pending != null && pending.isFile()) {
                            autoConvertPath = "";
                            refreshLibrary(pending);
                        } else if (converted != null) {
                            pendingPlannedTransfer = preserveAll
                                    ? (plannedModelSpools == null ? null
                                            : plannedModelSpools.clone())
                                    : ColorAssignmentLogic.plannedBySlot(
                                            plannedModelSpools, mapping);
                            setStatus(I18n.t("Converti : ")
                                    + converted.getName()
                                    + I18n.t(". Passage au trancheur…"));
                            refreshLibrary(converted);
                        } else {
                            autoConvertPath = "";
                            setFlowStage(
                                    SlicerFlowLogic.STAGE_CONVERT, true);
                            setStatus(resultError == null
                                    ? I18n.t("Conversion impossible.") : resultError);
                            renderDetail();
                        }
                    }
                });
            }
        });
    }

    private void sendToSlicer() {
        if (selected == null) {
            return;
        }
        if (selected.getName().toLowerCase(Locale.ROOT)
                .endsWith("-u1.3mf") && selectedSummary != null
                && !perPlateMode(selectedSummary)
                && (placementDirty
                        || ColorAssignmentLogic.mappingChanged(
                        ColorAssignmentLogic.identityMapping(
                                selectedSummary.filaments.size()),
                        filamentToHead))) {
            Toast.makeText(getContext(),
                    I18n.t("Têtes ou placement modifiés après conversion : reconvertis ")
                            + I18n.t("d'abord (étape 2) pour appliquer ")
                            + I18n.t("l'affectation, puis envoie au slicer."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        Uri uri = ShareFileProvider.uriFor(getContext(), selected);
        boolean installed;
        try {
            getContext().getPackageManager().getPackageInfo(SLICER_PACKAGE, 0);
            installed = true;
        } catch (PackageManager.NameNotFoundException e) {
            installed = false;
        }
        if (installed) {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "model/3mf");
            intent.setPackage(SLICER_PACKAGE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                getContext().startActivity(intent);
                setStatus(I18n.t("Fichier envoyé au slicer U1. Après le tranchage, ")
                        + I18n.t("partage ou importe le G-code ici pour imprimer."));
                return;
            } catch (Exception e) {
                // Repli partage ci-dessous.
            }
        }
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Slicer U1 du téléphone"))
                .setMessage(installed
                        ? I18n.t("Le slicer U1 n’a pas accepté le fichier directement. ")
                                + I18n.t("Tu peux le partager vers un autre slicer.")
                        : I18n.t("Le tranchage se fait avec « Your One Slicer », le ")
                                + I18n.t("slicer Android pour la U1 (moteur Snapmaker ")
                                + I18n.t("Orca, gratuit, non officiel). Installe-le une ")
                                + I18n.t("fois, puis reviens ici : le bouton enverra le ")
                                + I18n.t("fichier converti directement dedans."))
                .setNegativeButton(I18n.t("Plus tard"), null)
                .setNeutralButton(I18n.t("Partager vers un autre slicer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                shareFile(selected, "model/3mf");
                            }
                        })
                .setPositiveButton(installed ? I18n.t("Ouvrir la page du slicer")
                                : I18n.t("Installer le slicer U1"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                try {
                                    getContext().startActivity(new Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(SLICER_INSTALL_URL)));
                                } catch (Exception e) {
                                    Toast.makeText(getContext(),
                                            I18n.t("Impossible d’ouvrir le navigateur."),
                                            Toast.LENGTH_LONG).show();
                                }
                            }
                        })
                .show();
    }

    private void shareFile(File file, String type) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(type);
        intent.putExtra(Intent.EXTRA_STREAM,
                ShareFileProvider.uriFor(getContext(), file));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            getContext().startActivity(Intent.createChooser(
                    intent, I18n.t("Envoyer le modèle au slicer")));
        } catch (Exception e) {
            Toast.makeText(getContext(),
                    I18n.t("Aucune application pour recevoir ce fichier."),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ G-code

    private void renderGcodeDetail() {
        step2Card = null;
        LinearLayout step3 = card();
        step3Card = step3;
        step3.addView(sectionTitle(I18n.t("3 · Trancher et imprimer")));
        if (!detailedReady && !selected.getName()
                .toLowerCase(Locale.ROOT).endsWith(".stl")) {
            // Couleurs/plateaux/placement seulement quand l'analyse
            // complète (arrière-plan, en cache) est prête.
            loadingText = paddedMuted(I18n.t("Lecture du fichier…")
                    + (loadingPercent >= 0
                            ? " " + loadingPercent + " %" : ""));
            step3.addView(loadingText);
            detailBox.addView(step3);
            return;
        }
        TextView fileName = new TextView(getContext());
        fileName.setText(selected.getName());
        fileName.setTextColor(COLOR_TEXT);
        fileName.setTextSize(15);
        fileName.setTypeface(Typeface.DEFAULT_BOLD);
        fileName.setPadding(0, dp(4), 0, 0);
        step3.addView(fileName);
        if (selectedGcode == null) {
            step3.addView(paddedMuted(I18n.t("Lecture du G-code…")));
        } else if (!selectedGcode.ok) {
            // En-têtes sans estimation lisible : on peut quand même
            // envoyer, simplement sans durée/filament annoncés.
            step3.addView(paddedMuted(I18n.t("Estimations non lisibles dans ")
                    + I18n.t("l’en-tête de ce G-code : vérifie le fichier dans ")
                    + I18n.t("le slicer avant d’imprimer.")));
        } else {
            TextView summary = muted(selectedGcode.summaryText());
            summary.setTextSize(13);
            summary.setPadding(0, dp(6), 0, 0);
            step3.addView(summary);
            if (selectedGcode.filamentCount > 4) {
                TextView warn = paddedMuted(I18n.t("Ce G-code utilise plus de ")
                        + I18n.t("4 filaments : envoie-le en attente puis prépare ")
                        + I18n.t("l’assignation des bobines dans la page web ")
                        + I18n.t("MultiACE (preflight) avant de lancer."));
                warn.setTextColor(COLOR_WARNING);
                step3.addView(warn);
            }
        }
        // Miniature image du G-code (v9.3), celle que verront
        // l'écran U1 et l'onglet Fichiers.
        if (selectedThumbnail != null) {
            ImageView thumb = new ImageView(getContext());
            thumb.setImageBitmap(selectedThumbnail);
            thumb.setContentDescription(
                    I18n.t("Miniature image de ") + selected.getName());
            LinearLayout.LayoutParams thumbParams =
                    new LinearLayout.LayoutParams(dp(200), dp(200));
            thumbParams.gravity = Gravity.CENTER_HORIZONTAL;
            thumbParams.topMargin = dp(10);
            step3.addView(thumb, thumbParams);
        }
        // Aperçu 3D du fichier tranché (v9.4) : glisser pour
        // tourner, pincement zoom, boutons Vue 3D/Dessus/Face,
        // curseur de couches + lecture combinables.
        if (!previewRequested) {
            Button showPreview = secondaryButton(previewLoading
                    ? I18n.t("Aperçu en préparation…")
                    : I18n.t("Voir l’aperçu 3D"));
            showPreview.setEnabled(!previewLoading);
            showPreview.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    loadPreviewLazy();
                }
            });
            step3.addView(showPreview, topMargin(matchWrap(), 12));
        } else {
        TextView previewTitle = new TextView(getContext());
        previewTitle.setText(I18n.t("Aperçu 3D du fichier tranché"));
        previewTitle.setTextColor(COLOR_TEXT);
        previewTitle.setTextSize(15);
        previewTitle.setTypeface(Typeface.DEFAULT_BOLD);
        previewTitle.setPadding(0, dp(12), 0, dp(6));
        step3.addView(previewTitle);
        final GcodePreviewView previewView =
                new GcodePreviewView(getContext());
        previewView.setPreview(selectedPreview);
        previewView.setToolColorOverrides(gcodeChosenPalette());
        step3.addView(previewView, matchWrap());
        LinearLayout viewRow = new LinearLayout(getContext());
        viewRow.setOrientation(LinearLayout.HORIZONTAL);
        Button view3d = secondaryButton("Vue 3D");
        view3d.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                previewView.view3d();
            }
        });
        Button viewTop = secondaryButton(I18n.t("Dessus"));
        viewTop.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                previewView.viewTop();
            }
        });
        Button viewFront = secondaryButton(I18n.t("Face"));
        viewFront.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                previewView.viewFront();
            }
        });
        LinearLayout.LayoutParams viewParams =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        viewParams.rightMargin = dp(4);
        viewRow.addView(view3d, viewParams);
        LinearLayout.LayoutParams viewParams2 =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        viewParams2.leftMargin = dp(4);
        viewParams2.rightMargin = dp(4);
        viewRow.addView(viewTop, viewParams2);
        LinearLayout.LayoutParams viewParams3 =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        viewParams3.leftMargin = dp(4);
        viewRow.addView(viewFront, viewParams3);
        step3.addView(viewRow, topMargin(matchWrap(), 8));
        TextView previewHint = muted(I18n.t("Glisse sur l’aperçu pour ")
                + I18n.t("tourner autour de la pièce, pince pour zoomer, ")
                + I18n.t("double-tap pour recentrer."));
        previewHint.setPadding(0, dp(4), 0, 0);
        step3.addView(previewHint);
        final TextView layerLabel = muted(selectedPreview == null
                ? I18n.t("Aperçu en préparation…")
                : selectedPreview.dimensionsText());
        layerLabel.setPadding(0, dp(6), 0, 0);
        step3.addView(layerLabel);
        if (selectedPreview != null && selectedPreview.ok) {
            final int layers = selectedPreview.layerCount();
            previewSeek = new SeekBar(getContext());
            previewSeek.setMax(Math.max(0, layers - 1));
            previewSeek.setProgress(previewLayerIndex >= 0
                    && previewLayerIndex < layers
                    ? previewLayerIndex : layers - 1);
            final GcodePreviewLogic.Preview previewRef = selectedPreview;
            previewSeek.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                        @Override public void onProgressChanged(
                                SeekBar bar, int value, boolean fromUser) {
                            previewView.setLayerIndex(value);
                            layerLabel.setText(previewRef.dimensionsText()
                                    + I18n.t("\nCouche ") + (value + 1) + "/"
                                    + layers + " · Z "
                                    + String.format(I18n.locale(), "%.2f",
                                            previewRef.layers.get(value).z)
                                    + " mm");
                        }
                        @Override public void onStartTrackingTouch(
                                SeekBar bar) { }
                        @Override public void onStopTrackingTouch(
                                SeekBar bar) { }
                    });
            step3.addView(previewSeek, topMargin(matchWrap(), 4));
            previewPlayButton = secondaryButton(I18n.t("▶ Lire les couches"));
            previewPlayButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    if (previewPlaying) {
                        previewPlaying = false;
                        previewPlayButton.setText(I18n.t("▶ Lire les couches"));
                        return;
                    }
                    if (previewSeek.getProgress() >= layers - 1) {
                        previewSeek.setProgress(0);
                    }
                    previewPlaying = true;
                    previewPlayButton.setText("⏸ Pause");
                    mainHandler.postDelayed(previewPlayStep, 90);
                }
            });
            step3.addView(previewPlayButton, topMargin(matchWrap(), 6));
        }
        }
        step3.addView(gcodeAssignmentBlock());
        uploadProgressBar = new ProgressBar(getContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        uploadProgressBar.setMax(100);
        uploadProgressBar.setProgress(0);
        uploadProgressBar.setVisibility(View.GONE);
        step3.addView(uploadProgressBar, topMargin(matchWrap(), 10));
        uploadProgressText = muted("");
        step3.addView(uploadProgressText);
        // Interrupteurs juste au-dessus d'Envoyer (capture v11.7 :
        // invisibles dans la seule confirmation).
        printOptionsHolder = PrintOptions.inlineView(getContext());
        step3.addView(printOptionsHolder.view,
                topMargin(matchWrap(), 12));
        Button print = primaryButton(gcodeAssignmentChanged()
                ? I18n.t("Re-trancher pour appliquer les têtes")
                : I18n.t("Envoyer à l’imprimante et imprimer"));
        print.setEnabled(!gcodeAssignmentChanged());
        print.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { confirmPrint(); }
        });
        step3.addView(print, topMargin(matchWrap(), 12));
        Button uploadOnly = secondaryButton(
                I18n.t("Envoyer en attente, sans lancer"));
        uploadOnly.setEnabled(!gcodeAssignmentChanged());
        uploadOnly.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { uploadGcode(false); }
        });
        step3.addView(uploadOnly, topMargin(matchWrap(), 8));
        Button shareGcode = secondaryButton(I18n.t("Partager / enregistrer le G-code"));
        shareGcode.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                shareFile(selected, "text/x-gcode");
            }
        });
        step3.addView(shareGcode, topMargin(matchWrap(), 8));
        if (!lastUploadDiagnostic.isEmpty()) {
            Button diagnostic = secondaryButton(
                    I18n.t("Copier le diagnostic du dernier envoi"));
            diagnostic.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    ClipboardManager clipboard = (ClipboardManager)
                            getContext().getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                                I18n.t("Diagnostic envoi"), lastUploadDiagnostic));
                        Toast.makeText(getContext(),
                                I18n.t("Diagnostic copié : colle-le dans ton ")
                                        + I18n.t("message si ça bloque."),
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            step3.addView(diagnostic, topMargin(matchWrap(), 8));
        }
        step3.addView(paddedMuted(I18n.t("Surveille la première couche de la ")
                + I18n.t("première impression d’un nouveau modèle.")));
        detailBox.addView(step3);
    }

    /** Résumé filament → tête → bobine, pour la confirmation. */
    private String gcodeAssignmentSummary() {
        if (gcodeWantedHeads == null || gcodeWantedHeads.length == 0) {
            return "";
        }
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < gcodeWantedHeads.length; i++) {
            if (gcodeUsedSlots != null && i < gcodeUsedSlots.length
                    && !gcodeUsedSlots[i]) {
                continue;
            }
            final String color = selectedPreview != null
                    && i < selectedPreview.filamentColors.size()
                    ? selectedPreview.filamentColors.get(i) : "";
            final String type = selectedPreview != null
                    && i < selectedPreview.filamentTypes.size()
                    ? selectedPreview.filamentTypes.get(i) : "";
            int head = gcodeWantedHeads[i];
            if (text.length() > 0) {
                text.append("\n");
            }
            text.append("Filament ").append(i + 1);
            if (!color.isEmpty()) {
                text.append(' ').append(color);
            }
            if (!type.isEmpty()) {
                text.append(' ').append(type);
            }
            text.append(" → ")
                    .append(ColorAssignmentLogic.spoolLine(heads[head]));
            ColorAssignmentLogic.PlannedSpool planned = plannedAt(true, i);
            if (planned != null) {
                text.append("\n").append(
                        ColorAssignmentLogic.plannedLine(planned, aceState()));
            }
            String warning = planned != null
                    ? ColorAssignmentLogic.plannedWarningText(
                            type, planned, aceState())
                    : ColorAssignmentLogic.warningText(type, heads[head]);
            if (!warning.isEmpty()) {
                text.append("\n").append(warning);
            }
        }
        return text.toString();
    }

    private void confirmPrint() {
        if (selected == null || busy) {
            return;
        }
        if (gcodeAssignmentChanged()) {
            Toast.makeText(getContext(),
                    I18n.t("Affectation modifiée après tranchage : ")
                            + I18n.t("re-tranche le modèle avec ces têtes."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder message = new StringBuilder(selected.getName());
        if (selectedGcode != null && selectedGcode.ok) {
            message.append("\n").append(selectedGcode.summaryText());
        }
        String assignment = gcodeAssignmentSummary();
        if (!assignment.isEmpty()) {
            message.append(I18n.t("\n\nCouleurs avant impression :\n"))
                    .append(assignment);
        }
        if (!PlannedSpoolLoader.hasPlanned(plannedGcodeSpools)) {
            message.append(I18n.t("\n\nSans ACE, les bobines ")
                    + I18n.t("déclarées doivent déjà être chargées ")
                    + I18n.t("à la main : une tête vide ou non ")
                    + I18n.t("déclarée bloquera le lancement."));
        }
        if (PlannedSpoolLoader.hasPlanned(plannedGcodeSpools)) {
            message.append(I18n.t("\n\nLes bobines choisies seront ")
                    + I18n.t("chargées automatiquement sur leurs ")
                    + I18n.t("têtes avant le départ (déchargement ")
                    + I18n.t("de l'ancienne bobine si la tête est ")
                    + I18n.t("occupée). Si un chargement échoue, ")
                    + I18n.t("l'impression ne partira pas."));
        }
        message.append(I18n.t("\n\nPlateau libre et propre ? L’imprimante ")
                + I18n.t("démarrera après les chargements. ")
                + I18n.t("Surveille la première couche."));
        final PrintOptions.Holder options = PrintOptions.dialogView(
                getContext(), message.toString());
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Lancer l’impression ?"))
                .setView(options.view)
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Plateau libre, imprimer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                uploadGcode(true, PrintOptions.fromHolder(
                                        getContext(), options));
                            }
                        })
                .show();
    }

    private void uploadGcode(final boolean startAfter) {
        uploadGcode(startAfter, null);
    }

    private void uploadGcode(final boolean startAfter,
            final PrintOptionsLogic.Options printOptions) {
        if (busy || selected == null) {
            return;
        }
        if (gcodeAssignmentChanged()) {
            // Jamais d'envoi d'un G-code dont l'affectation voulue
            // diffère de celle tranchée : re-tranchage obligatoire.
            setStatus(I18n.t("Affectation modifiée après tranchage : ")
                    + I18n.t("re-tranche le modèle avec ces têtes, ou reviens ")
                    + I18n.t("aux têtes du G-code."));
            return;
        }
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            Toast.makeText(getContext(),
                    I18n.t("Aucune imprimante configurée."), Toast.LENGTH_LONG).show();
            return;
        }
        busy = true;
        setStatus(startAfter
                ? I18n.t("Vérification de l’imprimante, envoi du G-code…")
                : I18n.t("Envoi du G-code en attente…"));
        final File file = selected;
        final ColorAssignmentLogic.PlannedSpool[] plannedSnapshot =
                plannedGcodeSpools == null ? null
                        : plannedGcodeSpools.clone();
        final int[] wantedSnapshot = gcodeWantedHeads == null
                ? null : gcodeWantedHeads.clone();
        network.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                boolean started = false;
                boolean uploaded = false;
                try {
                    if (startAfter) {
                        Boolean busyPrinter = fetchPrinterBusy(origin);
                        String decision =
                                MakerWorldLogic.printGuardDecision(busyPrinter);
                        if ("unknown".equals(decision)) {
                            error = I18n.t("État de l’imprimante inconnu : lancement ")
                                    + I18n.t("annulé par prudence. Vérifie la ")
                                    + I18n.t("connexion puis réessaie.");
                        } else if ("busy".equals(decision)) {
                            error = I18n.t("Une impression est déjà en cours ou en ")
                                    + I18n.t("pause : lancement annulé. Tu peux ")
                                    + I18n.t("envoyer le fichier en attente.");
                        }
                    }
                    if (error == null) {
                        MoonrakerUpload.Result result =
                                MoonrakerUpload.upload(origin, file,
                                        new MoonrakerUpload.Progress() {
                                            @Override public void onProgress(
                                                    final int percent,
                                                    long sent, long total) {
                                                mainHandler.post(
                                                        new Runnable() {
                                                    @Override public void run() {
                                                        if (uploadProgressBar != null) {
                                                            uploadProgressBar.setVisibility(View.VISIBLE);
                                                            uploadProgressBar.setProgress(percent);
                                                        }
                                                        if (uploadProgressText != null) {
                                                            uploadProgressText.setText(
                                                                    I18n.t("Envoi à l’imprimante : ")
                                                                            + percent + " %");
                                                        }
                                                    }
                                                });
                                            }
                                        });
                        uploaded = result.ok;
                        if (!uploaded) {
                            error = result.errorFr;
                            lastUploadDiagnostic = result.diagnostic;
                        } else {
                            lastUploadDiagnostic = "";
                        }
                    }
                    if (error == null && startAfter) {
                        // Revérification juste avant le lancement.
                        Boolean busyPrinter = fetchPrinterBusy(origin);
                        String decision =
                                MakerWorldLogic.printGuardDecision(busyPrinter);
                        if (!"ok".equals(decision)) {
                            error = I18n.t("Fichier envoyé, mais lancement annulé : ")
                                    + ("busy".equals(decision)
                                            ? I18n.t("impression en cours ou en pause.")
                                            : I18n.t("état de l’imprimante inconnu."));
                        } else if (!loadPlannedBeforeStart(
                                origin, plannedSnapshot,
                                wantedSnapshot)) {
                            error = I18n.t("Fichier envoyé, mais ")
                                    + plannedLoadError;
                        } else if ((error = PrintOptions.applyBeforePrint(
                                origin, printOptions)) != null) {
                            error = I18n.t("Fichier envoyé, mais ") + error;
                        } else {
                            // Lumière de chambre (v9.7, réglage activé
                            // par défaut) : découverte + allumage juste
                            // avant le lancement, échec sans conséquence.
                            PrintLight.turnOnBeforePrint(getContext(), origin);
                            int code = httpPostEmpty(origin
                                    + "/printer/print/start?filename="
                                    + Uri.encode(file.getName(), "/"));
                            started = code >= 200 && code < 300;
                            if (!started) {
                                error = I18n.t("Fichier envoyé, lancement refusé ")
                                        + "(HTTP " + code + ").";
                            }
                        }
                    }
                } catch (Exception e) {
                    error = I18n.t("Imprimante injoignable : ")
                            + MoonrakerUpload.stripAddresses(
                                    String.valueOf(e.getMessage()));
                    lastUploadDiagnostic = MoonrakerUpload.diagnostic(
                            file.getName(), file.length(), 0, "",
                            String.valueOf(e.getMessage()));
                }
                final boolean okStarted = started;
                final boolean okUploaded = uploaded;
                final String resultError = error;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (uploadProgressBar != null) {
                            uploadProgressBar.setVisibility(View.GONE);
                        }
                        if (uploadProgressText != null) {
                            uploadProgressText.setText("");
                        }
                        if (okUploaded) {
                            PlannedSpoolStore.save(getContext(), serverUrl,
                                    file.getName(), plannedSnapshot,
                                    wantedSnapshot);
                        }
                        if (okStarted) {
                            setStatus(I18n.t("Impression lancée : ") + file.getName()
                                    + I18n.t(". Surveille la première couche."));
                            Toast.makeText(getContext(),
                                    I18n.t("Impression lancée : ") + file.getName(),
                                    Toast.LENGTH_LONG).show();
                            if (listener != null) {
                                listener.onPrintStarted(file.getName());
                            }
                        } else if (resultError != null) {
                            setStatus(resultError);
                            Toast.makeText(getContext(), resultError,
                                    Toast.LENGTH_LONG).show();
                            renderDetail();
                        } else if (okUploaded) {
                            PlannedSpoolStore.save(getContext(), serverUrl,
                                    file.getName(), plannedSnapshot,
                                    wantedSnapshot);
                            String plannedSummary = ColorAssignmentLogic
                                    .plannedToLoadSummary(plannedSnapshot,
                                            aceState());
                            setStatus(I18n.t("G-code envoyé en attente : ")
                                    + file.getName() + I18n.t(". Tu le retrouveras ")
                                    + I18n.t("dans Fichiers, ou prépare-le dans ")
                                    + I18n.t("MultiACE si plus de 4 filaments.")
                                    + (plannedSummary.isEmpty() ? ""
                                            : I18n.t("\nAffectations conservées, ")
                                                    + I18n.t("chargement automatique ")
                                                    + I18n.t("au lancement :\n")
                                                    + plannedSummary));
                            if (selectedGcode != null
                                    && selectedGcode.filamentCount > 4
                                    && listener != null) {
                                listener.onOpenWebMultiAce();
                            }
                        }
                    }
                });
            }
        });
    }

    private String plannedLoadError = "";

    /**
     * Chargement automatique des bobines planifiées avant le
     * départ (thread réseau) : séquentiel, déchargement de
     * l'occupante si besoin, confirmations état ACE. Faux =
     * ne pas lancer, plannedLoadError dit pourquoi.
     */
    private boolean loadPlannedBeforeStart(
            String origin,
            ColorAssignmentLogic.PlannedSpool[] planned,
            int[] wantedHeads) {
        plannedLoadError = "";
        PlannedSpoolLoader.Result result =
                PlannedSpoolLoader.prepareBeforeStart(
                origin, planned, wantedHeads, gcodeUsedSlots,
                declaredColors, declaredMaterials,
                new PlannedSpoolLoader.Progress() {
                    @Override public void onProgress(
                            final String message) {
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                setStatus(message);
                            }
                        });
                    }
                });
        if (!result.ok) {
            plannedLoadError = result.error;
        }
        return result.ok;
    }

    private Boolean fetchPrinterBusy(String origin) {
        try {
            String json = httpGetText(
                    origin + "/printer/objects/query?print_stats");
            PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
            if (status.state == null || status.state.isEmpty()) {
                return null;
            }
            return status.isActiveJob();
        } catch (Exception e) {
            return null;
        }
    }

    private String httpGetText(String url) throws Exception {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(6000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > 1024 * 1024) {
                    break;
                }
            }
            in.close();
            return out.toString("UTF-8");
        } finally {
            connection.disconnect();
        }
    }

    private int httpPostEmpty(String url) throws Exception {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(10000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(0);
        OutputStream out = connection.getOutputStream();
        out.close();
        int code = connection.getResponseCode();
        connection.disconnect();
        return code;
    }

    // ------------------------------------------------------------ Divers

    private void setStatus(String text) {
        statusText.setText(text == null ? "" : text);
        statusText.setTextColor(text != null && !text.isEmpty()
                ? COLOR_WARNING : COLOR_MUTED);
    }

    /** Aperçu seulement sur demande, échantillonné, OOM rattrapé. */
    private void loadPreviewLazy() {
        if (selected == null || previewLoading) return;
        previewRequested = true;
        previewLoading = true;
        final File file = selected;
        renderDetail();
        network.execute(new Runnable() {
            @Override public void run() {
                GcodePreviewLogic.Preview parsed = null;
                Bitmap thumb = null;
                try {
                    parsed = GcodePreviewLogic.parse(
                            new FileInputStream(file),
                            GcodePreviewLogic.MAX_SEGMENTS);
                    int namedPlate = GcodeThumbnailLogic
                            .plateIndexFromGcodeName(file.getName());
                    thumb = GcodeThumbnailRenderer.ensureThumbnail(
                            file, null, parsed, namedPlate,
                            namedPlate >= 0);
                } catch (Throwable ignored) {
                    parsed = null;
                }
                final GcodePreviewLogic.Preview result = parsed;
                final Bitmap resultThumb = thumb;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        previewLoading = false;
                        if (selected == null || !file.getAbsolutePath()
                                .equals(selected.getAbsolutePath())) return;
                        if (result != null && result.ok) {
                            selectedPreview = result;
                            if (resultThumb != null) {
                                selectedThumbnail = resultThumb;
                            }
                            setStatus("");
                        } else {
                            previewRequested = false;
                            setStatus(I18n.t("Aperçu trop lourd, "
                                    + "le fichier reste prêt à envoyer."));
                        }
                        renderDetail();
                    }
                });
            }
        });
    }

    private static String readTail(File file, int maxBytes)
            throws Exception {
        java.io.RandomAccessFile raf =
                new java.io.RandomAccessFile(file, "r");
        long start = Math.max(0, raf.length() - maxBytes);
        raf.seek(start);
        byte[] buffer = new byte[(int) Math.min(maxBytes,
                raf.length() - start)];
        raf.readFully(buffer);
        raf.close();
        return new String(buffer, "UTF-8");
    }

    private static String readHead(File file, int maxBytes) throws Exception {
        InputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while (out.size() < maxBytes
                && (read = in.read(buffer, 0,
                        Math.min(buffer.length, maxBytes - out.size()))) != -1) {
            out.write(buffer, 0, read);
        }
        in.close();
        return out.toString("UTF-8");
    }


    private static void writeUtf8(OutputStream out, String text)
            throws Exception {
        out.write(text.getBytes("UTF-8"));
    }

    private static int parseColor(String hex) {
        // RRGGBBAA (Bambu/MakerWorld) : alpha en dernier.
        // L'ancien substring(2) lisait A42C24FF comme 2C24FF,
        // d'où des pastilles bleues pour un rouge (2026-12-19).
        int rgb = ProjectImageLogic.parseRgb(hex);
        return rgb < 0 ? Color.GRAY : 0xFF000000 | rgb;
    }

    private static String formatDate(long millis) {
        return new SimpleDateFormat("dd/MM/yyyy HH:mm", I18n.locale())
                .format(new Date(millis));
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), COLOR_BORDER);
        card.setBackground(bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(14));
        return card;
    }

    private void addCard(View card) {
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(10);
        content.addView(card, params);
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private TextView muted(String text) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextColor(COLOR_MUTED);
        view.setTextSize(13);
        return view;
    }

    private TextView paddedMuted(String text) {
        TextView view = muted(text);
        view.setPadding(0, dp(8), 0, 0);
        return view;
    }

    private Button primaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.BLACK);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_EMERALD);
        bg.setCornerRadius(dp(10));
        button.setBackground(bg);
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        return button;
    }

    private Button secondaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 38, 31));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), COLOR_BORDER);
        button.setBackground(bg);
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        return button;
    }

    private Button smallButton(String text) {
        Button button = secondaryButton(text);
        button.setTextSize(12);
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        return button;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams topMargin(
            LinearLayout.LayoutParams params, int marginDp) {
        params.topMargin = dp(marginDp);
        return params;
    }

    private int dp(int value) {
        return Math.round(value
                * getResources().getDisplayMetrics().density);
    }

    // Référence pour éviter un import inutilisé selon les variantes.
    @SuppressWarnings("unused")
    private static final List<String> KNOWN_TYPES =
            Arrays.asList("model/3mf", "text/x-gcode");
}
