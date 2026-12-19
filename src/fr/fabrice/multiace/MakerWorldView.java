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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Écran « MakerWorld → U1 » (v8.0, menu Plus), en 3 étapes :
 * 1 Récupérer (page MakerWorld officielle, import, partage),
 * 2 Convertir (profil auteur gardé, machine U1, mapping couleurs),
 * 3 Trancher et imprimer (slicer U1 compagnon, retour G-code,
 * envoi Moonraker confirmé).
 *
 * Aucune API MakerWorld non officielle, aucun mot de passe Bambu
 * saisi ni stocké par l'application : la connexion se fait sur la
 * page officielle, dans la WebView, par l'utilisateur lui-même.
 */
final class MakerWorldView extends ScrollView {

    interface Listener {
        void onOpenMakerWorld(String url);
        void onImportFile(boolean gcode);
        void onOpenWebMultiAce();
        void onPrintStarted(String filename);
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
    private static final int COLOR_ORANGE = Color.rgb(255, 138, 61);
    private static final int COLOR_GREEN = Color.rgb(46, 204, 113);
    private static final int COLOR_RED = Color.rgb(255, 107, 107);

    private final LinearLayout content;
    private final EditText linkInput;
    private final LinearLayout libraryBox;
    private final TextView statusText;
    private final LinearLayout detailBox;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();

    private Listener listener;
    private String serverUrl;
    private String aceStateJson;
    private File selected;
    private ThreeMfConverter.Summary selectedSummary;
    private MakerWorldLogic.GcodeSummary selectedGcode;
    private int[] filamentToHead;
    private boolean busy;
    private SlicerLogic.Overrides sliceOverrides;
    private ProgressBar sliceProgressBar;
    private TextView sliceProgressText;
    private Button sliceHereButton;
    private Button sliceCancelButton;
    private String lastSliceDiagnostic = "";
    private GcodePreviewLogic.Preview selectedPreview;
    private Bitmap selectedThumbnail;
    private String lastUploadDiagnostic = "";
    private ProgressBar uploadProgressBar;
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
                    previewPlayButton.setText("▶ Lire les couches");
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
        TextView intro = muted("Récupère un modèle MakerWorld avec le profil "
                + "de l’auteur, convertis-le pour ta U1, tranche-le sur le "
                + "téléphone et imprime depuis l’application.");
        intro.setPadding(0, dp(4), 0, dp(6));
        content.addView(intro);

