package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Onglet Fichiers natif (refait en v5.2) : G-codes de l'imprimante
 * (Moonraker /server/files/list?root=gcodes), tri au choix mémorisé
 * (Récents / Nom / Taille), recherche texte locale, cartes avec
 * grande vignette et badges durée/filament/taille/date, menu par
 * fichier (Imprimer, Détails, Supprimer avec confirmation et
 * garde-fous), métadonnées et vignettes chargées
 * paresseusement pour les cartes visibles seulement, séquentiellement
 * (un seul fil réseau : aucun martelage, important en 5G/Tailscale),
 * avec caches mémoire.
 *
 * Lancement d'impression : confirmation explicite, boutons désactivés
 * si une impression est en cours/en pause (print_stats vérifié au
 * chargement puis à nouveau juste avant l'envoi ; état inconnu =
 * lancement refusé par prudence), POST /printer/print/start.
 *
 * Suppression (v7.11) : autorisée même pendant une impression ou
 * en pause, confirmation irréversible, sauf le fichier en cours
 * d'impression (chemin exact print_stats.filename) ; état
 * revérifié juste avant le DELETE (FilesDeleteLogic).
 *
 * Intégration : constructeur (Context), setServerUrl(String),
 * setListener(Listener), start() quand l'onglet devient visible
 * (charge/actualise), stop() quand il est masqué (coupe le GET en
 * vol, les tâches en file deviennent inertes). refresh() optionnel.
 */
final class FilesView extends LinearLayout {

    interface Listener {
        /** Appelé après un lancement accepté par l'imprimante. */
        void onPrintStarted(String filename);
    }

    private static final int COLOR_BG = Color.rgb(11, 13, 16);        // #0B0D10
    private static final int COLOR_CARD = Color.rgb(23, 27, 33);      // #171B21
    private static final int COLOR_CARD_BORDER = Color.rgb(38, 43, 53);
    private static final int COLOR_THUMB_BG = Color.rgb(35, 40, 51);
    private static final int COLOR_DISABLED = Color.rgb(45, 50, 60);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_WARNING = Color.rgb(255, 138, 61);
    private static final int COLOR_GREEN = Color.rgb(16, 185, 129);

    private static final int MAX_RENDERED = 100;
    private static final String PREF_FILES_SORT = "files_sort";
    private static final int THUMBNAIL_TARGET_PX = 256;
    private static final int MAX_LIST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final int MAX_THUMBNAIL_BYTES = 2 * 1024 * 1024;

    /** Carte affichée et ses vues modifiables (métadonnées, bouton). */
    private static final class Card {
        FilesParser.GcodeFile file;
        View root;
        ImageView thumbnail;
        LinearLayout estimateChips;
        TextView durationChip;
        TextView filamentChip;
        Button printButton;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** Un seul fil : liste, métadonnées, vignettes et envoi séquentiels. */
    private final ExecutorService network =
            Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "multiace-files");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private final TextView subtitleText;
    private final ProgressBar headerProgress;
    private final List<Button> sortButtons = new ArrayList<>();
    private FilesParser.SortMode sortMode = FilesParser.SortMode.RECENT;
    private final TextView bannerText;
    private final PrintOptions.Holder printOptionsHolder;
    private final EditText searchInput;
    private final ScrollView scrollView;
    private final LinearLayout listContainer;
    private final LinearLayout loadingLayout;
    private final LinearLayout errorLayout;
    private final TextView errorText;
    private final TextView emptyText;

    private String printProgressText = "";
    private final String[] declaredColors = {"", "", "", ""};
    private final String[] declaredMaterials = {"", "", "", ""};
    private Listener listener;
    private String serverUrl;
    private boolean running;
    private volatile int generation;
    private volatile HttpURLConnection currentGet;

    private List<FilesParser.GcodeFile> files = new ArrayList<>();
    private final List<Card> cards = new ArrayList<>();
    private boolean hasLoaded;
    private boolean stateKnown;
    private boolean printerBusy;
    /** Dernier état print_stats lu ("" si inconnu) et son fichier. */
    private String printerState = "";
    private String currentPrintFilename = "";
    private boolean startingPrint;
    private boolean deletingFile;

    // Caches et files d'attente : accès fil UI uniquement.
    private final Map<String, FilesParser.Metadata> metadataCache = new HashMap<>();
    private final Set<String> metadataQueued = new HashSet<>();
    private final Set<String> metadataFailed = new HashSet<>();
    private final LruCache<String, Bitmap> thumbnailCache =
            new LruCache<String, Bitmap>(12 * 1024 * 1024) {
                @Override protected int sizeOf(String key, Bitmap bitmap) {
                    return bitmap.getByteCount();
                }
            };

