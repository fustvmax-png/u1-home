package fr.fabrice.multiace;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.database.Cursor;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Typeface;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.os.Looper;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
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
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Comparator;
import java.util.Locale;

/**
 * MultiACE : coquille Android plein écran autour de l'interface web MultiACE
 * d'une Snapmaker U1. Version partageable : chaque utilisateur saisit
 * l'adresse de sa propre imprimante au premier lancement (IP locale,
 * IP Tailscale ou nom d'hôte) ; aucune adresse n'est intégrée à l'app.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_FILE_CHOOSER = 1001;
    private static final int REQUEST_NOTIFICATIONS = 1002;
    private static final int REQUEST_STORAGE_PHOTO = 1003;
    private static final int REQUEST_IMPORT_MODEL = 1004;
    private static final int REQUEST_IMPORT_GCODE = 1005;

    private static final int COLOR_BG = Color.rgb(16, 18, 22);
    private static final int COLOR_BAR = Color.rgb(23, 26, 33);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(184, 189, 199);
    private static final int COLOR_ACCENT = Color.rgb(16, 185, 129); // vert emeraude

    private static final int TAB_HOME = 0;
    private static final int TAB_FILES = 1;
    private static final int TAB_MULTIACE = 2;
    private static final int TAB_CAMERA = 3;
    private static final int TAB_SCREEN = 4;
    private static final int TAB_HISTORY = 5;
    private static final int TAB_WEB = 6;
    private static final int TAB_MEDIA = 7;
    private static final int TAB_FIRMWARE = 8;
    private static final int TAB_MAINTENANCE = 9;
    private static final int TAB_MAKER = 10;
    private static final int TAB_PRINTER = 11;

    private WebView webView;
    private ScrollView dashboardScroll;
    private DashboardView dashboardView;
    private RemoteScreenView screenView;
    private FilesView filesView;
    private HistoryView historyView;
    private MediaView mediaView;
    private FirmwareView firmwareView;
    private MaintenanceView maintenanceView;
    private MakerWorldView makerView;
    /** WebView page officielle MakerWorld (seule source, v10.6). */
    private boolean makerWorldMode;
    /** URL MakerWorld, séparée de l'adresse imprimante. */
    private String makerWorldUrl;
    private String defaultUserAgent;
    private String printerUserAgent;
    /** Réessais automatiques bornés 503/504 de MakerWorld. */
    private final Handler modelRetryHandler =
            new Handler(Looper.getMainLooper());
    private int modelRetryAttempts;
    private Runnable modelRetryRunnable;
    private Button cameraPhotoButton;
    private ScrollView aceScroll;
    private MultiAceNativeView aceView;
    private ScrollView normalHeadsScroll;
    private NormalHeadsView normalHeadsView;
    private volatile int multiAceAvailability =
            MultiAceAvailabilityLogic.UNKNOWN;
    private final MultiAceAvailabilityLogic.Tracker
            multiAceTracker = new MultiAceAvailabilityLogic.Tracker();
    private QuickControlsView quickControlsView;
    private LinearLayout headerView;
    private View bottomNavView;
    private TextView profileButton;
    private int currentTab = TAB_HOME;
    /** Onglet à retrouver en quittant la caméra plein écran (v5.2). */
    private int tabBeforeCamera = TAB_HOME;
    private boolean activityResumed;
    private volatile boolean dashboardRunning;
    private volatile int dashboardGeneration;
    /** Flux données et flux caméra séparés : aucun ne bloque l'autre. */
    private Thread statusThread;
    private Thread cameraThread;
    private volatile HttpURLConnection statusConnection;
    private volatile HttpURLConnection cameraConnection;
    private List<String> discoveredObjects;
    private boolean discoveryFallback;
    private long nextDiscoveryRetryAt;
    private boolean fallbackChamberRejected;
    private long lastAceFetchAt;
    private long aceFetchIntervalMs;
    private volatile String lastAceStateJson;
    private boolean toolheadCommandInFlight;
    private long lastToolheadTapAt;
    private boolean cameraUseFallback;
    private Bitmap cameraBitmap;
    /**
     * Aperçu Accueil WebRTC (v4.2) : machine d'état HomeCameraPolicy.
     * Le WebRTC est chargé en premier à chaque affichage ; le snapshot
     * n'est qu'un repli temporaire avec nouvel essai automatique.
     * (Avant : un booléen se verrouillait au premier échec de la
     * session et l'Accueil restait en snapshot.)
     */
    private final HomeCameraPolicy homeCameraPolicy = new HomeCameraPolicy();
    private String homeCameraLoadedUrl;
    private final Handler homeCameraHandler =
            new Handler(Looper.getMainLooper());
    private double homeCameraLastVideoTime = -1;
    private long homeCameraLastVideoProgressAt;
    /** Dernier statut affiché, pour ancrer le compte à rebours. */
    private PrinterStatus lastDashboardStatus;
    /** Cache métadonnées fichier (estimated_time slicer), par fichier. */
    private String metadataFilename;
    private double metadataEstimatedSeconds = -1;
    private long metadataRetryAtMillis;
    private android.graphics.Bitmap metadataThumbnail;
    private boolean metadataThumbnailTried;
    private ProgressBar progressBar;
    private LinearLayout errorView;
    private TextView errorHeading;
    private TextView errorMessage;
    private Button errorSettingsButton;
    private ValueCallback<Uri[]> filePathCallback;
    private String serverUrl;
    private String currentUrl;
    private Button cameraFallbackButton;
    private final java.util.List<LinearLayout> navItems = new ArrayList<>();
    private int activeNavIndex = 0;
    private boolean mainFrameFailed;
    private boolean openCameraWhenReady;
    // Connexion Tailscale automatique (v4.1) : une tentative par
    // lancement/session, état discret sous l'en-tête.
    private LinearLayout tailscaleBanner;
    private TextView tailscaleBannerText;
    private Button tailscaleBannerButton;
    private final TailscaleAutoConnect.AttemptGate tailscaleGate =
            new TailscaleAutoConnect.AttemptGate();
    private final Handler tailscaleHandler = new Handler(Looper.getMainLooper());
    private boolean tailscaleConnecting;
    private boolean tailscaleAutomationTried;
    private long tailscaleAttemptStartedAt;
    /** Dernière joignabilité connue de l'imprimante (null = inconnue). */
    private volatile Boolean printerReachable;
    private WidgetTriggers.Handle widgetTriggers;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        I18n.init(this);

        // Migration douce : une adresse enregistrée par une version
        // précédente (même clé de préférence) est conservée telle quelle.
        serverUrl = PrinterProfiles.activeUrl(this);
        openCameraWhenReady = getIntent() != null
                && getIntent().getBooleanExtra(ServerConfig.EXTRA_OPEN_CAMERA, false);

        if (serverUrl == null) {
            // Premier lancement : écran de configuration de l'adresse.
            setContentView(buildSetupUi());
        } else {
            showMainUi();
        }
        // Partage/ouverture d'un .3mf ou .gcode vers l'app (v8.0).
        handleIncomingFileIntent(getIntent());
        // L'ouverture actualise les widgets et relance la surveillance
        // notifications si elle est activée.
        CameraWidgetProvider.requestUpdate(this);
        PrintWidgetProvider.requestUpdate(this);
        // Écran allumé / déverrouillage / réseau pendant que le
        // processus vit : les widgets suivent (v7.2).
        widgetTriggers = WidgetTriggers.register(this);
        PrintMonitorService.startIfEnabled(this);
        // Temps réel widget caméra écran allumé (v7.3).
        WidgetRealtimeService.startIfNeeded(this);
        // Alertes firmware (v5.0) : alarme ~12 h + vérification
        // économe à l'ouverture (première fois silencieuse), et
        // rappels d'entretien dus d'après les compteurs en cache.
        FirmwareUpdateManager.scheduleAlarm(this);
        FirmwareUpdateManager.maybeCheck(this, false, null);
        MaintenanceStore.checkDueNotifications(this);
        // Mises à jour de l'application via GitHub (v9.8) : à
        // l'ouverture, proposition immédiate si une mise à jour
        // connue attend, sinon vérification au plus 1 fois/heure,
        // échec silencieux.
        AppUpdateManager.maybeCheckOnStartup(this);
    }

    /** Affiche l'interface principale (adresse déjà configurée). */
    private void showMainUi() {
        setContentView(buildUi());
        configureWebView();
        if (openCameraWhenReady) {
            openCameraWhenReady = false;
            goCamera();
        } else {
            goHome();
        }
        // Adresse Tailscale et VPN coupé : connecter sans ouvrir
        // l'application Tailscale (une tentative par lancement).
        maybeAutoConnectTailscale();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null
                && intent.getBooleanExtra(ServerConfig.EXTRA_OPEN_CAMERA, false)) {
            // Tap sur le widget alors que l'application est déjà ouverte.
            if (serverUrl != null && webView != null) {
                goCamera();
            } else {
                openCameraWhenReady = true;
            }
        }
        CameraWidgetProvider.requestUpdate(this);
        PrintWidgetProvider.requestUpdate(this);
        handleIncomingFileIntent(intent);
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        applySystemInsets(root);

        // En-tête simple : titre sur une seule ligne, sans boutons.
        LinearLayout header = new LinearLayout(this);
        headerView = header;
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COLOR_BAR);
        header.setPadding(dp(16), dp(10), dp(16), dp(10));

        TextView title = new TextView(this);
        title.setText("U1 Home");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        profileButton = new TextView(this);
        profileButton.setTextColor(COLOR_MUTED);
        profileButton.setTextSize(13);
        profileButton.setSingleLine(true);
        profileButton.setPadding(dp(10), dp(6), dp(10), dp(6));
        profileButton.setClickable(true);
        profileButton.setContentDescription("Changer d'imprimante");
        profileButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showProfileSwitcher(); }
        });
        header.addView(profileButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        updateProfileButton();
        TextView refreshButton = new TextView(this);
        refreshButton.setText("\u21BB");
        refreshButton.setTextColor(COLOR_MUTED);
        refreshButton.setTextSize(22);
        refreshButton.setGravity(Gravity.CENTER);
        refreshButton.setContentDescription(I18n.t("Recharger"));
        refreshButton.setPadding(dp(14), dp(2), dp(2), dp(2));
        refreshButton.setClickable(true);
        refreshButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshCurrent(); }
        });
        header.addView(refreshButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Bandeau discret d'état Tailscale (connexion automatique),
        // caché tant qu'il n'y a rien à signaler.
        tailscaleBanner = new LinearLayout(this);
        tailscaleBanner.setOrientation(LinearLayout.HORIZONTAL);
        tailscaleBanner.setGravity(Gravity.CENTER_VERTICAL);
        tailscaleBanner.setBackgroundColor(Color.rgb(18, 38, 31));
        tailscaleBanner.setPadding(dp(16), dp(8), dp(8), dp(8));
        tailscaleBanner.setVisibility(View.GONE);
        tailscaleBannerText = new TextView(this);
        tailscaleBannerText.setTextColor(COLOR_TEXT);
        tailscaleBannerText.setTextSize(13);
        tailscaleBanner.addView(tailscaleBannerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tailscaleBannerButton = new Button(this);
        tailscaleBannerButton.setAllCaps(false);
        tailscaleBannerButton.setTextColor(COLOR_ACCENT);
        tailscaleBannerButton.setBackgroundColor(Color.TRANSPARENT);
        tailscaleBannerButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!TailscaleConnector.openTailscale(MainActivity.this)) {
                    Toast.makeText(MainActivity.this,
                            I18n.t("Impossible d'ouvrir Tailscale ni le Play Store."),
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        tailscaleBanner.addView(tailscaleBannerButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(tailscaleBanner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);

        dashboardView = new DashboardView(this);
        dashboardView.setListener(new DashboardView.Listener() {
            @Override public void onCameraTap() { goCamera(); }
            @Override public void onPhotoTap() { takePhoto(); }
            @Override public void onCommand(String action) { handleCommand(action); }
            @Override public void onToolheadTap(int head) { showToolheadPanel(head); }
            @Override public void onPrintProjectTap() { goMakerWorld(); }
        });
        dashboardView.mirrorView().setListener(new RemoteScreenView.Listener() {
            @Override public void onOpenFirmwareConfig() { openFirmwareConfig(); }
        });
        dashboardView.mirrorView().setServerUrl(serverUrl);
        // Miroir intégré au tableau de bord : cadence réduite pour ne
        // pas affamer données + caméra sur un lien lent.
        dashboardView.mirrorView().setFramePeriodMs(700);
        quickControlsView = new QuickControlsView(this);
        quickControlsView.setServerUrl(serverUrl);
        dashboardView.setQuickControlsView(quickControlsView);
        configureDashboardCamera();
        dashboardScroll = new ScrollView(this);
        dashboardScroll.setFillViewport(true);
        dashboardScroll.setBackgroundColor(COLOR_BG);
        dashboardScroll.addView(dashboardView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(dashboardScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        webView = new WebView(this);
        webView.setBackgroundColor(COLOR_BG);
        webView.setVisibility(View.GONE);
        content.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        screenView = new RemoteScreenView(this, true);
        screenView.setListener(new RemoteScreenView.Listener() {
            @Override public void onOpenFirmwareConfig() { openFirmwareConfig(); }
        });
        screenView.setServerUrl(serverUrl);
        screenView.setVisibility(View.GONE);
        content.addView(screenView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        filesView = new FilesView(this);
        filesView.setServerUrl(serverUrl);
        filesView.setListener(new FilesView.Listener() {
            @Override public void onPrintStarted(String filename) { goHome(); }
        });
        filesView.setVisibility(View.GONE);
        content.addView(filesView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        aceView = new MultiAceNativeView(this);
        aceView.setServerUrl(serverUrl);
        aceView.setListener(new MultiAceNativeView.Listener() {
            @Override public void onOpenWebPage() { goWebMultiAce(); }
            @Override public void onOpenMySpools() { showMySpools(); }
            @Override public void onOpenFirmwareConfig() {
                openFirmwareConfig();
            }
            @Override public void onOpenFluidd() { openFluidd(); }
            @Override public void onStateJson(String json) {
                // Cache partagé : l'Accueil affiche les couleurs des
                // têtes sans relire l'état tout de suite.
                lastAceStateJson = json;
                lastAceFetchAt = System.currentTimeMillis();
                aceFetchIntervalMs = 10000;
            }
            @Override public void onAvailability(int availability) {
                recordMultiAceAvailability(availability);
            }
        });
        // MultiAceNativeView est un contenu long (cartes ACE et
        // emplacements) prévu pour un ScrollView, comme DashboardView :
        // sans cette enveloppe, tout ce qui dépasse la hauteur de
        // l'écran est coupé et inaccessible (bug v4.2, « on peut pas
        // défiler »). fillViewport : fond plein écran quand le contenu
        // est court ; marge basse dans la vue pour dégager le dernier
        // emplacement et le bouton page web de la navigation du bas.
        aceScroll = new ScrollView(this);
        aceScroll.setFillViewport(true);
        aceScroll.setBackgroundColor(COLOR_BG);
        aceScroll.addView(aceView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        aceScroll.setVisibility(View.GONE);
        content.addView(aceScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        normalHeadsView = new NormalHeadsView(this);
        normalHeadsView.setListener(new NormalHeadsView.Listener() {
            @Override public void onHeadTap(int head) {
                showToolheadPanel(head);
            }
            @Override public void onChooseColor(int head) {
                if (toolheadStateReady(head)) {
                    chooseMaterialThenColor(head,
                            ToolheadFilamentLogic.ACTION_DECLARE);
                }
            }
            @Override public void onLoadHead(int head) {
                if (toolheadStateReady(head)) {
                    chooseMaterialThenColor(head,
                            ToolheadFilamentLogic.ACTION_LOAD);
                }
            }
            @Override public void onUnloadHead(int head) {
                if (toolheadStateReady(head)) {
                    confirmToolheadUnload(head);
                }
            }
            @Override public void onOpenFirmwareConfig() {
                openFirmwareConfig();
            }
            @Override public void onOpenFluidd() { openFluidd(); }
        });
        normalHeadsScroll = new ScrollView(this);
        normalHeadsScroll.setFillViewport(true);
        normalHeadsScroll.setBackgroundColor(COLOR_BG);
        normalHeadsScroll.addView(normalHeadsView,
                new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        normalHeadsScroll.setVisibility(View.GONE);
        content.addView(normalHeadsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        historyView = new HistoryView(this);
        historyView.setServerUrl(serverUrl);
        historyView.setVisibility(View.GONE);
        content.addView(historyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Écrans v5.0 (menu Plus) : photos/timelapses, firmware,
        // entretien. Chacun est un ScrollView plein cadre.
        mediaView = new MediaView(this);
        mediaView.setListener(new MediaView.Listener() {
            @Override public void onPhotoTap() { takePhoto(); }
        });
        mediaView.setVisibility(View.GONE);
        content.addView(mediaView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        firmwareView = new FirmwareView(this);
        firmwareView.setListener(new FirmwareView.Listener() {
            @Override public void onEnableAlerts() {
                requestNotificationPermissionIfNeeded();
            }
        });
        firmwareView.setVisibility(View.GONE);
        content.addView(firmwareView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        maintenanceView = new MaintenanceView(this);
        maintenanceView.setServerUrl(serverUrl);
        maintenanceView.setVisibility(View.GONE);
        content.addView(maintenanceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // MakerWorld → U1 (v8.0, menu Plus).
        makerView = new MakerWorldView(this);
        makerView.setServerUrl(serverUrl);
        makerView.setListener(new MakerWorldView.Listener() {
            @Override public void onOpenMakerWorld(String url) {
                openMakerWorldPage(url);
            }
            @Override public void onImportFile(boolean gcode) {
                startImportFile(gcode);
            }
            @Override public void onImportLatestDownload() {
                importLatestDownload();
            }
            @Override public void onOpenWebMultiAce() { goWebMultiAce(); }
            @Override public void onPrintStarted(String filename) { goHome(); }
            @Override public void onDeclaredSaved(int head, String color,
                                                  String material) {
                saveDeclared(head, color, material);
            }
        });
        makerView.setVisibility(View.GONE);
        content.addView(makerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        errorView = buildErrorView();
        errorView.setVisibility(View.GONE);
        content.addView(errorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Bouton photo flottant, visible seulement sur l'écran
        // caméra plein écran (v5.0).
        cameraPhotoButton = new Button(this);
        cameraPhotoButton.setText("Photo");
        cameraPhotoButton.setAllCaps(false);
        cameraPhotoButton.setTextColor(COLOR_TEXT);
        cameraPhotoButton.setTypeface(Typeface.DEFAULT_BOLD);
        android.graphics.drawable.GradientDrawable photoBg =
                new android.graphics.drawable.GradientDrawable();
        photoBg.setColor(Color.argb(210, 18, 38, 31));
        photoBg.setCornerRadius(dp(12));
        cameraPhotoButton.setBackground(photoBg);
        cameraPhotoButton.setPadding(dp(18), dp(10), dp(18), dp(10));
        cameraPhotoButton.setContentDescription(
                I18n.t("Prendre une photo de la caméra"));
        cameraPhotoButton.setVisibility(View.GONE);
        cameraPhotoButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { takePhoto(); }
        });
        FrameLayout.LayoutParams photoParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        photoParams.gravity = Gravity.BOTTOM | Gravity.END;
        photoParams.setMargins(0, 0, dp(16), dp(16));
        content.addView(cameraPhotoButton, photoParams);

        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Navigation en bas : icône au-dessus du libellé, grandes zones tactiles.
        bottomNavView = buildBottomNav();
        root.addView(bottomNavView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    /** Respecte barre de statut et barre de navigation système (edge-to-edge). */
    private void applySystemInsets(final View root) {
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars());
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                } else {
                    v.setPadding(insets.getSystemWindowInsetLeft(),
                            insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(),
                            insets.getSystemWindowInsetBottom());
                }
                return insets;
            }
        });
    }

    private View buildBottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(COLOR_BAR);
        nav.setPadding(dp(4), dp(6), dp(4), dp(6));
        navItems.clear();
        nav.addView(navItem(R.drawable.ic_nav_home, I18n.t("Accueil"), 0,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goHome(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_screen, I18n.t("Imprimante"), 1,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goPrinter(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_files, I18n.t("Fichiers"), 2,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goFiles(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_multiace, "MultiACE", 3,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goMultiAce(); }
                }));
        // v9.8 : Trancher (MakerWorld → U1) en accès direct à
        // la place de l'ancien onglet Caméra. La caméra reste
        // sur l'Accueil (WebRTC, plein écran et photo au toucher
        // de la carte) et via le widget.
        nav.addView(navItem(R.drawable.ic_nav_slicer, I18n.t("Trancher"), 4,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goMakerWorld(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_more, I18n.t("Plus"), 5,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showMoreMenu(); }
                }));
        updateNavState();
        return nav;
    }

    private View navItem(int iconRes, String label, final int index,
                         View.OnClickListener listener) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(4), dp(6), dp(4), dp(6));
        item.setClickable(true);
        item.setFocusable(true);
        item.setContentDescription(label);
        item.setOnClickListener(listener);

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setContentDescription(null);
        item.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));

        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(11);
        text.setSingleLine(true);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(3), 0, 0);
        item.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        navItems.add(item);
        return itemWithWeight(item);
    }

    private View itemWithWeight(LinearLayout item) {
        item.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return item;
    }

    /** Onglet actif en accent sur fond arrondi, les autres en gris. */
    private void updateNavState() {
        for (int i = 0; i < navItems.size(); i++) {
            LinearLayout item = navItems.get(i);
            boolean active = i == activeNavIndex;
            int color = active ? COLOR_ACCENT : COLOR_MUTED;
            ImageView icon = (ImageView) item.getChildAt(0);
            TextView text = (TextView) item.getChildAt(1);
            icon.setImageTintList(ColorStateList.valueOf(color));
            text.setTextColor(color);
            text.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (active) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.rgb(10, 46, 36));
                bg.setCornerRadius(dp(16));
                item.setBackground(bg);
            } else {
                item.setBackgroundColor(Color.TRANSPARENT);
            }
        }
    }

    private LinearLayout buildErrorView() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setBackgroundColor(COLOR_BG);
        layout.setPadding(dp(32), dp(32), dp(32), dp(32));

        errorHeading = new TextView(this);
        errorHeading.setText(I18n.t("Impossible de joindre l'imprimante"));
        errorHeading.setTextColor(COLOR_TEXT);
        errorHeading.setTextSize(20);
        errorHeading.setTypeface(Typeface.DEFAULT_BOLD);
        errorHeading.setGravity(Gravity.CENTER);
        layout.addView(errorHeading);

        errorMessage = new TextView(this);
        errorMessage.setTextColor(COLOR_MUTED);
        errorMessage.setTextSize(15);
        errorMessage.setGravity(Gravity.CENTER);
        errorMessage.setPadding(0, dp(16), 0, dp(24));
        layout.addView(errorMessage);

        Button retry = new Button(this);
        retry.setText(I18n.t("Réessayer"));
        retry.setAllCaps(false);
        retry.setTextColor(Color.BLACK);
        retry.setBackgroundColor(COLOR_ACCENT);
        retry.setPadding(dp(28), dp(12), dp(28), dp(12));
        retry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { reload(); }
        });
        layout.addView(retry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Repli proposé uniquement si le flux caméra a échoué :
        // WebRTC -> MJPEG -> page du service caméra.
        cameraFallbackButton = new Button(this);
        cameraFallbackButton.setText(I18n.t("Ouvrir le flux MJPEG"));
        cameraFallbackButton.setAllCaps(false);
        cameraFallbackButton.setTextColor(COLOR_TEXT);
        cameraFallbackButton.setBackgroundColor(Color.TRANSPARENT);
        cameraFallbackButton.setVisibility(View.GONE);
        cameraFallbackButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goCameraFallback(); }
        });
        LinearLayout.LayoutParams fallbackParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fallbackParams.topMargin = dp(8);
        layout.addView(cameraFallbackButton, fallbackParams);

        errorSettingsButton = new Button(this);
        errorSettingsButton.setText(I18n.t("Vérifier l'adresse du serveur"));
        errorSettingsButton.setAllCaps(false);
        errorSettingsButton.setTextColor(COLOR_TEXT);
        errorSettingsButton.setBackgroundColor(Color.TRANSPARENT);
        errorSettingsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (makerWorldMode) {
                    hideError();
                    goMakerWorld();
                } else {
                    showSettings();
                }
            }
        });
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsParams.topMargin = dp(12);
        layout.addView(errorSettingsButton, settingsParams);

        return layout;
    }

    private void showError(String detail) {
        mainFrameFailed = true;
        progressBar.setVisibility(View.GONE);
        if (makerWorldMode) {
            // Un échec MakerWorld n'est jamais un échec
            // imprimante : ni Wi-Fi, ni Tailscale, ni réglage
            // d'adresse. L'adresse imprimante n'est pas touchée.
            errorHeading.setText(I18n.t("Impossible d’ouvrir MakerWorld"));
            errorMessage.setText(
                    I18n.t("Le site de modèles ne répond pas pour le moment. ")
                            + I18n.t("Ton imprimante et son adresse ne sont pas en cause.\n\n")
                            + I18n.t("Adresse : ")
                            + (makerWorldUrl == null ? "" : makerWorldUrl)
                            + (detail == null || detail.isEmpty()
                                    ? "" : "\n\n" + detail));
            errorSettingsButton.setText(I18n.t("Retour à Trancher"));
            cameraFallbackButton.setVisibility(View.GONE);
            boolean webTab = currentTab == TAB_WEB || currentTab == TAB_CAMERA;
            errorView.setVisibility(webTab ? View.VISIBLE : View.GONE);
            if (webTab) {
                webView.setVisibility(View.INVISIBLE);
            }
            return;
        }
        errorHeading.setText(I18n.t("Impossible de joindre l'imprimante"));
        errorSettingsButton.setText(I18n.t("Vérifier l'adresse du serveur"));
        errorMessage.setText(
                I18n.t("Vérifie que le téléphone est sur le même réseau Wi-Fi que ")
                        + I18n.t("l'imprimante (ou que Tailscale est connecté) et que ")
                        + I18n.t("l'imprimante est allumée.\n\n")
                        + I18n.t("Adresse : ") + currentUrl
                        + (detail == null || detail.isEmpty() ? "" : "\n\n" + detail));
        boolean webrtcFailed = currentUrl != null
                && currentUrl.equals(ServerConfig.cameraLiveUrl(serverUrl));
        boolean mjpegFailed = currentUrl != null
                && currentUrl.equals(ServerConfig.cameraMjpegUrl(serverUrl));
        if (webrtcFailed) {
            cameraFallbackButton.setText(I18n.t("Ouvrir le flux MJPEG"));
        } else if (mjpegFailed) {
            cameraFallbackButton.setText(I18n.t("Ouvrir la page caméra"));
        }
        cameraFallbackButton.setVisibility(
                (webrtcFailed || mjpegFailed) ? View.VISIBLE : View.GONE);
        boolean webTab = currentTab == TAB_WEB || currentTab == TAB_CAMERA;
        errorView.setVisibility(webTab ? View.VISIBLE : View.GONE);
        if (webTab) {
            webView.setVisibility(View.INVISIBLE);
        }
    }

    private void hideError() {
        errorView.setVisibility(View.GONE);
        if (currentTab == TAB_WEB || currentTab == TAB_CAMERA) {
            webView.setVisibility(View.VISIBLE);
        }
    }


    // ------------------------------------------- Caméra Accueil (WebRTC)

    /**
     * Aperçu caméra de l'Accueil : flux WebRTC intégré à la carte
     * (v3.2, demande Fabrice : les snapshots laggaient). Depuis la
     * v4.2, le WebRTC est le comportement normal et persistant :
     * chargé en premier à chaque affichage de l'Accueil, retenté
     * automatiquement après tout échec ; le snapshot n'est qu'un
     * repli temporaire (voir HomeCameraPolicy). Avant, un seul échec
     * transitoire (démarrage avant Tailscale, chargement annulé en
     * quittant l'onglet, hoquet 5G) verrouillait l'Accueil en
     * snapshot pour toute la session.
     */
    private void configureDashboardCamera() {
        WebView view = dashboardView.cameraWebView();
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        view.setWebChromeClient(new WebChromeClient());
        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v,
                                                   WebResourceRequest request) {
                // Le player ne doit jamais naviguer ailleurs dans la carte.
                return !ServerConfig.isSameHost(serverUrl, request.getUrl());
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (isCurrentHomeCameraPage(url)) {
                    injectCameraCardCss(v);
                }
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest request,
                                        WebResourceError error) {
                // Frame principale de la tentative courante seulement :
                // les erreurs de ressources secondaires, les chargements
                // annulés en quittant l'onglet (about:blank) et les
                // callbacks périmés ne doivent jamais faire basculer
                // l'aperçu en snapshot.
                if (request.isForMainFrame()
                        && isCurrentHomeCameraPage(
                                String.valueOf(request.getUrl()))) {
                    onHomeCameraPageError();
                }
            }

            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() >= 400
                        && isCurrentHomeCameraPage(
                                String.valueOf(request.getUrl()))) {
                    onHomeCameraPageError();
                }
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler handler,
                                           SslError error) {
                handler.cancel();
                if (isCurrentHomeCameraPage(error.getUrl())) {
                    onHomeCameraPageError();
                }
            }
        });
    }

    /**
     * True si l'URL concerne la tentative WebRTC courante, Accueil
     * visible au premier plan. Tout le reste est périmé : session
     * coupée, onglet quitté, arrière-plan, ancien profil.
     */
    private boolean isCurrentHomeCameraPage(String url) {
        return activityResumed && currentTab == TAB_HOME
                && homeCameraLoadedUrl != null && url != null
                && (homeCameraLoadedUrl.equals(url)
                        || url.startsWith(homeCameraLoadedUrl + "?")
                        || url.startsWith(homeCameraLoadedUrl + "#"));
    }

    private boolean homeCameraVisible() {
        return activityResumed && currentTab == TAB_HOME
                && dashboardView != null && serverUrl != null;
    }

    /**
     * Vidéo plein cadre dans la carte : fond noir, aucun défilement,
     * aucun contrôle du player, autoplay muet. Un MutationObserver
     * rattrape la balise vidéo créée après coup par le player WebRTC.
     */
    private void injectCameraCardCss(WebView view) {
        String js = "(function(){"
                + "var st=document.createElement('style');"
                + "st.textContent='html,body{margin:0!important;padding:0!important;"
                + "background:#000!important;height:100%!important;"
                + "overflow:hidden!important}"
                + "video{position:fixed!important;inset:0!important;"
                + "width:100vw!important;height:100vh!important;"
                + "object-fit:cover!important;background:#000!important;"
                + "z-index:9999!important}';"
                + "(document.head||document.documentElement).appendChild(st);"
                + "function fix(){document.querySelectorAll('video').forEach("
                + "function(v){v.muted=true;v.autoplay=true;v.controls=false;"
                + "v.setAttribute('playsinline','');"
                + "if(v.paused&&v.play){var p=v.play();"
                + "if(p&&p.catch){p.catch(function(){});}}});}"
                + "fix();"
                + "new MutationObserver(fix).observe(document.documentElement,"
                + "{childList:true,subtree:true});"
                + "})();";
        view.evaluateJavascript(js, null);
    }

    /**
     * Accueil visible : charge toujours le WebRTC en premier. Si le
     * flux est déjà en cours/en lecture et qu'on ne force pas, on ne
     * recharge pas (pas de double session). force = ↻ manuel.
     */
    private void startHomeCamera() {
        startHomeCamera(false);
    }

    private void startHomeCamera(boolean force) {
        if (!homeCameraVisible()) {
            return;
        }
        WebView view = dashboardView.cameraWebView();
        view.onResume();
        HomeCameraPolicy.Action action = homeCameraPolicy.onShow(
                System.currentTimeMillis(), force);
        if (action == HomeCameraPolicy.Action.LOAD_WEBRTC) {
            loadHomeCameraWebRtc();
        } else {
            updateHomeCameraIndicator();
            scheduleHomeCameraWatchdog();
        }
    }

    /** Charge /webcam/webrtc dans la carte et arme la surveillance. */
    private void loadHomeCameraWebRtc() {
        cancelHomeCameraTimers();
        stopSnapshotPreviewThread();
        dashboardView.setCameraFallbackVisible(false);
        String url = ServerConfig.cameraLiveUrl(serverUrl);
        homeCameraLoadedUrl = url;
        homeCameraLastVideoTime = -1;
        homeCameraLastVideoProgressAt = System.currentTimeMillis();
        WebView view = dashboardView.cameraWebView();
        view.onResume();
        view.loadUrl(url);
        updateHomeCameraIndicator();
        scheduleHomeCameraWatchdog();
    }

    /**
     * Coupe proprement la session WebRTC de la carte hors Accueil /
     * arrière-plan : pas de session fantôme, pas de lien consommé,
     * et jamais deux sessions avec l'onglet Caméra plein écran.
     * L'état est réarmé : au retour, le WebRTC repart en premier.
     */
    private void stopHomeCamera() {
        homeCameraPolicy.onHide();
        cancelHomeCameraTimers();
        stopSnapshotPreviewThread();
        if (dashboardView == null) {
            homeCameraLoadedUrl = null;
            return;
        }
        WebView view = dashboardView.cameraWebView();
        if (homeCameraLoadedUrl != null) {
            // Null avant about:blank : l'erreur du chargement annulé
            // sera reconnue comme périmée et ignorée.
            homeCameraLoadedUrl = null;
            view.loadUrl("about:blank");
        }
        dashboardView.setCameraFallbackVisible(false);
        updateHomeCameraIndicator();
        view.onPause();
    }

    /**
     * Échec de chargement de la page WebRTC : nouvel essai de page
     * après un court délai (cas typique : VPN pas encore monté), puis
     * repli snapshot temporaire après échecs répétés, toujours avec
     * retour automatique au WebRTC.
     */
    private void onHomeCameraPageError() {
        HomeCameraPolicy.Action action = homeCameraPolicy.onPageError(
                System.currentTimeMillis());
        if (action == HomeCameraPolicy.Action.SCHEDULE_PAGE_RETRY) {
            homeCameraLoadedUrl = null;
            dashboardView.cameraWebView().loadUrl("about:blank");
            updateHomeCameraIndicator();
            scheduleHomeCameraRetry(homeCameraPolicy.pageRetryDelayMs());
        } else if (action
                == HomeCameraPolicy.Action.SHOW_SNAPSHOT_AND_SCHEDULE_RETRY) {
            enterHomeCameraSnapshotFallback();
        }
    }

    /** Snapshot temporaire + retour WebRTC programmé. Jamais permanent. */
    private void enterHomeCameraSnapshotFallback() {
        cancelHomeCameraTimers();
        homeCameraLoadedUrl = null;
        dashboardView.setCameraFallbackVisible(true);
        dashboardView.cameraWebView().loadUrl("about:blank");
        updateHomeCameraIndicator();
        ensureSnapshotPreviewThread();
        scheduleHomeCameraRetry(homeCameraPolicy.fallbackRetryDelayMs());
    }

    private void scheduleHomeCameraRetry(long delayMs) {
        homeCameraHandler.removeCallbacks(homeCameraRetryRunnable);
        homeCameraHandler.postDelayed(homeCameraRetryRunnable, delayMs);
    }

    private final Runnable homeCameraRetryRunnable = new Runnable() {
        @Override public void run() {
            if (!homeCameraVisible()) {
                return;
            }
            HomeCameraPolicy.Action action = homeCameraPolicy.onRetryDue(
                    System.currentTimeMillis());
            if (action == HomeCameraPolicy.Action.LOAD_WEBRTC) {
                loadHomeCameraWebRtc();
            }
        }
    };

    /**
     * Surveillance du flux : vérifie toutes les 2,5 s que la vidéo
     * joue réellement (readyState, pause, horloge qui avance). Une
     * lenteur de démarrage (5G + Tailscale) ne fait rien basculer
     * avant le délai de grâce de 30 s ; un flux figé depuis 30 s est
     * rechargé. Aucun trafic réseau ajouté : lecture locale du DOM.
     */
    private void scheduleHomeCameraWatchdog() {
        homeCameraHandler.removeCallbacks(homeCameraWatchdogRunnable);
        if (homeCameraPolicy.mode() == HomeCameraPolicy.Mode.WEBRTC_LOADING
                || homeCameraPolicy.mode() == HomeCameraPolicy.Mode.WEBRTC_LIVE) {
            homeCameraHandler.postDelayed(homeCameraWatchdogRunnable, 2500L);
        }
    }

    private final Runnable homeCameraWatchdogRunnable = new Runnable() {
        @Override public void run() {
            if (!homeCameraVisible() || homeCameraLoadedUrl == null) {
                return;
            }
            final int generation = homeCameraPolicy.generation();
            String js = "(function(){var v=document.querySelector('video');"
                    + "if(!v)return '0,1,0,0';"
                    + "v.muted=true;"
                    + "if(v.paused&&v.play){var p=v.play();"
                    + "if(p&&p.catch){p.catch(function(){});}}"
                    + "return [v.readyState,v.paused?1:0,v.videoWidth,"
                    + "v.currentTime].join(',');})()";
            dashboardView.cameraWebView().evaluateJavascript(js,
                    new ValueCallback<String>() {
                        @Override public void onReceiveValue(String value) {
                            onHomeCameraVideoSample(generation, value);
                        }
                    });
            scheduleHomeCameraWatchdog();
        }
    };

    private void onHomeCameraVideoSample(int generation, String value) {
        if (!homeCameraVisible() || homeCameraLoadedUrl == null
                || generation != homeCameraPolicy.generation()) {
            return;
        }
        long now = System.currentTimeMillis();
        int readyState = 0;
        boolean paused = true;
        int videoWidth = 0;
        double currentTime = 0;
        try {
            String cleaned = value == null ? ""
                    : value.replace("\"", "").trim();
            String[] parts = cleaned.split(",");
            if (parts.length == 4) {
                readyState = Integer.parseInt(parts[0].trim());
                paused = "1".equals(parts[1].trim());
                videoWidth = Integer.parseInt(parts[2].trim());
                currentTime = Double.parseDouble(parts[3].trim());
            }
        } catch (Exception ignored) {
            // Échantillon illisible : traité comme vidéo pas encore prête.
        }
        boolean live = HomeCameraPolicy.isVideoLive(readyState, paused,
                videoWidth, currentTime, homeCameraLastVideoTime);
        if (currentTime > homeCameraLastVideoTime + 0.05) {
            homeCameraLastVideoProgressAt = now;
        }
        if (currentTime >= 0) {
            homeCameraLastVideoTime = currentTime;
        }
        if (live) {
            boolean wasLive = homeCameraPolicy.mode()
                    == HomeCameraPolicy.Mode.WEBRTC_LIVE;
            homeCameraPolicy.onVideoLive();
            if (!wasLive) {
                updateHomeCameraIndicator();
            }
            return;
        }
        if (homeCameraPolicy.mode() == HomeCameraPolicy.Mode.WEBRTC_LOADING) {
            HomeCameraPolicy.Action action =
                    homeCameraPolicy.onVideoStartTimeout(now);
            if (action
                    == HomeCameraPolicy.Action.SHOW_SNAPSHOT_AND_SCHEDULE_RETRY) {
                enterHomeCameraSnapshotFallback();
            }
        } else if (homeCameraPolicy.mode()
                == HomeCameraPolicy.Mode.WEBRTC_LIVE
                && now - homeCameraLastVideoProgressAt
                        >= HomeCameraPolicy.VIDEO_START_GRACE_MS) {
            // Flux figé depuis 30 s : recharger le WebRTC d'abord,
            // le snapshot ne vient qu'après échecs répétés.
            onHomeCameraPageError();
        }
    }

    private void cancelHomeCameraTimers() {
        homeCameraHandler.removeCallbacks(homeCameraRetryRunnable);
        homeCameraHandler.removeCallbacks(homeCameraWatchdogRunnable);
    }

    private void updateHomeCameraIndicator() {
        if (dashboardView == null) {
            return;
        }
        dashboardView.setCameraStreamState(homeCameraPolicy.label(),
                homeCameraPolicy.mode() == HomeCameraPolicy.Mode.WEBRTC_LIVE,
                homeCameraPolicy.isFallback());
    }

    /** Démarre le flux snapshot de repli si l'Accueil est visible. */
    private void ensureSnapshotPreviewThread() {
        synchronized (this) {
            if (dashboardRunning && cameraThread == null) {
                final int generation = dashboardGeneration;
                cameraThread = new Thread(new Runnable() {
                    @Override public void run() { cameraLoop(generation); }
                }, "multiace-camera-preview");
                cameraThread.start();
            }
        }
    }

    private void stopSnapshotPreviewThread() {
        synchronized (this) {
            disconnectQuietly(cameraConnection);
            if (cameraThread != null) {
                cameraThread.interrupt();
                cameraThread = null;
            }
        }
    }

    // ------------------------------------------------------------- WebView

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(false);
        // L'interface locale peut mélanger HTTP (webcam, websockets) et HTTPS.
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        defaultUserAgent = WebSettings.getDefaultUserAgent(this);
        String ua = settings.getUserAgentString();
        if (ua != null && !ua.contains("U1Home-Android/4.2")) {
            ua = ua + " U1Home-Android/4.2";
            settings.setUserAgentString(ua);
        }
        printerUserAgent = ua;

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNavigation(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                mainFrameFailed = false;
                progressBar.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progressBar.setVisibility(View.GONE);
                CookieManager.getInstance().flush();
                if (makerWorldMode) {
                    // MakerWorld peut répondre un JSON passerelle
                    // brut (504) en page principale : ne jamais le
                    // montrer, réessayer ou écran d'erreur propre.
                    checkMakerWorldRawBody(view);
                    return;
                }
                if (!mainFrameFailed) {
                    hideError();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame()) {
                    showError(I18n.t("Erreur réseau : ") + error.getDescription());
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (!request.isForMainFrame()
                        || response.getStatusCode() < 400) {
                    return;
                }
                if (makerWorldMode
                        && scheduleMakerWorldRetry(
                                response.getStatusCode())) {
                    return;
                }
                showError(I18n.t("Le serveur a répondu avec le code ")
                        + response.getStatusCode() + ".");
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                showError(I18n.t("Erreur de certificat SSL, connexion refusée par sécurité."));
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                             ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;

                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                String[] acceptTypes = params.getAcceptTypes();
                if (acceptTypes != null && acceptTypes.length == 1
                        && acceptTypes[0] != null && !acceptTypes[0].isEmpty()) {
                    intent.setType(acceptTypes[0]);
                } else {
                    intent.setType("*/*");
                    if (acceptTypes != null && acceptTypes.length > 1) {
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes);
                    }
                }
                if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try {
                    startActivityForResult(intent, REQUEST_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    Toast.makeText(MainActivity.this,
                            I18n.t("Aucune application pour choisir un fichier."),
                            Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                if (makerWorldMode && url != null
                        && (url.startsWith("https://") || url.startsWith("http://"))) {
                    // Téléchargement depuis la page officielle
                    // MakerWorld : récupéré dans
                    // la bibliothèque de
                    // l'app avec les cookies de session de la WebView
                    // (connexion faite par l'utilisateur lui-même).
                    downloadModelFile(url, userAgent,
                            contentDisposition, mimeType);
                    return;
                }
                if (url != null && url.startsWith("blob:")) {
                    Toast.makeText(MainActivity.this,
                            I18n.t("Ce téléchargement n'est pas pris en charge dans l'application."),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                openExternal(Uri.parse(url));
            }
        });
    }

    /**
     * 503/504 du site de modèles : réessai automatique borné
     * (1,5 s / 3 s / 6 s), page d'erreur propre ensuite.
     */
    private boolean scheduleMakerWorldRetry(int statusCode) {
        long delay = MakerWorldLogic.makerWorldRetryDelayMs(
                statusCode, modelRetryAttempts);
        if (delay < 0 || makerWorldUrl == null) {
            return false;
        }
        modelRetryAttempts++;
        mainFrameFailed = true;
        hideError();
        webView.setVisibility(View.INVISIBLE);
        progressBar.setVisibility(View.VISIBLE);
        Toast.makeText(this,
                I18n.t("Le site de modèles répond lentement, nouvel essai…"),
                Toast.LENGTH_SHORT).show();
        cancelMakerWorldRetry();
        final String url = makerWorldUrl;
        modelRetryRunnable = new Runnable() {
            @Override public void run() {
                if (makerWorldMode && url.equals(makerWorldUrl)) {
                    mainFrameFailed = false;
                    webView.setVisibility(View.VISIBLE);
                    webView.loadUrl(url);
                }
            }
        };
        modelRetryHandler.postDelayed(modelRetryRunnable, delay);
        return true;
    }

    private void cancelMakerWorldRetry() {
        if (modelRetryRunnable != null) {
            modelRetryHandler.removeCallbacks(modelRetryRunnable);
            modelRetryRunnable = null;
        }
    }

    /** JSON passerelle brut en page principale : réessai ou erreur propre. */
    private void checkMakerWorldRawBody(WebView view) {
        view.evaluateJavascript(
                "(document.body?document.body.innerText:'').slice(0,2000)",
                new ValueCallback<String>() {
                    @Override public void onReceiveValue(String value) {
                        if (!makerWorldMode) {
                            return;
                        }
                        String text = value == null ? "" : value;
                        if (text.length() >= 2
                                && text.startsWith("\"")
                                && text.endsWith("\"")) {
                            text = text.substring(1, text.length() - 1)
                                    .replace("\\\"", "\"")
                                    .replace("\\n", "\n");
                        }
                        if (MakerWorldLogic
                                .isTransientMakerWorldBody(text)) {
                            if (!scheduleMakerWorldRetry(504)) {
                                showError(I18n.t(
                                        "Le serveur a répondu avec le code ")
                                        + "504.");
                            }
                            return;
                        }
                        if (!mainFrameFailed) {
                            modelRetryAttempts = 0;
                            hideError();
                        }
                    }
                });
    }

    /** Même hôte que le serveur configuré : rester dans la WebView. Sinon navigateur. */
    private boolean handleNavigation(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || scheme.equals("about") || scheme.equals("data")
                || scheme.equals("blob") || scheme.equals("javascript")) {
            return false;
        }
        if (scheme.equals("http") || scheme.equals("https")) {
            String host = uri.getHost();
            if (makerWorldMode && scheme.equals("https")) {
                // Page officielle MakerWorld et ses
                // redirections de connexion : rester dans
                // la WebView pour que la session serve au téléchargement.
                return false;
            }
            if (host != null && host.equalsIgnoreCase(ServerConfig.hostOf(serverUrl))) {
                return false;
            }
            openExternal(uri);
            return true;
        }
        // tel:, mailto:, intent:, etc. : déléguer au système.
        openExternal(uri);
        return true;
    }

    private void openExternal(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, I18n.t("Aucune application pour ouvrir ce lien."),
                    Toast.LENGTH_LONG).show();
        }
    }

    // -------------------------------------------------------------- Actions

    /** Onglet Accueil : tableau de bord natif. */
    private boolean multiAceAbsent() {
        return MultiAceAvailabilityLogic.showNormalHeads(
                multiAceAvailability);
    }

    private void recordMultiAceAvailability(int candidate) {
        setMultiAceAvailability(multiAceTracker.record(candidate));
    }

    private void setMultiAceAvailability(final int availability) {
        if (availability == MultiAceAvailabilityLogic.UNKNOWN
                || availability == multiAceAvailability) return;
        multiAceAvailability = availability;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (navItems.size() > 3) {
                    LinearLayout item = navItems.get(3);
                    TextView text = (TextView) item.getChildAt(1);
                    String label = multiAceAbsent()
                            ? I18n.t("Têtes") : "MultiACE";
                    text.setText(label);
                    item.setContentDescription(label);
                }
                if (currentTab == TAB_MULTIACE) showTab(TAB_MULTIACE);
                else updatePolling();
            }
        });
    }

    private void goHome() {
        if (serverUrl != null) {
            showTab(TAB_HOME);
        }
    }

    private void goPrinter() {
        if (serverUrl != null) showTab(TAB_PRINTER);
    }

    private void goFiles() {
        if (serverUrl != null) {
            showTab(TAB_FILES);
        }
    }

    /** Onglet MultiACE natif (ACE, emplacements, commandes). */
    private void goMultiAce() {
        if (serverUrl != null) {
            showTab(TAB_MULTIACE);
        }
    }

    /** Page web MultiACE de l'imprimante (secours). */
    private void goWebMultiAce() {
        boolean wasMakerWorld = makerWorldMode;
        if (serverUrl != null) {
            showTab(TAB_WEB);
            if (wasMakerWorld || !serverUrl.equals(currentUrl)) {
                loadPage(serverUrl);
            }
        }
    }

    private void goHistory() {
        if (serverUrl != null) {
            showTab(TAB_HISTORY);
        }
    }

    private void goMedia() {
        if (serverUrl != null) {
            showTab(TAB_MEDIA);
        }
    }

    private void goFirmware() {
        if (serverUrl != null) {
            showTab(TAB_FIRMWARE);
        }
    }

    private void goMaintenance() {
        if (serverUrl != null) {
            showTab(TAB_MAINTENANCE);
        }
    }

    /** MakerWorld → U1 / Trancher (v9.8 : onglet bas direct, aussi dans Plus). */
    private void goMakerWorld() {
        if (serverUrl != null) {
            cancelMakerWorldRetry();
            makerWorldMode = false;
            makerWorldUrl = null;
            makerView.setServerUrl(serverUrl);
            makerView.setAceStateJson(lastAceStateJson);
            passDeclaredToMaker();
            showTab(TAB_MAKER);
            makerView.start();
        }
    }

    /** Page officielle dans la WebView (connexion par l'utilisateur). */
    private void openMakerWorldPage(String url) {
        // Routage séparé : cette URL va uniquement dans la WebView
        // du site de modèles. serverUrl/currentUrl (imprimante)
        // ne sont jamais écrasés, même depuis le menu Plus.
        makerWorldMode = true;
        makerWorldUrl = url;
        cancelMakerWorldRetry();
        modelRetryAttempts = 0;
        if (webView != null) {
            // UA Chrome Android complet, sans marqueurs WebView ni
            // suffixe U1Home (refus anti-robot 503). Cache contourné
            // pour ne pas resservir une page 503 périmée ; cookies
            // de session conservés (connexion déjà faite gardée).
            webView.getSettings().setUserAgentString(
                    MakerWorldLogic.chromeAndroidUserAgent(
                            defaultUserAgent));
            webView.getSettings().setCacheMode(
                    WebSettings.LOAD_NO_CACHE);
            webView.clearCache(true);
            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            cookies.setAcceptThirdPartyCookies(webView, true);
            cookies.flush();
        }
        showTab(TAB_WEB);
        hideError();
        webView.setVisibility(View.VISIBLE);
        webView.loadUrl(makerWorldUrl);
        Toast.makeText(this,
                I18n.t("Connecte-toi si le site le demande, choisis le profil de ")
                        + I18n.t("l’auteur puis touche Télécharger : le fichier ")
                        + I18n.t("arrivera dans U1 Home."),
                Toast.LENGTH_LONG).show();
    }

    /** Cherche le dernier modèle téléchargé et l'importe. */
    private void importLatestDownload() {
        // Import générique : dernier .3mf/.stl téléchargé (24 h).
        final long since = System.currentTimeMillis()
                - 24L * 60 * 60 * 1000;
        new Thread(new Runnable() {
            @Override public void run() {
                Uri found = null;
                String foundName = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        Uri collection = MediaStore.Downloads
                                .getContentUri(MediaStore.VOLUME_EXTERNAL);
                        String[] projection = {
                                MediaStore.Downloads._ID,
                                MediaStore.Downloads.DISPLAY_NAME,
                                MediaStore.Downloads.DATE_MODIFIED,
                                MediaStore.Downloads.SIZE};
                        Cursor cursor = getContentResolver().query(
                                collection, projection, null, null,
                                MediaStore.Downloads.DATE_MODIFIED
                                        + " DESC");
                        if (cursor != null) {
                            java.util.List<String> names =
                                    new ArrayList<>();
                            java.util.List<Long> modified =
                                    new ArrayList<>();
                            java.util.List<Long> sizes =
                                    new ArrayList<>();
                            java.util.List<Long> ids =
                                    new ArrayList<>();
                            while (cursor.moveToNext()
                                    && names.size() < 200) {
                                ids.add(cursor.getLong(0));
                                names.add(cursor.getString(1));
                                // DATE_MODIFIED en secondes.
                                modified.add(cursor.getLong(2) * 1000L);
                                sizes.add(cursor.getLong(3));
                            }
                            cursor.close();
                            String[] nameArray = names.toArray(
                                    new String[0]);
                            long[] modifiedArray = new long[names.size()];
                            long[] sizeArray = new long[names.size()];
                            for (int i = 0; i < names.size(); i++) {
                                modifiedArray[i] = modified.get(i);
                                sizeArray[i] = sizes.get(i);
                            }
                            long effectiveSince = since;
                            int index = MakerWorldLogic
                                    .newestDownloadedModelIndex(
                                            nameArray, modifiedArray,
                                            sizeArray, effectiveSince);
                            if (index >= 0) {
                                found = android.content.ContentUris
                                        .withAppendedId(collection,
                                                ids.get(index));
                                foundName = nameArray[index];
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Accès téléchargements refusé : repli manuel.
                }
                final Uri result = found;
                final String name = foundName;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (result != null) {
                            Toast.makeText(MainActivity.this,
                                    I18n.t("Fichier téléchargé trouvé : ")
                                            + name,
                                    Toast.LENGTH_LONG).show();
                            importUriToLibrary(result, false);
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(I18n.t(
                                            "Aucun fichier trouvé"))
                                    .setMessage(I18n.t(
                                            "Je n’ai pas vu de nouveau ")
                                            + I18n.t(".3mf ou .stl dans les ")
                                            + I18n.t("téléchargements. Choisis ")
                                            + I18n.t("le fichier, ou partage-le ")
                                            + I18n.t("depuis le navigateur vers ")
                                            + "U1 Home.")
                                    .setPositiveButton(I18n.t(
                                            "Choisir le fichier"),
                                            new android.content
                                                    .DialogInterface
                                                    .OnClickListener() {
                                                @Override public void
                                                onClick(android.content
                                                        .DialogInterface d,
                                                        int which) {
                                                    startImportFile(false);
                                                }
                                            })
                                    .setNegativeButton(I18n.t("Annuler"),
                                            null)
                                    .show();
                        }
                    }
                });
            }
        }, "multiace-download-scan").start();
    }


    /** Mes bobines : stock MultiACE par couleur, recherche, filtres, poids. */
    private void showMySpools() {
        if (multiAceAbsent()) {
            goMultiAce();
            return;
        }
        if (serverUrl == null) {
            showMySpoolsWith(lastAceStateJson, null);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                String json = lastAceStateJson;
                String orca = null;
                try {
                    json = httpGetText(AceStateParser.cacheBusted(
                            ServerConfig.multiaceStateUrl(serverUrl),
                            System.currentTimeMillis()), false);
                    lastAceStateJson = json;
                } catch (Exception ignored) { }
                try {
                    orca = httpGetText(ServerConfig.originOf(serverUrl)
                            + "/multiace/api/orca/spools", false);
                } catch (Exception ignored) { }
                try { httpGetText(ServerConfig.originOf(serverUrl)
                            + "/multiace/api/preflight/livedata", false);
                } catch (Exception ignored) { }
                final String shownJson = json;
                final String shownOrca = orca;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        showMySpoolsWith(shownJson, shownOrca);
                    }
                });
            }
        }, "multiace-tspool").start();
    }

    private void showMySpoolsWith(String aceJson, String orcaJson) {
        AceStateParser.State state = aceJson == null ? null
                : AceStateParser.parse(aceJson);
        final List<AceStateParser.Slot> slots =
                new ArrayList<AceStateParser.Slot>();
        slots.addAll(AceStateParser.extractTspools(aceJson));
        boolean fromTspool = !slots.isEmpty();
        if (!fromTspool && state != null) {
            for (AceStateParser.AceUnit ace : state.aces) {
                for (AceStateParser.Slot slot : ace.slots) {
                    if (!slot.isEmpty()) slots.add(slot);
                }
            }
        }
        AceStateParser.mergeOrcaSpoolWeights(slots, orcaJson);
        Collections.sort(slots, new Comparator<AceStateParser.Slot>() {
            @Override public int compare(AceStateParser.Slot a,
                                         AceStateParser.Slot b) {
                int c = a.color.compareToIgnoreCase(b.color);
                if (c != 0) return c;
                c = a.material.compareToIgnoreCase(b.material);
                if (c != 0) return c;
                c = a.aceIndex - b.aceIndex;
                return c != 0 ? c : a.slotIndex - b.slotIndex;
            }
        });
        final AceStateParser.State shownState = state;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setPadding(dp(18), dp(14), dp(18), dp(18));
        TextView title = new TextView(this);
        title.setText(I18n.t("Mes bobines"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        double totalGrams = 0;
        boolean anyGrams = false;
        for (AceStateParser.Slot slot : slots) {
            if (!Double.isNaN(slot.remainingGrams)) {
                totalGrams += slot.remainingGrams;
                anyGrams = true;
            }
        }
        TextView summary = new TextView(this);
        summary.setText(slots.size() + I18n.t(" bobines")
               
                + (anyGrams ? " · " + Math.round(totalGrams) + " g" : ""));
        summary.setTextColor(COLOR_ACCENT);
        summary.setTextSize(14);
        summary.setTypeface(Typeface.DEFAULT_BOLD);
        summary.setPadding(0, dp(4), 0, dp(10));
        root.addView(summary);
        final EditText search = new EditText(this);
        search.setHint(I18n.t("Rechercher une couleur, un matériau…"));
        search.setTextColor(COLOR_TEXT);
        search.setHintTextColor(COLOR_MUTED);
        search.setSingleLine(true);
        root.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final String[] filter = {""};
        LinearLayout filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filters.setPadding(0, dp(8), 0, dp(4));
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] renderHolder = new Runnable[1];
        String[] names = {"Tous", "PLA", "PETG", "ABS", "TPU"};
        for (final String name : names) {
            Button chip = new Button(this);
            chip.setText(I18n.t(name));
            chip.setAllCaps(false);
            chip.setTextSize(12);
            chip.setTextColor(COLOR_TEXT);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.rgb(18, 38, 31));
            bg.setCornerRadius(dp(18));
            bg.setStroke(dp(1), COLOR_ACCENT);
            chip.setBackground(bg);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    filter[0] = "Tous".equals(name) ? "" : name;
                    renderHolder[0].run();
                }
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (filters.getChildCount() > 0) cp.leftMargin = dp(6);
            filters.addView(chip, cp);
        }
        android.widget.HorizontalScrollView filterScroll =
                new android.widget.HorizontalScrollView(this);
        filterScroll.addView(filters);
        root.addView(filterScroll);
        root.addView(list);
        renderHolder[0] = new Runnable() {
            @Override public void run() {
                list.removeAllViews();
                String query = search.getText().toString().trim()
                        .toLowerCase(Locale.ROOT);
                int shown = 0;
                LinearLayout gridRow = null;
                int column = 0;
                for (AceStateParser.Slot slot : slots) {
                    String hay = (slot.material + " " + slot.brand + " "
                            + slot.subtype + " " + slot.color + " ACE "
                            + (shownState == null ? slot.aceIndex + 1
                                    : shownState.displayIndex(slot.aceIndex)))
                            .toLowerCase(Locale.ROOT);
                    if (!filter[0].isEmpty() && !slot.material
                            .toUpperCase(Locale.ROOT)
                            .startsWith(filter[0])) continue;
                    if (!query.isEmpty() && !hay.contains(query)) continue;
                    shown++;
                    if (column % 3 == 0) {
                        gridRow = new LinearLayout(MainActivity.this);
                        gridRow.setOrientation(LinearLayout.HORIZONTAL);
                        list.addView(gridRow);
                    }
                    column++;
                    LinearLayout card = new LinearLayout(MainActivity.this);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setGravity(Gravity.CENTER);
                    card.setPadding(dp(6), dp(10), dp(6), dp(10));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(Color.rgb(18, 38, 31));
                    bg.setCornerRadius(dp(14));
                    bg.setStroke(dp(1), Color.rgb(6, 95, 70));
                    card.setBackground(bg);
                    TextView small = new TextView(MainActivity.this);
                    small.setText(AcePhotoLogic.spoolName(slot.brand, slot.subtype, slot.material));
                    small.setTextColor(COLOR_TEXT); small.setTextSize(12);
                    small.setTypeface(Typeface.DEFAULT_BOLD);
                    small.setGravity(Gravity.CENTER); small.setMaxLines(2);
                    small.setPadding(0, 0, 0, dp(7));
                    card.addView(small);
                    View swatch = new View(MainActivity.this);
                    GradientDrawable sw = new GradientDrawable();
                    sw.setShape(GradientDrawable.OVAL);
                    int parsed = 0;
                    try { parsed = Color.parseColor(slot.color); }
                    catch (Exception ignored) { }
                    sw.setColor(parsed != 0 ? parsed : Color.rgb(90, 96, 108));
                    sw.setStroke(dp(2), Color.rgb(190, 196, 208));
                    swatch.setBackground(sw);
                    card.addView(swatch, new LinearLayout.LayoutParams(dp(58), dp(58)));
                    String quantity = AcePhotoLogic.quantityDetail(
                            slot.remainingPercent, slot.remainingGrams);
                    TextView weight = new TextView(MainActivity.this);
                    weight.setText(quantity.isEmpty() ? "—" : quantity);
                    weight.setTextColor(COLOR_TEXT); weight.setTextSize(14); weight.setSingleLine(true);
                    weight.setTypeface(Typeface.DEFAULT_BOLD);
                    weight.setGravity(Gravity.CENTER); weight.setPadding(0, dp(7), 0, 0);
                    card.addView(weight);
                    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cp.setMargins(dp(3), dp(6), dp(3), 0);
                    gridRow.addView(card, cp);
                }
                while (gridRow != null && column % 3 != 0) {
                    View spacer = new View(MainActivity.this);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
                    sp.setMargins(dp(3), dp(6), dp(3), 0);
                    gridRow.addView(spacer, sp); column++;
                }
                if (shown == 0) {
                    TextView empty = new TextView(MainActivity.this);
                    empty.setText(slots.isEmpty()
                            ? I18n.t("Aucune bobine lue. Ouvre MultiACE "
                                    + "pour relire l'état.")
                            : I18n.t("Aucune bobine pour ce filtre."));
                    empty.setTextColor(COLOR_MUTED);
                    empty.setTextSize(14);
                    empty.setPadding(0, dp(14), 0, 0);
                    list.addView(empty);
                }
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) { renderHolder[0].run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        renderHolder[0].run();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.addView(root);
        new AlertDialog.Builder(this).setView(scroll)
                .setNegativeButton(I18n.t("Fermer"), null).show();
    }

    /** Menu Plus en tuiles icones (v10.7), sections emeraude. */
    private void showMoreMenu() {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setPadding(dp(18), dp(14), dp(18), dp(18));

        TextView title = new TextView(this);
        title.setText(I18n.t("Plus"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        // Imprimante
        addMoreSection(root, I18n.t("Imprimante"));
        LinearLayout row1 = moreRow(root);
        addMoreTile(row1, holder, R.drawable.ic_nav_screen,
                I18n.t("Écran de l'imprimante"), new Runnable() {
                    @Override public void run() { goScreen(); }
                });
        if (multiAceAbsent()) {
            addMoreTile(row1, holder, R.drawable.ic_nav_multiace,
                    I18n.t("Têtes et bobines"), new Runnable() {
                        @Override public void run() { goMultiAce(); }
                    });
        } else {
            addMoreTile(row1, holder, R.drawable.ic_nav_multiace,
                    "Page web MultiACE", new Runnable() {
                        @Override public void run() { goWebMultiAce(); }
                    });
        }
        addMoreTile(row1, holder, R.drawable.ic_nav_history,
                I18n.t("Historique"), new Runnable() {
                    @Override public void run() { goHistory(); }
                });

        // Imprimer
        addMoreSection(root, I18n.t("Imprimer"));
        LinearLayout row2 = moreRow(root);
        addMoreTile(row2, holder, R.drawable.ic_nav_slicer,
                "MakerWorld → U1", new Runnable() {
                    @Override public void run() { goMakerWorld(); }
                });
        addMoreTile(row2, holder, R.drawable.ic_nav_camera,
                I18n.t("Photos et timelapses"), new Runnable() {
                    @Override public void run() { goMedia(); }
                });
        addMoreTile(row2, holder, R.drawable.ic_nav_files,
                I18n.t("Fichiers"), new Runnable() {
                    @Override public void run() { goFiles(); }
                });

        LinearLayout rowSpools = moreRow(root);
        addMoreTile(rowSpools, holder, R.drawable.ic_nav_multiace,
                multiAceAbsent() ? I18n.t("Têtes et bobines")
                        : I18n.t("Mes bobines"), new Runnable() {
                    @Override public void run() {
                        if (multiAceAbsent()) goMultiAce();
                        else showMySpools();
                    }
                });

        // Entretien
        addMoreSection(root, I18n.t("Entretien"));
        LinearLayout row3 = moreRow(root);
        addMoreTile(row3, holder, R.drawable.ic_qc_temp,
                I18n.t("Entretien"), new Runnable() {
                    @Override public void run() { goMaintenance(); }
                });
        addMoreTile(row3, holder, R.drawable.ic_nav_refresh,
                I18n.t("Mises à jour firmware"), new Runnable() {
                    @Override public void run() { goFirmware(); }
                });
        addMoreTile(row3, holder, R.drawable.ic_nav_refresh,
                I18n.t("Vérifier les mises à jour"), new Runnable() {
                    @Override public void run() {
                        AppUpdateManager.checkManually(MainActivity.this);
                    }
                });

        // Réglages, tuile large
        addMoreSection(root, I18n.t("Réglages"));
        LinearLayout row4 = moreRow(root);
        addMoreTile(row4, holder, R.drawable.ic_nav_settings,
                I18n.t("Réglages"), new Runnable() {
                    @Override public void run() { showSettings(); }
                });

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.addView(root);
        holder[0] = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton(I18n.t("Fermer"), null)
                .create();
        holder[0].show();
    }

    private void addMoreSection(LinearLayout root, String label) {
        TextView section = new TextView(this);
        section.setText(label);
        section.setTextColor(COLOR_ACCENT);
        section.setTextSize(14);
        section.setTypeface(Typeface.DEFAULT_BOLD);
        section.setPadding(0, dp(16), 0, dp(8));
        root.addView(section);
    }

    private LinearLayout moreRow(LinearLayout root) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void addMoreTile(LinearLayout row,
                             final AlertDialog[] holder,
                             int iconRes, String label,
                             final Runnable action) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(6), dp(14), dp(6), dp(12));
        tile.setClickable(true);
        tile.setContentDescription(label);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 38, 31));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.rgb(6, 95, 70));
        tile.setBackground(bg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(COLOR_ACCENT);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextColor(COLOR_TEXT);
        text.setTextSize(12);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(8), 0, 0);
        tile.addView(text);
        tile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                action.run();
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (row.getChildCount() > 0) {
            params.leftMargin = dp(10);
        }
        row.addView(tile, params);
    }

    /**
     * Écran caméra WebRTC plein écran (v9.8 : plus d'onglet
     * Caméra en bas, remplacé par Trancher) : tap sur la carte
     * caméra de l'Accueil ou widget. Photo sur la carte Accueil.
     * Le retour Android revient à l'onglet précédent.
     */
    private void goCamera() {
        if (serverUrl != null) {
            if (currentTab != TAB_CAMERA) {
                tabBeforeCamera = currentTab;
            }
            showTab(TAB_CAMERA);
            loadPage(ServerConfig.cameraLiveUrl(serverUrl));
        }
    }

    /** Onglet Écran : écran miroir plein cadre. */
    private void goScreen() {
        if (serverUrl != null) {
            showTab(TAB_SCREEN);
        }
    }

    /** Fluidd : interface web racine de l'imprimante, dans l'app. */
    private void openFluidd() {
        if (serverUrl != null) {
            showTab(TAB_WEB);
            activeNavIndex = 3;
            updateNavState();
            loadPage(ServerConfig.printerHomeUrl(serverUrl));
        }
    }

    /** Page firmware-config dans l'application (activation Remote Screen). */
    private void openFirmwareConfig() {
        if (serverUrl != null) {
            showTab(TAB_WEB);
            activeNavIndex = 5;
            updateNavState();
            loadPage(ServerConfig.firmwareConfigUrl(serverUrl));
        }
    }

    /**
     * Bascule d'onglet : un seul contenu visible, polling du tableau de
     * bord et des écrans miroirs uniquement quand ils sont affichés.
     */
    private void showTab(int tab) {
        int previous = currentTab;
        currentTab = tab;
        // Barre du bas v9.8 : Accueil/Fichiers/MultiACE/Trancher/Plus.
        // Les écrans de Plus allument « Plus », la caméra plein
        // écran garde l'Accueil allumé (NavigationLogic).
        activeNavIndex = NavigationLogic.navIndexForTab(tab, makerWorldMode);
        updateNavState();
        dashboardScroll.setVisibility(tab == TAB_HOME || tab == TAB_PRINTER ? View.VISIBLE : View.GONE);
        dashboardView.setPrinterMode(tab == TAB_PRINTER);
        screenView.setVisibility(tab == TAB_SCREEN ? View.VISIBLE : View.GONE);
        filesView.setVisibility(tab == TAB_FILES ? View.VISIBLE : View.GONE);
        aceScroll.setVisibility(tab == TAB_MULTIACE && !multiAceAbsent()
                ? View.VISIBLE : View.GONE);
        if (normalHeadsScroll != null) {
            normalHeadsScroll.setVisibility(
                    tab == TAB_MULTIACE && multiAceAbsent()
                            ? View.VISIBLE : View.GONE);
            if (tab == TAB_MULTIACE && multiAceAbsent()
                    && normalHeadsView != null) {
                normalHeadsView.update(lastDashboardStatus);
            }
        }
        historyView.setVisibility(tab == TAB_HISTORY ? View.VISIBLE : View.GONE);
        mediaView.setVisibility(tab == TAB_MEDIA ? View.VISIBLE : View.GONE);
        firmwareView.setVisibility(tab == TAB_FIRMWARE ? View.VISIBLE : View.GONE);
        maintenanceView.setVisibility(
                tab == TAB_MAINTENANCE ? View.VISIBLE : View.GONE);
        if (makerView != null) {
            makerView.setVisibility(tab == TAB_MAKER ? View.VISIBLE : View.GONE);
        }
        cameraPhotoButton.setVisibility(
                tab == TAB_CAMERA ? View.VISIBLE : View.GONE);
        boolean webTab = tab == TAB_WEB || tab == TAB_CAMERA;
        webView.setVisibility(webTab ? View.VISIBLE : View.GONE);
        if (!webTab) {
            errorView.setVisibility(View.GONE);
            progressBar.setVisibility(View.GONE);
            if (previous == TAB_CAMERA) {
                // Couper le flux WebRTC quand on quitte la caméra.
                webView.loadUrl("about:blank");
                currentUrl = null;
            }
        }
        updatePolling();
        if (tab == TAB_MULTIACE && previous != TAB_MULTIACE
                && !multiAceAbsent() && aceView != null) {
            // Retour dans l'onglet (y compris depuis la page web
            // MultiACE intégrée) : relire tout de suite les bobines,
            // un changement fait dans la page web doit apparaître
            // sans attendre le cycle de 3 s ni rouvrir l'app.
            aceView.refreshNow();
        }
    }

    /** Démarre/arrête les rafraîchissements selon onglet et premier plan. */
    private void updatePolling() {
        if (dashboardView == null) {
            return;
        }
        boolean homeVisible = activityResumed && currentTab == TAB_HOME
                && serverUrl != null;
        boolean printerVisible = activityResumed && currentTab == TAB_PRINTER
                && serverUrl != null;
        boolean normalHeadsVisible = activityResumed
                && currentTab == TAB_MULTIACE && multiAceAbsent()
                && serverUrl != null;
        if (homeVisible || printerVisible || normalHeadsVisible) {
            startDashboardPolling();
            dashboardView.startTicker();
        } else {
            stopDashboardPolling();
            dashboardView.stopTicker();
        }
        if (homeVisible) startHomeCamera(); else stopHomeCamera();
        if (printerVisible) dashboardView.mirrorView().start();
        else dashboardView.mirrorView().stop();
        if (activityResumed && currentTab == TAB_SCREEN && serverUrl != null) {
            screenView.start();
        } else {
            screenView.stop();
        }
        if (filesView != null) {
            if (activityResumed && currentTab == TAB_FILES && serverUrl != null) {
                filesView.start();
            } else {
                filesView.stop();
            }
        }
        if (aceView != null) {
            if (activityResumed && currentTab == TAB_MULTIACE
                    && !multiAceAbsent() && serverUrl != null) {
                aceView.start();
            } else {
                aceView.stop();
            }
        }
        if (historyView != null) {
            if (activityResumed && currentTab == TAB_HISTORY && serverUrl != null) {
                historyView.start();
            } else {
                historyView.stop();
            }
        }
        if (quickControlsView != null) {
            if (homeVisible) {
                quickControlsView.start();
            } else {
                quickControlsView.stop();
            }
        }
        if (activityResumed && serverUrl != null) {
            if (currentTab == TAB_MEDIA && mediaView != null) {
                mediaView.start();
            } else if (currentTab == TAB_FIRMWARE && firmwareView != null) {
                firmwareView.start();
            } else if (currentTab == TAB_MAINTENANCE
                    && maintenanceView != null) {
                maintenanceView.start();
            }
        }
        applyCameraOrientation();
    }

    /** Caméra plein écran en paysage : en-tête et navigation masqués. */
    private void applyCameraOrientation() {
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean fullscreen = landscape && currentTab == TAB_CAMERA;
        if (headerView != null) {
            headerView.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        }
        if (bottomNavView != null) {
            bottomNavView.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        }
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyCameraOrientation();
    }

    /** Bouton ↻ de l'en-tête : recharge le contenu de l'onglet courant. */
    private void refreshCurrent() {
        if (currentTab == TAB_HOME || currentTab == TAB_PRINTER) {
            // ↻ manuel : réarmer une tentative Tailscale si besoin.
            if (!tailscaleConnecting
                    && !TailscaleConnector.isTailscaleActive(this)) {
                tailscaleGate.reset();
                maybeAutoConnectTailscale();
            }
            interruptDashboardThreads();
            // ↻ recharge toujours le WebRTC de l'Accueil en premier,
            // y compris depuis le repli snapshot temporaire.
            if (currentTab == TAB_HOME) startHomeCamera(true);
            if (currentTab == TAB_PRINTER) dashboardView.mirrorView().retry();
        } else if (currentTab == TAB_SCREEN) {
            screenView.retry();
        } else if (currentTab == TAB_FILES) {
            filesView.refresh();
        } else if (currentTab == TAB_HISTORY) {
            historyView.refresh();
        } else if (currentTab == TAB_MULTIACE) {
            // ↻ : relecture immédiate de l'état des bobines.
            if (multiAceAbsent()) {
                lastAceFetchAt = 0;
                aceFetchIntervalMs = 0;
                interruptDashboardThreads();
            } else {
                aceView.refreshNow();
            }
        } else if (currentTab == TAB_MEDIA) {
            mediaView.refresh();
        } else if (currentTab == TAB_FIRMWARE) {
            firmwareView.start();
        } else if (currentTab == TAB_MAINTENANCE) {
            maintenanceView.start();
        } else if (currentTab == TAB_MAKER) {
            makerView.setAceStateJson(lastAceStateJson);
            passDeclaredToMaker();
            makerView.start();
        } else {
            reload();
        }
    }

    /** Repli en cas d'échec caméra : MJPEG, puis page du service caméra. */
    private void goCameraFallback() {
        if (serverUrl == null) {
            return;
        }
        if (currentUrl != null
                && currentUrl.equals(ServerConfig.cameraMjpegUrl(serverUrl))) {
            loadPage(ServerConfig.cameraIndexUrl(serverUrl));
        } else {
            loadPage(ServerConfig.cameraMjpegUrl(serverUrl));
        }
    }

    /** Pages imprimante uniquement (MultiACE web, caméra, firmware). */
    private void loadPage(String url) {
        cancelMakerWorldRetry();
        makerWorldMode = false;
        makerWorldUrl = null;
        if (webView != null) {
            if (printerUserAgent != null) {
                webView.getSettings().setUserAgentString(printerUserAgent);
            }
            webView.getSettings().setCacheMode(
                    WebSettings.LOAD_DEFAULT);
        }
        currentUrl = url;
        hideError();
        webView.setVisibility(View.VISIBLE);
        webView.loadUrl(url);
    }

    private void reload() {
        if (currentTab == TAB_HOME || currentTab == TAB_PRINTER || currentTab == TAB_SCREEN) {
            refreshCurrent();
            return;
        }
        hideError();
        if (makerWorldMode && makerWorldUrl != null) {
            cancelMakerWorldRetry();
            modelRetryAttempts = 0;
            webView.setVisibility(View.VISIBLE);
            webView.loadUrl(makerWorldUrl);
        } else if (webView.getUrl() == null || mainFrameFailed) {
            // Réessayer recharge la page visée (accueil ou caméra), pas
            // systématiquement l'accueil.
            webView.loadUrl(currentUrl == null ? serverUrl : currentUrl);
        } else {
            webView.reload();
        }
    }

    // --------------------------------- Connexion Tailscale automatique

    /**
     * Au démarrage et au retour au premier plan (imprimante
     * injoignable) : si le profil actif vise une adresse Tailscale
     * et qu'aucune interface Tailscale n'est active, envoyer la
     * commande de connexion à l'application Tailscale, sans
     * l'ouvrir. Une seule tentative par lancement/session ; les
     * requêtes du tableau de bord reprennent dès que ça répond.
     * Adresse locale : ne rien déclencher. Jamais de déconnexion.
     */
    private void maybeAutoConnectTailscale() {
        if (serverUrl == null || tailscaleBanner == null) {
            return;
        }
        boolean target = TailscaleAutoConnect.isTailscaleUrl(serverUrl);
        if (!target) {
            cancelTailscaleAttempt();
            hideTailscaleBanner();
            return;
        }
        boolean active = TailscaleConnector.isTailscaleActive(this);
        if (active) {
            if (tailscaleConnecting) {
                onTailscaleConnected();
            }
            return;
        }
        TailscaleAutoConnect.Decision decision = TailscaleAutoConnect.decide(
                TailscaleConnector.isAutoConnectEnabled(this), true, false,
                TailscaleConnector.isOtherVpnActive(this),
                TailscaleConnector.isInstalled(this),
                tailscaleGate.hasAttempted());
        switch (decision) {
            case OTHER_VPN:
                showTailscaleBanner(I18n.t("Un autre VPN est actif : Tailscale ")
                        + I18n.t("ne peut pas se connecter automatiquement. ")
                        + I18n.t("Coupe l'autre VPN ou ouvre Tailscale."),
                        I18n.t("Ouvrir Tailscale"));
                break;
            case NOT_INSTALLED:
                showTailscaleBanner(I18n.t("Tailscale n'est pas installé sur ce ")
                        + I18n.t("téléphone : l'adresse de l'imprimante est une ")
                        + "adresse Tailscale, installe l'application puis "
                        + I18n.t("connecte-toi à ton compte."),
                        I18n.t("Installer Tailscale"));
                break;
            case CONNECT:
                if (!tailscaleGate.tryAcquire()) {
                    break;
                }
                tailscaleConnecting = true;
                tailscaleAutomationTried = false;
                tailscaleAttemptStartedAt = System.currentTimeMillis();
                showTailscaleBanner(I18n.t("Connexion Tailscale…"), null);
                TailscaleConnector.sendConnectBroadcast(this);
                scheduleTailscaleCheck(1000);
                break;
            default:
                break;
        }
    }

    private void scheduleTailscaleCheck(long delayMs) {
        tailscaleHandler.removeCallbacks(tailscaleCheckRunnable);
        tailscaleHandler.postDelayed(tailscaleCheckRunnable, delayMs);
    }

    private final Runnable tailscaleCheckRunnable = new Runnable() {
        @Override public void run() {
            if (!tailscaleConnecting) {
                return;
            }
            if (TailscaleConnector.isTailscaleActive(MainActivity.this)) {
                onTailscaleConnected();
                return;
            }
            long elapsed = System.currentTimeMillis() - tailscaleAttemptStartedAt;
            if (!tailscaleAutomationTried && elapsed >= 5000) {
                // Broadcast sans effet : repli activité d'automatisation.
                tailscaleAutomationTried = true;
                if (activityResumed) {
                    TailscaleConnector.startAutomationActivity(MainActivity.this);
                }
                scheduleTailscaleCheck(1000);
                return;
            }
            if (elapsed >= 12000) {
                tailscaleConnecting = false;
                showTailscaleBanner(I18n.t("Tailscale ne s'est pas connecté. ")
                        + I18n.t("Vérifie dans Tailscale que tu es connecté à ton ")
                        + I18n.t("compte et que le VPN est autorisé, puis touche ")
                        + I18n.t("↻ pour réessayer."), I18n.t("Ouvrir Tailscale"));
                return;
            }
            scheduleTailscaleCheck(1000);
        }
    };

    private void onTailscaleConnected() {
        tailscaleConnecting = false;
        tailscaleHandler.removeCallbacks(tailscaleCheckRunnable);
        showTailscaleBanner(I18n.t("Tailscale connecté."), null);
        tailscaleHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!tailscaleConnecting) {
                    hideTailscaleBanner();
                }
            }
        }, 3000);
        // Reprendre tout de suite les requêtes du tableau de bord.
        interruptDashboardThreads();
        updatePolling();
    }

    private void cancelTailscaleAttempt() {
        tailscaleConnecting = false;
        tailscaleHandler.removeCallbacks(tailscaleCheckRunnable);
    }

    private void showTailscaleBanner(String message, String buttonText) {
        if (tailscaleBanner == null) {
            return;
        }
        tailscaleBannerText.setText(message);
        if (buttonText == null) {
            tailscaleBannerButton.setVisibility(View.GONE);
        } else {
            tailscaleBannerButton.setText(buttonText);
            tailscaleBannerButton.setVisibility(View.VISIBLE);
        }
        tailscaleBanner.setVisibility(View.VISIBLE);
    }

    private void hideTailscaleBanner() {
        if (tailscaleBanner != null) {
            tailscaleBanner.setVisibility(View.GONE);
        }
    }

    /**
     * Avant un test d'adresse Tailscale (configuration, ajout de
     * profil) : déclencher la connexion et laisser quelques
     * secondes au VPN pour monter, sinon le test échouerait alors
     * que tout va bien. True s'il faut attendre avant de tester.
     */
    private boolean prepareTailscaleForTest(String normalizedUrl) {
        if (!TailscaleAutoConnect.isTailscaleUrl(normalizedUrl)
                || !TailscaleConnector.isAutoConnectEnabled(this)
                || TailscaleConnector.isTailscaleActive(this)
                || TailscaleConnector.isOtherVpnActive(this)
                || !TailscaleConnector.isInstalled(this)
                || !tailscaleGate.tryAcquire()) {
            return false;
        }
        TailscaleConnector.sendConnectBroadcast(this);
        return true;
    }

    // ------------------------------------------- Tableau de bord (Moonraker)

    private synchronized void startDashboardPolling() {
        if (dashboardRunning || serverUrl == null) {
            return;
        }
        dashboardRunning = true;
        final int generation = ++dashboardGeneration;
        // Flux données indépendant et single-flight. L'aperçu caméra
        // est le WebRTC intégré (startHomeCamera) ; le thread snapshot
        // ne tourne qu'en repli temporaire si le WebRTC a échoué.
        statusThread = new Thread(new Runnable() {
            @Override public void run() { statusLoop(generation); }
        }, "multiace-status");
        statusThread.start();
        if (homeCameraPolicy.isFallback()) {
            cameraThread = new Thread(new Runnable() {
                @Override public void run() { cameraLoop(generation); }
            }, "multiace-camera-preview");
            cameraThread.start();
        }
    }

    private synchronized void stopDashboardPolling() {
        dashboardRunning = false;
        dashboardGeneration++;
        disconnectQuietly(statusConnection);
        disconnectQuietly(cameraConnection);
        if (statusThread != null) {
            statusThread.interrupt();
            statusThread = null;
        }
        if (cameraThread != null) {
            cameraThread.interrupt();
            cameraThread = null;
        }
    }

    /** Rafraîchissement immédiat demandé (bouton ↻, après commande). */
    private void interruptDashboardThreads() {
        if (statusThread != null) {
            statusThread.interrupt();
        }
        if (cameraThread != null) {
            cameraThread.interrupt();
        }
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    private boolean dashboardActive(int generation) {
        return dashboardRunning && generation == dashboardGeneration;
    }

    /** Données impression : ~1 s si le lien suit, backoff sinon. */
    private void statusLoop(int generation) {
        int failures = 0;
        while (dashboardActive(generation)) {
            long startedAt = System.currentTimeMillis();
            boolean ok = fetchStatusOnce(generation);
            failures = ok ? 0 : failures + 1;
            if (failures >= 3) {
                // Échecs répétés seulement : redécouvrir les objets au
                // prochain cycle (machine redémarrée, firmware mis à
                // jour...). Un hoquet réseau isolé ne coûte plus une
                // requête de découverte supplémentaire.
                discoveredObjects = null;
                failures = 0;
            }
            long delay = PollingPolicy.statusDelayMs(
                    System.currentTimeMillis() - startedAt, ok ? 0 : failures);
            if (!sleepInterruptibly(delay, generation)) {
                return;
            }
        }
    }

    /**
     * Repli aperçu caméra Accueil, uniquement pendant le repli
     * temporaire si le WebRTC intégré a échoué : snapshots
     * single-flight à cadence adaptative, chaque image affichée est
     * la plus fraîche récupérable. La boucle s'arrête dès le retour
     * au WebRTC.
     */
    private void cameraLoop(int generation) {
        int failures = 0;
        while (dashboardActive(generation) && homeCameraPolicy.isFallback()) {
            long startedAt = System.currentTimeMillis();
            boolean ok = fetchCameraOnce(generation);
            failures = ok ? 0 : failures + 1;
            long delay = PollingPolicy.cameraDelayMs(
                    System.currentTimeMillis() - startedAt, ok ? 0 : failures);
            if (!sleepInterruptibly(delay, generation)) {
                return;
            }
        }
    }

    /** Dort, sauf interruption. False = boucle à terminer. */
    private boolean sleepInterruptibly(long delayMs, int generation) {
        if (delayMs <= 0) {
            return dashboardActive(generation);
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            // Interruption = rafraîchissement immédiat ou arrêt.
        }
        return dashboardActive(generation);
    }

    private boolean fetchStatusOnce(final int generation) {
        try {
            if (discoveredObjects == null
                    || (discoveryFallback
                    && System.currentTimeMillis() >= nextDiscoveryRetryAt)) {
                discoverObjects();
            }
            String json = httpGetText(
                    ServerConfig.objectsQueryUrl(serverUrl, discoveredObjects),
                    true);
            final PrinterStatus status = PrinterStatus.fromMoonrakerJson(json);
            printerReachable = Boolean.TRUE;
            status.receivedAtMillis = System.currentTimeMillis();
            // Temps restant comme l'écran : estimation slicer du
            // fichier (métadonnées Moonraker, en cache par fichier).
            applyEstimatedTime(status);
            status.anchorRemainingFrom(lastDashboardStatus,
                    status.receivedAtMillis);
            lastDashboardStatus = status;
            // Couleurs/matériaux des têtes : état ACE en cache fusionné
            // AVANT le seul affichage du cycle (v10.0). Avant, un
            // premier affichage sans ACE puis un second avec faisaient
            // clignoter les cartes T1-T4 chaque seconde (vidéo
            // Fabrice 19/12 17 h 41). Relu au plus toutes les 10 s ;
            // déclaration locale en repli.
            if (lastAceStateJson != null) {
                status.mergeAceStateJson(lastAceStateJson);
            }
            applyDeclaredToStatus(status);
            postStatus(generation, status);
            // État MultiACE lu depuis l'Accueil dès l'ouverture, sans
            // passer par l'onglet et sans dépendre de la découverte
            // des objets Moonraker : en 7.8, la lecture était gardée
            // par la présence d'un objet « ace » dans la liste
            // Moonraker ; quand la découverte échouait ou ne le
            // listait pas, les couleurs des têtes ne venaient jamais
            // (capture du 19/12 : bandeaux gris, « — » partout).
            // Ici on essaie toujours : succès relu toutes les 10 s,
            // échec retenté après 3 s, 404 (pas de MultiACE) après
            // 60 s. Anti-cache comme l'onglet, cache jamais écrasé
            // par une réponse vide/illisible.
            long now = System.currentTimeMillis();
            if (now - lastAceFetchAt >= aceFetchIntervalMs) {
                lastAceFetchAt = now;
                try {
                    String aceJson = httpGetText(AceStateParser.cacheBusted(
                            ServerConfig.multiaceStateUrl(serverUrl), now),
                            true);
                    AceStateParser.State parsedAce =
                            AceStateParser.parse(aceJson);
                    if (parsedAce.hasData()) {
                        recordMultiAceAvailability(
                                MultiAceAvailabilityLogic.fromState(
                                        parsedAce.parseOk, true));
                        boolean aceChanged =
                                !aceJson.equals(lastAceStateJson);
                        lastAceStateJson = aceJson;
                        aceFetchIntervalMs = 10000;
                        if (aceChanged) {
                            status.mergeAceStateJson(lastAceStateJson);
                            applyDeclaredToStatus(status);
                            postStatus(generation, status);
                        }
                    } else {
                        recordMultiAceAvailability(
                                MultiAceAvailabilityLogic.UNKNOWN);
                        aceFetchIntervalMs = multiAceAbsent()
                                ? MultiAceAvailabilityLogic
                                        .RETRY_WHEN_ABSENT_MS : 3000;
                    }
                } catch (Exception e) {
                    String message = e.getMessage() == null
                            ? "" : e.getMessage();
                    recordMultiAceAvailability(
                            MultiAceAvailabilityLogic
                                    .fromErrorMessage(message));
                    aceFetchIntervalMs = multiAceAbsent()
                            ? MultiAceAvailabilityLogic
                                    .RETRY_WHEN_ABSENT_MS : 3000;
                    // Matériaux ACE indisponibles : info imprimante
                    // seule, nouvel essai au cycle prévu.
                }
            }
            return true;
        } catch (Exception e) {
            if (discoveryFallback && discoveredObjects != null
                    && discoveredObjects.remove("temperature_sensor cavity")) {
                // Machine sans ce capteur : ne pas casser tout l'état,
                // la redécouverte périodique reste le chemin normal.
                fallbackChamberRejected = true;
            }
            if (!dashboardActive(generation)) {
                return false;
            }
            printerReachable = Boolean.FALSE;
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (generation == dashboardGeneration && dashboardView != null) {
                        dashboardView.update(null, false, null);
                    }
                    // Imprimante injoignable au premier plan : si c'est
                    // une adresse Tailscale et le VPN est coupé, tenter
                    // la connexion (une fois par session).
                    if (activityResumed) {
                        maybeAutoConnectTailscale();
                    }
                }
            });
            return false;
        }
    }

    /**
     * Récupère estimated_time du fichier en cours, une fois par
     * fichier (cache), tolérant aux échecs (repli estimation par
     * progression, nouvel essai après 60 s). Appelé sur le thread
     * données, avant affichage, pour ne pas montrer un restant faux.
     */
    private void applyEstimatedTime(PrinterStatus status) {
        if (!status.isActiveJob() || status.filename.isEmpty()) {
            return;
        }
        if (status.filename.equals(metadataFilename)
                && metadataEstimatedSeconds > 0 && metadataThumbnailTried) {
            status.estimatedTimeSeconds = metadataEstimatedSeconds;
            postPrintThumbnail(status.filename);
            return;
        }
        long now = System.currentTimeMillis();
        if (status.filename.equals(metadataFilename)
                && now < metadataRetryAtMillis) {
            return;
        }
        try {
            String json = httpGetText(ServerConfig.fileMetadataUrl(
                    serverUrl, status.filename), true);
            double estimated = PrinterStatus.parseEstimatedTimeJson(json);
            FilesParser.Metadata metadata = null;
            try { metadata = FilesParser.parseMetadata(json, status.filename); } catch (Exception ignored) { }
            metadataThumbnail = null; metadataThumbnailTried = true;
            if (metadata != null && !metadata.thumbnailPath.isEmpty()) {
                try {
                    byte[] bytes = httpGetBytes(ServerConfig.originOf(serverUrl)
                            + "/server/files/gcodes/"
                            + Uri.encode(metadata.thumbnailPath, "/"), true);
                    metadataThumbnail = decodeSampled(bytes, 700, 700);
                } catch (Exception ignored) { }
            }
            metadataFilename = status.filename;
            postPrintThumbnail(status.filename);
            metadataEstimatedSeconds = estimated;
            metadataRetryAtMillis = estimated > 0 ? 0 : now + 60000;
            if (estimated > 0) {
                status.estimatedTimeSeconds = estimated;
            }
        } catch (Exception ignored) {
            metadataFilename = status.filename;
            metadataEstimatedSeconds = -1;
            metadataRetryAtMillis = now + 60000;
            metadataThumbnailTried = true;
            postPrintThumbnail(status.filename);
        }
    }

    private void postPrintThumbnail(final String filename) {
        final android.graphics.Bitmap bitmap = metadataThumbnail;
        runOnUiThread(new Runnable() { @Override public void run() {
            if (dashboardView != null) dashboardView.setPrintThumbnail(filename, bitmap);
        }});
    }

    private void postStatus(final int generation, final PrinterStatus status) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (generation == dashboardGeneration && dashboardView != null) {
                    dashboardView.update(status, true, null);
                    if (normalHeadsView != null) {
                        normalHeadsView.update(status);
                    }
                }
            }
        });
    }

    private boolean fetchCameraOnce(final int generation) {
        // Essayer d'abord l'adresse qui a marché la dernière fois :
        // pas d'attente doublée à chaque image si le principal échoue.
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean fallback = cameraUseFallback ^ (attempt == 1);
            String url = fallback
                    ? ServerConfig.snapshotFallbackUrl(serverUrl)
                    : ServerConfig.snapshotUrl(serverUrl);
            try {
                byte[] bytes = httpGetBytes(url, false);
                final Bitmap bitmap = decodeSampled(bytes, 960, 540);
                if (bitmap == null) {
                    continue;
                }
                cameraUseFallback = fallback;
                if (!dashboardActive(generation)) {
                    bitmap.recycle();
                    return false;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (generation != dashboardGeneration
                                || dashboardView == null) {
                            bitmap.recycle();
                            return;
                        }
                        Bitmap previous = cameraBitmap;
                        cameraBitmap = bitmap;
                        dashboardView.setCameraBitmap(bitmap);
                        if (previous != null && previous != bitmap) {
                            previous.recycle();
                        }
                    }
                });
                return true;
            } catch (Exception ignored) {
                if (!dashboardActive(generation)) {
                    return false;
                }
                // Essayer l'autre adresse.
            }
        }
        return false;
    }

    /** Décodage à taille réduite adaptée à la carte caméra. */
    private static Bitmap decodeSampled(byte[] bytes, int maxWidth, int maxHeight) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = PollingPolicy.sampleSize(
                bounds.outWidth, bounds.outHeight, maxWidth, maxHeight);
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    /**
     * Découvre les objets Moonraker de la machine et retient ceux du
     * tableau de bord. Repli sur les noms usuels si la liste échoue.
     */
    private void discoverObjects() {
        List<String> selected = new ArrayList<>();
        try {
            String json = httpGetText(ServerConfig.objectsListUrl(serverUrl), true, 8000);
            java.util.Map<String, Object> root =
                    PrinterStatus.asMap(MiniJson.parse(json));
            java.util.Map<String, Object> result = root == null ? null
                    : PrinterStatus.asMap(root.get("result"));
            List<Object> objects = result == null ? null
                    : PrinterStatus.asList(result.get("objects"));
            if (objects == null) {
                throw new IllegalStateException("liste d'objets illisible");
            }
            List<String> available = new ArrayList<>();
            for (Object object : objects) {
                if (object instanceof String) {
                    available.add((String) object);
                }
            }
            String[] wanted = {"print_stats", "virtual_sdcard", "display_status",
                    "toolhead", "heater_bed", "print_task_config"};
            for (String name : wanted) {
                if (available.contains(name)) {
                    selected.add(name);
                }
            }
            for (String name : available) {
                if (PrinterStatus.isExtruderName(name)) {
                    selected.add(name);
                } else if (name.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("temperature_sensor")
                        && PrinterStatus.isChamberName(
                                name.toLowerCase(java.util.Locale.ROOT))) {
                    selected.add(name);
                } else if (name.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("heater_generic")
                        && PrinterStatus.isChamberName(
                                name.toLowerCase(java.util.Locale.ROOT))) {
                    selected.add(name);
                }
            }
            if (selected.isEmpty()) {
                throw new IllegalStateException(I18n.t("aucun objet connu"));
            }
            discoveryFallback = false;
        } catch (Exception e) {
            // Via Tailscale, la liste des objets peut dépasser le délai
            // court alors que l'état répond : le repli doit inclure le
            // capteur chambre U1 et être retenté, pas figé sans lui.
            discoveryFallback = true;
            nextDiscoveryRetryAt = System.currentTimeMillis() + 15000;
            selected.clear();
            String[] fallback = {"print_stats", "virtual_sdcard", "display_status",
                    "toolhead", "extruder", "extruder1", "extruder2", "extruder3",
                    "heater_bed"};
            if (!fallbackChamberRejected) {
                selected.add("temperature_sensor cavity");
            }
            for (String name : fallback) {
                selected.add(name);
            }
        }
        discoveredObjects = selected;
    }

    private String httpGetText(String url, boolean statusFlux) throws Exception {
        return new String(httpGetBytes(url, statusFlux), "UTF-8");
    }

    private String httpGetText(String url, boolean statusFlux, int timeoutMs)
            throws Exception {
        return new String(httpGetBytes(url, statusFlux, timeoutMs), "UTF-8");
    }

    /**
     * GET avec timeouts courts et connexion suivie : stopDashboardPolling
     * peut couper une requête en vol au lieu d'attendre son timeout.
     */
    private byte[] httpGetBytes(String url, boolean statusFlux) throws Exception {
        return httpGetBytes(url, statusFlux, 2500);
    }

    private byte[] httpGetBytes(String url, boolean statusFlux, int timeoutMs)
            throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            if (statusFlux) {
                statusConnection = connection;
            } else {
                cameraConnection = connection;
            }
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.9");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code + I18n.t(" sur ") + url);
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            input.close();
            return output.toByteArray();
        } finally {
            if (statusFlux && statusConnection == connection) {
                statusConnection = null;
            }
            if (!statusFlux && cameraConnection == connection) {
                cameraConnection = null;
            }
            disconnectQuietly(connection);
        }
    }

    // ------------------------------------------------- Commandes impression

    /**
     * Pause/Reprendre directs ; Annuler et Arrêt d'urgence seulement
     * après confirmation explicite. Aucune commande sans tap.
     */
    private void handleCommand(final String action) {
        if ("cancel".equals(action)) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t("Annuler l'impression ?"))
                    .setMessage(I18n.t("L'impression en cours sera définitivement ")
                            + I18n.t("arrêtée. Cette action est irréversible."))
                    .setNegativeButton(I18n.t("Non"), null)
                    .setPositiveButton(I18n.t("Oui, annuler"),
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        android.content.DialogInterface dialog, int which) {
                                    executeCommand(action);
                                }
                            })
                    .show();
        } else if ("emergency".equals(action)) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t("Arrêt d'urgence ?"))
                    .setMessage(I18n.t("L'imprimante s'arrêtera immédiatement ")
                            + I18n.t("(moteurs et chauffages coupés). Elle devra ")
                            + I18n.t("ensuite être redémarrée."))
                    .setNegativeButton(I18n.t("Non"), null)
                    .setPositiveButton(I18n.t("Oui, arrêt d'urgence"),
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        android.content.DialogInterface dialog, int which) {
                                    executeCommand(action);
                                }
                            })
                    .show();
        } else {
            executeCommand(action);
        }
    }


    // ------------------------------------------- Filament par tête (v7.8)

    private String declaredPrefKey() {
        PrinterProfiles.Profile profile = PrinterProfiles.active(this);
        return "declared_filaments_" + (profile == null ? "none" : profile.id);
    }

    private String declaredFullPrefKey() {
        PrinterProfiles.Profile profile = PrinterProfiles.active(this);
        return "declared_spools_full_"
                + (profile == null ? "none" : profile.id);
    }

    private void loadDeclaredFull(String[] colors, String[] materials,
                                  String[] brands, String[] subtypes,
                                  int[] grams) {
        android.content.SharedPreferences prefs =
                getSharedPreferences(ServerConfig.PREFS, MODE_PRIVATE);
        ToolheadFilamentLogic.decodeDeclaredFull(
                prefs.getString(declaredFullPrefKey(), ""), colors,
                materials, brands, subtypes, grams);
        // Ancienne déclaration couleur/matière : la garder si la
        // complète est vide pour cette tête.
        String[] oldColors = new String[4];
        String[] oldMaterials = new String[4];
        ToolheadFilamentLogic.decodeDeclared(
                prefs.getString(declaredPrefKey(), ""),
                oldColors, oldMaterials);
        for (int i = 0; i < 4; i++) {
            if (colors[i].isEmpty()) colors[i] = oldColors[i];
            if (materials[i].isEmpty()) materials[i] = oldMaterials[i];
        }
    }

    private void applyDeclaredToStatus(PrinterStatus status) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        String[] brands = new String[4];
        String[] subtypes = new String[4];
        int[] grams = new int[4];
        loadDeclaredFull(colors, materials, brands, subtypes, grams);
        status.applyDeclaredFull(colors, materials, brands, subtypes,
                grams);
    }

    private void saveDeclared(int head, String color, String material) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        String[] brands = new String[4];
        String[] subtypes = new String[4];
        int[] grams = new int[4];
        loadDeclaredFull(colors, materials, brands, subtypes, grams);
        saveDeclaredFull(head, color, material, brands[head],
                subtypes[head], grams[head]);
    }

    private void saveDeclaredFull(int head, String color, String material,
                                  String brand, String subtype, int grams) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        String[] brands = new String[4];
        String[] subtypes = new String[4];
        int[] weights = new int[4];
        loadDeclaredFull(colors, materials, brands, subtypes, weights);
        colors[head] = color;
        materials[head] = material;
        brands[head] = brand;
        subtypes[head] = subtype;
        weights[head] = grams;
        android.content.SharedPreferences prefs =
                getSharedPreferences(ServerConfig.PREFS, MODE_PRIVATE);
        prefs.edit()
                .putString(declaredPrefKey(),
                        ToolheadFilamentLogic.encodeDeclared(
                                colors, materials))
                .putString(declaredFullPrefKey(),
                        ToolheadFilamentLogic.encodeDeclaredFull(
                                colors, materials, brands, subtypes,
                                weights))
                .apply();
    }

    private void passDeclaredToMaker() {
        String[] colors = new String[4];
        String[] materials = new String[4];
        ToolheadFilamentLogic.decodeDeclared(
                getSharedPreferences(ServerConfig.PREFS, MODE_PRIVATE)
                        .getString(declaredPrefKey(), ""), colors, materials);
        makerView.setDeclaredFilaments(colors, materials);
        if (filesView != null) {
            filesView.setDeclaredFilaments(colors, materials);
        }
    }

    private boolean toolheadStateReady(int head) {
        PrinterStatus status = lastDashboardStatus;
        if (status == null || head >= status.toolheads.size()) {
            Toast.makeText(this, I18n.t("État des têtes pas encore lu, ")
                    + I18n.t("réessaie dans quelques secondes."),
                    Toast.LENGTH_LONG).show();
            return false;
        }
        if (status.toolheads.get(head).aceFed) {
            showToolheadPanel(head);
            return false;
        }
        return true;
    }

    /** Panneau d'une tête : couleur/matériau, charger, décharger, déclarer. */
    private void showToolheadPanel(final int head) {
        long now = System.currentTimeMillis();
        if (now - lastToolheadTapAt < 600) {
            return; // anti-double-tap
        }
        lastToolheadTapAt = now;
        PrinterStatus status = lastDashboardStatus;
        if (status == null || head >= status.toolheads.size()) {
            Toast.makeText(this, I18n.t("État des têtes pas encore lu, ")
                    + I18n.t("réessaie dans quelques secondes."), Toast.LENGTH_LONG).show();
            return;
        }
        final PrinterStatus.Toolhead tool = status.toolheads.get(head);
        StringBuilder info = new StringBuilder();
        info.append(tool.material.isEmpty() ? I18n.t("Matériau inconnu") : tool.material);
        if (!tool.color.isEmpty()) {
            info.append(I18n.t(" · couleur ")).append(tool.color);
        }
        info.append("\n").append(tool.aceFed
                ? I18n.t("Alimentée par un ACE.")
                : tool.loadedKnown
                ? (tool.loaded ? I18n.t("Filament chargé (capteur).")
                        : I18n.t("Aucun filament détecté (capteur)."))
                : I18n.t("État chargé/vide inconnu."));
        if ("declared".equals(tool.filamentSource)) {
            info.append(I18n.t("\nCouleur/matériau déclarés dans l'application ")
                    + I18n.t("(pas lus sur l'imprimante)."));
        }
        if (!tool.vendor.isEmpty() || !tool.subtype.isEmpty()) {
            info.append("\n").append(tool.vendor);
            if (!tool.subtype.isEmpty()) {
                info.append(" ").append(tool.subtype);
            }
        }
        if (tool.declaredGrams >= 0) {
            info.append("\n").append(I18n.t("Quantité déclarée : "))
                    .append(tool.declaredGrams).append(" g");
        }
        info.append("\nBuse : ").append(
                PrinterStatus.formatTemperature(tool.temperature));
        if (tool.aceFed) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t("Tête T") + (head + 1))
                    .setMessage(info + I18n.t("\n\nChargement et déchargement de ")
                            + I18n.t("cette tête se font dans l'onglet MultiACE, ")
                            + I18n.t("pour ne pas casser le flux ACE."))
                    .setNegativeButton(I18n.t("Fermer"), null)
                    .setPositiveButton(I18n.t("Ouvrir MultiACE"),
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        android.content.DialogInterface d, int w) {
                                    goMultiAce();
                                }
                            }).show();
            return;
        }
        final String[] actions = {I18n.t("↓ Charger un filament"),
                I18n.t("↑ Décharger le filament"),
                I18n.t("Choisir la bobine (couleur, matière…)")};
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Tête T") + (head + 1))
                .setMessage(info.toString())
                .setItems(actions,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                if (which == 0) {
                                    chooseMaterialThenColor(head,
                                            ToolheadFilamentLogic.ACTION_LOAD);
                                } else if (which == 1) {
                                    confirmToolheadUnload(head);
                                } else {
                                    chooseMaterialThenColor(head,
                                            ToolheadFilamentLogic.ACTION_DECLARE);
                                }
                            }
                        })
                .setNegativeButton(I18n.t("Fermer"), null)
                .show();
    }

    private void chooseMaterialThenColor(final int head, final int action) {
        String[] items = new String[ToolheadFilamentLogic.MATERIALS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = ToolheadFilamentLogic.MATERIALS[i] + "  (~"
                    + ToolheadFilamentLogic.MATERIAL_TEMPS[i] + " °C)";
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Matériau de la bobine T") + (head + 1))
                .setItems(items,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                chooseBrand(head, action,
                                        ToolheadFilamentLogic.MATERIALS[which]);
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void chooseBrand(final int head, final int action,
                             final String material) {
        String[] brands = new String[ToolheadFilamentLogic.BRANDS.length];
        for (int i = 0; i < brands.length; i++) {
            String brand = ToolheadFilamentLogic.BRANDS[i];
            brands[i] = "Cailab".equals(brand)
                    && ("PLA".equals(material) || "PLA+".equals(material))
                    ? brand + "  (~220 °C)" : brand;
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Marque de la bobine"))
                .setItems(brands,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                chooseSubtype(head, action, material,
                                        ToolheadFilamentLogic.BRANDS[which]);
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void chooseSubtype(final int head, final int action,
                               final String material, final String brand) {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Type de filament"))
                .setItems(ToolheadFilamentLogic.SUBTYPES,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                chooseQuantity(head, action, material, brand,
                                        ToolheadFilamentLogic.SUBTYPES[which]);
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void chooseQuantity(final int head, final int action,
                                final String material, final String brand,
                                final String subtype) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        String[] brands = new String[4];
        String[] subtypes = new String[4];
        int[] grams = new int[4];
        loadDeclaredFull(colors, materials, brands, subtypes, grams);
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(grams[head] >= 0 ? grams[head] : 1000));
        input.setSelectAllOnFocus(true);
        input.setHint(I18n.t("Grammes restants"));
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Quantité de la bobine"))
                .setMessage(I18n.t("Grammes restants (0 à 10000). "
                        + "La quantité reste dans l'application, "
                        + "l'imprimante reçoit couleur, matière, "
                        + "marque et type."))
                .setView(input)
                .setNegativeButton(I18n.t("Annuler"), null)
                .setNeutralButton(I18n.t("Sans quantité"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                chooseColor(head, action, material, brand,
                                        subtype, -1);
                            }
                        })
                .setPositiveButton(I18n.t("Valider"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                int weight;
                                try {
                                    weight = Integer.parseInt(
                                            input.getText().toString().trim());
                                } catch (Exception e) {
                                    weight = -2;
                                }
                                if (weight < 0 || weight > 10000) {
                                    Toast.makeText(MainActivity.this,
                                            I18n.t("Quantité hors limites : "
                                                    + "0 à 10000 g."),
                                            Toast.LENGTH_LONG).show();
                                    chooseQuantity(head, action, material,
                                            brand, subtype);
                                    return;
                                }
                                chooseColor(head, action, material, brand,
                                        subtype, weight);
                            }
                        })
                .show();
    }

    private void chooseColor(final int head, final int action,
                             final String material, final String brand,
                             final String subtype, final int grams) {
        // Mode Têtes seulement (pas MultiACE, demande Fabrice du
        // 2026-12-20) : une pastille de la vraie couleur en face de
        // chaque nom, pour choisir sans deviner.
        CharSequence[] names = I18n.tArray(
                ToolheadFilamentLogic.COLOR_NAMES);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(I18n.t("Couleur de la bobine"))
                .setView(scroll)
                .setNegativeButton(I18n.t("Annuler"), null)
                .create();
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            row.setMinimumHeight(dp(56));
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription(names[i]);
            View swatch = new View(this);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(Color.parseColor(
                    ToolheadFilamentLogic.COLOR_HEX[i]));
            dot.setStroke(dp(2), Color.rgb(190, 196, 208));
            swatch.setBackground(dot);
            LinearLayout.LayoutParams swatchParams =
                    new LinearLayout.LayoutParams(dp(30), dp(30));
            swatchParams.rightMargin = dp(16);
            row.addView(swatch, swatchParams);
            TextView label = new TextView(this);
            label.setText(names[i]);
            label.setTextColor(COLOR_TEXT);
            label.setTextSize(18);
            row.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dialog.dismiss();
                    finishSpoolChoice(head, action, material,
                            brand, subtype, grams,
                            ToolheadFilamentLogic.COLOR_HEX[index]);
                }
            });
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout customRow = new LinearLayout(this);
        customRow.setOrientation(LinearLayout.HORIZONTAL);
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        customRow.setPadding(dp(16), dp(10), dp(16), dp(10));
        customRow.setMinimumHeight(dp(56));
        customRow.setClickable(true);
        customRow.setFocusable(true);
        View customSwatch = new View(this);
        GradientDrawable rainbow = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.rgb(229, 57, 53),
                        Color.rgb(253, 216, 53),
                        Color.rgb(67, 209, 124),
                        Color.rgb(30, 136, 229),
                        Color.rgb(142, 36, 170)});
        rainbow.setShape(GradientDrawable.OVAL);
        rainbow.setStroke(dp(2), Color.rgb(190, 196, 208));
        customSwatch.setBackground(rainbow);
        LinearLayout.LayoutParams customParams =
                new LinearLayout.LayoutParams(dp(30), dp(30));
        customParams.rightMargin = dp(16);
        customRow.addView(customSwatch, customParams);
        TextView customLabel = new TextView(this);
        customLabel.setText(I18n.t("Couleur personnalisée…"));
        customLabel.setTextColor(COLOR_TEXT);
        customLabel.setTextSize(18);
        customRow.addView(customLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        customRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                chooseCustomColor(head, action, material,
                        brand, subtype, grams);
            }
        });
        list.addView(customRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.show();
    }

    private void chooseCustomColor(final int head, final int action,
                                   final String material, final String brand,
                                   final String subtype, final int grams) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("#E53935");
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Couleur personnalisée"))
                .setMessage(I18n.t("Code couleur hexadécimal, "
                        + "par exemple #E53935."))
                .setView(input)
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Valider"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                String color = ToolheadFilamentLogic
                                        .normalizeColor(input.getText()
                                                .toString());
                                if (color.isEmpty()) {
                                    Toast.makeText(MainActivity.this,
                                            I18n.t("Couleur illisible, "
                                                    + "exemple #E53935."),
                                            Toast.LENGTH_LONG).show();
                                    chooseCustomColor(head, action, material,
                                            brand, subtype, grams);
                                    return;
                                }
                                finishSpoolChoice(head, action, material,
                                        brand, subtype, grams, color);
                            }
                        })
                .show();
    }

    private void finishSpoolChoice(int head, int action, String material,
                                   String brand, String subtype, int grams,
                                   String color) {
        if (action == ToolheadFilamentLogic.ACTION_LOAD) {
            confirmToolheadLoad(head, material, brand, subtype, grams, color);
        } else {
            saveDeclaredFull(head, color, material, brand, subtype, grams);
            runToolheadAction(head, ToolheadFilamentLogic.ACTION_DECLARE,
                    material, color, brand, subtype, grams);
        }
    }

    private void confirmToolheadLoad(final int head, final String material,
                                     final String brand,
                                     final String subtype, final int grams,
                                     final String color) {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Charger T") + (head + 1) + " ?")
                .setMessage(I18n.t("Bobine ") + brand + " " + material
                        + " " + subtype + " " + color
                        + (grams >= 0 ? " · " + grams + " g" : "")
                        + ".\n\n"
                        + I18n.t("Avant de valider : coupe le bout du filament en ")
                        + I18n.t("biseau (45°) et pousse-le dans l'entrée du ")
                        + "chargeur n°" + (head + 1) + I18n.t(" jusqu'à sentir ")
                        + I18n.t("l'entraînement.\n\nL'imprimante va chauffer la ")
                        + "buse (~" + ToolheadFilamentLogic.filamentTemp(material, brand)
                        + I18n.t(" °C), alimenter puis purger un peu de filament. ")
                        + I18n.t("La première fois, surveille la tête."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Oui, charger"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                runToolheadAction(head,
                                        ToolheadFilamentLogic.ACTION_LOAD,
                                        material, color, brand, subtype,
                                        grams);
                            }
                        }).show();
    }

    private void confirmToolheadUnload(final int head) {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Décharger T") + (head + 1) + " ?")
                .setMessage(I18n.t("L'imprimante va chauffer la buse puis ")
                        + I18n.t("rétracter le filament vers le chargeur. ")
                        + I18n.t("Enroule ensuite la bobine à la main pour ")
                        + I18n.t("rentrer le filament restant."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Oui, décharger"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                runToolheadAction(head,
                                        ToolheadFilamentLogic.ACTION_UNLOAD,
                                        "", "");
                            }
                        }).show();
    }

    /**
     * Revérifie l'état d'impression juste avant l'envoi, applique les
     * garde-fous, puis envoie le script (feed natif : réponse longue,
     * jusqu'à ~3 min le temps de chauffer).
     */
    private void runToolheadAction(int head, int action,
                                   String material, String color) {
        runToolheadAction(head, action, material, color,
                "Generic", "Basic", -1);
    }

    private void runToolheadAction(final int head, final int action,
                                   final String material, final String color,
                                   final String brand, final String subtype,
                                   final int grams) {
        if (serverUrl == null || toolheadCommandInFlight) {
            return;
        }
        toolheadCommandInFlight = true;
        final String url = serverUrl;
        Toast.makeText(this, "T" + (head + 1) + I18n.t(" : vérification…"),
                Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    String json = httpGetText(ServerConfig.originOf(url)
                            + "/printer/objects/query?print_stats=state"
                            + "&print_task_config=filament_exist,filament_official"
                            + "&extruder&extruder1&extruder2&extruder3",
                            true);
                    PrinterStatus fresh = PrinterStatus.fromMoonrakerJson(json);
                    // Têtes absentes de cette réponse ciblée : état
                    // chargé/official depuis le dernier état complet.
                    boolean loadedKnown = false;
                    boolean loaded = false;
                    boolean official = false;
                    boolean aceFed = false;
                    if (head < fresh.toolheads.size()) {
                        PrinterStatus.Toolhead tool =
                                fresh.toolheads.get(head);
                        loadedKnown = tool.loadedKnown;
                        loaded = tool.loaded;
                        official = tool.official;
                    }
                    PrinterStatus last = lastDashboardStatus;
                    if (last != null && head < last.toolheads.size()) {
                        PrinterStatus.Toolhead tool = last.toolheads.get(head);
                        if (head >= fresh.toolheads.size()) {
                            loadedKnown = tool.loadedKnown;
                            loaded = tool.loaded;
                            official = tool.official;
                        }
                        aceFed = tool.aceFed;
                    }
                    String refusal = ToolheadFilamentLogic.refusalReason(
                            action, fresh.state, aceFed, loadedKnown, loaded,
                            official);
                    if (!refusal.isEmpty()
                            && action != ToolheadFilamentLogic.ACTION_DECLARE) {
                        outcome = refusal;
                    } else if (action == ToolheadFilamentLogic.ACTION_DECLARE
                            && (official || aceFed
                            || "printing".equals(fresh.state)
                            || "paused".equals(fresh.state))) {
                        outcome = "T" + (head + 1) + I18n.t(" : couleur/matériau ")
                                + I18n.t("enregistrés dans l'application seulement ")
                                + I18n.t("(imprimante non modifiée : ")
                                + (official ? I18n.t("bobine RFID reconnue")
                                        : aceFed ? I18n.t("tête alimentée par un ACE")
                                        : I18n.t("impression en cours")) + ").";
                    } else {
                        String script;
                        if (action == ToolheadFilamentLogic.ACTION_LOAD) {
                            script = ToolheadFilamentLogic.loadScript(
                                    head, material, color, official,
                                    brand, subtype);
                        } else if (action == ToolheadFilamentLogic.ACTION_UNLOAD) {
                            script = ToolheadFilamentLogic.unloadCommand(head);
                        } else {
                            script = ToolheadFilamentLogic.declareScript(
                                    head, material, color, brand, subtype);
                        }
                        postGcodeScript(url, script, 180000);
                        if (action == ToolheadFilamentLogic.ACTION_LOAD) {
                            saveDeclaredFull(head, color, material,
                                    brand, subtype, grams);
                            outcome = "T" + (head + 1) + I18n.t(" : chargement terminé. ")
                                    + I18n.t("Vérifie que le filament sort bien ")
                                    + "purge faite.";
                        } else if (action == ToolheadFilamentLogic.ACTION_UNLOAD) {
                            outcome = "T" + (head + 1) + I18n.t(" : déchargement ")
                                    + I18n.t("terminé, enroule la bobine.");
                        } else {
                            outcome = "T" + (head + 1) + I18n.t(" : bobine ")
                                    + I18n.t("enregistrée sur l'imprimante.")
                                    + (grams >= 0
                                    ? I18n.t(" Quantité gardée dans "
                                            + "l'application.")
                                    : "");
                        }
                    }
                } catch (Exception e) {
                    outcome = "T" + (head + 1) + I18n.t(" : échec ou délai dépassé. ")
                            + I18n.t("Vérifie l'état de la tête avant de réessayer ")
                            + I18n.t("(ne relance pas un chargement à l'aveugle).");
                }
                final String message = outcome;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        toolheadCommandInFlight = false;
                        Toast.makeText(MainActivity.this, message,
                                Toast.LENGTH_LONG).show();
                        interruptDashboardThreads();
                    }
                });
            }
        }, "multiace-toolhead").start();
    }

    private void postGcodeScript(String url, String script, int readTimeoutMs)
            throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    AceStateParser.gcodeScriptUrl(
                            ServerConfig.originOf(url), script)).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.8");
            OutputStream output = connection.getOutputStream();
            output.write(new byte[0]);
            output.close();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void executeCommand(final String action) {
        if (serverUrl == null || dashboardView == null) {
            return;
        }
        dashboardView.setCommandInFlight(true);
        final String url = ServerConfig.commandUrl(serverUrl, action);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean success = false;
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) new URL(url).openConnection();
                    connection.setConnectTimeout(4000);
                    connection.setReadTimeout(4000);
                    connection.setRequestMethod("POST");
                    connection.setDoOutput(true);
                    connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.9");
                    OutputStream output = connection.getOutputStream();
                    output.write(new byte[0]);
                    output.close();
                    int code = connection.getResponseCode();
                    success = code >= 200 && code < 300;
                } catch (Exception ignored) {
                    success = false;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
                final boolean ok = success;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (dashboardView != null) {
                            dashboardView.setCommandInFlight(false);
                        }
                        String label = "pause".equals(action) ? "Pause"
                                : "resume".equals(action) ? I18n.t("Reprise")
                                : "cancel".equals(action) ? I18n.t("Annulation")
                                : I18n.t("Arrêt d'urgence");
                        Toast.makeText(MainActivity.this,
                                ok ? label + I18n.t(" : commande envoyée.")
                                        : label + I18n.t(" : échec, imprimante injoignable ")
                                        + I18n.t("ou commande refusée."),
                                Toast.LENGTH_LONG).show();
                        interruptDashboardThreads();
                    }
                });
            }
        }, "multiace-command").start();
    }

    // ------------------------------------------- Configuration de l'adresse

    /** Écran de premier lancement : saisir l'adresse de son imprimante. */
    private View buildSetupUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        applySystemInsets(scroll);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(28), dp(40), dp(28), dp(40));
        scroll.addView(layout);

        TextView title = new TextView(this);
        title.setText("U1 Home");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(title);

        TextView intro = new TextView(this);
        intro.setText(I18n.t("Application non officielle, non affiliée à Snapmaker.\n\nBienvenue ! Indique l'adresse de ta Snapmaker U1 pour ")
                + I18n.t("la contrôler depuis U1 Home.\n\n")
                + I18n.t("Tu la trouves sur l'écran de l'imprimante (réglages réseau) ")
                + I18n.t("ou dans l'application Tailscale si tu l'utilises à distance."));
        intro.setTextColor(COLOR_MUTED);
        intro.setTextSize(15);
        intro.setPadding(0, dp(16), 0, dp(24));
        layout.addView(intro);

        final AddressForm form = buildAddressForm(layout, null);

        TextView examples = new TextView(this);
        examples.setText("Exemples :\n"
                + I18n.t("• Même Wi-Fi à la maison : 192.168.1.50\n")
                + I18n.t("• À distance via Tailscale : 100.64.0.10\n")
                + I18n.t("• Nom d'hôte : snapmaker.local\n\n")
                + I18n.t("Le téléphone doit être sur le même réseau Wi-Fi que ")
                + I18n.t("l'imprimante, ou connecté à Tailscale, et l'imprimante ")
                + I18n.t("doit être allumée."));
        examples.setTextColor(COLOR_MUTED);
        examples.setTextSize(13);
        examples.setPadding(0, dp(20), 0, 0);
        layout.addView(examples);

        form.testButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                testAndSave(form, new Runnable() {
                    @Override public void run() { showMainUi(); }
                });
            }
        });
        form.saveAnywayButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (saveAddressFromForm(form)) {
                    showMainUi();
                }
            }
        });
        return scroll;
    }

    private static String languageModeLabel(String mode) {
        if (I18n.MODE_FR.equals(mode)) {
            return "Français";
        }
        if (I18n.MODE_EN.equals(mode)) {
            return "English";
        }
        return "Auto";
    }

    /** Réglages : changer l'adresse à tout moment, avec test. */
    private void showSettings() {
        ScrollView settingsScroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), dp(4));
        settingsScroll.addView(layout);

        // Langue (v10.2) : Auto / Français / English.
        final Button languageButton = new Button(this);
        languageButton.setAllCaps(false);
        languageButton.setTextColor(COLOR_TEXT);
        languageButton.setBackgroundColor(Color.TRANSPARENT);
        languageButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        languageButton.setText(I18n.t("Langue / Language : ")
                + languageModeLabel(I18n.mode()));
        languageButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String[] modes = {
                        I18n.MODE_AUTO, I18n.MODE_FR, I18n.MODE_EN};
                CharSequence[] labels = {
                        "Auto", "Français", "English"};
                int current = 0;
                for (int i = 0; i < modes.length; i++) {
                    if (modes[i].equals(I18n.mode())) {
                        current = i;
                    }
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Langue / Language")
                        .setSingleChoiceItems(labels, current,
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    @Override public void onClick(
                                            android.content.DialogInterface d,
                                            int which) {
                                        d.dismiss();
                                        if (!modes[which].equals(
                                                I18n.mode())) {
                                            I18n.setMode(MainActivity.this,
                                                    modes[which]);
                                            CameraWidgetProvider
                                                    .requestUpdate(
                                                            MainActivity.this);
                                            PrintWidgetProvider
                                                    .requestUpdate(
                                                            MainActivity.this);
                                            recreate();
                                        }
                                    }
                                })
                        .setNegativeButton(I18n.t("Annuler"), null)
                        .show();
            }
        });
        layout.addView(languageButton);
        TextView languageHint = new TextView(this);
        languageHint.setText(I18n.t("Auto suit la langue du téléphone. ")
                + I18n.t("Le changement s'applique tout de suite, ")
                + I18n.t("widgets et notifications compris."));
        languageHint.setTextColor(COLOR_MUTED);
        languageHint.setTextSize(12);
        languageHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(languageHint);

        // Connexion Tailscale automatique (v4.1).
        final android.widget.Switch tailscaleSwitch =
                new android.widget.Switch(this);
        tailscaleSwitch.setText(I18n.t("Connexion Tailscale automatique"));
        tailscaleSwitch.setTextColor(COLOR_TEXT);
        tailscaleSwitch.setTextSize(15);
        tailscaleSwitch.setChecked(
                TailscaleConnector.isAutoConnectEnabled(this));
        tailscaleSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        TailscaleConnector.setAutoConnectEnabled(
                                MainActivity.this, checked);
                        if (checked) {
                            tailscaleGate.reset();
                            maybeAutoConnectTailscale();
                        } else {
                            cancelTailscaleAttempt();
                            hideTailscaleBanner();
                        }
                    }
                });
        layout.addView(tailscaleSwitch);
        TextView tailscaleHint = new TextView(this);
        tailscaleHint.setText(I18n.t("Si l'imprimante active a une adresse ")
                + I18n.t("Tailscale (100.x ou …ts.net) et que le VPN est coupé, ")
                + I18n.t("l'application demande à Tailscale de se connecter à ")
                + I18n.t("l'ouverture, sans ouvrir l'application Tailscale. ")
                + I18n.t("Il faut Tailscale installé, connecté à ton compte et ")
                + I18n.t("autorisé comme VPN au moins une fois. Pour une ")
                + I18n.t("connexion permanente dès le démarrage du téléphone : ")
                + I18n.t("Paramètres Android → VPN → Tailscale → VPN toujours ")
                + I18n.t("actif. Les widgets et les notifications ne lancent ")
                + I18n.t("pas le VPN depuis l'arrière-plan."));
        tailscaleHint.setTextColor(COLOR_MUTED);
        tailscaleHint.setTextSize(12);
        tailscaleHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(tailscaleHint);

        // Notifications d'impression (surveillance arrière-plan).
        final android.widget.Switch notifSwitch = new android.widget.Switch(this);
        notifSwitch.setText(I18n.t("Notifications d'impression"));
        notifSwitch.setTextColor(COLOR_TEXT);
        notifSwitch.setTextSize(15);
        notifSwitch.setChecked(PrintMonitorService.isEnabled(this));
        notifSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        setNotificationsEnabled(checked);
                    }
                });
        layout.addView(notifSwitch);
        TextView notifHint = new TextView(this);
        notifHint.setText(I18n.t("Prévenir quand l'impression se termine, se met ")
                + I18n.t("en pause ou tombe en erreur, même application fermée. ")
                + I18n.t("Une notification discrète reste affichée pendant la ")
                + I18n.t("surveillance ; Tailscale doit rester connecté."));
        notifHint.setTextColor(COLOR_MUTED);
        notifHint.setTextSize(12);
        notifHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(notifHint);

        // Lumière de chambre au lancement (v9.7), activée par défaut.
        final android.widget.Switch printLightSwitch =
                new android.widget.Switch(this);
        printLightSwitch.setText(I18n.t("Allumer la lumière à l’impression"));
        printLightSwitch.setTextColor(COLOR_TEXT);
        printLightSwitch.setTextSize(15);
        printLightSwitch.setChecked(PrintLight.isEnabled(this));
        printLightSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        PrintLight.setEnabled(MainActivity.this, checked);
                        Toast.makeText(MainActivity.this, checked
                                        ? I18n.t("Lumière allumée au lancement ")
                                                + I18n.t("des impressions.")
                                        : I18n.t("Lumière inchangée au lancement ")
                                                + I18n.t("des impressions."),
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(printLightSwitch);
        TextView printLightHint = new TextView(this);
        printLightHint.setText(I18n.t("Allume la lumière de la chambre juste ")
                + I18n.t("avant de lancer une impression depuis l’application ")
                + I18n.t("(Fichiers ou MakerWorld), pour bien voir la première ")
                + I18n.t("couche et la caméra. La lumière est détectée ")
                + I18n.t("automatiquement sur l’imprimante ; si elle ne répond ")
                + I18n.t("pas, l’impression démarre quand même. Ne concerne ")
                + I18n.t("pas les lancements depuis l’écran de l’imprimante."));
        printLightHint.setTextColor(COLOR_MUTED);
        printLightHint.setTextSize(12);
        printLightHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(printLightHint);

        // Timelapse automatique (v5.0), désactivé par défaut.
        final android.widget.Switch timelapseSwitch =
                new android.widget.Switch(this);
        timelapseSwitch.setText(I18n.t("Timelapse automatique"));
        timelapseSwitch.setTextColor(COLOR_TEXT);
        timelapseSwitch.setTextSize(15);
        timelapseSwitch.setChecked(TimelapseManager.isEnabled(this));
        timelapseSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        TimelapseManager.setEnabled(MainActivity.this, checked);
                        if (checked) {
                            requestNotificationPermissionIfNeeded();
                            PrintMonitorService.startIfEnabled(
                                    MainActivity.this);
                        }
                        Toast.makeText(MainActivity.this, checked
                                        ? I18n.t("Timelapse activé : capture pendant ")
                                                + I18n.t("les impressions.")
                                        : I18n.t("Timelapse désactivé."),
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(timelapseSwitch);
        final Button timelapseInterval = new Button(this);
        timelapseInterval.setAllCaps(false);
        timelapseInterval.setTextColor(COLOR_TEXT);
        timelapseInterval.setBackgroundColor(Color.TRANSPARENT);
        timelapseInterval.setText(I18n.t("Intervalle de capture : toutes les ")
                + TimelapsePolicy.intervalLabel(
                        TimelapseManager.intervalSeconds(this)));
        timelapseInterval.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t("Intervalle de capture"))
                        .setSingleChoiceItems(
                                TimelapseManager.intervalLabels(),
                                TimelapseManager.intervalChoiceIndex(
                                        TimelapseManager.intervalSeconds(
                                                MainActivity.this)),
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    @Override public void onClick(
                                            android.content.DialogInterface d,
                                            int which) {
                                        TimelapseManager.setIntervalSeconds(
                                                MainActivity.this,
                                                TimelapsePolicy
                                                        .INTERVAL_CHOICES_SECONDS[which]);
                                        timelapseInterval.setText(
                                                I18n.t("Intervalle de capture : ")
                                                        + I18n.t("toutes les ")
                                                        + TimelapsePolicy
                                                                .intervalLabel(
                                                                        TimelapseManager
                                                                                .intervalSeconds(
                                                                                        MainActivity.this)));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton(I18n.t("Annuler"), null)
                        .show();
            }
        });
        layout.addView(timelapseInterval);
        TextView timelapseHint = new TextView(this);
        timelapseHint.setText(I18n.t("Pendant une impression, une image de la ")
                + I18n.t("caméra est capturée à l'intervalle choisi, puis la ")
                + I18n.t("vidéo MP4 est assemblée à la fin et copiée dans la ")
                + I18n.t("galerie (Movies/U1 Home). Le téléphone doit ")
                + I18n.t("rester joignable à l'imprimante (même Wi-Fi ou ")
                + I18n.t("Tailscale) ; la surveillance discrète reste affichée ")
                + I18n.t("et Android peut la limiter à environ 6 h par jour. ")
                + I18n.t("Plus → Photos et timelapses pour lire, partager, ")
                + "supprimer.");
        timelapseHint.setTextColor(COLOR_MUTED);
        timelapseHint.setTextSize(12);
        timelapseHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(timelapseHint);

        // Alertes firmware paxx12 (v5.0), activées par défaut.
        final android.widget.Switch firmwareSwitch =
                new android.widget.Switch(this);
        firmwareSwitch.setText(I18n.t("Alertes firmware paxx12"));
        firmwareSwitch.setTextColor(COLOR_TEXT);
        firmwareSwitch.setTextSize(15);
        firmwareSwitch.setChecked(FirmwareUpdateManager.isEnabled(this));
        firmwareSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        FirmwareUpdateManager.setEnabled(
                                MainActivity.this, checked);
                        if (checked) {
                            requestNotificationPermissionIfNeeded();
                            FirmwareUpdateManager.scheduleAlarm(
                                    MainActivity.this);
                            FirmwareUpdateManager.maybeCheck(
                                    MainActivity.this, false, null);
                        }
                        Toast.makeText(MainActivity.this, checked
                                        ? I18n.t("Alertes firmware activées.")
                                        : I18n.t("Alertes firmware désactivées."),
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(firmwareSwitch);
        TextView firmwareHint = new TextView(this);
        firmwareHint.setText(I18n.t("Notification quand une nouvelle release ")
                + I18n.t("du firmware étendu paxx12 paraît sur GitHub, ")
                + I18n.t("y compris chaque changement du build de ")
                + I18n.t("développement rolling/develop. Vérification à ")
                + I18n.t("l'ouverture et environ toutes les 12 h ; la ")
                + I18n.t("première vérification initialise l'état sans ")
                + I18n.t("notifier les versions existantes. Rien n'est ")
                + I18n.t("installé automatiquement. Détail : Plus → ")
                + I18n.t("Mises à jour firmware."));
        firmwareHint.setTextColor(COLOR_MUTED);
        firmwareHint.setTextSize(12);
        firmwareHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(firmwareHint);


        // Widgets : temps réel écran allumé (v7.3, défaut activé)
        // + actualisation automatique arrière-plan (v7.2).
        TextView widgetTitle = new TextView(this);
        widgetTitle.setText(I18n.t("Widgets d'écran d'accueil"));
        widgetTitle.setTextColor(COLOR_TEXT);
        widgetTitle.setTextSize(15);
        widgetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(widgetTitle);
        final android.widget.Switch realtimeSwitch =
                new android.widget.Switch(this);
        realtimeSwitch.setText(I18n.t("Temps réel écran allumé"));
        realtimeSwitch.setTextColor(COLOR_TEXT);
        realtimeSwitch.setTextSize(15);
        realtimeSwitch.setChecked(
                WidgetRefreshScheduler.realtimeEnabled(this));
        realtimeSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        WidgetRefreshScheduler.setRealtimeEnabled(
                                MainActivity.this, checked);
                        WidgetRealtimeService.refresh(MainActivity.this);
                        Toast.makeText(MainActivity.this, checked
                                        ? I18n.t("Temps réel widget activé : image ")
                                                + I18n.t("renouvelée toutes les ")
                                                + I18n.t("quelques secondes écran ")
                                                + I18n.t("allumé.")
                                        : I18n.t("Temps réel widget désactivé : ")
                                                + I18n.t("retour à 1 minute."),
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(realtimeSwitch);
        final Button realtimeCadence = new Button(this);
        realtimeCadence.setAllCaps(false);
        realtimeCadence.setTextColor(COLOR_TEXT);
        realtimeCadence.setBackgroundColor(Color.TRANSPARENT);
        realtimeCadence.setText(I18n.t("Temps réel : image toutes les ")
                + WidgetLogic.realtimeCadenceLabel(
                        WidgetRefreshScheduler.realtimeCadenceMs(this)));
        realtimeCadence.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String[] labels = {I18n.t("Toutes les 3 secondes (le plus fluide)"),
                        I18n.t("Toutes les 4 secondes (recommandé)"),
                        I18n.t("Toutes les 5 secondes"),
                        I18n.t("Toutes les 1 minute (batterie)")};
                long current = WidgetRefreshScheduler
                        .realtimeCadenceMs(MainActivity.this);
                int index = current == 3_000L ? 0
                        : current == 5_000L ? 2
                        : current == 60_000L ? 3 : 1;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t("Temps réel du widget caméra"))
                        .setSingleChoiceItems(labels, index,
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    @Override public void onClick(
                                            android.content.DialogInterface d,
                                            int which) {
                                        long cadence = WidgetLogic
                                                .REALTIME_CHOICES_MS[which];
                                        WidgetRefreshScheduler
                                                .setRealtimeCadenceMs(
                                                        MainActivity.this,
                                                        cadence);
                                        WidgetRealtimeService.refresh(
                                                MainActivity.this);
                                        realtimeCadence.setText(
                                                I18n.t("Temps réel : image toutes les ")
                                                        + WidgetLogic
                                                                .realtimeCadenceLabel(cadence));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton(I18n.t("Annuler"), null)
                        .show();
            }
        });
        layout.addView(realtimeCadence);
        TextView realtimeHint = new TextView(this);
        realtimeHint.setText(I18n.t("Écran allumé, l'image du widget caméra ")
                + I18n.t("et le suivi se renouvellent toutes les quelques ")
                + I18n.t("secondes : on voit l'impression bouger. Un widget ")
                + I18n.t("Android ne peut pas afficher de vidéo continue ; ")
                + I18n.t("le vrai direct fluide reste au toucher sur ")
                + I18n.t("l'image. Écran éteint, retour automatique à ")
                + I18n.t("1 minute. Coût : une petite image par cycle, ")
                + I18n.t("seulement écran allumé (données et batterie). ")
                + I18n.t("Une notification discrète indique le service, ")
                + I18n.t("comme Android l'exige. Agrandis le widget en ")
                + I18n.t("hauteur (4×3) pour une image plus grande."));
        realtimeHint.setTextColor(COLOR_MUTED);
        realtimeHint.setTextSize(12);
        realtimeHint.setPadding(0, dp(4), 0, dp(8));
        layout.addView(realtimeHint);
        final Button widgetCadence = new Button(this);
        widgetCadence.setAllCaps(false);
        widgetCadence.setTextColor(COLOR_TEXT);
        widgetCadence.setBackgroundColor(Color.TRANSPARENT);
        widgetCadence.setText(I18n.t("Écran éteint / arrière-plan : toutes les ")
                + WidgetLogic.cadenceLabel(
                        WidgetRefreshScheduler.cadenceMs(this)));
        widgetCadence.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String[] labels = {I18n.t("Toutes les 1 minute (recommandé)"),
                        I18n.t("Toutes les 5 minutes (batterie)")};
                int current = WidgetRefreshScheduler.cadenceMs(MainActivity.this)
                        == WidgetLogic.CADENCE_FAST_MS ? 0 : 1;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t("Actualisation automatique des widgets"))
                        .setSingleChoiceItems(labels, current,
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    @Override public void onClick(
                                            android.content.DialogInterface d,
                                            int which) {
                                        long cadence =
                                                WidgetLogic.CADENCE_CHOICES_MS[which];
                                        WidgetRefreshScheduler.setCadenceMs(
                                                MainActivity.this, cadence);
                                        CameraWidgetProvider.onCadenceChanged(
                                                MainActivity.this);
                                        PrintWidgetProvider.onCadenceChanged(
                                                MainActivity.this);
                                        widgetCadence.setText(
                                                I18n.t("Écran éteint / arrière-plan : toutes les ")
                                                        + WidgetLogic.cadenceLabel(cadence));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton(I18n.t("Annuler"), null)
                        .show();
            }
        });
        layout.addView(widgetCadence);
        TextView widgetHint = new TextView(this);
        widgetHint.setText(I18n.t("Écran éteint, le widget caméra se met ")
                + I18n.t("à jour tout seul à cette cadence, sans toucher ↻. ")
                + I18n.t("Si ton téléphone ")
                + I18n.t("(Xiaomi/MIUI…) retarde quand même les widgets, les ")
                + I18n.t("deux boutons ci-dessous règlent ça en une touche."));
        widgetHint.setTextColor(COLOR_MUTED);
        widgetHint.setTextSize(12);
        widgetHint.setPadding(0, dp(4), 0, dp(8));
        layout.addView(widgetHint);
        if (Build.VERSION.SDK_INT >= 31
                && !WidgetRefreshScheduler.canScheduleExact(this)) {
            Button exactButton = new Button(this);
            exactButton.setText(I18n.t("Autoriser l'actualisation automatique du widget"));
            exactButton.setAllCaps(false);
            exactButton.setTextColor(COLOR_TEXT);
            exactButton.setBackgroundColor(Color.TRANSPARENT);
            exactButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        Intent intent = new Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this,
                                I18n.t("Ouvre Paramètres Android → Applications → ")
                                        + I18n.t("U1 Home → Alarmes et rappels, ")
                                        + "puis autorise.",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            layout.addView(exactButton);
        }
        PowerManager powerManager =
                (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null
                && !powerManager.isIgnoringBatteryOptimizations(getPackageName())) {
            Button batteryButton = new Button(this);
            batteryButton.setText(I18n.t("Batterie : sans restriction pour U1 Home"));
            batteryButton.setAllCaps(false);
            batteryButton.setTextColor(COLOR_TEXT);
            batteryButton.setBackgroundColor(Color.TRANSPARENT);
            batteryButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        Intent intent = new Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this,
                                I18n.t("Ouvre Paramètres Android → Applications → ")
                                        + "U1 Home → Batterie → "
                                        + I18n.t("Sans restriction."),
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            layout.addView(batteryButton);
        }
        TextView widgetHint2 = new TextView(this);
        widgetHint2.setText("");
        widgetHint2.setPadding(0, 0, 0, dp(8));
        layout.addView(widgetHint2);

        // Profils d'imprimantes.
        TextView profilesTitle = new TextView(this);
        profilesTitle.setText(I18n.t("Imprimantes"));
        profilesTitle.setTextColor(COLOR_TEXT);
        profilesTitle.setTextSize(15);
        profilesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(profilesTitle);
        final LinearLayout profilesBox = new LinearLayout(this);
        profilesBox.setOrientation(LinearLayout.VERTICAL);
        layout.addView(profilesBox);
        Button addProfile = new Button(this);
        addProfile.setText(I18n.t("Ajouter une imprimante"));
        addProfile.setAllCaps(false);
        addProfile.setTextColor(COLOR_TEXT);
        addProfile.setBackgroundColor(Color.TRANSPARENT);
        addProfile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAddProfile(); }
        });
        layout.addView(addProfile);
        // Rempli après création du dialogue (besoin de le fermer).
        settingsProfilesBox = profilesBox;

        final AddressForm form = buildAddressForm(layout,
                serverUrl == null ? null : ServerConfig.displayAddress(serverUrl));

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(I18n.t("Réglages"))
                .setView(settingsScroll)
                .setNegativeButton(I18n.t("Fermer"), null)
                .create();
        form.testButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                testAndSave(form, new Runnable() {
                    @Override public void run() {
                        dialog.dismiss();
                        goHome();
                    }
                });
            }
        });
        form.saveAnywayButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (saveAddressFromForm(form)) {
                    dialog.dismiss();
                    goHome();
                }
            }
        });
        dialog.show();
        fillProfilesBox(dialog);
    }

    private LinearLayout settingsProfilesBox;

    private void fillProfilesBox(final AlertDialog settingsDialog) {
        if (settingsProfilesBox == null) {
            return;
        }
        settingsProfilesBox.removeAllViews();
        PrinterProfiles.Profile active = PrinterProfiles.active(this);
        for (final PrinterProfiles.Profile profile : PrinterProfiles.load(this)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            boolean isActive = active != null && active.id.equals(profile.id);
            label.setText((isActive ? "● " : "○ ") + profile.name + "\n"
                    + ServerConfig.displayAddress(profile.url));
            label.setTextColor(isActive ? COLOR_ACCENT : COLOR_TEXT);
            label.setTextSize(14);
            label.setPadding(0, dp(8), dp(8), dp(8));
            label.setClickable(true);
            label.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (PrinterProfiles.setActive(MainActivity.this, profile.id)) {
                        applyActiveProfile();
                        settingsDialog.dismiss();
                        goHome();
                    }
                }
            });
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button delete = new Button(this);
            delete.setText(I18n.t("Supprimer"));
            delete.setAllCaps(false);
            delete.setTextColor(COLOR_MUTED);
            delete.setBackgroundColor(Color.TRANSPARENT);
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(I18n.t("Supprimer ") + profile.name + " ?")
                            .setMessage(I18n.t("Le profil sera retiré de ce téléphone."))
                            .setNegativeButton(I18n.t("Non"), null)
                            .setPositiveButton(I18n.t("Supprimer"),
                                    new android.content.DialogInterface.OnClickListener() {
                                        @Override public void onClick(
                                                android.content.DialogInterface d, int w) {
                                            PrinterProfiles.delete(
                                                    MainActivity.this, profile.id);
                                            applyActiveProfile();
                                            fillProfilesBox(settingsDialog);
                                        }
                                    })
                            .show();
                }
            });
            row.addView(delete);
            settingsProfilesBox.addView(row);
        }
    }

    private void showAddProfile() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), dp(4));
        final EditText nameInput = new EditText(this);
        nameInput.setHint("Nom (ex. U1 atelier)");
        nameInput.setSingleLine(true);
        nameInput.setTextColor(COLOR_TEXT);
        nameInput.setHintTextColor(COLOR_MUTED);
        layout.addView(nameInput);
        final AddressForm form = buildAddressForm(layout, null);
        // Dialogue défilant : sur petit écran ou clavier ouvert, le
        // formulaire complet (nom + adresse + boutons) reste accessible.
        ScrollView addProfileScroll = new ScrollView(this);
        addProfileScroll.addView(layout, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(I18n.t("Ajouter une imprimante"))
                .setView(addProfileScroll)
                .setNegativeButton(I18n.t("Annuler"), null)
                .create();
        form.testButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                testAddressOnly(form, new Runnable() {
                    @Override public void run() {
                        String normalized = ServerConfig.normalizeUrl(
                                form.input.getText().toString());
                        PrinterProfiles.Profile created = PrinterProfiles.add(
                                MainActivity.this,
                                nameInput.getText().toString(), normalized);
                        if (created != null) {
                            PrinterProfiles.setActive(MainActivity.this, created.id);
                            applyActiveProfile();
                            dialog.dismiss();
                            goHome();
                        }
                    }
                });
            }
        });
        form.saveAnywayButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String normalized = ServerConfig.normalizeUrl(
                        form.input.getText().toString());
                if (normalized == null) {
                    setFormStatus(form, "Adresse invalide.");
                    return;
                }
                PrinterProfiles.Profile created = PrinterProfiles.add(
                        MainActivity.this, nameInput.getText().toString(), normalized);
                if (created != null) {
                    PrinterProfiles.setActive(MainActivity.this, created.id);
                    applyActiveProfile();
                    dialog.dismiss();
                    goHome();
                }
            }
        });
        dialog.show();
    }

    /** Bascule rapide d'imprimante depuis l'en-tête. */
    private void showProfileSwitcher() {
        final java.util.List<PrinterProfiles.Profile> profiles =
                PrinterProfiles.load(this);
        if (profiles.isEmpty()) {
            showSettings();
            return;
        }
        PrinterProfiles.Profile active = PrinterProfiles.active(this);
        String[] names = new String[profiles.size()];
        int checked = -1;
        for (int i = 0; i < profiles.size(); i++) {
            names[i] = profiles.get(i).name + "  ("
                    + ServerConfig.displayAddress(profiles.get(i).url) + ")";
            if (active != null && active.id.equals(profiles.get(i).id)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("Imprimante"))
                .setSingleChoiceItems(names, checked,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface dialog, int which) {
                                PrinterProfiles.setActive(MainActivity.this,
                                        profiles.get(which).id);
                                applyActiveProfile();
                                dialog.dismiss();
                                goHome();
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void updateProfileButton() {
        if (profileButton == null) {
            return;
        }
        PrinterProfiles.Profile active = PrinterProfiles.active(this);
        profileButton.setText(active == null ? "" : active.name + " ▾");
    }

    /** Applique le profil actif partout (vues, widgets, surveillance). */
    private void applyActiveProfile() {
        serverUrl = PrinterProfiles.activeUrl(this);
        discoveredObjects = null;
        // Nouveau profil : aucun état ACE de l'ancienne imprimante
        // ne doit colorer les têtes de la nouvelle.
        lastAceStateJson = null;
        multiAceAvailability = MultiAceAvailabilityLogic.UNKNOWN;
        multiAceTracker.reset();
        lastAceFetchAt = 0;
        aceFetchIntervalMs = 0;
        currentUrl = null;
        lastDashboardStatus = null;
        metadataFilename = null;
        metadataEstimatedSeconds = -1;
        metadataRetryAtMillis = 0;
        metadataThumbnail = null;
        metadataThumbnailTried = false;
        // Nouveau profil : session caméra coupée et réarmée, le
        // WebRTC de la nouvelle imprimante repart en premier.
        stopHomeCamera();
        if (dashboardView != null) {
            dashboardView.setCameraFallbackVisible(false);
            dashboardView.mirrorView().setServerUrl(serverUrl);
        }
        if (screenView != null) {
            screenView.setServerUrl(serverUrl);
        }
        if (filesView != null) {
            filesView.setServerUrl(serverUrl);
        }
        if (aceView != null) {
            aceView.setServerUrl(serverUrl);
        }
        if (historyView != null) {
            historyView.setServerUrl(serverUrl);
        }
        if (quickControlsView != null) {
            quickControlsView.setServerUrl(serverUrl);
        }
        if (maintenanceView != null) {
            maintenanceView.setServerUrl(serverUrl);
            maintenanceView.refresh();
        }
        if (makerView != null) {
            makerView.setServerUrl(serverUrl);
            makerView.setAceStateJson(null);
        }
        if (mediaView != null) {
            mediaView.refresh();
        }
        updateProfileButton();
        CameraWidgetProvider.requestForceUpdate(this);
        PrintWidgetProvider.requestForceUpdate(this);
        PrintMonitorService.startIfEnabled(this);
        // Nouveau profil actif : nouvelle session pour Tailscale.
        cancelTailscaleAttempt();
        tailscaleGate.reset();
        printerReachable = null;
        hideTailscaleBanner();
        updatePolling();
        if (activityResumed) {
            maybeAutoConnectTailscale();
        }
    }

    private boolean photoInProgress;

    /**
     * Photo caméra (v5.0) : snapshot haute résolution de
     * l'imprimante active, enregistré dans la galerie (album
     * U1 Home), partage proposé. Android 8/9 : permission
     * d'écriture demandée une fois.
     */
    private void takePhoto() {
        if (serverUrl == null) {
            Toast.makeText(this, I18n.t("Configure d'abord ton imprimante."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (photoInProgress) {
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 29
                && checkSelfPermission(
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PHOTO);
            return;
        }
        photoInProgress = true;
        Toast.makeText(this, I18n.t("Photo en cours…"), Toast.LENGTH_SHORT).show();
        final String url = serverUrl;
        new Thread(new Runnable() {
            @Override public void run() {
                Uri saved = null;
                String error = null;
                try {
                    byte[] jpeg = CameraMedia.fetchSnapshotBytes(url);
                    saved = CameraMedia.saveImageToGallery(
                            MainActivity.this, jpeg,
                            CameraMedia.photoFileName(
                                    System.currentTimeMillis()));
                } catch (Exception e) {
                    error = e.getMessage() == null
                            ? "Photo impossible." : e.getMessage();
                }
                final Uri savedUri = saved;
                final String errorText = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        photoInProgress = false;
                        if (savedUri == null) {
                            Toast.makeText(MainActivity.this,
                                    errorText == null
                                            ? "Photo impossible." : errorText,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(I18n.t("Photo enregistrée"))
                                .setMessage(I18n.t("Dans ta galerie, album ")
                                        + "U1 Home.")
                                .setNegativeButton(I18n.t("Fermer"), null)
                                .setPositiveButton(I18n.t("Partager"),
                                        new android.content.DialogInterface
                                                .OnClickListener() {
                                            @Override public void onClick(
                                                    android.content
                                                            .DialogInterface d,
                                                    int w) {
                                                try {
                                                    startActivity(
                                                            CameraMedia
                                                                    .shareIntent(
                                                                            savedUri,
                                                                            "image/jpeg",
                                                                            I18n.t("Photo Snapmaker")));
                                                } catch (Exception e) {
                                                    Toast.makeText(
                                                            MainActivity.this,
                                                            "Partage impossible.",
                                                            Toast.LENGTH_LONG)
                                                            .show();
                                                }
                                            }
                                        })
                                .show();
                    }
                });
            }
        }, "camera-photo").start();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    android.Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    private void setNotificationsEnabled(boolean enabled) {
        if (enabled) {
            requestNotificationPermissionIfNeeded();
        }
        boolean running = PrintMonitorService.setEnabled(this, enabled);
        Toast.makeText(this, enabled
                        ? (running ? I18n.t("Notifications d'impression activées.")
                                : I18n.t("Notifications activées, surveillance au ")
                                        + "prochain lancement.")
                        : I18n.t("Notifications d'impression désactivées."),
                Toast.LENGTH_LONG).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            PrintMonitorService.startIfEnabled(this);
        } else if (requestCode == REQUEST_STORAGE_PHOTO) {
            if (results.length > 0 && results[0]
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                takePhoto();
            } else {
                Toast.makeText(this, I18n.t("Sans l'autorisation de stockage, ")
                        + I18n.t("la photo ne peut pas aller dans la galerie."),
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Champs communs premier lancement / Réglages. */
    private static final class AddressForm {
        EditText input;
        TextView status;
        Button testButton;
        Button saveAnywayButton;
    }

    private AddressForm buildAddressForm(LinearLayout parent, String initialValue) {
        final AddressForm form = new AddressForm();

        TextView label = new TextView(this);
        label.setText(I18n.t("Adresse IP de l'imprimante"));
        label.setTextColor(COLOR_TEXT);
        label.setTextSize(15);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(label);

        form.input = new EditText(this);
        form.input.setHint(I18n.t("Ex. 192.168.1.50 ou 100.64.0.10"));
        form.input.setSingleLine(true);
        form.input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        form.input.setTextColor(COLOR_TEXT);
        form.input.setHintTextColor(COLOR_MUTED);
        if (initialValue != null) {
            form.input.setText(initialValue);
            form.input.setSelection(form.input.getText().length());
        }
        parent.addView(form.input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        form.status = new TextView(this);
        form.status.setTextColor(COLOR_MUTED);
        form.status.setTextSize(14);
        form.status.setPadding(0, dp(12), 0, dp(12));
        form.status.setVisibility(View.GONE);
        parent.addView(form.status);

        form.testButton = new Button(this);
        form.testButton.setText(I18n.t("Tester et enregistrer"));
        form.testButton.setAllCaps(false);
        form.testButton.setTextColor(Color.BLACK);
        form.testButton.setBackgroundColor(COLOR_ACCENT);
        form.testButton.setPadding(dp(20), dp(12), dp(20), dp(12));
        parent.addView(form.testButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Visible seulement après un test en échec : l'imprimante peut
        // simplement être éteinte au moment de la configuration.
        form.saveAnywayButton = new Button(this);
        form.saveAnywayButton.setText(I18n.t("Enregistrer quand même"));
        form.saveAnywayButton.setAllCaps(false);
        form.saveAnywayButton.setTextColor(COLOR_TEXT);
        form.saveAnywayButton.setBackgroundColor(Color.TRANSPARENT);
        form.saveAnywayButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams anywayParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        anywayParams.topMargin = dp(8);
        parent.addView(form.saveAnywayButton, anywayParams);

        return form;
    }

    private void setFormStatus(AddressForm form, String message) {
        form.status.setText(message);
        form.status.setVisibility(View.VISIBLE);
    }

    /** Valide, teste la joignabilité, puis enregistre si le test passe. */
    private void testAndSave(final AddressForm form, final Runnable onSaved) {
        final String normalized =
                ServerConfig.normalizeUrl(form.input.getText().toString());
        if (normalized == null) {
            setFormStatus(form, "Adresse invalide. Exemples valides : "
                    + "192.168.1.50, 100.64.0.10, snapmaker.local, "
                    + I18n.t("avec un port si besoin (192.168.1.50:8080)."));
            form.saveAnywayButton.setVisibility(View.GONE);
            return;
        }
        form.testButton.setEnabled(false);
        form.saveAnywayButton.setVisibility(View.GONE);
        final boolean waitTailscale = prepareTailscaleForTest(normalized);
        setFormStatus(form, waitTailscale
                ? I18n.t("Connexion Tailscale, puis test vers ")
                        + ServerConfig.displayAddress(normalized) + "…"
                : I18n.t("Test de connexion vers ")
                        + ServerConfig.displayAddress(normalized) + "…");
        new Thread(new Runnable() {
            @Override public void run() {
                if (waitTailscale) {
                    try { Thread.sleep(4000); }
                    catch (InterruptedException ignored) { }
                }
                final boolean reachable = isReachable(normalized)
                        || isReachable(ServerConfig.printerHomeUrl(normalized));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        form.testButton.setEnabled(true);
                        if (reachable) {
                            setFormStatus(form, I18n.t("Connexion réussie, ")
                                    + I18n.t("l'imprimante répond."));
                            if (saveAddress(normalized)) {
                                onSaved.run();
                            }
                        } else {
                            setFormStatus(form, I18n.t("Impossible de joindre ")
                                    + I18n.t("l'imprimante à cette adresse. Vérifie ")
                                    + I18n.t("l'adresse, que le téléphone est sur le ")
                                    + I18n.t("même Wi-Fi (ou Tailscale connecté) et ")
                                    + I18n.t("que l'imprimante est allumée.\n\n")
                                    + I18n.t("Si elle est simplement éteinte pour ")
                                    + I18n.t("le moment, tu peux enregistrer quand même."));
                            form.saveAnywayButton.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }, "multiace-address-test").start();
    }

    /** Teste l'adresse du formulaire sans l'enregistrer. */
    private void testAddressOnly(final AddressForm form, final Runnable onOk) {
        final String normalized =
                ServerConfig.normalizeUrl(form.input.getText().toString());
        if (normalized == null) {
            setFormStatus(form, "Adresse invalide. Exemples valides : "
                    + "192.168.1.50, 100.64.0.10, snapmaker.local.");
            return;
        }
        form.testButton.setEnabled(false);
        final boolean waitTailscale = prepareTailscaleForTest(normalized);
        setFormStatus(form, waitTailscale
                ? I18n.t("Connexion Tailscale, puis test vers ")
                        + ServerConfig.displayAddress(normalized) + "…"
                : I18n.t("Test de connexion vers ")
                        + ServerConfig.displayAddress(normalized) + "…");
        new Thread(new Runnable() {
            @Override public void run() {
                if (waitTailscale) {
                    try { Thread.sleep(4000); }
                    catch (InterruptedException ignored) { }
                }
                final boolean reachable = isReachable(normalized)
                        || isReachable(ServerConfig.printerHomeUrl(normalized));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        form.testButton.setEnabled(true);
                        if (reachable) {
                            onOk.run();
                        } else {
                            setFormStatus(form, I18n.t("Impossible de joindre ")
                                    + I18n.t("l'imprimante à cette adresse. Si elle ")
                                    + I18n.t("est éteinte, enregistre quand même."));
                            form.saveAnywayButton.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }, "multiace-address-test").start();
    }

    /** GET court : l'adresse répond-elle (code HTTP < 400) ? */
    private boolean isReachable(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4000);
            connection.setInstanceFollowRedirects(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.9");
            int code = connection.getResponseCode();
            return code >= 200 && code < 400;
        } catch (Exception e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private boolean saveAddressFromForm(AddressForm form) {
        String normalized = ServerConfig.normalizeUrl(form.input.getText().toString());
        if (normalized == null) {
            setFormStatus(form, "Adresse invalide. Exemples valides : "
                    + "192.168.1.50, 100.64.0.10, snapmaker.local.");
            return false;
        }
        return saveAddress(normalized);
    }

    private boolean saveAddress(String normalizedUrl) {
        PrinterProfiles.Profile active = PrinterProfiles.active(this);
        if (active == null) {
            PrinterProfiles.Profile created = PrinterProfiles.add(
                    this, PrinterProfiles.MIGRATED_NAME, normalizedUrl);
            if (created != null) {
                PrinterProfiles.setActive(this, created.id);
            }
        } else {
            PrinterProfiles.update(this, active.id, active.name, normalizedUrl);
        }
        applyActiveProfile();
        Toast.makeText(this, I18n.t("Adresse enregistrée : ")
                + ServerConfig.displayAddress(normalizedUrl),
                Toast.LENGTH_SHORT).show();
        return true;
    }

    // ------------------------------------------------------------- Cycle de vie


    // ------------------------------------------- MakerWorld → U1 (v8.0)

    /** Import manuel d'un .3mf ou d'un .gcode depuis le téléphone. */
    private void startImportFile(boolean gcode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, gcode
                ? new String[]{"text/x-gcode", "application/x-gcode",
                        "application/octet-stream", "text/plain"}
                : new String[]{"model/3mf",
                        "application/vnd.ms-3mfdocument", "model/stl",
                        "application/sla", "application/octet-stream",
                        "application/zip"});
        try {
            startActivityForResult(intent,
                    gcode ? REQUEST_IMPORT_GCODE : REQUEST_IMPORT_MODEL);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this,
                    I18n.t("Aucune application pour choisir un fichier."),
                    Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Fichier partagé/ouvert vers U1 Home (.3mf ou .gcode) :
     * copié dans la bibliothèque de l'app, écran MakerWorld → U1
     * ouvert dessus. Aucun autre intent n'est intercepté.
     */
    private void handleIncomingFileIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) {
                uri = (Uri) stream;
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        }
        if (uri == null) {
            return;
        }
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) {
            return;
        }
        importUriToLibrary(uri, false);
    }

    /** Copie un Uri (import ou partage) dans la bibliothèque locale. */
    private void importUriToLibrary(final Uri uri, final boolean gcodeHint) {
        new Thread(new Runnable() {
            @Override public void run() {
                File copied = null;
                String error = null;
                try {
                    copied = copyUriToLibrary(uri, gcodeHint);
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final File result = copied;
                final String failure = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (result != null) {
                            Toast.makeText(MainActivity.this,
                                    I18n.t("Fichier reçu : ") + result.getName(),
                                    Toast.LENGTH_LONG).show();
                            if (serverUrl != null && makerView != null) {
                                goMakerWorld();
                                makerView.onFileArrived(result);
                            }
                        } else {
                            Toast.makeText(MainActivity.this,
                                    "Import impossible"
                                            + (failure == null ? "."
                                                    : " : " + failure),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "multiace-import").start();
    }

    private File copyUriToLibrary(Uri uri, boolean gcodeHint)
            throws Exception {
        String displayName = queryDisplayName(uri);
        String lower = displayName == null
                ? "" : displayName.toLowerCase(java.util.Locale.ROOT);
        boolean gcode = gcodeHint || lower.endsWith(".gcode");
        boolean stl = lower.endsWith(".stl");
        if (!gcode && !stl && !lower.endsWith(".3mf")) {
            throw new IllegalArgumentException(
                    I18n.t("seuls les fichiers .3mf, .stl et .gcode sont ")
                            + I18n.t("acceptés ici"));
        }
        String safeName = MakerWorldLogic.safeFileName(displayName,
                gcode ? ".gcode" : stl ? ".stl" : ".3mf");
        File target = new File(MakerWorldView.libraryDir(this), safeName);
        InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) {
            throw new IllegalArgumentException(I18n.t("fichier illisible"));
        }
        long maxBytes = (gcode ? 300L : 150L) * 1024 * 1024;
        long total = 0;
        OutputStream output = new FileOutputStream(target);
        byte[] buffer = new byte[64 * 1024];
        int read;
        try {
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    output.close();
                    input.close();
                    target.delete();
                    throw new IllegalArgumentException(
                            I18n.t("fichier trop gros pour le téléphone"));
                }
                output.write(buffer, 0, read);
            }
        } finally {
            try { input.close(); } catch (Exception ignored) { }
            try { output.close(); } catch (Exception ignored) { }
        }
        return target;
    }

    private String queryDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "modele.3mf" : segment;
    }

    /**
     * Téléchargement déclenché par l'utilisateur sur la page
     * officielle MakerWorld : récupéré avec les
     * cookies de session de la WebView uniquement, puis rangé dans
     * la bibliothèque. Aucune API non officielle, aucun mot de
     * passe lu ni stocké.
     */
    private void downloadModelFile(final String url,
                                        final String userAgent,
                                        final String contentDisposition,
                                        final String mimeType) {
        Toast.makeText(this, I18n.t("Téléchargement du modèle…"),
                Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                File downloaded = null;
                String error = null;
                try {
                    String fileName = fileNameFromDownload(
                            url, contentDisposition);
                    String extension = MakerWorldLogic
                            .modelDownloadExtension(fileName, mimeType, url);
                    if (extension == null) {
                        throw new IllegalArgumentException(
                                I18n.t("ce téléchargement n’est ni un .3mf ")
                                        + I18n.t("ni un .stl"));
                    }
                    String safeName = MakerWorldLogic.safeFileName(
                            fileName, extension);
                    HttpURLConnection connection = (HttpURLConnection)
                            new URL(url).openConnection();
                    connection.setConnectTimeout(10000);
                    connection.setReadTimeout(120000);
                    connection.setInstanceFollowRedirects(true);
                    if (userAgent != null) {
                        connection.setRequestProperty("User-Agent", userAgent);
                    }
                    String cookie = CookieManager.getInstance()
                            .getCookie(url);
                    if (cookie != null && !cookie.isEmpty()) {
                        connection.setRequestProperty("Cookie", cookie);
                    }
                    int code = connection.getResponseCode();
                    if (code < 200 || code >= 300) {
                        throw new IllegalArgumentException(
                                I18n.t("le site a répondu HTTP ") + code
                                        + I18n.t(" (connexion au compte requise ?)"));
                    }
                    File target = new File(
                            MakerWorldView.libraryDir(MainActivity.this),
                            safeName);
                    InputStream input = connection.getInputStream();
                    OutputStream output = new FileOutputStream(target);
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    long total = 0;
                    try {
                        while ((read = input.read(buffer)) != -1) {
                            total += read;
                            if (total > 150L * 1024 * 1024) {
                                throw new IllegalArgumentException(
                                        I18n.t("fichier trop gros pour le téléphone"));
                            }
                            output.write(buffer, 0, read);
                        }
                    } finally {
                        try { input.close(); } catch (Exception ignored) { }
                        try { output.close(); } catch (Exception ignored) { }
                        connection.disconnect();
                    }
                    downloaded = target;
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final File result = downloaded;
                final String failure = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (result != null) {
                            Toast.makeText(MainActivity.this,
                                    I18n.t("Modèle reçu : ") + result.getName(),
                                    Toast.LENGTH_LONG).show();
                            goMakerWorld();
                            makerView.onFileArrived(result);
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(I18n.t("Téléchargement impossible"))
                                    .setMessage(I18n.t("Le fichier n’a pas pu être ")
                                            + I18n.t("récupéré")
                                            + (failure == null ? "."
                                                    : " : " + failure)
                                            + I18n.t("\n\nVérifie que tu es connecté ")
                                            + I18n.t("à ton compte MakerWorld sur la ")
                                            + "page, puis retouche "
                                            + I18n.t("Télécharger. Si la connexion ")
                                            + I18n.t("Google est refusée ici ou si un ")
                                            + I18n.t("anti-robot bloque, télécharge le ")
                                            + I18n.t("fichier dans ton navigateur puis ")
                                            + I18n.t("importe-le ou partage-le vers ")
                                            + "U1 Home.")
                                    .setPositiveButton(I18n.t("Compris"), null)
                                    .show();
                        }
                    }
                });
            }
        }, "multiace-model-download").start();
    }

    private static String fileNameFromDownload(String url,
                                               String contentDisposition) {
        if (contentDisposition != null) {
            String marker = "filename=";
            int start = contentDisposition.toLowerCase(
                    java.util.Locale.ROOT).indexOf(marker);
            if (start >= 0) {
                String name = contentDisposition.substring(
                        start + marker.length()).trim();
                if (name.startsWith("\"") && name.length() > 1) {
                    int end = name.indexOf('"', 1);
                    if (end > 0) {
                        name = name.substring(1, end);
                    }
                } else {
                    int end = name.indexOf(';');
                    if (end > 0) {
                        name = name.substring(0, end);
                    }
                }
                try {
                    name = java.net.URLDecoder.decode(name, "UTF-8");
                } catch (Exception ignored) {
                }
                if (!name.isEmpty()) {
                    return name;
                }
            }
        }
        String path = Uri.parse(url).getLastPathSegment();
        return path == null || path.isEmpty() ? "modele.3mf" : path;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_IMPORT_MODEL
                || requestCode == REQUEST_IMPORT_GCODE) {
            if (resultCode == RESULT_OK && data != null
                    && data.getData() != null) {
                importUriToLibrary(data.getData(),
                        requestCode == REQUEST_IMPORT_GCODE);
            }
            return;
        }
        if (requestCode != REQUEST_FILE_CHOOSER || filePathCallback == null) {
            return;
        }
        Uri[] results = null;
        if (resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clipData = data.getClipData();
            if (clipData != null) {
                for (int i = 0; i < clipData.getItemCount(); i++) {
                    Uri uri = clipData.getItemAt(i).getUri();
                    if (uri != null) {
                        uris.add(uri);
                    }
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                results = uris.toArray(new Uri[0]);
            }
        }
        filePathCallback.onReceiveValue(results);
        filePathCallback = null;
    }

    @Override
    public void onBackPressed() {
        if (currentTab == TAB_CAMERA) {
            // Caméra plein écran : retour à l'onglet précédent.
            showTab(tabBeforeCamera == TAB_CAMERA ? TAB_HOME : tabBeforeCamera);
            return;
        }
        boolean webTab = currentTab == TAB_WEB;
        if (webTab && makerWorldMode && errorView != null
                && errorView.getVisibility() == View.VISIBLE) {
            hideError();
            goMakerWorld();
        } else if (webTab && makerWorldMode && webView != null
                && !webView.canGoBack()) {
            hideError();
            goMakerWorld();
        } else if (webTab && webView != null && webView.canGoBack()) {
            hideError();
            webView.goBack();
        } else if (currentTab != TAB_HOME && serverUrl != null
                && dashboardView != null) {
            goHome();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        updatePolling();
        if (webView != null) {
            webView.onPause();
        }
        if (dashboardView != null) {
            dashboardView.cameraWebView().onPause();
        }
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        // Retour des réglages « sources inconnues » (v9.5) :
        // lancer l'installation de la mise à jour téléchargée.
        AppUpdateManager.maybeInstallPending(this);
        // Retour au premier plan (v9.8) : reproposer une mise à
        // jour connue pas encore installée (une fois par
        // lancement) et revérifier au plus une fois par heure.
        AppUpdateManager.maybeCheckOnStartup(this);
        // Retour au premier plan : les widgets se recalent tout
        // seuls (anti-rafale, échéance garantie sans repoussage).
        CameraWidgetProvider.requestAutoUpdate(this);
        PrintWidgetProvider.requestAutoUpdate(this);
        WidgetRealtimeService.startIfNeeded(this);
        if (webView != null) {
            webView.onResume();
        }
        updatePolling();
        // Retour au premier plan, imprimante injoignable : tenter la
        // connexion Tailscale si elle n'a pas encore été tentée.
        if (Boolean.FALSE.equals(printerReachable)) {
            maybeAutoConnectTailscale();
        }
    }

    @Override
    protected void onDestroy() {
        activityResumed = false;
        if (widgetTriggers != null) {
            widgetTriggers.close();
            widgetTriggers = null;
        }
        cancelTailscaleAttempt();
        tailscaleHandler.removeCallbacksAndMessages(null);
        homeCameraPolicy.onHide();
        homeCameraHandler.removeCallbacksAndMessages(null);
        stopDashboardPolling();
        if (dashboardView != null) {
            dashboardView.mirrorView().stop();
            WebView cameraView = dashboardView.cameraWebView();
            ViewGroup cameraParent = (ViewGroup) cameraView.getParent();
            if (cameraParent != null) {
                cameraParent.removeView(cameraView);
            }
            cameraView.destroy();
        }
        if (screenView != null) {
            screenView.stop();
        }
        if (filesView != null) {
            filesView.stop();
        }
        if (aceView != null) {
            aceView.stop();
        }
        if (historyView != null) {
            historyView.stop();
        }
        if (quickControlsView != null) {
            quickControlsView.stop();
        }
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