        // ---- Étape 1 : Récupérer
        LinearLayout step1 = card();
        step1.addView(sectionTitle("1 · Récupérer le modèle"));
        step1.addView(muted("Colle le lien du modèle MakerWorld, puis "
                + "« Ouvrir MakerWorld » : tu te connectes toi-même sur la "
                + "page officielle (l’application ne voit ni ne garde ton "
                + "mot de passe), tu choisis le profil de l’auteur et tu "
                + "touches Télécharger. Le fichier .3mf arrivera tout seul "
                + "dans la bibliothèque ci-dessous. Un compte MakerWorld est "
                + "demandé par le site pour télécharger un profil."));
        linkInput = new EditText(context);
        linkInput.setHint("https://makerworld.com/fr/models/…");
        linkInput.setTextColor(COLOR_TEXT);
        linkInput.setHintTextColor(COLOR_MUTED);
        linkInput.setSingleLine(true);
        LinearLayout.LayoutParams linkParams = matchWrap();
        linkParams.topMargin = dp(10);
        step1.addView(linkInput, linkParams);
        Button openButton = primaryButton("Ouvrir MakerWorld");
        openButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { openMakerWorld(); }
        });
        step1.addView(openButton, topMargin(matchWrap(), 10));
        Button importButton = secondaryButton(
                "Importer un fichier .3mf ou .stl du téléphone");
        importButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onImportFile(false);
                }
            }
        });
        step1.addView(importButton, topMargin(matchWrap(), 8));
        step1.addView(paddedMuted("Tu peux aussi partager un .3mf depuis "
                + "Bambu Handy ou ton navigateur vers U1 Home."));
        addCard(step1);

        // ---- Bibliothèque
        LinearLayout library = card();
        library.addView(sectionTitle("Bibliothèque de l’application"));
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
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setServerUrl(String serverUrl) {
        this.serverUrl = serverUrl;
    }

    /** État MultiACE déjà lu par l’Accueil, pour proposer les bobines. */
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
        refreshLibrary(null);
    }

    /** Après import/partage/téléchargement : sélectionner le fichier. */
    void onFileArrived(File file) {
        refreshLibrary(file);
        setStatus("Fichier reçu : " + file.getName()
                + ". Vérifie le résumé, puis convertis.");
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
                        "Ce lien n’est pas un lien MakerWorld. Colle un lien "
                                + "makerworld.com, ou laisse le champ vide "
                                + "pour ouvrir la page d’accueil.",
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
            libraryBox.addView(paddedMuted("Aucun modèle pour l’instant. "
                    + "Récupère un .3mf MakerWorld ou importe un fichier."));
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
            name.setTextColor(isSelected ? COLOR_ORANGE : COLOR_TEXT);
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
            Button delete = smallButton("Supprimer");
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
            selected = null;
            selectedSummary = null;
            selectedGcode = null;
            renderDetail();
        }
    }

    private void confirmDelete(final File file) {
        new AlertDialog.Builder(getContext())
                .setTitle("Supprimer ce fichier ?")
                .setMessage(file.getName() + "\n\nSeule la copie dans "
                        + "l’application part. Rien n’est touché sur "
                        + "l’imprimante ni sur MakerWorld.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Supprimer",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                if (file.delete()) {
                                    if (selected != null && file.getAbsolutePath()
                                            .equals(selected.getAbsolutePath())) {
                                        selected = null;
                                        selectedSummary = null;
                                        selectedGcode = null;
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
            return;
        }
        selected = file;
        selectedSummary = null;
        selectedGcode = null;
        selectedPreview = null;
        selectedThumbnail = null;
        previewPlaying = false;
        filamentToHead = null;
        gcodeWantedHeads = null;
        gcodeUsedSlots = null;
        previewLayerIndex = -1;
        sliceOverrides = null;
        refreshLibrary(null);
        renderDetail();
        setStatus("Lecture de " + file.getName() + "…");
        busy = true;
        network.execute(new Runnable() {
            @Override public void run() {
                final String name = file.getName().toLowerCase(Locale.ROOT);
                ThreeMfConverter.Summary summary = null;
                MakerWorldLogic.GcodeSummary gcode = null;
                GcodePreviewLogic.Preview preview = null;
                Bitmap thumbnail = null;
                String error = null;
                try {
                    if (name.endsWith(".gcode")) {
                        if (file.length() > MAX_GCODE_BYTES) {
                            error = "G-code trop gros pour être lu ici ("
                                    + MakerWorldLogic.formatSize(file.length())
                                    + ").";
                        } else {
                            gcode = MakerWorldLogic.analyzeGcode(
                                    readHead(file, 512 * 1024));
                            // Aperçu du fichier tranché (v9.2),
                            // en arrière-plan, mémoire bornée.
                            try {
                                preview = GcodePreviewLogic.parse(
                                        new FileInputStream(file));
                            } catch (Exception ignored) {
                                preview = null;
                            }
                            // Miniature image (v9.3) : ajoutée au
                            // G-code s'il n'en a pas encore (ex.
                            // fichier tranché avant la 9.3), pour
                            // l'écran U1 et l'onglet Fichiers.
                            thumbnail = GcodeThumbnailRenderer
                                    .ensureThumbnail(file, null,
                                            preview);
                        }
                    } else if (name.endsWith(".stl")) {
                        summary = stlSummary();
                    } else if (file.length() > MAX_MODEL_BYTES) {
                        error = "Modèle trop gros pour être converti sur le "
                                + "téléphone ("
                                + MakerWorldLogic.formatSize(file.length())
                                + ").";
                    } else {
                        summary = ThreeMfConverter.analyze(readAll(file));
                    }
                } catch (Exception e) {
                    error = "Lecture impossible : " + e.getMessage();
                }
                final ThreeMfConverter.Summary resultSummary = summary;
                final MakerWorldLogic.GcodeSummary resultGcode = gcode;
                final GcodePreviewLogic.Preview resultPreview = preview;
                final Bitmap resultThumbnail = thumbnail;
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
                        if (resultSummary != null && resultSummary.ok) {
                            filamentToHead = defaultMapping(resultSummary);
                        }
                        if (resultGcode != null) {
                            initGcodeAssignment(resultGcode,
                                    resultPreview);
                        }
                        setStatus(resultError == null ? "" : resultError);
                        renderDetail();
                    }
                });
            }
        });
    }

    /** Mapping par défaut : tête i pour la couleur i, fusion au plus proche au-delà de 4. */
    private int[] defaultMapping(ThreeMfConverter.Summary summary) {
        int count = summary.filaments.size();
        int[] mapping = new int[count];
        for (int i = 0; i < count; i++) {
            if (i < 4) {
                mapping[i] = i;
            } else {
                List<String> colors = new ArrayList<>();
                List<String> materials = new ArrayList<>();
                for (int j = 0; j < 4; j++) {
                    colors.add(summary.filaments.get(j).color);
                    materials.add(summary.filaments.get(j).type);
                }
                int nearest = MakerWorldLogic.nearestSpoolIndex(
                        summary.filaments.get(i).color,
                        summary.filaments.get(i).type, colors, materials);
                mapping[i] = nearest >= 0 ? nearest : 0;
            }
        }
        return mapping;
    }

    // ----------------------------------------------------- Étapes 2 et 3

    private void renderDetail() {
        detailBox.removeAllViews();
        if (selected == null) {
            return;
        }
        String name = selected.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".gcode")) {
            renderGcodeDetail();
        } else {
            renderModelDetail();
        }
    }

    private void renderModelDetail() {
        LinearLayout step2 = card();
        step2.addView(sectionTitle("2 · Convertir pour la U1"));
        TextView fileName = new TextView(getContext());
        fileName.setText(selected.getName());
        fileName.setTextColor(COLOR_TEXT);
        fileName.setTextSize(15);
        fileName.setTypeface(Typeface.DEFAULT_BOLD);
        fileName.setPadding(0, dp(4), 0, 0);
        step2.addView(fileName);
        if (selectedSummary == null) {
            step2.addView(paddedMuted("Lecture du fichier…"));
            detailBox.addView(step2);
            return;
        }
        if (!selectedSummary.ok) {
            TextView error = paddedMuted("Ce fichier ne peut pas être "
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

        // Mapping couleurs -> têtes, bobine ACE réelle par tête.
        if (!selectedSummary.filaments.isEmpty()) {
            step2.addView(modelAssignmentBlock(false));
        }

        final boolean alreadyConverted = selected.getName()
                .toLowerCase(Locale.ROOT).endsWith("-u1.3mf");
        Button convert = primaryButton(alreadyConverted
                ? "Reconvertir pour la U1" : "Convertir pour la U1");
        convert.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { convertSelected(); }
        });
        step2.addView(convert, topMargin(matchWrap(), 12));
        detailBox.addView(step2);

        LinearLayout step3 = card();
        step3.addView(sectionTitle("3 · Trancher et imprimer"));
        final boolean isStl = selected.getName().toLowerCase(Locale.ROOT)
                .endsWith(".stl");
        step3.addView(muted(alreadyConverted || isStl
                ? "Tranche directement ici, dans U1 Home, avec le "
                        + "moteur Snapmaker Orca embarqué. Les réglages "
                        + "ci-dessous partent du profil de l’auteur : "
                        + "touche pour changer."
                : "Convertis d’abord le fichier (étape 2), puis tranche "
                        + "le fichier « -U1.3mf » ici même."));
        if (!selectedSummary.filaments.isEmpty()) {
            step3.addView(modelAssignmentBlock(true));
        }
        if (sliceOverrides == null) {
            sliceOverrides = SlicerLogic.defaultsFromSummary(
                    selectedSummary);
        }
        step3.addView(sliceSettingsRow());
        sliceHereButton = primaryButton("Trancher ici");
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
        sliceCancelButton = secondaryButton("Annuler le tranchage");
        sliceCancelButton.setVisibility(SlicerEngine.isSlicing()
                ? View.VISIBLE : View.GONE);
        sliceCancelButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                SlicerEngine.cancel();
                setStatus("Annulation du tranchage…");
            }
        });
        step3.addView(sliceCancelButton, topMargin(matchWrap(), 8));
        if (!SlicerEngine.isAvailable()) {
            TextView warn = paddedMuted("Le moteur embarqué ne démarre "
                    + "pas sur ce téléphone (arm64 requis). Utilise le "
                    + "slicer externe ci-dessous.");
            warn.setTextColor(COLOR_ORANGE);
            step3.addView(warn);
        }
        Button external = secondaryButton(
                "Trancher avec le slicer externe (repli)");
        external.setEnabled(alreadyConverted || isStl);
        external.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { sendToSlicer(); }
        });
        step3.addView(external, topMargin(matchWrap(), 8));
        Button importGcode = secondaryButton(
                "Importer le G-code tranché (.gcode)");
        importGcode.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onImportFile(true);
                }
            }
        });
        step3.addView(importGcode, topMargin(matchWrap(), 8));
        if (!lastSliceDiagnostic.isEmpty()) {
            Button diagnostic = secondaryButton(
                    "Copier le diagnostic du dernier tranchage");
            diagnostic.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    ClipboardManager clipboard = (ClipboardManager)
                            getContext().getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                                "Diagnostic slicer", lastSliceDiagnostic));
                        Toast.makeText(getContext(),
                                "Diagnostic copié : colle-le dans ton "
                                        + "message si ça bloque.",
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
        return box;
    }

    private String layerLabel() {
        return sliceOverrides.layerHeight > 0
                ? "Couche " + String.format(Locale.ROOT, "%.2f",
                        sliceOverrides.layerHeight) + " mm"
                : "Couche : auteur";
    }

    private String infillLabel() {
        return sliceOverrides.infillPercent >= 0
                ? "Remplissage " + sliceOverrides.infillPercent + " %"
                : "Remplissage : auteur";
    }

    private String wallsLabel() {
        return sliceOverrides.wallLoops > 0
                ? "Parois " + sliceOverrides.wallLoops
                : "Parois : auteur";
    }

    private String supportsLabel() {
        return sliceOverrides.supports == 1 ? "Supports : oui"
                : sliceOverrides.supports == 0 ? "Supports : non"
                : "Supports : auteur";
    }

    private ThreeMfConverter.Summary stlSummary() {
        ThreeMfConverter.Summary summary = new ThreeMfConverter.Summary();
        summary.ok = true;
        summary.sourcePrinter = "Fichier STL";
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

    /** Tranchage embarqué, en arrière-plan, avec progression. */
    private void sliceHere() {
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
        final boolean reconvertFirst = converted && summary != null
                && ColorAssignmentLogic.mappingChanged(
                        ColorAssignmentLogic.identityMapping(
                                summary.filaments.size()),
                        filamentToHead);
        final int[] mapping = isStl
                ? ColorAssignmentLogic.identityMapping(1)
                : filamentToHead == null ? null : filamentToHead.clone();
        final SlicerLogic.Overrides overrides = sliceOverrides;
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
        setStatus("Tranchage dans l’application… laisse l’application "
                + "ouverte, ça peut prendre un moment selon le modèle.");
        network.execute(new Runnable() {
            @Override public void run() {
                ThreeMfConverter.Summary sliceSummary = summary;
                int[] sliceMapping = mapping;
                String reconvertError = null;
                if (reconvertFirst) {
                    try {
                        ThreeMfConverter.Result result =
                                ThreeMfConverter.convert(readAll(model),
                                        mapping);
                        if (!result.ok) {
                            reconvertError = "Reconversion avec les "
                                    + "nouvelles têtes impossible : "
                                    + result.error;
                        } else {
                            writeAll(model, result.data);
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
                                        filamentToHead = ColorAssignmentLogic
                                                .identityMapping(synced
                                                        .filaments.size());
                                    }
                                }
                            });
                        }
                    } catch (Exception e) {
                        reconvertError = "Reconversion avec les "
                                + "nouvelles têtes impossible : "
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
                final SlicerEngine.Outcome outcome = SlicerEngine.slice(
                        getContext(), model, sliceSummary, sliceMapping,
                        overrides,
                        new SlicerEngine.Progress() {
                            @Override public void onProgress(
                                    final int percentage,
                                    final String stage) {
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (sliceProgressBar != null) {
                                            sliceProgressBar.setProgress(
                                                    percentage);
                                        }
                                        if (sliceProgressText != null) {
                                            sliceProgressText.setText(
                                                    percentage + " % · "
                                                            + stage);
                                        }
                                    }
                                });
                            }
                        });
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
                                    "Tranché ici : ")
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
                                        .append(" couches");
                            }
                            message.append(". Vérifie, puis envoie à "
                                    + "l’imprimante ci-dessous.");
                            setStatus(message.toString());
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
    }

    /** Bobine réelle de chaque tête, d'après l'état MultiACE lu. */
    private ColorAssignmentLogic.HeadSpool[] headSpools() {
        AceStateParser.State state = aceStateJson == null
                ? null : AceStateParser.parse(aceStateJson);
        return ColorAssignmentLogic.resolveHeads(state);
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
    private View modelAssignmentBlock(boolean step3) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = sectionTitle("Couleurs avant impression");
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        final boolean isStl = selected.getName().toLowerCase(Locale.ROOT)
                .endsWith(".stl");
        final boolean converted = selected.getName()
                .toLowerCase(Locale.ROOT).endsWith("-u1.3mf");
        box.addView(muted(isStl
                ? "Fichier STL : une seule couleur, imprimée sur T1. "
                        + "Vérifie la bobine présente sur T1."
                : step3 && converted
                ? "Dernière vérification avant de trancher : touche "
                        + "une tête pour changer l'affectation. Le choix "
                        + "part réellement dans le tranchage."
                : step3
                ? "Touche une tête pour changer l'affectation, puis "
                        + "convertis (étape 2) : c'est là qu'elle est "
                        + "appliquée, avant le tranchage."
                : "Touche une tête pour la changer (T1 à T4). "
                        + "L'affectation est appliquée à la conversion, "
                        + "puis au tranchage."));
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        List<AceStateParser.Slot> spools = occupiedSpools();
        for (int i = 0; i < selectedSummary.filaments.size(); i++) {
            final int index = i;
            ThreeMfConverter.Filament filament =
                    selectedSummary.filaments.get(i);
            StringBuilder label = new StringBuilder("Couleur ")
                    .append(index + 1);
            if (!filament.color.isEmpty()) {
                label.append(" · ").append(filament.color);
            }
            if (!filament.type.isEmpty()) {
                label.append(" · ").append(filament.type);
            }
            if (!filament.nozzleTemp.isEmpty()) {
                label.append(" · ").append(filament.nozzleTemp)
                        .append(" °C");
            }
            int head = filamentToHead != null
                    && index < filamentToHead.length
                    ? filamentToHead[index] : Math.min(index, 3);
            String proposed = ColorAssignmentLogic.warningFor(
                    filament.type, heads[head])
                    == ColorAssignmentLogic.Warning.OK
                    ? "" : proposedSpool(filament, spools);
            box.addView(assignmentRow(label.toString(), filament.color,
                    filament.type, head, heads[head], !isStl, proposed,
                    new HeadChangeListener() {
                        @Override public void onHead(int newHead) {
                            filamentToHead[index] = newHead;
                            renderDetailKeepingScroll();
                        }
                    }));
        }
        if (selectedSummary.filaments.size() > 4) {
            TextView warn = paddedMuted("Plus de 4 couleurs : le "
                    + "tranchage sur le téléphone est limité à 4 têtes. "
                    + "La conversion fusionnera les couleurs en trop "
                    + "vers la tête choisie ci-dessus. MultiACE pourra "
                    + "gérer plus de bobines plus tard, mais pas encore "
                    + "au tranchage sur téléphone.");
            warn.setTextColor(COLOR_ORANGE);
            box.addView(warn);
        } else if (ColorAssignmentLogic
                .duplicateHeadAmongFirstFour(filamentToHead)) {
            TextView warn = paddedMuted("⚠ Deux couleurs partent sur "
                    + "la même tête : une seule bobine les imprimera "
                    + "toutes les deux.");
            warn.setTextColor(COLOR_ORANGE);
            box.addView(warn);
        }
        if (converted && ColorAssignmentLogic.mappingChanged(
                ColorAssignmentLogic.identityMapping(
                        selectedSummary.filaments.size()),
                filamentToHead)) {
            TextView note = paddedMuted("Têtes modifiées après "
                    + "conversion : « Trancher ici » reconvertira "
                    + "d'abord le modèle avec ces têtes, puis "
                    + "tranchera. Pour le slicer externe, reconvertis "
                    + "d'abord (étape 2).");
            note.setTextColor(COLOR_ORANGE);
            box.addView(note);
        }
        return box;
    }

    /** Filaments du G-code tranché : têtes figées = identité. */
    private void initGcodeAssignment(MakerWorldLogic.GcodeSummary gcode,
                                     GcodePreviewLogic.Preview preview) {
        int count = gcode == null ? 0 : gcode.filamentCount;
        if (preview != null) {
            count = Math.max(count, preview.filamentColors.size());
            count = Math.max(count, preview.filamentTypes.size());
            for (int i = 0; i < Math.min(4, preview.toolsUsed.length);
                    i++) {
                if (preview.toolsUsed[i]) {
                    count = Math.max(count, i + 1);
                }
            }
        }
        count = Math.min(ColorAssignmentLogic.HEAD_COUNT, count);
        gcodeWantedHeads = ColorAssignmentLogic.identityMapping(count);
        gcodeUsedSlots = new boolean[count];
        for (int i = 0; i < count; i++) {
            gcodeUsedSlots[i] = preview == null
                    || i >= preview.toolsUsed.length
                    || preview.toolsUsed[i]
                    || !anyToolUsed(preview);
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
        return gcodeWantedHeads != null && ColorAssignmentLogic
                .mappingChanged(ColorAssignmentLogic.identityMapping(
                        gcodeWantedHeads.length), gcodeWantedHeads);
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
        TextView title = sectionTitle("Couleurs avant impression");
        title.setPadding(0, dp(12), 0, dp(2));
        box.addView(title);
        if (gcodeWantedHeads == null || gcodeWantedHeads.length == 0) {
            box.addView(muted("Filaments du G-code non lisibles : "
                    + "vérifie les bobines sur les têtes avant "
                    + "d'imprimer."));
            return box;
        }
        box.addView(muted("Chaque filament du projet tranché et la "
                + "tête qui l'imprimera, avec la bobine ACE réelle "
                + "sur cette tête. Touche une tête pour changer "
                + "l'affectation."));
        ColorAssignmentLogic.HeadSpool[] heads = headSpools();
        for (int i = 0; i < gcodeWantedHeads.length; i++) {
            if (gcodeUsedSlots != null && i < gcodeUsedSlots.length
                    && !gcodeUsedSlots[i]) {
                continue;
            }
            final int slot = i;
            String color = selectedPreview != null
                    && slot < selectedPreview.filamentColors.size()
                    ? selectedPreview.filamentColors.get(slot) : "";
            String type = selectedPreview != null
                    && slot < selectedPreview.filamentTypes.size()
                    ? selectedPreview.filamentTypes.get(slot) : "";
            StringBuilder label = new StringBuilder("Filament ")
                    .append(slot + 1).append(" du G-code");
            if (!color.isEmpty()) {
                label.append(" · ").append(color);
            }
            if (!type.isEmpty()) {
                label.append(" · ").append(type);
            }
            label.append(" · tranché pour T").append(slot + 1);
            int head = gcodeWantedHeads[slot];
            box.addView(assignmentRow(label.toString(), color, type,
                    head, heads[head], true, "",
                    new HeadChangeListener() {
                        @Override public void onHead(int newHead) {
                            gcodeWantedHeads[slot] = newHead;
                            renderDetailKeepingScroll();
                        }
                    }));
        }
        if (gcodeAssignmentChanged()) {
            TextView banner = paddedMuted("⚠ Affectation modifiée "
                    + "après tranchage : le G-code contient les "
                    + "températures et macros de chaque tête, on ne "
                    + "peut pas le réécrire sans risque. Re-tranche le "
                    + "modèle avec ces têtes (étape 2/3 du modèle), "
                    + "ou reviens aux têtes du G-code ci-dessous. "
                    + "Envoi bloqué en attendant.");
            banner.setTextColor(COLOR_RED);
            box.addView(banner);
            Button reset = secondaryButton(
                    "Revenir aux têtes du G-code");
            reset.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    gcodeWantedHeads = ColorAssignmentLogic
                            .identityMapping(gcodeWantedHeads.length);
                    renderDetailKeepingScroll();
                }
            });
            box.addView(reset, topMargin(matchWrap(), 8));
        }
        return box;
    }

    /** Une ligne : pastille modèle → tête (dessin) → bobine réelle. */
    private View assignmentRow(String label, String modelColor,
                               String modelType, final int head,
                               ColorAssignmentLogic.HeadSpool spool,
                               boolean headEditable, String proposed,
                               final HeadChangeListener listener) {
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
        chip.setContentDescription("Couleur du modèle " + modelColor);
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
        String warning = ColorAssignmentLogic.warningText(modelType, spool);
        if (!warning.isEmpty()) {
            TextView warnText = muted(warning);
            warnText.setTextSize(12);
            warnText.setTextColor(ColorAssignmentLogic.warningFor(
                    modelType, spool)
                    == ColorAssignmentLogic.Warning.UNKNOWN
                    ? COLOR_MUTED : COLOR_ORANGE);
            texts.addView(warnText);
        }
        if (proposed != null && !proposed.isEmpty()) {
            TextView proposedText = muted(proposed
                    + " — charge-la sur T" + (head + 1)
                    + " ou choisis sa tête.");
            proposedText.setTextSize(12);
            texts.addView(proposedText);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));

        row.addView(headDrawing(spool));
        final Button headButton = smallButton("T" + (head + 1));
        headButton.setContentDescription("Tête T" + (head + 1)
                + (headEditable ? ", toucher pour changer" : ""));
        headButton.setEnabled(headEditable);
        if (headEditable) {
            headButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    listener.onHead(ColorAssignmentLogic.nextHead(head));
                }
            });
        }
        LinearLayout.LayoutParams buttonParams =
                new LinearLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT);
        buttonParams.leftMargin = dp(6);
        row.addView(headButton, buttonParams);
        return row;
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
        image.setContentDescription("Tête T"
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
        StringBuilder text = new StringBuilder("Bobine proposée : ");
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
        if (busy || selected == null) {
            return;
        }
        busy = true;
        setStatus("Conversion pour la U1…");
        final File source = selected;
        final int[] mapping = filamentToHead == null
                ? null : filamentToHead.clone();
        network.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                File output = null;
                ThreeMfConverter.Result result = null;
                try {
                    result = ThreeMfConverter.convert(readAll(source), mapping);
                    if (!result.ok) {
                        error = result.error;
                    } else {
                        output = new File(libraryDir(getContext()),
                                MakerWorldLogic.convertedName(source.getName()));
                        writeAll(output, result.data);
                    }
                } catch (Exception e) {
                    error = "Conversion impossible : " + e.getMessage();
                }
                final File converted = output;
                final String resultError = error;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (converted != null) {
                            setStatus("Converti : " + converted.getName()
                                    + ". Étape 3 : tranche-le avec le slicer U1.");
                            refreshLibrary(converted);
                        } else {
                            setStatus(resultError == null
                                    ? "Conversion impossible." : resultError);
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
                && ColorAssignmentLogic.mappingChanged(
                        ColorAssignmentLogic.identityMapping(
                                selectedSummary.filaments.size()),
                        filamentToHead)) {
            Toast.makeText(getContext(),
                    "Têtes modifiées après conversion : reconvertis "
                            + "d'abord (étape 2) pour appliquer "
                            + "l'affectation, puis envoie au slicer.",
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
                setStatus("Fichier envoyé au slicer U1. Après le tranchage, "
                        + "partage ou importe le G-code ici pour imprimer.");
                return;
            } catch (Exception e) {
                // Repli partage ci-dessous.
            }
        }
        new AlertDialog.Builder(getContext())
                .setTitle("Slicer U1 du téléphone")
                .setMessage(installed
                        ? "Le slicer U1 n’a pas accepté le fichier directement. "
                                + "Tu peux le partager vers un autre slicer."
                        : "Le tranchage se fait avec « Your One Slicer », le "
                                + "slicer Android pour la U1 (moteur Snapmaker "
                                + "Orca, gratuit, non officiel). Installe-le une "
                                + "fois, puis reviens ici : le bouton enverra le "
                                + "fichier converti directement dedans.")
                .setNegativeButton("Plus tard", null)
                .setNeutralButton("Partager vers un autre slicer",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                shareFile(selected, "model/3mf");
                            }
                        })
                .setPositiveButton(installed ? "Ouvrir la page du slicer"
                                : "Installer le slicer U1",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                try {
                                    getContext().startActivity(new Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(SLICER_INSTALL_URL)));
                                } catch (Exception e) {
                                    Toast.makeText(getContext(),
                                            "Impossible d’ouvrir le navigateur.",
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
                    intent, "Envoyer le modèle au slicer"));
        } catch (Exception e) {
            Toast.makeText(getContext(),
                    "Aucune application pour recevoir ce fichier.",
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ G-code

    private void renderGcodeDetail() {
        LinearLayout step3 = card();
        step3.addView(sectionTitle("3 · Trancher et imprimer"));
        TextView fileName = new TextView(getContext());
        fileName.setText(selected.getName());
        fileName.setTextColor(COLOR_TEXT);
        fileName.setTextSize(15);
        fileName.setTypeface(Typeface.DEFAULT_BOLD);
        fileName.setPadding(0, dp(4), 0, 0);
        step3.addView(fileName);
        if (selectedGcode == null) {
            step3.addView(paddedMuted("Lecture du G-code…"));
        } else if (!selectedGcode.ok) {
            // En-têtes sans estimation lisible : on peut quand même
            // envoyer, simplement sans durée/filament annoncés.
            step3.addView(paddedMuted("Estimations non lisibles dans "
                    + "l’en-tête de ce G-code : vérifie le fichier dans "
                    + "le slicer avant d’imprimer."));
        } else {
            TextView summary = muted(selectedGcode.summaryText());
            summary.setTextSize(13);
            summary.setPadding(0, dp(6), 0, 0);
            step3.addView(summary);
            if (selectedGcode.filamentCount > 4) {
                TextView warn = paddedMuted("Ce G-code utilise plus de "
                        + "4 filaments : envoie-le en attente puis prépare "
                        + "l’assignation des bobines dans la page web "
                        + "MultiACE (preflight) avant de lancer.");
                warn.setTextColor(COLOR_ORANGE);
                step3.addView(warn);
            }
        }
        // Miniature image du G-code (v9.3), celle que verront
        // l'écran U1 et l'onglet Fichiers.
        if (selectedThumbnail != null) {
            ImageView thumb = new ImageView(getContext());
            thumb.setImageBitmap(selectedThumbnail);
            thumb.setContentDescription(
                    "Miniature image de " + selected.getName());
            LinearLayout.LayoutParams thumbParams =
                    new LinearLayout.LayoutParams(dp(200), dp(200));
            thumbParams.gravity = Gravity.CENTER_HORIZONTAL;
            thumbParams.topMargin = dp(10);
            step3.addView(thumb, thumbParams);
        }
        // Aperçu 3D du fichier tranché (v9.4) : glisser pour
        // tourner, pincement zoom, boutons Vue 3D/Dessus/Face,
        // curseur de couches + lecture combinables.
        TextView previewTitle = new TextView(getContext());
        previewTitle.setText("Aperçu 3D du fichier tranché");
        previewTitle.setTextColor(COLOR_TEXT);
        previewTitle.setTextSize(15);
        previewTitle.setTypeface(Typeface.DEFAULT_BOLD);
        previewTitle.setPadding(0, dp(12), 0, dp(6));
        step3.addView(previewTitle);
        final GcodePreviewView previewView =
                new GcodePreviewView(getContext());
        previewView.setPreview(selectedPreview);
        step3.addView(previewView, matchWrap());
        LinearLayout viewRow = new LinearLayout(getContext());
        viewRow.setOrientation(LinearLayout.HORIZONTAL);
        Button view3d = secondaryButton("Vue 3D");
        view3d.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                previewView.view3d();
            }
        });
        Button viewTop = secondaryButton("Dessus");
        viewTop.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                previewView.viewTop();
            }
        });
        Button viewFront = secondaryButton("Face");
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
        TextView previewHint = muted("Glisse sur l’aperçu pour "
                + "tourner autour de la pièce, pince pour zoomer, "
                + "double-tap pour recentrer.");
        previewHint.setPadding(0, dp(4), 0, 0);
        step3.addView(previewHint);
        final TextView layerLabel = muted(selectedPreview == null
                ? "Aperçu en préparation…"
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
                                    + "\nCouche " + (value + 1) + "/"
                                    + layers + " · Z "
                                    + String.format(Locale.FRANCE, "%.2f",
                                            previewRef.layers.get(value).z)
                                    + " mm");
                        }
                        @Override public void onStartTrackingTouch(
                                SeekBar bar) { }
                        @Override public void onStopTrackingTouch(
                                SeekBar bar) { }
                    });
            step3.addView(previewSeek, topMargin(matchWrap(), 4));
            previewPlayButton = secondaryButton("▶ Lire les couches");
            previewPlayButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    if (previewPlaying) {
                        previewPlaying = false;
                        previewPlayButton.setText("▶ Lire les couches");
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
        step3.addView(gcodeAssignmentBlock());
        uploadProgressBar = new ProgressBar(getContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        uploadProgressBar.setMax(100);
        uploadProgressBar.setProgress(0);
        uploadProgressBar.setVisibility(View.GONE);
        step3.addView(uploadProgressBar, topMargin(matchWrap(), 10));
        uploadProgressText = muted("");
        step3.addView(uploadProgressText);
        Button print = primaryButton(gcodeAssignmentChanged()
                ? "Re-trancher pour appliquer les têtes"
                : "Envoyer à l’imprimante et imprimer");
        print.setEnabled(!gcodeAssignmentChanged());
        print.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { confirmPrint(); }
        });
        step3.addView(print, topMargin(matchWrap(), 12));
        Button uploadOnly = secondaryButton(
                "Envoyer en attente, sans lancer");
        uploadOnly.setEnabled(!gcodeAssignmentChanged());
        uploadOnly.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { uploadGcode(false); }
        });
        step3.addView(uploadOnly, topMargin(matchWrap(), 8));
        Button shareGcode = secondaryButton("Partager / enregistrer le G-code");
        shareGcode.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                shareFile(selected, "text/x-gcode");
            }
        });
        step3.addView(shareGcode, topMargin(matchWrap(), 8));
        if (!lastUploadDiagnostic.isEmpty()) {
            Button diagnostic = secondaryButton(
                    "Copier le diagnostic du dernier envoi");
            diagnostic.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    ClipboardManager clipboard = (ClipboardManager)
                            getContext().getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                                "Diagnostic envoi", lastUploadDiagnostic));
                        Toast.makeText(getContext(),
                                "Diagnostic copié : colle-le dans ton "
                                        + "message si ça bloque.",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            step3.addView(diagnostic, topMargin(matchWrap(), 8));
        }
        step3.addView(paddedMuted("Surveille la première couche de la "
                + "première impression d’un nouveau modèle."));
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
            String color = selectedPreview != null
                    && i < selectedPreview.filamentColors.size()
                    ? selectedPreview.filamentColors.get(i) : "";
            String type = selectedPreview != null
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
            String warning = ColorAssignmentLogic.warningText(
                    type, heads[head]);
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
                    "Affectation modifiée après tranchage : "
                            + "re-tranche le modèle avec ces têtes.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder message = new StringBuilder(selected.getName());
        if (selectedGcode != null && selectedGcode.ok) {
            message.append("\n").append(selectedGcode.summaryText());
        }
        String assignment = gcodeAssignmentSummary();
        if (!assignment.isEmpty()) {
            message.append("\n\nCouleurs avant impression :\n")
                    .append(assignment);
        }
        message.append("\n\nPlateau libre et propre ? L’imprimante "
                + "démarrera immédiatement. Surveille la première couche.");
        new AlertDialog.Builder(getContext())
                .setTitle("Lancer l’impression ?")
                .setMessage(message.toString())
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Plateau libre, imprimer",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                uploadGcode(true);
                            }
                        })
                .show();
    }

    private void uploadGcode(final boolean startAfter) {
        if (busy || selected == null) {
            return;
        }
        if (gcodeAssignmentChanged()) {
            // Jamais d'envoi d'un G-code dont l'affectation voulue
            // diffère de celle tranchée : re-tranchage obligatoire.
            setStatus("Affectation modifiée après tranchage : "
                    + "re-tranche le modèle avec ces têtes, ou reviens "
                    + "aux têtes du G-code.");
            return;
        }
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            Toast.makeText(getContext(),
                    "Aucune imprimante configurée.", Toast.LENGTH_LONG).show();
            return;
        }
        busy = true;
        setStatus(startAfter
                ? "Vérification de l’imprimante, envoi du G-code…"
                : "Envoi du G-code en attente…");
        final File file = selected;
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
                            error = "État de l’imprimante inconnu : lancement "
                                    + "annulé par prudence. Vérifie la "
                                    + "connexion puis réessaie.";
                        } else if ("busy".equals(decision)) {
                            error = "Une impression est déjà en cours ou en "
                                    + "pause : lancement annulé. Tu peux "
                                    + "envoyer le fichier en attente.";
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
                                                                    "Envoi à l’imprimante : "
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
                            error = "Fichier envoyé, mais lancement annulé : "
                                    + ("busy".equals(decision)
                                            ? "impression en cours ou en pause."
                                            : "état de l’imprimante inconnu.");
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
                                error = "Fichier envoyé, lancement refusé "
                                        + "(HTTP " + code + ").";
                            }
                        }
                    }
                } catch (Exception e) {
                    error = "Imprimante injoignable : "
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
                        if (okStarted) {
                            setStatus("Impression lancée : " + file.getName()
                                    + ". Surveille la première couche.");
                            Toast.makeText(getContext(),
                                    "Impression lancée : " + file.getName(),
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
                            setStatus("G-code envoyé en attente : "
                                    + file.getName() + ". Tu le retrouveras "
                                    + "dans Fichiers, ou prépare-le dans "
                                    + "MultiACE si plus de 4 filaments.");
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
                if (out.size() > 256 * 1024) {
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
                ? COLOR_ORANGE : COLOR_MUTED);
    }

    private static byte[] readAll(File file) throws Exception {
        InputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        in.close();
        return out.toByteArray();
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

    private static void writeAll(File file, byte[] data) throws Exception {
        OutputStream out = new FileOutputStream(file);
        out.write(data);
        out.close();
    }

    private static void writeUtf8(OutputStream out, String text)
            throws Exception {
        out.write(text.getBytes("UTF-8"));
    }

    private static int parseColor(String hex) {
        if (hex == null) {
            return Color.GRAY;
        }
        try {
            String value = hex.trim();
            if (value.startsWith("#")) {
                value = value.substring(1);
            }
            if (value.length() == 8) {
                value = value.substring(2);
            }
            return Color.parseColor("#" + value);
        } catch (Exception e) {
            return Color.GRAY;
        }
    }

    private static String formatDate(long millis) {
        return new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE)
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
        bg.setColor(COLOR_ORANGE);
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
        bg.setColor(Color.rgb(31, 41, 55));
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