    FilesView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        sortMode = FilesParser.SortMode.fromName(context
                .getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_FILES_SORT, null));
        setBackgroundColor(COLOR_BG);
        setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText(I18n.t("Fichiers"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        headerProgress = new ProgressBar(context);
        headerProgress.setVisibility(GONE);
        LayoutParams progressParams = new LayoutParams(dp(22), dp(22));
        progressParams.rightMargin = dp(10);
        header.addView(headerProgress, progressParams);
        Button refreshButton = new Button(context);
        refreshButton.setText(I18n.t("Actualiser"));
        refreshButton.setTextColor(COLOR_EMERALD);
        refreshButton.setTextSize(14);
        refreshButton.setAllCaps(false);
        refreshButton.setBackground(rounded(COLOR_CARD, 12, true));
        refreshButton.setPadding(dp(14), dp(6), dp(14), dp(6));
        refreshButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) {
                refresh();
            }
        });
        header.addView(refreshButton);
        addView(header);

        subtitleText = new TextView(context);
        subtitleText.setText(I18n.t("G-codes sur l’imprimante"));
        subtitleText.setTextColor(COLOR_MUTED);
        subtitleText.setTextSize(13);
        subtitleText.setPadding(dp(2), dp(2), dp(2), dp(10));
        addView(subtitleText);

        bannerText = new TextView(context);
        bannerText.setTextColor(COLOR_WARNING);
        bannerText.setTextSize(13);
        bannerText.setBackground(rounded(Color.rgb(43, 32, 22), 12, false));
        bannerText.setPadding(dp(12), dp(9), dp(12), dp(9));
        bannerText.setVisibility(GONE);
        LayoutParams bannerParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bannerParams.bottomMargin = dp(10);
        addView(bannerText, bannerParams);

        // Options avant impression compactes et repliables dans
        // Fichiers (v11.9, vidéo Fabrice : le grand bloc fixe
        // écrasait la liste). Fermées par défaut, une ligne ;
        // toucher déplie. La confirmation les montre toujours.
        LayoutParams optionsParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        optionsParams.bottomMargin = dp(8);
        printOptionsHolder = PrintOptions.compactView(context);
        addView(printOptionsHolder.view, optionsParams);

        searchInput = new EditText(context);
        searchInput.setHint(I18n.t("Rechercher un fichier…"));
        searchInput.setTextColor(COLOR_TEXT);
        searchInput.setHintTextColor(COLOR_MUTED);
        searchInput.setTextSize(15);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setBackground(rounded(COLOR_CARD, 12, true));
        searchInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start,
                                                    int count, int after) {
            }

            @Override public void onTextChanged(CharSequence s, int start,
                                                int before, int count) {
            }

            @Override public void afterTextChanged(Editable editable) {
                render();
            }
        });
        LayoutParams searchParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        searchParams.bottomMargin = dp(10);
        addView(searchInput, searchParams);

        // Tri au choix, mémorisé (v5.2) : Récents / Nom / Taille.
        LinearLayout sortRow = new LinearLayout(context);
        sortRow.setOrientation(HORIZONTAL);
        TextView sortLabel = new TextView(context);
        sortLabel.setText("Trier :");
        sortLabel.setTextColor(COLOR_MUTED);
        sortLabel.setTextSize(13);
        sortLabel.setPadding(dp(2), 0, dp(8), 0);
        sortRow.addView(sortLabel, new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        for (final FilesParser.SortMode mode : FilesParser.SortMode.values()) {
            Button sortButton = new Button(context);
            sortButton.setText(mode.label());
            sortButton.setTextSize(13);
            sortButton.setAllCaps(false);
            sortButton.setPadding(dp(14), dp(5), dp(14), dp(5));
            sortButton.setContentDescription(I18n.t("Trier par ") + mode.label());
            sortButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View view) {
                    if (sortMode != mode) {
                        sortMode = mode;
                        getContext().getSharedPreferences(ServerConfig.PREFS,
                                        Context.MODE_PRIVATE).edit()
                                .putString(PREF_FILES_SORT, mode.name()).apply();
                        render();
                    }
                }
            });
            sortButtons.add(sortButton);
            LayoutParams sortParams = new LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sortParams.rightMargin = dp(8);
            sortRow.addView(sortButton, sortParams);
        }
        LayoutParams sortRowParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sortRowParams.bottomMargin = dp(12);
        addView(sortRow, sortRowParams);
        updateSortButtons();

        FrameLayout content = new FrameLayout(context);
        scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(COLOR_BG);
        scrollView.setVerticalFadingEdgeEnabled(false);
        scrollView.setScrollBarStyle(SCROLLBARS_OUTSIDE_OVERLAY);
        scrollView.setClipToPadding(true);
        listContainer = new LinearLayout(context);
        listContainer.setOrientation(VERTICAL);
        listContainer.setPadding(0, 0, 0, dp(6));
        scrollView.addView(listContainer, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        scrollView.setOnScrollChangeListener(new OnScrollChangeListener() {
            @Override public void onScrollChange(View view, int scrollX, int scrollY,
                                                 int oldScrollX, int oldScrollY) {
                scheduleVisibleMetadata();
            }
        });
        content.addView(scrollView, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        loadingLayout = new LinearLayout(context);
        loadingLayout.setOrientation(VERTICAL);
        loadingLayout.setGravity(Gravity.CENTER);
        ProgressBar progress = new ProgressBar(context);
        loadingLayout.addView(progress);
        TextView loadingText = new TextView(context);
        loadingText.setText(I18n.t("Chargement des fichiers…"));
        loadingText.setTextColor(COLOR_MUTED);
        loadingText.setTextSize(14);
        loadingText.setPadding(0, dp(12), 0, 0);
        loadingLayout.addView(loadingText);
        content.addView(loadingLayout, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        errorLayout = new LinearLayout(context);
        errorLayout.setOrientation(VERTICAL);
        errorLayout.setGravity(Gravity.CENTER);
        errorLayout.setPadding(dp(24), 0, dp(24), 0);
        errorText = new TextView(context);
        errorText.setTextColor(COLOR_MUTED);
        errorText.setTextSize(15);
        errorText.setGravity(Gravity.CENTER);
        errorLayout.addView(errorText);
        Button retryButton = new Button(context);
        retryButton.setText(I18n.t("Réessayer"));
        retryButton.setTextColor(Color.rgb(4, 32, 22));
        retryButton.setTextSize(15);
        retryButton.setAllCaps(false);
        retryButton.setBackground(rounded(COLOR_EMERALD, 12, false));
        retryButton.setPadding(dp(22), dp(10), dp(22), dp(10));
        retryButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) {
                refresh();
            }
        });
        LayoutParams retryParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(16);
        errorLayout.addView(retryButton, retryParams);
        errorLayout.setVisibility(GONE);
        content.addView(errorLayout, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        emptyText = new TextView(context);
        emptyText.setTextColor(COLOR_MUTED);
        emptyText.setTextSize(15);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyText.setVisibility(GONE);
        content.addView(emptyText, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        addView(content, new LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // ------------------------------------------------------------ API parent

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

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setServerUrl(String serverUrl) {
        if (serverUrl == null ? this.serverUrl == null
                : serverUrl.equals(this.serverUrl)) {
            return;
        }
        this.serverUrl = serverUrl;
        generation++;
        files = new ArrayList<>();
        hasLoaded = false;
        stateKnown = false;
        printerBusy = false;
        printerState = "";
        currentPrintFilename = "";
        metadataCache.clear();
        metadataQueued.clear();
        metadataFailed.clear();
        thumbnailCache.evictAll();
        render();
        if (running) {
            load();
        }
    }

    /** Onglet visible : (re)charge liste et état d'impression. */
    void start() {
        if (running) {
            return;
        }
        running = true;
        PrintOptions.refresh(getContext(), printOptionsHolder);
        load();
    }

    /** Onglet masqué : plus aucun chargement, GET en vol coupé. */
    void stop() {
        running = false;
        generation++;
        metadataQueued.clear();
        HttpURLConnection connection = currentGet;
        if (connection != null) {
            connection.disconnect();
        }
    }

    void refresh() {
        if (running) {
            load();
        } else {
            start();
        }
    }

    // ------------------------------------------------------------ Chargement

    private void load() {
        final String url = serverUrl;
        final String origin = url == null ? "" : ServerConfig.originOf(url);
        if (origin.isEmpty()) {
            showError(I18n.t("Adresse de l’imprimante non configurée.\n")
                    + I18n.t("Renseignez-la dans les Réglages."));
            return;
        }
        final int gen = ++generation;
        metadataFailed.clear();
        headerProgress.setVisibility(VISIBLE);
        if (!hasLoaded) {
            showLoading();
        }
        network.execute(new Runnable() {
            @Override public void run() {
                List<FilesParser.GcodeFile> loaded;
                try {
                    String json = httpGetText(
                            origin + "/server/files/list?root=gcodes",
                            MAX_LIST_BYTES, 8000);
                    loaded = FilesParser.parseList(json);
                } catch (Exception e) {
                    postLoadError(gen);
                    return;
                }
                // État d'impression : échec = inconnu (lancement
                // désactivé), la liste reste affichée.
                PrinterStatus status = fetchPrinterStatus(origin, true);
                final List<FilesParser.GcodeFile> result = loaded;
                final PrinterStatus statusResult = status;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation || !running) {
                            return;
                        }
                        files = result;
                        hasLoaded = true;
                        applyPrinterStatus(statusResult);
                        render();
                    }
                });
            }
        });
    }

    private void postLoadError(final int gen) {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (gen != generation || !running) {
                    return;
                }
                headerProgress.setVisibility(GONE);
                if (hasLoaded) {
                    // Actualisation ratée : garder la liste affichée.
                    Toast.makeText(getContext(),
                            I18n.t("Actualisation impossible : imprimante injoignable."),
                            Toast.LENGTH_LONG).show();
                } else {
                    showError(I18n.t("Impossible de charger les fichiers.\n")
                            + I18n.t("Vérifiez la connexion à l’imprimante, puis réessayez."));
                }
            }
        });
    }

    /**
     * État print_stats complet (state + filename), null si inconnu.
     * Fil réseau. track=false pour la revérification d'une action
     * confirmée : stop() ne doit pas la couper si l'utilisateur
     * change d'onglet.
     */
    private PrinterStatus fetchPrinterStatus(String origin, boolean track) {
        try {
            String json = httpGetText(
                    origin + "/printer/objects/query?print_stats",
                    MAX_METADATA_BYTES, 6000, track);
            PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
            if (status.state == null || status.state.isEmpty()) {
                return null;
            }
            return status;
        } catch (Exception e) {
            return null;
        }
    }

    /** true/false si print_stats lu, null si état inconnu. */
    private Boolean fetchPrinterBusy(String origin, boolean track) {
        PrinterStatus status = fetchPrinterStatus(origin, track);
        return status == null ? null : status.isActiveJob();
    }

    /** Mémorise le dernier état lu (fil UI). Null = inconnu. */
    private void applyPrinterStatus(PrinterStatus status) {
        stateKnown = status != null;
        printerBusy = status != null && status.isActiveJob();
        printerState = status == null || status.state == null
                ? "" : status.state;
        currentPrintFilename = status == null || status.filename == null
                ? "" : status.filename;
    }

    // ------------------------------------------------------------ Rendu

    private void render() {
        String query = searchInput.getText() == null
                ? "" : searchInput.getText().toString();
        List<FilesParser.GcodeFile> displayed =
                FilesParser.sort(FilesParser.filter(files, query), sortMode);
        headerProgress.setVisibility(GONE);
        updateSortButtons();
        if (!hasLoaded) {
            subtitleText.setText(I18n.t("G-codes sur l’imprimante"));
        } else if (displayed.size() == files.size()) {
            subtitleText.setText(files.size()
                    + (files.size() != 1 ? I18n.t(" fichiers") : I18n.t(" fichier"))
                    + " • tri " + sortMode.label().toLowerCase(I18n.locale()));
        } else {
            subtitleText.setText(displayed.size() + I18n.t(" sur ") + files.size()
                    + I18n.t(" fichiers • tri ")
                    + sortMode.label().toLowerCase(I18n.locale()));
        }

        cards.clear();
        listContainer.removeAllViews();
        int rendered = Math.min(displayed.size(), MAX_RENDERED);
        for (int i = 0; i < rendered; i++) {
            Card card = buildCard(displayed.get(i));
            cards.add(card);
            LayoutParams params = new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(10);
            listContainer.addView(card.root, params);
        }
        if (displayed.size() > rendered) {
            TextView more = new TextView(getContext());
            more.setText(I18n.t("… et ") + (displayed.size() - rendered)
                    + I18n.t(" autres fichiers. Affinez la recherche pour les voir."));
            more.setTextColor(COLOR_MUTED);
            more.setTextSize(13);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(12), dp(6), dp(12), dp(12));
            listContainer.addView(more);
        }

        loadingLayout.setVisibility(GONE);
        errorLayout.setVisibility(GONE);
        if (hasLoaded && displayed.isEmpty()) {
            emptyText.setText(files.isEmpty()
                    ? I18n.t("Aucun fichier G-code sur l’imprimante.")
                    : I18n.t("Aucun fichier ne correspond à « ") + query.trim() + " ».");
            emptyText.setVisibility(VISIBLE);
            scrollView.setVisibility(GONE);
        } else {
            emptyText.setVisibility(GONE);
            scrollView.setVisibility(VISIBLE);
        }
        updateBannerAndButtons();
        listContainer.post(new Runnable() {
            @Override public void run() {
                scheduleVisibleMetadata();
            }
        });
    }

    private Card buildCard(final FilesParser.GcodeFile file) {
        Context context = getContext();
        final Card card = new Card();
        card.file = file;

        // Carte verticale verrouillée (v6.0, bug « je vois plus
        // les fichiers ») : nom/badges/boutons toujours visibles
        // dès la liste reçue, sans dépendre des métadonnées ni
        // d'une colonne pondérée fragile en rangée horizontale.
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(VERTICAL);
        root.setBackground(rounded(COLOR_CARD, 16, true));
        root.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.setLongClickable(true);
        root.setOnLongClickListener(new OnLongClickListener() {
            @Override public boolean onLongClick(View view) {
                showFileMenu(file);
                return true;
            }
        });
        card.root = root;

        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(topRow, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Vignette à gauche ; icône fichier (pas dossier) si absente.
        ImageView thumbnail = new ImageView(context);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setBackground(rounded(COLOR_THUMB_BG, 12, false));
        thumbnail.setContentDescription(I18n.t("Vignette de ") + file.cardTitle());
        Bitmap cached = thumbnailCache.get(file.cacheKey());
        if (cached != null) {
            thumbnail.setImageBitmap(cached);
        } else {
            thumbnail.setImageResource(R.drawable.ic_file_gcode);
            thumbnail.setImageTintList(
                    android.content.res.ColorStateList.valueOf(COLOR_MUTED));
            thumbnail.setPadding(dp(18), dp(18), dp(18), dp(18));
        }
        card.thumbnail = thumbnail;
        topRow.addView(thumbnail, new LayoutParams(dp(72), dp(72)));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(VERTICAL);
        LayoutParams textsParams = new LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f);
        textsParams.leftMargin = dp(12);
        topRow.addView(texts, textsParams);

        TextView name = new TextView(context);
        name.setText(file.cardTitle());
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(16);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        name.setVisibility(VISIBLE);
        texts.addView(name, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        if (!file.folder().isEmpty()) {
            TextView folder = new TextView(context);
            folder.setText(file.folder());
            folder.setTextColor(COLOR_MUTED);
            folder.setTextSize(12);
            folder.setMaxLines(1);
            folder.setEllipsize(TextUtils.TruncateAt.END);
            folder.setPadding(0, dp(2), 0, 0);
            texts.addView(folder, new LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT));
        }

        Button menuButton = new Button(context);
        menuButton.setText("\u22EE");
        menuButton.setTextColor(COLOR_TEXT);
        menuButton.setTextSize(20);
        menuButton.setAllCaps(false);
        menuButton.setBackground(rounded(COLOR_THUMB_BG, 10, false));
        menuButton.setPadding(dp(12), dp(4), dp(12), dp(4));
        menuButton.setContentDescription(
                I18n.t("Options pour ") + file.cardTitle());
        menuButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) {
                showFileMenu(file);
            }
        });
        LayoutParams menuParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        menuParams.leftMargin = dp(8);
        topRow.addView(menuButton, menuParams);

        // Badges taille / date, connus dès la liste : toujours là.
        LinearLayout infoChips = new LinearLayout(context);
        infoChips.setOrientation(HORIZONTAL);
        LayoutParams infoParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        infoParams.topMargin = dp(10);
        root.addView(infoChips, infoParams);
        infoChips.addView(chip(FilesParser.formatSize(file.sizeBytes),
                COLOR_TEXT));
        TextView dateChip = chip(
                FilesParser.formatDate(file.modifiedSeconds), COLOR_TEXT);
        LayoutParams dateParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dateParams.leftMargin = dp(6);
        infoChips.addView(dateChip, dateParams);

        // Badges durée / filament (métadonnées paresseuses).
        LinearLayout estimateChips = new LinearLayout(context);
        estimateChips.setOrientation(HORIZONTAL);
        estimateChips.setVisibility(GONE);
        LayoutParams chipsParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        chipsParams.topMargin = dp(6);
        root.addView(estimateChips, chipsParams);
        card.estimateChips = estimateChips;
        card.durationChip = chip("", COLOR_EMERALD);
        card.filamentChip = chip("", COLOR_EMERALD);
        estimateChips.addView(card.durationChip);
        LayoutParams filamentParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        filamentParams.leftMargin = dp(6);
        estimateChips.addView(card.filamentChip, filamentParams);

        FilesParser.Metadata metadata = metadataCache.get(file.cacheKey());
        if (metadata != null) {
            applyMetadata(card, metadata);
        }

        Button printButton = new Button(context);
        printButton.setText(I18n.t("Imprimer"));
        printButton.setTextColor(Color.rgb(4, 32, 22));
        printButton.setTextSize(15);
        printButton.setTypeface(Typeface.DEFAULT_BOLD);
        printButton.setAllCaps(false);
        printButton.setBackground(rounded(COLOR_GREEN, 12, false));
        printButton.setPadding(dp(16), dp(10), dp(16), dp(10));
        printButton.setVisibility(VISIBLE);
        printButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) {
                confirmPrint(file);
            }
        });
        card.printButton = printButton;
        LayoutParams printParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        printParams.topMargin = dp(10);
        root.addView(printButton, printParams);
        return card;
    }

    /** Petit badge arrondi (durée, filament, taille, date). */
    private TextView chip(String text, int color) {
        TextView chip = new TextView(getContext());
        chip.setText(text);
        chip.setTextColor(color);
        chip.setTextSize(12);
        chip.setSingleLine(true);
        chip.setBackground(rounded(COLOR_THUMB_BG, 10, false));
        chip.setPadding(dp(8), dp(3), dp(8), dp(3));
        return chip;
    }

    private void applyMetadata(Card card, FilesParser.Metadata metadata) {
        boolean any = false;
        if (metadata.estimatedTimeSeconds > 0) {
            card.durationChip.setText("\u2248 " + FilesParser
                    .formatEstimatedTime(metadata.estimatedTimeSeconds));
            card.durationChip.setVisibility(VISIBLE);
            any = true;
        } else {
            card.durationChip.setVisibility(GONE);
        }
        if (metadata.filamentTotalMm > 0) {
            card.filamentChip.setText(FilesParser
                    .formatFilament(metadata.filamentTotalMm) + " filament");
            card.filamentChip.setVisibility(VISIBLE);
            any = true;
        } else {
            card.filamentChip.setVisibility(GONE);
        }
        card.estimateChips.setVisibility(any ? VISIBLE : GONE);
    }

    private void updateSortButtons() {
        FilesParser.SortMode[] modes = FilesParser.SortMode.values();
        for (int i = 0; i < sortButtons.size() && i < modes.length; i++) {
            boolean active = modes[i] == sortMode;
            Button button = sortButtons.get(i);
            button.setTextColor(active ? Color.rgb(4, 32, 22) : COLOR_MUTED);
            button.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            button.setBackground(rounded(
                    active ? COLOR_EMERALD : COLOR_CARD, 12, !active));
        }
    }

    /** Menu par fichier : Imprimer / Détails / Supprimer. */
    private void showFileMenu(final FilesParser.GcodeFile file) {
        new AlertDialog.Builder(getContext())
                .setTitle(file.displayName())
                .setItems(new String[] {I18n.t("Imprimer"), I18n.t("Détails"),
                        I18n.t("Supprimer de l’imprimante")},
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                if (which == 0) {
                                    confirmPrint(file);
                                } else if (which == 1) {
                                    showDetails(file);
                                } else {
                                    confirmDelete(file);
                                }
                            }
                        })
                .show();
    }

    /** Détails complets ; métadonnées récupérées à la demande si besoin. */
    private void showDetails(final FilesParser.GcodeFile file) {
        FilesParser.Metadata cached = metadataCache.get(file.cacheKey());
        if (cached != null) {
            showDetailsDialog(file, cached);
            return;
        }
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            showDetailsDialog(file, null);
            return;
        }
        Toast.makeText(getContext(), I18n.t("Chargement des détails…"),
                Toast.LENGTH_SHORT).show();
        network.execute(new Runnable() {
            @Override public void run() {
                FilesParser.Metadata metadata = null;
                try {
                    String json = httpGetText(origin
                                    + "/server/files/metadata?filename="
                                    + Uri.encode(file.path, "/"),
                            MAX_METADATA_BYTES, 6000, false);
                    metadata = FilesParser.parseMetadata(json, file.path);
                } catch (Exception ignored) {
                    // Détails partiels affichés quand même.
                }
                final FilesParser.Metadata result = metadata;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (result != null) {
                            metadataCache.put(file.cacheKey(), result);
                            metadataFailed.remove(file.cacheKey());
                            for (Card card : cards) {
                                if (card.file.cacheKey()
                                        .equals(file.cacheKey())) {
                                    applyMetadata(card, result);
                                }
                            }
                        }
                        showDetailsDialog(file, result);
                    }
                });
            }
        });
    }

    private void showDetailsDialog(FilesParser.GcodeFile file,
                                   FilesParser.Metadata metadata) {
        StringBuilder message = new StringBuilder();
        message.append("Chemin : ").append(file.path);
        message.append("\nTaille : ")
                .append(FilesParser.formatSize(file.sizeBytes));
        message.append(I18n.t("\nModifié : "))
                .append(FilesParser.formatDate(file.modifiedSeconds));
        if (metadata == null) {
            message.append(I18n.t("\n\nMétadonnées indisponibles pour ce fichier."));
        } else {
            if (metadata.estimatedTimeSeconds > 0) {
                message.append(I18n.t("\nDurée estimée : \u2248 ")).append(FilesParser
                        .formatEstimatedTime(metadata.estimatedTimeSeconds));
            }
            if (metadata.filamentTotalMm > 0) {
                message.append("\nFilament : ").append(FilesParser
                        .formatFilament(metadata.filamentTotalMm));
            }
            if (metadata.filamentWeightGrams > 0) {
                message.append("\nPoids filament : ")
                        .append(FilesParser.formatDecimal(
                                metadata.filamentWeightGrams)).append(" g");
            }
            if (metadata.layerCount > 0) {
                message.append(I18n.t("\nCouches : ")).append(metadata.layerCount);
            }
            if (metadata.objectHeightMm > 0) {
                message.append(I18n.t("\nHauteur objet : "))
                        .append(FilesParser.formatDecimal(
                                metadata.objectHeightMm)).append(" mm");
            }
            if (metadata.firstLayerExtruderTemp > 0) {
                message.append(I18n.t("\nBuse (1re couche) : "))
                        .append(Math.round(metadata.firstLayerExtruderTemp))
                        .append(" °C");
            }
            if (metadata.firstLayerBedTemp > 0) {
                message.append(I18n.t("\nPlateau (1re couche) : "))
                        .append(Math.round(metadata.firstLayerBedTemp))
                        .append(" °C");
            }
        }
        // Miniature image (v9.3) en tête du détail quand
        // Moonraker la fournit (cache des cartes).
        Bitmap thumb = thumbnailCache.get(file.cacheKey());
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext())
                .setTitle(file.displayName())
                .setPositiveButton(I18n.t("Fermer"), null);
        if (thumb != null) {
            LinearLayout box = new LinearLayout(getContext());
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(24), dp(12), dp(24), dp(4));
            ImageView image = new ImageView(getContext());
            image.setImageBitmap(thumb);
            image.setContentDescription(
                    I18n.t("Miniature image de ") + file.displayName());
            LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(dp(220), dp(220));
            params.gravity = Gravity.CENTER_HORIZONTAL;
            box.addView(image, params);
            TextView text = new TextView(getContext());
            text.setText(message.toString());
            text.setTextSize(14);
            text.setPadding(0, dp(12), 0, 0);
            box.addView(text);
            ScrollView scroll = new ScrollView(getContext());
            scroll.addView(box);
            builder.setView(scroll);
        } else {
            builder.setMessage(message.toString());
        }
        builder.show();
    }

    /**
     * Suppression sur l'imprimante (v7.11) : confirmation explicite,
     * autorisée pendant une impression et en pause, sauf le fichier
     * en cours d'impression (chemin exact) ; refus si état inconnu.
     * Revérification fraîche juste avant le DELETE, pour couvrir un
     * lancement survenu entre-temps.
     */
    private void confirmDelete(final FilesParser.GcodeFile file) {
        if (deletingFile || startingPrint) {
            return;
        }
        FilesDeleteLogic.Decision decision = FilesDeleteLogic.decide(
                stateKnown ? printerState : null,
                currentPrintFilename, file.path);
        if (decision == FilesDeleteLogic.Decision.UNKNOWN_STATE) {
            Toast.makeText(getContext(),
                    I18n.t("État de l’imprimante inconnu : actualisez avant de supprimer."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (decision == FilesDeleteLogic.Decision.CURRENT_FILE) {
            Toast.makeText(getContext(),
                    I18n.t("C’est le fichier en cours d’impression : ")
                            + I18n.t("suppression refusée."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Supprimer ce fichier ?"))
                .setMessage(file.path + I18n.t("\n\nLe fichier sera définitivement ")
                        + I18n.t("supprimé de l’imprimante. Cette action est ")
                        + I18n.t("irréversible.")
                        + (printerBusy
                                ? I18n.t("\n\nL’impression en cours continuera.")
                                : ""))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Supprimer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                deleteFile(file);
                            }
                        })
                .show();
    }

    private void deleteFile(final FilesParser.GcodeFile file) {
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty() || deletingFile) {
            return;
        }
        deletingFile = true;
        updateBannerAndButtons();
        network.execute(new Runnable() {
            @Override public void run() {
                // Revérification fraîche juste avant le DELETE :
                // une impression a pu démarrer (sur ce fichier ou
                // un autre) depuis la confirmation.
                PrinterStatus status = fetchPrinterStatus(origin, false);
                FilesDeleteLogic.Decision decision = FilesDeleteLogic.decide(
                        status == null ? null : status.state,
                        status == null ? null : status.filename,
                        file.path);
                boolean success = false;
                String failure = null;
                if (decision == FilesDeleteLogic.Decision.UNKNOWN_STATE) {
                    failure = I18n.t("État de l’imprimante inconnu : ")
                            + I18n.t("suppression annulée par prudence.");
                } else if (decision
                        == FilesDeleteLogic.Decision.CURRENT_FILE) {
                    failure = I18n.t("C’est le fichier en cours d’impression : ")
                            + I18n.t("suppression refusée.");
                } else {
                    try {
                        int code = httpDelete(origin
                                + "/server/files/gcodes/"
                                + Uri.encode(file.path, "/"));
                        success = code >= 200 && code < 300;
                        if (!success) {
                            failure = I18n.t("Suppression refusée par l’imprimante ")
                                    + "(HTTP " + code + ").";
                        }
                    } catch (Exception e) {
                        failure = I18n.t("Échec de la suppression : ")
                                + I18n.t("imprimante injoignable.");
                    }
                }
                final boolean ok = success;
                final PrinterStatus statusResult = status;
                final String failureMessage = failure;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        deletingFile = false;
                        if (statusResult != null) {
                            applyPrinterStatus(statusResult);
                        }
                        if (ok) {
                            files.remove(file);
                            metadataCache.remove(file.cacheKey());
                            metadataFailed.remove(file.cacheKey());
                            thumbnailCache.remove(file.cacheKey());
                            render();
                            if (running) {
                                // Liste rafraîchie depuis l'imprimante.
                                load();
                            }
                        } else {
                            updateBannerAndButtons();
                        }
                        Toast.makeText(getContext(), ok
                                        ? I18n.t("Fichier supprimé : ")
                                                + file.displayName()
                                        : failureMessage,
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void updateBannerAndButtons() {
        boolean canPrint = stateKnown && !printerBusy && !startingPrint && !deletingFile;
        for (Card card : cards) {
            card.printButton.setEnabled(canPrint);
            card.printButton.setTextColor(canPrint ? Color.rgb(4, 32, 22) : COLOR_MUTED);
            card.printButton.setBackground(
                    rounded(canPrint ? COLOR_EMERALD : COLOR_DISABLED, 12, false));
            card.printButton.setAlpha(canPrint ? 1f : 0.6f);
        }
        String banner = null;
        if (deletingFile) {
            banner = I18n.t("Suppression du fichier en cours…");
        } else if (startingPrint) {
            banner = printProgressText.isEmpty()
                    ? I18n.t("Lancement de l’impression en cours…")
                    : printProgressText;
        } else if (hasLoaded && !stateKnown) {
            banner = I18n.t("État de l’imprimante inconnu : lancement désactivé ")
                    + I18n.t("par prudence. Actualisez pour réessayer.");
        } else if (printerBusy) {
            banner = I18n.t("Impression en cours ou en pause : ")
                    + I18n.t("lancement d’un nouveau fichier désactivé. ")
                    + I18n.t("Vous pouvez supprimer les autres fichiers, ")
                    + I18n.t("sauf celui en cours d’impression.");
        }
        bannerText.setText(banner == null ? "" : banner);
        bannerText.setVisibility(banner == null ? GONE : VISIBLE);
    }

    private void showLoading() {
        loadingLayout.setVisibility(VISIBLE);
        errorLayout.setVisibility(GONE);
        emptyText.setVisibility(GONE);
        scrollView.setVisibility(GONE);
    }

    private void showError(String message) {
        errorText.setText(message);
        errorLayout.setVisibility(VISIBLE);
        loadingLayout.setVisibility(GONE);
        emptyText.setVisibility(GONE);
        scrollView.setVisibility(GONE);
    }

    // ------------------------------------------- Métadonnées paresseuses

    /**
     * N'enfile des métadonnées que pour les cartes visibles (plus une
     * demi-écran de marge), une requête à la fois sur le fil réseau,
     * résultats en cache : défiler vite n'envoie rien pour les cartes
     * déjà en cache, en échec ou déjà en file.
     */
    private void scheduleVisibleMetadata() {
        if (!running || serverUrl == null) {
            return;
        }
        int top = scrollView.getScrollY();
        int bottom = top + scrollView.getHeight();
        int margin = scrollView.getHeight() / 2;
        for (Card card : cards) {
            View root = card.root;
            if (root.getBottom() < top - margin
                    || root.getTop() > bottom + margin) {
                continue;
            }
            String key = card.file.cacheKey();
            if (metadataCache.containsKey(key)
                    || metadataQueued.contains(key)
                    || metadataFailed.contains(key)) {
                continue;
            }
            metadataQueued.add(key);
            card.durationChip.setText("Infos…");
            card.durationChip.setTextColor(COLOR_MUTED);
            card.durationChip.setVisibility(VISIBLE);
            card.filamentChip.setVisibility(GONE);
            card.estimateChips.setVisibility(VISIBLE);
            fetchMetadata(card.file, generation);
        }
    }

    private void fetchMetadata(final FilesParser.GcodeFile file, final int gen) {
        final String origin = ServerConfig.originOf(serverUrl);
        network.execute(new Runnable() {
            @Override public void run() {
                FilesParser.Metadata metadata = null;
                Bitmap bitmap = null;
                boolean failed = false;
                if (gen == generation && running) {
                    try {
                        String json = httpGetText(origin
                                        + "/server/files/metadata?filename="
                                        + Uri.encode(file.path, "/"),
                                MAX_METADATA_BYTES, 6000);
                        metadata = FilesParser.parseMetadata(json, file.path);
                        if (!metadata.thumbnailPath.isEmpty()
                                && gen == generation && running) {
                            byte[] bytes = httpGetBytes(origin
                                            + "/server/files/gcodes/"
                                            + Uri.encode(metadata.thumbnailPath, "/"),
                                    MAX_THUMBNAIL_BYTES, 8000);
                            bitmap = decodeSampled(bytes, THUMBNAIL_TARGET_PX);
                        }
                    } catch (Exception e) {
                        failed = metadata == null;
                    }
                }
                final FilesParser.Metadata resultMetadata = metadata;
                final Bitmap resultBitmap = bitmap;
                final boolean resultFailed = failed;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        metadataQueued.remove(file.cacheKey());
                        if (gen != generation || !running) {
                            // Rechargement entre-temps : les cartes
                            // visibles ont pu être sautées car la clé
                            // était encore en file, on reschedule.
                            if (running) {
                                scheduleVisibleMetadata();
                            }
                            return;
                        }
                        if (resultFailed) {
                            metadataFailed.add(file.cacheKey());
                        }
                        if (resultMetadata != null) {
                            metadataCache.put(file.cacheKey(), resultMetadata);
                        }
                        if (resultBitmap != null) {
                            thumbnailCache.put(file.cacheKey(), resultBitmap);
                        }
                        for (Card card : cards) {
                            if (!card.file.cacheKey().equals(file.cacheKey())) {
                                continue;
                            }
                            if (resultMetadata != null) {
                                card.durationChip.setTextColor(COLOR_EMERALD);
                                applyMetadata(card, resultMetadata);
                            } else if (resultFailed) {
                                card.estimateChips.setVisibility(GONE);
                            }
                            if (resultBitmap != null) {
                                card.thumbnail.setPadding(0, 0, 0, 0);
                                card.thumbnail.setImageTintList(null);
                                card.thumbnail.setImageBitmap(resultBitmap);
                            }
                        }
                    }
                });
            }
        });
    }

    /** Décodage échantillonné : jamais la vignette pleine taille en RAM. */
    private static Bitmap decodeSampled(byte[] bytes, int targetPx) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= targetPx
                && bounds.outHeight / (sample * 2) >= targetPx) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    // ------------------------------------------------------------ Impression

    private void confirmPrint(final FilesParser.GcodeFile file) {
        if (startingPrint) {
            return;
        }
        if (!stateKnown) {
            Toast.makeText(getContext(),
                    I18n.t("État de l’imprimante inconnu : actualisez avant d’imprimer."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (printerBusy) {
            Toast.makeText(getContext(),
                    I18n.t("Une impression est déjà en cours ou en pause."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder message = new StringBuilder(file.path);
        FilesParser.Metadata metadata = metadataCache.get(file.cacheKey());
        if (metadata != null && metadata.hasEstimates()) {
            message.append("\n");
            if (metadata.estimatedTimeSeconds > 0) {
                message.append(I18n.t("Durée estimée : ≈ "))
                        .append(FilesParser.formatEstimatedTime(
                                metadata.estimatedTimeSeconds));
            }
            if (metadata.filamentTotalMm > 0) {
                if (metadata.estimatedTimeSeconds > 0) {
                    message.append(" • ");
                }
                message.append("Filament : ")
                        .append(FilesParser.formatFilament(
                                metadata.filamentTotalMm));
            }
        }
        ColorAssignmentLogic.PlannedSpool[] planned =
                PlannedSpoolStore.load(getContext(), serverUrl, file.path);
        if (planned == null) {
            planned = PlannedSpoolStore.load(
                    getContext(), serverUrl, file.displayName());
        }
        String plannedSummary = ColorAssignmentLogic
                .plannedToLoadSummary(planned, null);
        if (!plannedSummary.isEmpty()) {
            message.append(I18n.t("\n\nBobines choisies, chargement ")
                    + I18n.t("automatique au lancement :\n"))
                    .append(plannedSummary)
                    .append(I18n.t("\nElles seront chargées sur leurs ")
                            + I18n.t("têtes avant le départ ")
                            + I18n.t("(déchargement de l'ancienne ")
                            + I18n.t("bobine si la tête est occupée). ")
                            + I18n.t("Si un chargement échoue, ")
                            + I18n.t("l'impression ne partira pas."));
        }
        message.append(I18n.t("\n\nSans ACE, les bobines ")
                + I18n.t("déclarées doivent déjà être chargées ")
                + I18n.t("à la main : une tête vide ou non ")
                + I18n.t("déclarée bloquera le lancement."));
        message.append(I18n.t("\n\nPlateau libre et propre ? ")
                + I18n.t("L’imprimante démarrera après les ")
                + I18n.t("chargements. Surveille la première couche."));
        final PrintOptions.Holder options = PrintOptions.dialogView(
                getContext(), message.toString());
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Lancer l’impression ?"))
                .setView(options.view)
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Imprimer"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        startPrint(file, PrintOptions.fromHolder(getContext(), options));
                    }
                })
                .show();
    }

    private void startPrint(final FilesParser.GcodeFile file,
            final PrintOptionsLogic.Options printOptions) {
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty() || startingPrint) {
            return;
        }
        startingPrint = true;
        updateBannerAndButtons();
        network.execute(new Runnable() {
            @Override public void run() {
                // Revérification fraîche juste avant l'envoi : l'état a
                // pu changer depuis le chargement de la liste. Non
                // suivie par stop() : action confirmée par l'utilisateur.
                Boolean busy = fetchPrinterBusy(origin, false);
                boolean success = false;
                String failure = null;
                if (busy == null) {
                    failure = I18n.t("État de l’imprimante inconnu : ")
                            + I18n.t("lancement annulé par prudence.");
                } else if (busy) {
                    failure = I18n.t("Une impression est déjà en cours ou en pause : ")
                            + I18n.t("lancement annulé.");
                } else {
                    // Chargement automatique des bobines choisies
                    // enregistrées pour ce fichier en attente :
                    // séquentiel, déchargement de l'occupante si
                    // besoin, confirmations état ACE. Échec =
                    // pas de lancement.
                    ColorAssignmentLogic.PlannedSpool[] planned =
                            PlannedSpoolStore.load(getContext(),
                                    serverUrl, file.path);
                    if (planned == null) {
                        planned = PlannedSpoolStore.load(getContext(),
                                serverUrl, file.displayName());
                    }
                    int[] wantedHeads = PlannedSpoolStore
                            .loadWantedHeads(getContext(),
                                    serverUrl, file.path);
                    if (wantedHeads == null) {
                        wantedHeads = PlannedSpoolStore
                                .loadWantedHeads(getContext(),
                                        serverUrl, file.displayName());
                    }
                    PlannedSpoolLoader.Result loadResult =
                            PlannedSpoolLoader.prepareBeforeStart(
                                    origin, planned, wantedHeads, null,
                                    declaredColors, declaredMaterials,
                                    new PlannedSpoolLoader.Progress() {
                                @Override public void onProgress(
                                        final String message) {
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            printProgressText = message;
                                            updateBannerAndButtons();
                                        }
                                    });
                                }
                            });
                    if (!loadResult.ok) {
                        failure = loadResult.error;
                    } else if ((failure = PrintOptions.applyBeforePrint(
                            origin, printOptions)) != null) {
                        // Option demandee refusee : pas de lancement.
                    } else try {
                        // Lumière de chambre (v9.7, réglage activé
                        // par défaut) : découverte + allumage juste
                        // avant le lancement, échec sans conséquence.
                        PrintLight.turnOnBeforePrint(getContext(), origin);
                        int code = httpPostEmpty(origin
                                + "/printer/print/start?filename="
                                + Uri.encode(file.path, "/"));
                        success = code >= 200 && code < 300;
                        if (!success) {
                            failure = I18n.t("Lancement refusé par l’imprimante (HTTP ")
                                    + code + ").";
                        }
                    } catch (Exception e) {
                        failure = I18n.t("Échec du lancement : imprimante injoignable.");
                    }
                }
                final boolean ok = success;
                final Boolean busyResult = busy;
                final String failureMessage = failure;
                // Résultat toujours rapporté, même si l'onglet a été
                // masqué entre-temps : l'utilisateur a confirmé.
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        startingPrint = false;
                        printProgressText = "";
                        if (ok) {
                            stateKnown = true;
                            printerBusy = true;
                        } else if (busyResult != null) {
                            stateKnown = true;
                            printerBusy = busyResult;
                        }
                        updateBannerAndButtons();
                        Toast.makeText(getContext(), ok
                                        ? I18n.t("Impression lancée : ") + file.displayName()
                                        : failureMessage,
                                Toast.LENGTH_LONG).show();
                        if (ok && listener != null) {
                            listener.onPrintStarted(file.path);
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------ HTTP

    private String httpGetText(String url, int maxBytes, int readTimeoutMs)
            throws Exception {
        return httpGetText(url, maxBytes, readTimeoutMs, true);
    }

    private String httpGetText(String url, int maxBytes, int readTimeoutMs,
                               boolean track) throws Exception {
        return new String(httpGetBytes(url, maxBytes, readTimeoutMs, track),
                "UTF-8");
    }

    private byte[] httpGetBytes(String url, int maxBytes, int readTimeoutMs)
            throws Exception {
        return httpGetBytes(url, maxBytes, readTimeoutMs, true);
    }

    private byte[] httpGetBytes(String url, int maxBytes, int readTimeoutMs,
                                boolean track) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            if (track) {
                currentGet = connection;
            }
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                if (output.size() > maxBytes) {
                    throw new IllegalStateException(I18n.t("réponse trop volumineuse"));
                }
            }
            input.close();
            return output.toByteArray();
        } finally {
            if (currentGet == connection) {
                currentGet = null;
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** POST sans corps ; jamais coupé par stop() (action confirmée). */
    private int httpPostEmpty(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            OutputStream output = connection.getOutputStream();
            output.write(new byte[0]);
            output.close();
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            if (stream != null) {
                byte[] buffer = new byte[4096];
                while (stream.read(buffer) != -1) {
                    // vider la réponse, contenu non utilisé
                }
                stream.close();
            }
            return code;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** DELETE sans corps ; jamais coupé par stop() (action confirmée). */
    private int httpDelete(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestMethod("DELETE");
            connection.setRequestProperty("User-Agent", "U1Home-Android/5.2");
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            if (stream != null) {
                byte[] buffer = new byte[4096];
                while (stream.read(buffer) != -1) {
                    // vider la réponse, contenu non utilisé
                }
                stream.close();
            }
            return code;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    // ------------------------------------------------------------ Style

    private GradientDrawable rounded(int color, int radiusDp, boolean border) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        if (border) {
            bg.setStroke(dp(1), COLOR_CARD_BORDER);
        }
        return bg;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
