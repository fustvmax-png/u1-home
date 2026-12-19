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
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.os.Looper;
import android.text.InputType;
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
    private static final int COLOR_ACCENT = Color.rgb(255, 138, 61);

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
    /** WebView sur la page officielle MakerWorld (v8.0). */
    private boolean makerWorldMode;
    private Button cameraPhotoButton;
    private ScrollView aceScroll;
    private MultiAceNativeView aceView;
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
    private ProgressBar progressBar;
    private LinearLayout errorView;
    private TextView errorMessage;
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
        refreshButton.setContentDescription("Recharger");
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
        tailscaleBanner.setBackgroundColor(Color.rgb(31, 41, 55));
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
                            "Impossible d'ouvrir Tailscale ni le Play Store.",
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
            @Override public void onStateJson(String json) {
                // Cache partagé : l'Accueil affiche les couleurs des
                // têtes sans relire l'état tout de suite.
                lastAceStateJson = json;
                lastAceFetchAt = System.currentTimeMillis();
                aceFetchIntervalMs = 10000;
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
            @Override public void onOpenWebMultiAce() { goWebMultiAce(); }
            @Override public void onPrintStarted(String filename) { goHome(); }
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
        photoBg.setColor(Color.argb(210, 31, 41, 55));
        photoBg.setCornerRadius(dp(12));
        cameraPhotoButton.setBackground(photoBg);
        cameraPhotoButton.setPadding(dp(18), dp(10), dp(18), dp(10));
        cameraPhotoButton.setContentDescription(
                "Prendre une photo de la caméra");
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
        nav.addView(navItem(R.drawable.ic_nav_home, "Accueil", 0,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goHome(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_files, "Fichiers", 1,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goFiles(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_multiace, "MultiACE", 2,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goMultiAce(); }
                }));
        // v9.8 : Trancher (MakerWorld → U1) en accès direct à
        // la place de l'ancien onglet Caméra. La caméra reste
        // sur l'Accueil (WebRTC, plein écran et photo au toucher
        // de la carte) et via le widget.
        nav.addView(navItem(R.drawable.ic_nav_slicer, "Trancher", 3,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { goMakerWorld(); }
                }));
        nav.addView(navItem(R.drawable.ic_nav_more, "Plus", 4,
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
                bg.setColor(Color.rgb(42, 36, 30));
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

        TextView heading = new TextView(this);
        heading.setText("Impossible de joindre l'imprimante");
        heading.setTextColor(COLOR_TEXT);
        heading.setTextSize(20);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setGravity(Gravity.CENTER);
        layout.addView(heading);

        errorMessage = new TextView(this);
        errorMessage.setTextColor(COLOR_MUTED);
        errorMessage.setTextSize(15);
        errorMessage.setGravity(Gravity.CENTER);
        errorMessage.setPadding(0, dp(16), 0, dp(24));
        layout.addView(errorMessage);

        Button retry = new Button(this);
        retry.setText("Réessayer");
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
        cameraFallbackButton.setText("Ouvrir le flux MJPEG");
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

        Button settings = new Button(this);
        settings.setText("Vérifier l'adresse du serveur");
        settings.setAllCaps(false);
        settings.setTextColor(COLOR_TEXT);
        settings.setBackgroundColor(Color.TRANSPARENT);
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        });
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsParams.topMargin = dp(12);
        layout.addView(settings, settingsParams);

        return layout;
    }

    private void showError(String detail) {
        mainFrameFailed = true;
        progressBar.setVisibility(View.GONE);
        errorMessage.setText(
                "Vérifie que le téléphone est sur le même réseau Wi-Fi que "
                        + "l'imprimante (ou que Tailscale est connecté) et que "
                        + "l'imprimante est allumée.\n\n"
                        + "Adresse : " + currentUrl
                        + (detail == null || detail.isEmpty() ? "" : "\n\n" + detail));
        boolean webrtcFailed = currentUrl != null
                && currentUrl.equals(ServerConfig.cameraLiveUrl(serverUrl));
        boolean mjpegFailed = currentUrl != null
                && currentUrl.equals(ServerConfig.cameraMjpegUrl(serverUrl));
        if (webrtcFailed) {
            cameraFallbackButton.setText("Ouvrir le flux MJPEG");
        } else if (mjpegFailed) {
            cameraFallbackButton.setText("Ouvrir la page caméra");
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
        String ua = settings.getUserAgentString();
        if (ua != null && !ua.contains("U1Home-Android/4.2")) {
            settings.setUserAgentString(ua + " U1Home-Android/4.2");
        }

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
                if (!mainFrameFailed) {
                    hideError();
                }
                CookieManager.getInstance().flush();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame()) {
                    showError("Erreur réseau : " + error.getDescription());
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() >= 400) {
                    showError("Le serveur a répondu avec le code "
                            + response.getStatusCode() + ".");
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                showError("Erreur de certificat SSL, connexion refusée par sécurité.");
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
                            "Aucune application pour choisir un fichier.",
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
                    // Téléchargement du profil auteur depuis la page
                    // officielle : récupéré dans la bibliothèque de
                    // l'app avec les cookies de session de la WebView
                    // (connexion faite par l'utilisateur lui-même).
                    downloadMakerWorldFile(url, userAgent,
                            contentDisposition, mimeType);
                    return;
                }
                if (url != null && url.startsWith("blob:")) {
                    Toast.makeText(MainActivity.this,
                            "Ce téléchargement n'est pas pris en charge dans l'application.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                openExternal(Uri.parse(url));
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
                // Page officielle MakerWorld et ses redirections de
                // connexion (Bambu, Google, anti-robot) : rester dans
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
            Toast.makeText(this, "Aucune application pour ouvrir ce lien.",
                    Toast.LENGTH_LONG).show();
        }
    }

    // -------------------------------------------------------------- Actions

    /** Onglet Accueil : tableau de bord natif. */
    private void goHome() {
        if (serverUrl != null) {
            showTab(TAB_HOME);
        }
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
        makerWorldMode = false;
        if (serverUrl != null) {
            showTab(TAB_WEB);
            if (!serverUrl.equals(currentUrl)) {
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
            makerWorldMode = false;
            makerView.setServerUrl(serverUrl);
            makerView.setAceStateJson(lastAceStateJson);
            showTab(TAB_MAKER);
            makerView.start();
        }
    }

    /** Page officielle MakerWorld dans la WebView (connexion par l'utilisateur). */
    private void openMakerWorldPage(String url) {
        makerWorldMode = true;
        showTab(TAB_WEB);
        loadPage(url);
        Toast.makeText(this,
                "Connecte-toi si le site le demande, choisis le profil de "
                        + "l’auteur puis touche Télécharger : le fichier "
                        + "arrivera dans U1 Home.",
                Toast.LENGTH_LONG).show();
    }

    /** Menu Plus : Écran, Historique, photos, firmware, entretien… */
    private void showMoreMenu() {
        final String[] items = {"Écran de l'imprimante",
                "Historique", "MakerWorld → U1", "Photos et timelapses",
                "Mises à jour firmware", "Entretien",
                "Page web MultiACE", "Vérifier les mises à jour",
                "Réglages"};
        new AlertDialog.Builder(this)
                .setTitle("Plus")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(
                            android.content.DialogInterface dialog, int which) {
                        if (which == 0) {
                            goScreen();
                        } else if (which == 1) {
                            goHistory();
                        } else if (which == 2) {
                            goMakerWorld();
                        } else if (which == 3) {
                            goMedia();
                        } else if (which == 4) {
                            goFirmware();
                        } else if (which == 5) {
                            goMaintenance();
                        } else if (which == 6) {
                            goWebMultiAce();
                        } else if (which == 7) {
                            AppUpdateManager.checkManually(
                                    MainActivity.this);
                        } else {
                            showSettings();
                        }
                    }
                })
                .show();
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

    /** Page firmware-config dans l'application (activation Remote Screen). */
    private void openFirmwareConfig() {
        if (serverUrl != null) {
            showTab(TAB_WEB);
            activeNavIndex = 4;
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
        activeNavIndex = NavigationLogic.navIndexForTab(tab);
        updateNavState();
        dashboardScroll.setVisibility(tab == TAB_HOME ? View.VISIBLE : View.GONE);
        screenView.setVisibility(tab == TAB_SCREEN ? View.VISIBLE : View.GONE);
        filesView.setVisibility(tab == TAB_FILES ? View.VISIBLE : View.GONE);
        aceScroll.setVisibility(tab == TAB_MULTIACE ? View.VISIBLE : View.GONE);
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
                && aceView != null) {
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
        if (homeVisible) {
            startDashboardPolling();
            startHomeCamera();
            dashboardView.mirrorView().start();
            dashboardView.startTicker();
        } else {
            stopDashboardPolling();
            stopHomeCamera();
            dashboardView.mirrorView().stop();
            dashboardView.stopTicker();
        }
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
            if (activityResumed && currentTab == TAB_MULTIACE && serverUrl != null) {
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
        if (currentTab == TAB_HOME) {
            // ↻ manuel : réarmer une tentative Tailscale si besoin.
            if (!tailscaleConnecting
                    && !TailscaleConnector.isTailscaleActive(this)) {
                tailscaleGate.reset();
                maybeAutoConnectTailscale();
            }
            interruptDashboardThreads();
            // ↻ recharge toujours le WebRTC de l'Accueil en premier,
            // y compris depuis le repli snapshot temporaire.
            startHomeCamera(true);
            dashboardView.mirrorView().retry();
        } else if (currentTab == TAB_SCREEN) {
            screenView.retry();
        } else if (currentTab == TAB_FILES) {
            filesView.refresh();
        } else if (currentTab == TAB_HISTORY) {
            historyView.refresh();
        } else if (currentTab == TAB_MULTIACE) {
            // ↻ : relecture immédiate de l'état des bobines.
            aceView.refreshNow();
        } else if (currentTab == TAB_MEDIA) {
            mediaView.refresh();
        } else if (currentTab == TAB_FIRMWARE) {
            firmwareView.start();
        } else if (currentTab == TAB_MAINTENANCE) {
            maintenanceView.start();
        } else if (currentTab == TAB_MAKER) {
            makerView.setAceStateJson(lastAceStateJson);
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

    private void loadPage(String url) {
        currentUrl = url;
        hideError();
        webView.setVisibility(View.VISIBLE);
        webView.loadUrl(url);
    }

    private void reload() {
        if (currentTab == TAB_HOME || currentTab == TAB_SCREEN) {
            refreshCurrent();
            return;
        }
        hideError();
        if (webView.getUrl() == null || mainFrameFailed) {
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
                showTailscaleBanner("Un autre VPN est actif : Tailscale "
                        + "ne peut pas se connecter automatiquement. "
                        + "Coupe l'autre VPN ou ouvre Tailscale.",
                        "Ouvrir Tailscale");
                break;
            case NOT_INSTALLED:
                showTailscaleBanner("Tailscale n'est pas installé sur ce "
                        + "téléphone : l'adresse de l'imprimante est une "
                        + "adresse Tailscale, installe l'application puis "
                        + "connecte-toi à ton compte.",
                        "Installer Tailscale");
                break;
            case CONNECT:
                if (!tailscaleGate.tryAcquire()) {
                    break;
                }
                tailscaleConnecting = true;
                tailscaleAutomationTried = false;
                tailscaleAttemptStartedAt = System.currentTimeMillis();
                showTailscaleBanner("Connexion Tailscale…", null);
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
                showTailscaleBanner("Tailscale ne s'est pas connecté. "
                        + "Vérifie dans Tailscale que tu es connecté à ton "
                        + "compte et que le VPN est autorisé, puis touche "
                        + "↻ pour réessayer.", "Ouvrir Tailscale");
                return;
            }
            scheduleTailscaleCheck(1000);
        }
    };

    private void onTailscaleConnected() {
        tailscaleConnecting = false;
        tailscaleHandler.removeCallbacks(tailscaleCheckRunnable);
        showTailscaleBanner("Tailscale connecté.", null);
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
            if (discoveredObjects == null) {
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
                    if (AceStateParser.parse(aceJson).hasData()) {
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
                        aceFetchIntervalMs = 3000;
                    }
                } catch (Exception e) {
                    String message = e.getMessage() == null
                            ? "" : e.getMessage();
                    aceFetchIntervalMs = message.contains("HTTP 404")
                            ? 60000 : 3000;
                    // Matériaux ACE indisponibles : info imprimante
                    // seule, nouvel essai au cycle prévu.
                }
            }
            return true;
        } catch (Exception e) {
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
                && metadataEstimatedSeconds > 0) {
            status.estimatedTimeSeconds = metadataEstimatedSeconds;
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
            metadataFilename = status.filename;
            metadataEstimatedSeconds = estimated;
            metadataRetryAtMillis = estimated > 0 ? 0 : now + 60000;
            if (estimated > 0) {
                status.estimatedTimeSeconds = estimated;
            }
        } catch (Exception ignored) {
            metadataFilename = status.filename;
            metadataEstimatedSeconds = -1;
            metadataRetryAtMillis = now + 60000;
        }
    }

    private void postStatus(final int generation, final PrinterStatus status) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (generation == dashboardGeneration && dashboardView != null) {
                    dashboardView.update(status, true, null);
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
            String json = httpGetText(ServerConfig.objectsListUrl(serverUrl), true);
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
                throw new IllegalStateException("aucun objet connu");
            }
        } catch (Exception e) {
            selected.clear();
            String[] fallback = {"print_stats", "virtual_sdcard", "display_status",
                    "toolhead", "extruder", "extruder1", "extruder2", "extruder3",
                    "heater_bed"};
            for (String name : fallback) {
                selected.add(name);
            }
        }
        discoveredObjects = selected;
    }

    private String httpGetText(String url, boolean statusFlux) throws Exception {
        return new String(httpGetBytes(url, statusFlux), "UTF-8");
    }

    /**
     * GET avec timeouts courts et connexion suivie : stopDashboardPolling
     * peut couper une requête en vol au lieu d'attendre son timeout.
     */
    private byte[] httpGetBytes(String url, boolean statusFlux) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            if (statusFlux) {
                statusConnection = connection;
            } else {
                cameraConnection = connection;
            }
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(2500);
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.9");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code + " sur " + url);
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
                    .setTitle("Annuler l'impression ?")
                    .setMessage("L'impression en cours sera définitivement "
                            + "arrêtée. Cette action est irréversible.")
                    .setNegativeButton("Non", null)
                    .setPositiveButton("Oui, annuler",
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        android.content.DialogInterface dialog, int which) {
                                    executeCommand(action);
                                }
                            })
                    .show();
        } else if ("emergency".equals(action)) {
            new AlertDialog.Builder(this)
                    .setTitle("Arrêt d'urgence ?")
                    .setMessage("L'imprimante s'arrêtera immédiatement "
                            + "(moteurs et chauffages coupés). Elle devra "
                            + "ensuite être redémarrée.")
                    .setNegativeButton("Non", null)
                    .setPositiveButton("Oui, arrêt d'urgence",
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

    private void applyDeclaredToStatus(PrinterStatus status) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        ToolheadFilamentLogic.decodeDeclared(
                getSharedPreferences(ServerConfig.PREFS, MODE_PRIVATE)
                        .getString(declaredPrefKey(), ""), colors, materials);
        status.applyDeclaredFilaments(colors, materials);
    }

    private void saveDeclared(int head, String color, String material) {
        String[] colors = new String[4];
        String[] materials = new String[4];
        android.content.SharedPreferences prefs =
                getSharedPreferences(ServerConfig.PREFS, MODE_PRIVATE);
        ToolheadFilamentLogic.decodeDeclared(
                prefs.getString(declaredPrefKey(), ""), colors, materials);
        colors[head] = color;
        materials[head] = material;
        prefs.edit().putString(declaredPrefKey(),
                ToolheadFilamentLogic.encodeDeclared(colors, materials)).apply();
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
            Toast.makeText(this, "État des têtes pas encore lu, "
                    + "réessaie dans quelques secondes.", Toast.LENGTH_LONG).show();
            return;
        }
        final PrinterStatus.Toolhead tool = status.toolheads.get(head);
        StringBuilder info = new StringBuilder();
        info.append(tool.material.isEmpty() ? "Matériau inconnu" : tool.material);
        if (!tool.color.isEmpty()) {
            info.append(" · couleur ").append(tool.color);
        }
        info.append("\n").append(tool.aceFed
                ? "Alimentée par un ACE."
                : tool.loadedKnown
                ? (tool.loaded ? "Filament chargé (capteur)."
                        : "Aucun filament détecté (capteur).")
                : "État chargé/vide inconnu.");
        if ("declared".equals(tool.filamentSource)) {
            info.append("\nCouleur/matériau déclarés dans l'application "
                    + "(pas lus sur l'imprimante).");
        }
        info.append("\nBuse : ").append(
                PrinterStatus.formatTemperature(tool.temperature));
        if (tool.aceFed) {
            new AlertDialog.Builder(this)
                    .setTitle("Tête T" + (head + 1))
                    .setMessage(info + "\n\nChargement et déchargement de "
                            + "cette tête se font dans l'onglet MultiACE, "
                            + "pour ne pas casser le flux ACE.")
                    .setNegativeButton("Fermer", null)
                    .setPositiveButton("Ouvrir MultiACE",
                            new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        android.content.DialogInterface d, int w) {
                                    goMultiAce();
                                }
                            }).show();
            return;
        }
        final String[] actions = {"↓ Charger un filament",
                "↑ Décharger le filament",
                "Déclarer couleur et matériau"};
        new AlertDialog.Builder(this)
                .setTitle("Tête T" + (head + 1))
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
                .setNegativeButton("Fermer", null)
                .show();
    }

    private void chooseMaterialThenColor(final int head, final int action) {
        String[] items = new String[ToolheadFilamentLogic.MATERIALS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = ToolheadFilamentLogic.MATERIALS[i] + "  (~"
                    + ToolheadFilamentLogic.MATERIAL_TEMPS[i] + " °C)";
        }
        new AlertDialog.Builder(this)
                .setTitle("Matériau de la bobine T" + (head + 1))
                .setItems(items,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                chooseColor(head, action,
                                        ToolheadFilamentLogic.MATERIALS[which]);
                            }
                        })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void chooseColor(final int head, final int action,
                             final String material) {
        new AlertDialog.Builder(this)
                .setTitle("Couleur de la bobine")
                .setItems(ToolheadFilamentLogic.COLOR_NAMES,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int which) {
                                String color =
                                        ToolheadFilamentLogic.COLOR_HEX[which];
                                if (action == ToolheadFilamentLogic.ACTION_LOAD) {
                                    confirmToolheadLoad(head, material, color);
                                } else {
                                    declareToolheadFilament(head, material, color);
                                }
                            }
                        })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void confirmToolheadLoad(final int head, final String material,
                                     final String color) {
        new AlertDialog.Builder(this)
                .setTitle("Charger T" + (head + 1) + " ?")
                .setMessage("Bobine " + material + " " + color + ".\n\n"
                        + "Avant de valider : coupe le bout du filament en "
                        + "biseau (45°) et pousse-le dans l'entrée du "
                        + "chargeur n°" + (head + 1) + " jusqu'à sentir "
                        + "l'entraînement.\n\nL'imprimante va chauffer la "
                        + "buse (~" + ToolheadFilamentLogic.materialTemp(material)
                        + " °C), alimenter puis purger un peu de filament. "
                        + "La première fois, surveille la tête.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Oui, charger",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                runToolheadAction(head,
                                        ToolheadFilamentLogic.ACTION_LOAD,
                                        material, color);
                            }
                        }).show();
    }

    private void confirmToolheadUnload(final int head) {
        new AlertDialog.Builder(this)
                .setTitle("Décharger T" + (head + 1) + " ?")
                .setMessage("L'imprimante va chauffer la buse puis "
                        + "rétracter le filament vers le chargeur. "
                        + "Enroule ensuite la bobine à la main pour "
                        + "rentrer le filament restant.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Oui, décharger",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                runToolheadAction(head,
                                        ToolheadFilamentLogic.ACTION_UNLOAD,
                                        "", "");
                            }
                        }).show();
    }

    private void declareToolheadFilament(final int head, final String material,
                                         final String color) {
        saveDeclared(head, color, material);
        runToolheadAction(head, ToolheadFilamentLogic.ACTION_DECLARE,
                material, color);
    }

    /**
     * Revérifie l'état d'impression juste avant l'envoi, applique les
     * garde-fous, puis envoie le script (feed natif : réponse longue,
     * jusqu'à ~3 min le temps de chauffer).
     */
    private void runToolheadAction(final int head, final int action,
                                   final String material, final String color) {
        if (serverUrl == null || toolheadCommandInFlight) {
            return;
        }
        toolheadCommandInFlight = true;
        final String url = serverUrl;
        Toast.makeText(this, "T" + (head + 1) + " : vérification…",
                Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    String json = httpGetText(ServerConfig.originOf(url)
                            + "/printer/objects/query?print_stats=state"
                            + "&print_task_config=filament_exist,filament_official",
                            true);
                    PrinterStatus fresh = PrinterStatus.fromMoonrakerJson(json);
                    // Têtes absentes de cette réponse ciblée : état
                    // chargé/official depuis le dernier état complet.
                    boolean loadedKnown = false;
                    boolean loaded = false;
                    boolean official = false;
                    boolean aceFed = false;
                    PrinterStatus last = lastDashboardStatus;
                    if (last != null && head < last.toolheads.size()) {
                        PrinterStatus.Toolhead tool = last.toolheads.get(head);
                        loadedKnown = tool.loadedKnown;
                        loaded = tool.loaded;
                        official = tool.official;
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
                        outcome = "T" + (head + 1) + " : couleur/matériau "
                                + "enregistrés dans l'application seulement "
                                + "(imprimante non modifiée : "
                                + (official ? "bobine RFID reconnue"
                                        : aceFed ? "tête alimentée par un ACE"
                                        : "impression en cours") + ").";
                    } else {
                        String script;
                        if (action == ToolheadFilamentLogic.ACTION_LOAD) {
                            script = ToolheadFilamentLogic.loadScript(
                                    head, material, color, official);
                        } else if (action == ToolheadFilamentLogic.ACTION_UNLOAD) {
                            script = ToolheadFilamentLogic.unloadCommand(head);
                        } else {
                            script = ToolheadFilamentLogic.declareScript(
                                    head, material, color);
                        }
                        postGcodeScript(url, script, 180000);
                        if (action == ToolheadFilamentLogic.ACTION_LOAD) {
                            saveDeclared(head, color, material);
                            outcome = "T" + (head + 1) + " : chargement terminé. "
                                    + "Vérifie que le filament sort bien "
                                    + "purge faite.";
                        } else if (action == ToolheadFilamentLogic.ACTION_UNLOAD) {
                            outcome = "T" + (head + 1) + " : déchargement "
                                    + "terminé, enroule la bobine.";
                        } else {
                            outcome = "T" + (head + 1) + " : couleur et matériau "
                                    + "enregistrés sur l'imprimante.";
                        }
                    }
                } catch (Exception e) {
                    outcome = "T" + (head + 1) + " : échec ou délai dépassé. "
                            + "Vérifie l'état de la tête avant de réessayer "
                            + "(ne relance pas un chargement à l'aveugle).";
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
                                : "resume".equals(action) ? "Reprise"
                                : "cancel".equals(action) ? "Annulation"
                                : "Arrêt d'urgence";
                        Toast.makeText(MainActivity.this,
                                ok ? label + " : commande envoyée."
                                        : label + " : échec, imprimante injoignable "
                                        + "ou commande refusée.",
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
        intro.setText("Application non officielle, non affiliée à Snapmaker.\n\nBienvenue ! Indique l'adresse de ta Snapmaker U1 pour "
                + "la contrôler depuis U1 Home.\n\n"
                + "Tu la trouves sur l'écran de l'imprimante (réglages réseau) "
                + "ou dans l'application Tailscale si tu l'utilises à distance.");
        intro.setTextColor(COLOR_MUTED);
        intro.setTextSize(15);
        intro.setPadding(0, dp(16), 0, dp(24));
        layout.addView(intro);

        final AddressForm form = buildAddressForm(layout, null);

        TextView examples = new TextView(this);
        examples.setText("Exemples :\n"
                + "• Même Wi-Fi à la maison : 192.168.1.50\n"
                + "• À distance via Tailscale : 100.64.0.10\n"
                + "• Nom d'hôte : snapmaker.local\n\n"
                + "Le téléphone doit être sur le même réseau Wi-Fi que "
                + "l'imprimante, ou connecté à Tailscale, et l'imprimante "
                + "doit être allumée.");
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

    /** Réglages : changer l'adresse à tout moment, avec test. */
    private void showSettings() {
        ScrollView settingsScroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), dp(4));
        settingsScroll.addView(layout);

        // Connexion Tailscale automatique (v4.1).
        final android.widget.Switch tailscaleSwitch =
                new android.widget.Switch(this);
        tailscaleSwitch.setText("Connexion Tailscale automatique");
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
        tailscaleHint.setText("Si l'imprimante active a une adresse "
                + "Tailscale (100.x ou …ts.net) et que le VPN est coupé, "
                + "l'application demande à Tailscale de se connecter à "
                + "l'ouverture, sans ouvrir l'application Tailscale. "
                + "Il faut Tailscale installé, connecté à ton compte et "
                + "autorisé comme VPN au moins une fois. Pour une "
                + "connexion permanente dès le démarrage du téléphone : "
                + "Paramètres Android → VPN → Tailscale → VPN toujours "
                + "actif. Les widgets et les notifications ne lancent "
                + "pas le VPN depuis l'arrière-plan.");
        tailscaleHint.setTextColor(COLOR_MUTED);
        tailscaleHint.setTextSize(12);
        tailscaleHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(tailscaleHint);

        // Notifications d'impression (surveillance arrière-plan).
        final android.widget.Switch notifSwitch = new android.widget.Switch(this);
        notifSwitch.setText("Notifications d'impression");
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
        notifHint.setText("Prévenir quand l'impression se termine, se met "
                + "en pause ou tombe en erreur, même application fermée. "
                + "Une notification discrète reste affichée pendant la "
                + "surveillance ; Tailscale doit rester connecté.");
        notifHint.setTextColor(COLOR_MUTED);
        notifHint.setTextSize(12);
        notifHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(notifHint);

        // Lumière de chambre au lancement (v9.7), activée par défaut.
        final android.widget.Switch printLightSwitch =
                new android.widget.Switch(this);
        printLightSwitch.setText("Allumer la lumière à l’impression");
        printLightSwitch.setTextColor(COLOR_TEXT);
        printLightSwitch.setTextSize(15);
        printLightSwitch.setChecked(PrintLight.isEnabled(this));
        printLightSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        PrintLight.setEnabled(MainActivity.this, checked);
                        Toast.makeText(MainActivity.this, checked
                                        ? "Lumière allumée au lancement "
                                                + "des impressions."
                                        : "Lumière inchangée au lancement "
                                                + "des impressions.",
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(printLightSwitch);
        TextView printLightHint = new TextView(this);
        printLightHint.setText("Allume la lumière de la chambre juste "
                + "avant de lancer une impression depuis l’application "
                + "(Fichiers ou MakerWorld), pour bien voir la première "
                + "couche et la caméra. La lumière est détectée "
                + "automatiquement sur l’imprimante ; si elle ne répond "
                + "pas, l’impression démarre quand même. Ne concerne "
                + "pas les lancements depuis l’écran de l’imprimante.");
        printLightHint.setTextColor(COLOR_MUTED);
        printLightHint.setTextSize(12);
        printLightHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(printLightHint);

        // Timelapse automatique (v5.0), désactivé par défaut.
        final android.widget.Switch timelapseSwitch =
                new android.widget.Switch(this);
        timelapseSwitch.setText("Timelapse automatique");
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
                                        ? "Timelapse activé : capture pendant "
                                                + "les impressions."
                                        : "Timelapse désactivé.",
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(timelapseSwitch);
        final Button timelapseInterval = new Button(this);
        timelapseInterval.setAllCaps(false);
        timelapseInterval.setTextColor(COLOR_TEXT);
        timelapseInterval.setBackgroundColor(Color.TRANSPARENT);
        timelapseInterval.setText("Intervalle de capture : toutes les "
                + TimelapsePolicy.intervalLabel(
                        TimelapseManager.intervalSeconds(this)));
        timelapseInterval.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Intervalle de capture")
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
                                                "Intervalle de capture : "
                                                        + "toutes les "
                                                        + TimelapsePolicy
                                                                .intervalLabel(
                                                                        TimelapseManager
                                                                                .intervalSeconds(
                                                                                        MainActivity.this)));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton("Annuler", null)
                        .show();
            }
        });
        layout.addView(timelapseInterval);
        TextView timelapseHint = new TextView(this);
        timelapseHint.setText("Pendant une impression, une image de la "
                + "caméra est capturée à l'intervalle choisi, puis la "
                + "vidéo MP4 est assemblée à la fin et copiée dans la "
                + "galerie (Movies/U1 Home). Le téléphone doit "
                + "rester joignable à l'imprimante (même Wi-Fi ou "
                + "Tailscale) ; la surveillance discrète reste affichée "
                + "et Android peut la limiter à environ 6 h par jour. "
                + "Plus → Photos et timelapses pour lire, partager, "
                + "supprimer.");
        timelapseHint.setTextColor(COLOR_MUTED);
        timelapseHint.setTextSize(12);
        timelapseHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(timelapseHint);

        // Alertes firmware paxx12 (v5.0), activées par défaut.
        final android.widget.Switch firmwareSwitch =
                new android.widget.Switch(this);
        firmwareSwitch.setText("Alertes firmware paxx12");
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
                                        ? "Alertes firmware activées."
                                        : "Alertes firmware désactivées.",
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(firmwareSwitch);
        TextView firmwareHint = new TextView(this);
        firmwareHint.setText("Notification quand une nouvelle release "
                + "du firmware étendu paxx12 paraît sur GitHub, "
                + "y compris chaque changement du build de "
                + "développement rolling/develop. Vérification à "
                + "l'ouverture et environ toutes les 12 h ; la "
                + "première vérification initialise l'état sans "
                + "notifier les versions existantes. Rien n'est "
                + "installé automatiquement. Détail : Plus → "
                + "Mises à jour firmware.");
        firmwareHint.setTextColor(COLOR_MUTED);
        firmwareHint.setTextSize(12);
        firmwareHint.setPadding(0, dp(4), 0, dp(16));
        layout.addView(firmwareHint);


        // Widgets : temps réel écran allumé (v7.3, défaut activé)
        // + actualisation automatique arrière-plan (v7.2).
        TextView widgetTitle = new TextView(this);
        widgetTitle.setText("Widgets d'écran d'accueil");
        widgetTitle.setTextColor(COLOR_TEXT);
        widgetTitle.setTextSize(15);
        widgetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(widgetTitle);
        final android.widget.Switch realtimeSwitch =
                new android.widget.Switch(this);
        realtimeSwitch.setText("Temps réel écran allumé");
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
                                        ? "Temps réel widget activé : image "
                                                + "renouvelée toutes les "
                                                + "quelques secondes écran "
                                                + "allumé."
                                        : "Temps réel widget désactivé : "
                                                + "retour à 1 minute.",
                                Toast.LENGTH_LONG).show();
                    }
                });
        layout.addView(realtimeSwitch);
        final Button realtimeCadence = new Button(this);
        realtimeCadence.setAllCaps(false);
        realtimeCadence.setTextColor(COLOR_TEXT);
        realtimeCadence.setBackgroundColor(Color.TRANSPARENT);
        realtimeCadence.setText("Temps réel : image toutes les "
                + WidgetLogic.realtimeCadenceLabel(
                        WidgetRefreshScheduler.realtimeCadenceMs(this)));
        realtimeCadence.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String[] labels = {"Toutes les 3 secondes (le plus fluide)",
                        "Toutes les 4 secondes (recommandé)",
                        "Toutes les 5 secondes",
                        "Toutes les 1 minute (batterie)"};
                long current = WidgetRefreshScheduler
                        .realtimeCadenceMs(MainActivity.this);
                int index = current == 3_000L ? 0
                        : current == 5_000L ? 2
                        : current == 60_000L ? 3 : 1;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Temps réel du widget caméra")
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
                                                "Temps réel : image toutes les "
                                                        + WidgetLogic
                                                                .realtimeCadenceLabel(cadence));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton("Annuler", null)
                        .show();
            }
        });
        layout.addView(realtimeCadence);
        TextView realtimeHint = new TextView(this);
        realtimeHint.setText("Écran allumé, l'image du widget caméra "
                + "et le suivi se renouvellent toutes les quelques "
                + "secondes : on voit l'impression bouger. Un widget "
                + "Android ne peut pas afficher de vidéo continue ; "
                + "le vrai direct fluide reste au toucher sur "
                + "l'image. Écran éteint, retour automatique à "
                + "1 minute. Coût : une petite image par cycle, "
                + "seulement écran allumé (données et batterie). "
                + "Une notification discrète indique le service, "
                + "comme Android l'exige. Agrandis le widget en "
                + "hauteur (4×3) pour une image plus grande.");
        realtimeHint.setTextColor(COLOR_MUTED);
        realtimeHint.setTextSize(12);
        realtimeHint.setPadding(0, dp(4), 0, dp(8));
        layout.addView(realtimeHint);
        final Button widgetCadence = new Button(this);
        widgetCadence.setAllCaps(false);
        widgetCadence.setTextColor(COLOR_TEXT);
        widgetCadence.setBackgroundColor(Color.TRANSPARENT);
        widgetCadence.setText("Écran éteint / arrière-plan : toutes les "
                + WidgetLogic.cadenceLabel(
                        WidgetRefreshScheduler.cadenceMs(this)));
        widgetCadence.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String[] labels = {"Toutes les 1 minute (recommandé)",
                        "Toutes les 5 minutes (batterie)"};
                int current = WidgetRefreshScheduler.cadenceMs(MainActivity.this)
                        == WidgetLogic.CADENCE_FAST_MS ? 0 : 1;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Actualisation automatique des widgets")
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
                                                "Écran éteint / arrière-plan : toutes les "
                                                        + WidgetLogic.cadenceLabel(cadence));
                                        d.dismiss();
                                    }
                                })
                        .setNegativeButton("Annuler", null)
                        .show();
            }
        });
        layout.addView(widgetCadence);
        TextView widgetHint = new TextView(this);
        widgetHint.setText("Écran éteint, le widget caméra se met "
                + "à jour tout seul à cette cadence, sans toucher ↻. "
                + "Si ton téléphone "
                + "(Xiaomi/MIUI…) retarde quand même les widgets, les "
                + "deux boutons ci-dessous règlent ça en une touche.");
        widgetHint.setTextColor(COLOR_MUTED);
        widgetHint.setTextSize(12);
        widgetHint.setPadding(0, dp(4), 0, dp(8));
        layout.addView(widgetHint);
        if (Build.VERSION.SDK_INT >= 31
                && !WidgetRefreshScheduler.canScheduleExact(this)) {
            Button exactButton = new Button(this);
            exactButton.setText("Autoriser l'actualisation automatique du widget");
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
                                "Ouvre Paramètres Android → Applications → "
                                        + "U1 Home → Alarmes et rappels, "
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
            batteryButton.setText("Batterie : sans restriction pour U1 Home");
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
                                "Ouvre Paramètres Android → Applications → "
                                        + "U1 Home → Batterie → "
                                        + "Sans restriction.",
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
        profilesTitle.setText("Imprimantes");
        profilesTitle.setTextColor(COLOR_TEXT);
        profilesTitle.setTextSize(15);
        profilesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        layout.addView(profilesTitle);
        final LinearLayout profilesBox = new LinearLayout(this);
        profilesBox.setOrientation(LinearLayout.VERTICAL);
        layout.addView(profilesBox);
        Button addProfile = new Button(this);
        addProfile.setText("Ajouter une imprimante");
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
                .setTitle("Réglages")
                .setView(settingsScroll)
                .setNegativeButton("Fermer", null)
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
            delete.setText("Supprimer");
            delete.setAllCaps(false);
            delete.setTextColor(COLOR_MUTED);
            delete.setBackgroundColor(Color.TRANSPARENT);
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Supprimer " + profile.name + " ?")
                            .setMessage("Le profil sera retiré de ce téléphone.")
                            .setNegativeButton("Non", null)
                            .setPositiveButton("Supprimer",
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
                .setTitle("Ajouter une imprimante")
                .setView(addProfileScroll)
                .setNegativeButton("Annuler", null)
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
                .setTitle("Imprimante")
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
                .setNegativeButton("Annuler", null)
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
        lastAceFetchAt = 0;
        aceFetchIntervalMs = 0;
        currentUrl = null;
        lastDashboardStatus = null;
        metadataFilename = null;
        metadataEstimatedSeconds = -1;
        metadataRetryAtMillis = 0;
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
            Toast.makeText(this, "Configure d'abord ton imprimante.",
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
        Toast.makeText(this, "Photo en cours…", Toast.LENGTH_SHORT).show();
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
                                .setTitle("Photo enregistrée")
                                .setMessage("Dans ta galerie, album "
                                        + "U1 Home.")
                                .setNegativeButton("Fermer", null)
                                .setPositiveButton("Partager",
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
                                                                            "Photo Snapmaker"));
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
                        ? (running ? "Notifications d'impression activées."
                                : "Notifications activées, surveillance au "
                                        + "prochain lancement.")
                        : "Notifications d'impression désactivées.",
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
                Toast.makeText(this, "Sans l'autorisation de stockage, "
                        + "la photo ne peut pas aller dans la galerie.",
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
        label.setText("Adresse IP de l'imprimante");
        label.setTextColor(COLOR_TEXT);
        label.setTextSize(15);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(label);

        form.input = new EditText(this);
        form.input.setHint("Ex. 192.168.1.50 ou 100.64.0.10");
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
        form.testButton.setText("Tester et enregistrer");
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
        form.saveAnywayButton.setText("Enregistrer quand même");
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
                    + "avec un port si besoin (192.168.1.50:8080).");
            form.saveAnywayButton.setVisibility(View.GONE);
            return;
        }
        form.testButton.setEnabled(false);
        form.saveAnywayButton.setVisibility(View.GONE);
        final boolean waitTailscale = prepareTailscaleForTest(normalized);
        setFormStatus(form, waitTailscale
                ? "Connexion Tailscale, puis test vers "
                        + ServerConfig.displayAddress(normalized) + "…"
                : "Test de connexion vers "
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
                            setFormStatus(form, "Connexion réussie, "
                                    + "l'imprimante répond.");
                            if (saveAddress(normalized)) {
                                onSaved.run();
                            }
                        } else {
                            setFormStatus(form, "Impossible de joindre "
                                    + "l'imprimante à cette adresse. Vérifie "
                                    + "l'adresse, que le téléphone est sur le "
                                    + "même Wi-Fi (ou Tailscale connecté) et "
                                    + "que l'imprimante est allumée.\n\n"
                                    + "Si elle est simplement éteinte pour "
                                    + "le moment, tu peux enregistrer quand même.");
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
                ? "Connexion Tailscale, puis test vers "
                        + ServerConfig.displayAddress(normalized) + "…"
                : "Test de connexion vers "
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
                            setFormStatus(form, "Impossible de joindre "
                                    + "l'imprimante à cette adresse. Si elle "
                                    + "est éteinte, enregistre quand même.");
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
        Toast.makeText(this, "Adresse enregistrée : "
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
                    "Aucune application pour choisir un fichier.",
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
                                    "Fichier reçu : " + result.getName(),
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
                    "seuls les fichiers .3mf, .stl et .gcode sont "
                            + "acceptés ici");
        }
        String safeName = MakerWorldLogic.safeFileName(displayName,
                gcode ? ".gcode" : stl ? ".stl" : ".3mf");
        File target = new File(MakerWorldView.libraryDir(this), safeName);
        InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) {
            throw new IllegalArgumentException("fichier illisible");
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
                            "fichier trop gros pour le téléphone");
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
     * officielle MakerWorld : le fichier est récupéré avec les
     * cookies de session de la WebView uniquement, puis rangé dans
     * la bibliothèque. Aucune API non officielle, aucun mot de
     * passe lu ni stocké.
     */
    private void downloadMakerWorldFile(final String url,
                                        final String userAgent,
                                        final String contentDisposition,
                                        final String mimeType) {
        Toast.makeText(this, "Téléchargement du modèle…",
                Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                File downloaded = null;
                String error = null;
                try {
                    String fileName = fileNameFromDownload(
                            url, contentDisposition);
                    String safeName = MakerWorldLogic.safeFileName(
                            fileName, ".3mf");
                    if (!safeName.toLowerCase(java.util.Locale.ROOT)
                            .endsWith(".3mf")) {
                        throw new IllegalArgumentException(
                                "ce téléchargement n’est pas un .3mf");
                    }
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
                                "le site a répondu HTTP " + code
                                        + " (connexion au compte requise ?)");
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
                                        "fichier trop gros pour le téléphone");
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
                                    "Modèle reçu : " + result.getName(),
                                    Toast.LENGTH_LONG).show();
                            goMakerWorld();
                            makerView.onFileArrived(result);
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Téléchargement impossible")
                                    .setMessage("Le fichier n’a pas pu être "
                                            + "récupéré"
                                            + (failure == null ? "."
                                                    : " : " + failure)
                                            + "\n\nVérifie que tu es connecté "
                                            + "à ton compte MakerWorld sur la "
                                            + "page, puis retouche "
                                            + "Télécharger. Si la connexion "
                                            + "Google est refusée ici ou si un "
                                            + "anti-robot bloque, télécharge le "
                                            + ".3mf dans ton navigateur puis "
                                            + "importe-le ou partage-le vers "
                                            + "U1 Home.")
                                    .setPositiveButton("Compris", null)
                                    .show();
                        }
                    }
                });
            }
        }, "multiace-makerworld-download").start();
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
        return path == null || path.isEmpty() ? "modele-makerworld.3mf" : path;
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
        if (webTab && makerWorldMode && webView != null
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
