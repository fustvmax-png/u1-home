package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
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
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Vue native MultiACE (remplace la page web dans l'onglet MultiACE) :
 * photo de l'ACE Pro par unité, bobines surimprimées aux vraies
 * couleurs, bobine en action éclairée en emeraude, touches
 * Charger/Décharger visibles sous chaque bobine, toucher une
 * bobine = couleur/matériau/charger/décharger, touche Séchage
 * par ACE, têtes T1-T4 et leur source. Confirmations explicites.
 *
 * Données : GET &lt;origine&gt;/multiace/api/state — la même source
 * que la page web mUlt1ACE+, qui fait foi pour les bobines liées
 * et les étiquettes — rafraîchi toutes les ~3 s uniquement quand
 * la vue est visible et attachée, single-flight, sans cache HTTP
 * (en-têtes no-cache + paramètre anti-cache) pour qu'un
 * changement fait dans la page web (couleur, matériau, quantité,
 * vide, ajout/retrait) soit récupéré tout seul en quelques
 * secondes. Relecture immédiate aussi au retour dans l'onglet,
 * au retour de la page web intégrée, au retour au premier plan
 * et au bouton ↻ (refreshNow/start). Commandes documentées multiACE (indices 0-based) :
 * ACE_LOAD_HEAD HEAD=n ACE=n SLOT=n / ACE_UNLOAD_HEAD HEAD=n, via
 * POST /printer/gcode/script?script=... Désactivées pendant un
 * échange (swap_in_progress) ; confirmation renforcée si une
 * impression est en cours (print_stats vérifié juste avant).
 *
 * Intégration : constructeur Context (activité), setServerUrl(url),
 * setListener(...), start() quand l'onglet devient visible,
 * stop() quand il se cache. À placer dans un ScrollView, comme
 * DashboardView. Le bouton « Page web MultiACE » reste en secours
 * via Listener.onOpenWebPage().
 */
final class MultiAceNativeView extends LinearLayout {

    interface Listener {
        void onOpenWebPage();
        void onOpenMySpools();
        void onOpenFirmwareConfig();
        void onOpenFluidd();
        /** État brut lu par l'onglet : partagé avec l'Accueil (cache). */
        void onStateJson(String json);
        /** Présence, échec franc 404/502, ou échec inconnu. */
        void onAvailability(int availability);
    }

    private static final int COLOR_BG = Color.rgb(11, 13, 16);       // #0B0D10
    private static final int COLOR_CARD = Color.rgb(23, 27, 33);     // #171B21
    private static final int COLOR_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_GREEN = Color.rgb(16, 185, 129);
    private static final int COLOR_EMERALD_DARK = Color.rgb(6, 95, 70);
    private static final int COLOR_RED = Color.rgb(220, 38, 38);

    private static final long POLL_PERIOD_MS = 3000;
    /** Hauteur image tete : identique Accueil et MultiACE (v10.6). */
    private static final int TOOLHEAD_IMAGE_DP = 124;
    private static Bitmap toolheadBase;
    private static final Map<Integer, Bitmap> TOOLHEAD_CACHE =
            new HashMap<Integer, Bitmap>();
    /** Un chargement ACE chauffe et alimente : réponse longue possible. */
    private static final int COMMAND_READ_TIMEOUT_MS = 300000;

    private final TextView subtitleText;
    private final TextView updatedText;
    private final TextView bannerText;
    private final LinearLayout content;
    private final Button webButton;

    private Listener listener;
    private volatile String serverUrl;
    private volatile boolean running;
    private volatile int generation;
    private final AtomicBoolean fetchInFlight = new AtomicBoolean(false);
    /** Relecture demandée pendant un fetch en vol : rejouée juste après. */
    private final AtomicBoolean fetchPending = new AtomicBoolean(false);
    private volatile HttpURLConnection activeConnection;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private AceStateParser.State lastState;
    private volatile String lastStateJson;
    /** Impression en cours + tête active (badge « En action »). */
    private boolean printActive;
    private int activeHead = -1;
    private String lastError = "";
    private long lastOkAtMs = 0;
    private String renderedSignature = null;
    private boolean commandInFlight;
    /** Anti-double-tap charger/décharger (touches et panneau). */
    private long lastLoadUnloadTapMs;
    /** Panneaux ouverts : le refresh 3 s ne reconstruit pas dessous. */
    private int openDialogs;
    private boolean renderDeferred;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) {
                return;
            }
            if (isEffectivelyVisible()) {
                fetchNow();
            }
            handler.postDelayed(this, POLL_PERIOD_MS);
        }
    };

    MultiAceNativeView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(COLOR_BG);
        // Marge basse généreuse : dans le ScrollView de l'onglet, le
        // dernier emplacement et le bouton « Page web MultiACE »
        // restent dégagés de la barre de navigation du bas.
        setPadding(dp(14), dp(12), dp(14), dp(28));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText("MultiACE");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        subtitleText = new TextView(context);
        subtitleText.setText("");
        subtitleText.setTextColor(COLOR_MUTED);
        subtitleText.setTextSize(13);
        subtitleText.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(subtitleText);
        addView(header);

        updatedText = new TextView(context);
        updatedText.setText("");
        updatedText.setTextColor(COLOR_MUTED);
        updatedText.setTextSize(12);
        updatedText.setPadding(0, dp(2), 0, 0);
        addView(updatedText);

        bannerText = new TextView(context);
        bannerText.setTextColor(Color.WHITE);
        bannerText.setTextSize(13);
        bannerText.setTypeface(Typeface.DEFAULT_BOLD);
        bannerText.setBackground(rounded(Color.rgb(6, 78, 59), 12));
        bannerText.setPadding(dp(12), dp(9), dp(12), dp(9));
        bannerText.setVisibility(GONE);
        LayoutParams bannerParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bannerParams.topMargin = dp(12);
        addView(bannerText, bannerParams);

        content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        addView(content, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        Button spoolsButton = new Button(context);
        spoolsButton.setText(I18n.t("Mes bobines"));
        spoolsButton.setAllCaps(false);
        spoolsButton.setTextColor(Color.WHITE);
        spoolsButton.setTextSize(15);
        spoolsButton.setTypeface(Typeface.DEFAULT_BOLD);
        spoolsButton.setBackground(rounded(COLOR_EMERALD_DARK, 12));
        spoolsButton.setPadding(dp(16), dp(13), dp(16), dp(13));
        spoolsButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenMySpools();
            }
        });
        LayoutParams spoolsParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        spoolsParams.topMargin = dp(16);
        addView(spoolsButton, spoolsParams);

        webButton = new Button(context);
        webButton.setText("Page web MultiACE");
        webButton.setAllCaps(false);
        webButton.setTextColor(COLOR_TEXT);
        webButton.setTextSize(15);
        webButton.setBackground(rounded(Color.rgb(35, 41, 52), 12));
        webButton.setPadding(dp(16), dp(13), dp(16), dp(13));
        webButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onOpenWebPage();
                } else {
                    toast("Page web MultiACE indisponible.");
                }
            }
        });
        LayoutParams webParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        webParams.topMargin = dp(16);
        addView(webButton, webParams);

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

    void setServerUrl(String url) {
        boolean changed = url == null ? serverUrl != null
                : !url.equals(serverUrl);
        serverUrl = url;
        if (changed) {
            generation++;
            lastState = null;
            lastError = "";
            renderedSignature = null;
            render();
            if (running) {
                fetchNow();
            }
        }
    }

    /**
     * Démarre le rafraîchissement (onglet visible, premier plan).
     * Appelé à chaque retour dans l'onglet / au premier plan :
     * même déjà en marche, il relit l'état tout de suite pour
     * récupérer un changement fait dans la page web.
     */
    void start() {
        if (running) {
            fetchNow();
            return;
        }
        running = true;
        generation++;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    /** Relecture immédiate (bouton ↻, retour de la page web). */
    void refreshNow() {
        if (running) {
            fetchNow();
        } else {
            start();
        }
    }

    /** Arrête le rafraîchissement et coupe la requête en vol. */
    void stop() {
        running = false;
        generation++;
        handler.removeCallbacks(tick);
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (running) {
            fetchNow();
        }
    }

    private boolean isEffectivelyVisible() {
        if (!isAttachedToWindow() || getVisibility() != VISIBLE) {
            return false;
        }
        android.view.ViewParent parent = getParent();
        while (parent instanceof View) {
            if (((View) parent).getVisibility() != VISIBLE) {
                return false;
            }
            parent = parent.getParent();
        }
        return true;
    }

    // ------------------------------------------------------------- Réseau

    private void fetchNow() {
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            lastError = I18n.t("Adresse de l'imprimante non configurée.");
            render();
            return;
        }
        if (!fetchInFlight.compareAndSet(false, true)) {
            // Single-flight, mais la demande n'est pas perdue :
            // elle sera rejouée dès la fin du fetch en vol (le
            // changement web peut dater d'après son départ).
            fetchPending.set(true);
            return;
        }
        final int gen = generation;
        new Thread(new Runnable() {
            @Override public void run() {
                AceStateParser.State parsed = null;
                String error = "";
                boolean activityKnown = false;
                boolean activityPrinting = false;
                int activityHead = -1;
                try {
                    String json = httpGetText(freshStateUrl(url));
                    lastStateJson = json;
                    parsed = AceStateParser.parse(json);
                    if (parsed.hasData() && listener != null) {
                        listener.onStateJson(json);
                        listener.onAvailability(
                                MultiAceAvailabilityLogic.PRESENT);
                    }
                    if ((!parsed.parseOk || !parsed.hasData())
                            && listener != null) {
                        listener.onAvailability(
                                MultiAceAvailabilityLogic.UNKNOWN);
                    }
                    if (!parsed.parseOk) {
                        error = I18n.t("Réponse MultiACE illisible. ")
                                + I18n.t("La page web reste disponible en secours.");
                        parsed = null;
                    }
                } catch (HttpStatusException e) {
                    if (listener != null) {
                        listener.onAvailability(
                                MultiAceAvailabilityLogic
                                        .fromHttpCode(e.code));
                    }
                    error = e.code == 404
                            ? I18n.t("Service MultiACE introuvable sur cette ")
                                    + I18n.t("imprimante (404). Vérifie que ")
                                    + I18n.t("multiACE est activé, ou ouvre la ")
                                    + I18n.t("page web en secours.")
                            : I18n.t("MultiACE a répondu HTTP ") + e.code + ".";
                } catch (Exception e) {
                    if (listener != null) {
                        listener.onAvailability(
                                MultiAceAvailabilityLogic.UNKNOWN);
                    }
                    error = I18n.t("Imprimante injoignable. Vérifie qu'elle est ")
                            + I18n.t("allumée et que le téléphone est sur le même ")
                            + I18n.t("Wi-Fi (ou Tailscale connecté).");
                }
                try {
                    String activityJson = httpGetText(
                            ServerConfig.originOf(url)
                                    + "/printer/objects/query"
                                    + "?print_stats=state&toolhead=extruder"
                                    + "&extruder&extruder1&extruder2"
                                    + "&extruder3");
                    PrinterStatus activity = PrinterStatus
                            .fromMoonrakerJson(activityJson);
                    activityKnown = true;
                    activityPrinting = activity.isActiveJob();
                    activityHead = activity.activeToolhead;
                } catch (Exception ignored) {
                    // Activité inconnue : aucun « En action » plutôt
                    // qu'un badge faux sur toutes les bobines.
                }
                fetchInFlight.set(false);
                if (fetchPending.getAndSet(false) && running
                        && gen == generation) {
                    handler.post(new Runnable() {
                        @Override public void run() {
                            fetchNow();
                        }
                    });
                }
                final AceStateParser.State result = parsed;
                final String resultError = error;
                final boolean resultActivityKnown = activityKnown;
                final boolean resultPrinting = activityPrinting;
                final int resultActiveHead = activityHead;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) {
                            return;
                        }
                        if (result != null) {
                            lastState = result;
                            lastOkAtMs = System.currentTimeMillis();
                        }
                        lastError = resultError;
                        printActive = resultActivityKnown
                                && resultPrinting;
                        activeHead = printActive ? resultActiveHead : -1;
                        render();
                    }
                });
            }
        }, "multiace-native-state").start();
    }

    private static final class HttpStatusException extends Exception {
        final int code;
        final String body;

        HttpStatusException(int code, String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body;
        }
    }

    /** URL d'état anti-cache : jamais une réponse périmée. */
    private static String freshStateUrl(String serverUrl) {
        return AceStateParser.cacheBusted(
                ServerConfig.multiaceStateUrl(serverUrl),
                System.currentTimeMillis());
    }

    private String httpGetText(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            activeConnection = connection;
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(4000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "U1Home-Android/7.7");
            int code = connection.getResponseCode();
            String body = readBody(code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, body);
            }
            return body;
        } finally {
            if (activeConnection == connection) {
                activeConnection = null;
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String readBody(InputStream input) throws Exception {
        if (input == null) {
            return "";
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
            if (output.size() > 1024 * 1024) {
                break;
            }
        }
        input.close();
        return new String(output.toByteArray(), "UTF-8");
    }

    // ----------------------------------------------------------- Commandes

    /** Anti-double-tap : vrai si ce toucher doit être pris en compte. */
    private boolean acceptLoadUnloadTap() {
        long now = System.currentTimeMillis();
        if (!AcePhotoLogic.tapAccepted(lastLoadUnloadTapMs, now)) {
            return false;
        }
        lastLoadUnloadTapMs = now;
        return true;
    }

    private void onLoadTap(final AceStateParser.Slot slot) {
        if (lastState == null || commandInFlight
                || !acceptLoadUnloadTap()) {
            return;
        }
        if (slot.isEmpty()) {
            toast(I18n.t("Emplacement vide : rien à charger."));
            return;
        }
        if (lastState.swapInProgress) {
            toast(I18n.t("Échange en cours : commandes désactivées."));
            return;
        }
        List<Integer> candidates = AceStateParser.candidateHeads(
                lastState, slot.aceIndex, slot.slotIndex);
        if (candidates.isEmpty()) {
            toast(I18n.t("Aucune tête n'est câblée à cette unité ACE ")
                    + "(mode Head).");
            return;
        }
        if (candidates.size() == 1) {
            confirmLoad(slot, candidates.get(0));
            return;
        }
        final CharSequence[] labels = new CharSequence[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            int head = candidates.get(i);
            AceStateParser.Toolhead toolhead = lastState.toolheadAt(head);
            String detail = toolhead != null && !toolhead.material.isEmpty()
                    ? " — actuellement " + toolhead.material
                    : toolhead != null && toolhead.hasFilament()
                            ? I18n.t(" — filament présent") : I18n.t(" — libre");
            labels[i] = "T" + (head + 1) + detail;
        }
        final List<Integer> choices = candidates;
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Charger vers quelle tête ?"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog,
                                                  int which) {
                        confirmLoad(slot, choices.get(which));
                    }
                })
                .setNegativeButton(I18n.t("Annuler"), null));
    }

    private void confirmLoad(final AceStateParser.Slot slot, final int head) {
        final String script;
        try {
            script = AceStateParser.loadCommand(head, slot.aceIndex,
                    slot.slotIndex);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        String material = slot.material.isEmpty() ? I18n.t("ce filament")
                : slot.material + (slot.brand.isEmpty() ? "" : " " + slot.brand);
        final String label = "Chargement T" + (head + 1);
        final String message = I18n.t("Charger ") + material + " (ACE "
                + display(slot.aceIndex) + ", emplacement "
                + display(slot.slotIndex) + I18n.t(") vers la tête T") + (head + 1)
                + I18n.t(" ?\n\nLa tête va chauffer et le filament sera alimenté.");
        confirmWithPrintCheck(I18n.t("Charger le filament ?"), message,
                I18n.t("Oui, charger"), script, label);
    }

    private void onUnloadTap(final int head) {
        if (lastState == null || commandInFlight
                || !acceptLoadUnloadTap()) {
            return;
        }
        if (lastState.swapInProgress) {
            toast(I18n.t("Échange en cours : commandes désactivées."));
            return;
        }
        final String script;
        try {
            script = AceStateParser.unloadCommand(head);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        AceStateParser.Toolhead toolhead = lastState.toolheadAt(head);
        String material = toolhead != null && !toolhead.material.isEmpty()
                ? " (" + toolhead.material + ")" : "";
        String message = I18n.t("Décharger la tête T") + (head + 1) + material
                + I18n.t(" ?\n\nLa tête va chauffer et le filament sera ")
                + I18n.t("rétracté vers son ACE.");
        confirmWithPrintCheck(I18n.t("Décharger la tête ?"), message,
                I18n.t("Oui, décharger"), script, I18n.t("Déchargement T") + (head + 1));
    }

    /**
     * Confirmation, renforcée si une impression est en cours :
     * print_stats est revérifié juste avant d'afficher le dialogue.
     * État inconnu (imprimante injoignable) = avertissement aussi.
     */
    private void confirmWithPrintCheck(final String title,
                                       final String message,
                                       final String positiveLabel,
                                       final String script,
                                       final String toastLabel) {
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            toast(I18n.t("Adresse de l'imprimante non configurée."));
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                String printState = "";
                try {
                    String json = httpGetText(ServerConfig.originOf(url)
                            + "/printer/objects/query?print_stats=state");
                    printState = AceStateParser.parsePrintState(json);
                } catch (Exception ignored) {
                    printState = "";
                }
                final String state = printState;
                handler.post(new Runnable() {
                    @Override public void run() {
                        String fullMessage = message;
                        String positive = positiveLabel;
                        if (AceStateParser.isPrintActive(state)) {
                            fullMessage = I18n.t("⚠ Impression en cours")
                                    + ("paused".equals(state)
                                            ? I18n.t(" (en pause)") : "")
                                    + I18n.t(" : cette action peut perturber ")
                                    + I18n.t("ou ruiner l'impression.\n\n")
                                    + message;
                            positive = I18n.t("Oui, malgré l'impression");
                        } else if (state.isEmpty()) {
                            fullMessage = I18n.t("⚠ État d'impression inconnu ")
                                    + I18n.t("(imprimante injoignable ?).\n\n")
                                    + message;
                        }
                        showDialog(new AlertDialog.Builder(getContext())
                                .setTitle(title)
                                .setMessage(fullMessage)
                                .setNegativeButton(I18n.t("Annuler"), null)
                                .setPositiveButton(positive,
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface dialog,
                                                    int which) {
                                                executeCommand(script,
                                                        toastLabel);
                                            }
                                        }));
                    }
                });
            }
        }, "multiace-native-printcheck").start();
    }

    private void executeCommand(final String script, final String label) {
        final String url = serverUrl;
        if (url == null || commandInFlight) {
            return;
        }
        if (lastState != null && lastState.swapInProgress) {
            toast(I18n.t("Échange en cours : commandes désactivées."));
            return;
        }
        commandInFlight = true;
        renderedSignature = null;
        render();
        toast(label + I18n.t(" : commande envoyée…"));
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    postGcode(ServerConfig.originOf(url), script);
                    outcome = label + I18n.t(" : terminé.");
                } catch (SocketTimeoutException e) {
                    outcome = label + I18n.t(" : commande envoyée, mais pas de ")
                            + I18n.t("réponse dans le délai. Vérifie l'état ")
                            + I18n.t("ci-dessus avant de réessayer.");
                } catch (HttpStatusException e) {
                    String detail = AceStateParser.errorMessage(e.body);
                    outcome = label + I18n.t(" : refusé (HTTP ") + e.code + ")"
                            + (detail.isEmpty() ? "." : " — " + truncate(detail));
                } catch (Exception e) {
                    outcome = label + I18n.t(" : échec, imprimante injoignable.");
                }
                final String message = outcome;
                handler.post(new Runnable() {
                    @Override public void run() {
                        commandInFlight = false;
                        renderedSignature = null;
                        render();
                        toast(message);
                        if (running) {
                            fetchNow();
                        }
                    }
                });
            }
        }, "multiace-native-command").start();
    }

    private void postGcode(String origin, String script) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    AceStateParser.gcodeScriptUrl(origin, script))
                    .openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(COMMAND_READ_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            OutputStream output = connection.getOutputStream();
            output.write(new byte[0]);
            output.close();
            int code = connection.getResponseCode();
            String body = readBody(code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, body);
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void showDialog(AlertDialog.Builder builder) {
        showDialog(builder.create());
    }

    private void showDialog(AlertDialog dialog) {
        boolean counted = false;
        try {
            openDialogs++;
            counted = true;
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface d) {
                    openDialogs = Math.max(0, openDialogs - 1);
                    if (openDialogs == 0 && renderDeferred) {
                        renderDeferred = false;
                        renderedSignature = null;
                        render();
                    }
                }
            });
            dialog.show();
        } catch (Exception e) {
            if (counted) {
                openDialogs = Math.max(0, openDialogs - 1);
            }
            toast(I18n.t("Impossible d'afficher la confirmation."));
        }
    }

    private void toast(String message) {
        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }

    private static String truncate(String text) {
        return text.length() <= 160 ? text : text.substring(0, 157) + "…";
    }

    private int display(int zeroBased) {
        return lastState == null ? zeroBased + 1
                : lastState.displayIndex(zeroBased);
    }

    // ------------------------------------------- Actions bobine (photo)

    /**
     * Panneau au toucher d'une bobine : identité en titre, grosses
     * touches dans l'ordre Charger, Décharger, puis Modifier la
     * bobine (couleur, matériau, quantité si bobine liée). Les
     * actions impossibles restent visibles, grisées, avec la raison.
     */
    private void onSpoolTap(final AceStateParser.Slot slot,
                            final AceStateParser.AceUnit ace) {
        if (lastState == null) {
            toast(I18n.t("État MultiACE pas encore lu, réessaie dans un instant."));
            return;
        }
        if (commandInFlight) {
            toast(I18n.t("Commande déjà en cours, attends sa fin."));
            return;
        }
        final int fedHead = lastState.headFedBy(slot.aceIndex, slot.slotIndex);
        StringBuilder title = new StringBuilder("ACE ")
                .append(display(slot.aceIndex)).append(" · emplacement ")
                .append(display(slot.slotIndex));
        if (fedHead >= 0) {
            title.append(I18n.t(" · sur T")).append(fedHead + 1);
        }
        String quantity = AcePhotoLogic.quantityDetail(
                slot.remainingPercent, slot.remainingGrams);
        String identity = slot.isEmpty() ? I18n.t("Vide")
                : (slot.material.isEmpty() ? I18n.t("Matériau inconnu") : slot.material)
                        + (slot.brand.isEmpty() ? "" : " " + slot.brand)
                        + (slot.subtype.isEmpty() ? "" : " " + slot.subtype)
                        + (slot.color.isEmpty() ? "" : " · " + slot.color)
                        + (quantity.isEmpty() ? "" : " · " + quantity)
                        + (fedHead >= 0 ? " · alimente T" + (fedHead + 1) : "");
        boolean connected = !ace.connectedKnown || ace.connected;
        final java.util.List<AcePhotoLogic.PanelAction> actions =
                AcePhotoLogic.panelActions(slot.isEmpty(), fedHead,
                        lastState.swapInProgress, connected,
                        !slot.spoolId.isEmpty());
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, dp(4));
        TextView identityView = new TextView(getContext());
        identityView.setText(identity);
        identityView.setTextColor(0xFFB9C4D6);
        identityView.setTextSize(14);
        box.addView(identityView);
        final AlertDialog[] holder = new AlertDialog[1];
        for (final AcePhotoLogic.PanelAction action : actions) {
            Button button = new Button(getContext());
            button.setText(action.enabled ? action.label
                    : action.label + " — " + action.reason);
            button.setAllCaps(false);
            button.setTextSize(16);
            button.setMinHeight(dp(56));
            button.setEnabled(action.enabled);
            boolean primary = action.kind == AcePhotoLogic.PANEL_LOAD
                    || action.kind == AcePhotoLogic.PANEL_UNLOAD;
            button.setTextColor(action.enabled
                    ? (primary ? 0xFFFFFFFF : 0xFFE8EEF7) : 0xFF6E7A8D);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(!action.enabled ? 0xFF232B3A
                    : action.kind == AcePhotoLogic.PANEL_UNLOAD
                            ? 0xFF065F46
                    : action.kind == AcePhotoLogic.PANEL_LOAD
                            ? 0xFF10B981 : 0xFF2C3A52);
            button.setBackground(bg);
            LayoutParams params = new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(8);
            button.setLayoutParams(params);
            button.setContentDescription(action.label
                    + (action.enabled ? "" : " : " + action.reason));
            button.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    // État relu au moment du toucher, jamais périmé.
                    AceStateParser.Slot current = lastState == null ? slot
                            : AceStateParser.findSlot(lastState,
                                    slot.aceIndex, slot.slotIndex);
                    if (current == null) {
                        current = slot;
                    }
                    int fed = lastState == null ? fedHead
                            : lastState.headFedBy(current.aceIndex,
                                    current.slotIndex);
                    switch (action.kind) {
                        case AcePhotoLogic.PANEL_LOAD:
                            onLoadTap(current);
                            break;
                        case AcePhotoLogic.PANEL_UNLOAD:
                            if (fed >= 0) {
                                onUnloadTap(fed);
                            } else {
                                toast(I18n.t("Cette bobine n'est plus chargée."));
                            }
                            break;
                        case AcePhotoLogic.PANEL_COLOR:
                            onColorTap(current);
                            break;
                        case AcePhotoLogic.PANEL_MATERIAL:
                            onMaterialTap(current);
                            break;
                        default:
                            onQuantityTap(current);
                            break;
                    }
                }
            });
            box.addView(button);
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(getContext());
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(getContext())
                .setTitle(title.toString())
                .setView(scroll)
                .setNegativeButton(I18n.t("Fermer"), null)
                .create();
        holder[0] = dialog;
        showDialog(dialog);
    }

    /** Quantité d'une bobine liée, en grammes (ACE_SPOOL_SET). */
    private void onQuantityTap(final AceStateParser.Slot slot) {
        if (slot.spoolId.isEmpty()) {
            toast(I18n.t("Aucune bobine liée : quantité non modifiable ici. ")
                    + I18n.t("Lie une bobine dans la page web MultiACE."));
            return;
        }
        final EditText input = new EditText(getContext());
        input.setHint("Grammes restants");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        if (!Double.isNaN(slot.remainingGrams)) {
            input.setText(String.valueOf(
                    Math.round(slot.remainingGrams)));
        }
        input.setSingleLine(true);
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Quantité de la bobine"))
                .setMessage(I18n.t("Grammes de filament restants (0 à 10000). ")
                        + I18n.t("La page web MultiACE verra la même valeur."))
                .setView(input)
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Appliquer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                int grams;
                                try {
                                    grams = Integer.parseInt(input.getText()
                                            .toString().trim());
                                } catch (Exception e) {
                                    toast(I18n.t("Quantité illisible : ")
                                            + I18n.t("nombre de grammes."));
                                    return;
                                }
                                executeSpoolWeight(slot, grams);
                            }
                        }));
    }

    private void executeSpoolWeight(final AceStateParser.Slot slot,
                                    final int grams) {
        final String url = serverUrl;
        if (url == null || url.isEmpty() || commandInFlight) {
            toast(I18n.t("Adresse de l'imprimante non configurée."));
            return;
        }
        final String command;
        try {
            command = AcePhotoLogic.spoolWeightCommand(
                    slot.spoolId, grams);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        commandInFlight = true;
        renderedSignature = null;
        render();
        toast(I18n.t("Quantité : envoi…"));
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    postGcode(ServerConfig.originOf(url), command);
                    AceStateParser.State fresh = AceStateParser.parse(
                            httpGetText(freshStateUrl(url)));
                    AceStateParser.Slot updated = AceStateParser.findSlot(
                            fresh, slot.aceIndex, slot.slotIndex);
                    boolean ok = updated != null
                            && !Double.isNaN(updated.remainingGrams)
                            && Math.abs(updated.remainingGrams - grams) < 1.0;
                    outcome = ok ? I18n.t("Quantité mise à jour : ") + grams + " g."
                            : I18n.t("Quantité envoyée, mais l'imprimante ne la ")
                                    + I18n.t("confirme pas encore. Vérifie dans ")
                                    + I18n.t("la page web MultiACE.");
                } catch (Exception e) {
                    outcome = I18n.t("Quantité : échec, imprimante injoignable.");
                }
                final String message = outcome;
                handler.post(new Runnable() {
                    @Override public void run() {
                        commandInFlight = false;
                        renderedSignature = null;
                        render();
                        toast(message);
                        if (running) {
                            fetchNow();
                        }
                    }
                });
            }
        }, "multiace-native-spool-weight").start();
    }

    private void onColorTap(final AceStateParser.Slot slot) {
        // Changer couleur ouvre d'abord le stock Mes bobines tspool.
        final String url = serverUrl;
        if (url == null || url.isEmpty()) { showColorMenu(slot, lastStateJson, null); return; }
        toast(I18n.t("Mes bobines : lecture du stock…"));
        new Thread(new Runnable() { @Override public void run() {
            String json = lastStateJson; String orca = null;
            try { json = httpGetText(freshStateUrl(url)); lastStateJson = json; } catch (Exception ignored) {}
            try { orca = httpGetText(ServerConfig.originOf(url) + "/multiace/api/orca/spools"); } catch (Exception ignored) {}
            final String shownJson = json; final String shownOrca = orca;
            handler.post(new Runnable() { @Override public void run() { showColorMenu(slot, shownJson, shownOrca); } });
        }}, "multiace-color-stock").start();
    }

    private TextView colorSection(LinearLayout box, String text) {
        TextView title = new TextView(getContext());
        title.setText(text); title.setTextColor(COLOR_EMERALD); title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD); title.setPadding(0, dp(14), 0, dp(6));
        box.addView(title); return title;
    }

    private void showColorMenu(final AceStateParser.Slot slot, String json, String orca) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL); box.setPadding(dp(18), dp(8), dp(18), dp(14));
        final AlertDialog[] holder = new AlertDialog[1];
        colorSection(box, I18n.t("Mes bobines"));
        java.util.List<AceStateParser.Slot> stock = AceStateParser.extractTspools(json);
        AceStateParser.mergeOrcaSpoolWeights(stock, orca);
        if (stock.isEmpty() && lastState != null) {
            for (AceStateParser.AceUnit ace : lastState.aces)
                for (AceStateParser.Slot item : ace.slots) if (!item.isEmpty()) stock.add(item);
        }
        AceStateParser.sortSlotsByColor(stock);
        if (stock.isEmpty()) {
            TextView empty = new TextView(getContext());
            empty.setText(I18n.t("Aucune bobine lue dans le stock."));
            empty.setTextColor(COLOR_MUTED); box.addView(empty);
        }
        LinearLayout stockGrid = null; int stockColumn = 0;
        for (final AceStateParser.Slot item : stock) {
            if (item.color.isEmpty()) continue;
            if (stockColumn % 3 == 0) { stockGrid = new LinearLayout(getContext()); stockGrid.setOrientation(HORIZONTAL); box.addView(stockGrid); }
            stockColumn++;
            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(VERTICAL); card.setGravity(Gravity.CENTER);
            card.setPadding(dp(6), dp(10), dp(6), dp(10)); card.setClickable(true);
            card.setBackground(rounded(Color.rgb(18,38,31), 14));
            TextView small = new TextView(getContext());
            small.setText(AcePhotoLogic.spoolName(item.brand, item.subtype, item.material));
            small.setTextColor(COLOR_TEXT); small.setTextSize(12); small.setGravity(Gravity.CENTER);
            small.setTypeface(Typeface.DEFAULT_BOLD); small.setMaxLines(2);
            small.setPadding(0, 0, 0, dp(7)); card.addView(small);
            View swatch = new View(getContext());
            GradientDrawable sw = new GradientDrawable(); sw.setShape(GradientDrawable.OVAL);
            int parsed = parseColor(item.color);
            sw.setColor(parsed != 0 ? parsed : Color.rgb(90,96,108));
            sw.setStroke(dp(2), Color.rgb(190,196,208)); swatch.setBackground(sw);
            card.addView(swatch, new LayoutParams(dp(58), dp(58)));
            String quantity = AcePhotoLogic.quantityDetail(item.remainingPercent, item.remainingGrams);
            TextView weight = new TextView(getContext());
            weight.setText(quantity.isEmpty() ? "—" : quantity);
            weight.setTextColor(COLOR_TEXT); weight.setTextSize(14); weight.setSingleLine(true);
            weight.setTypeface(Typeface.DEFAULT_BOLD); weight.setGravity(Gravity.CENTER);
            weight.setPadding(0, dp(7), 0, 0); card.addView(weight);
            card.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                executeSlotOverride(slot, item.color,
                        item.material.isEmpty() ? slot.material : item.material,
                        item.brand, item.subtype, I18n.t("Couleur"));
            }});
            LayoutParams cp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            cp.setMargins(dp(3), dp(6), dp(3), 0); stockGrid.addView(card, cp);
        }
        while (stockGrid != null && stockColumn % 3 != 0) {
            View spacer = new View(getContext());
            LayoutParams sp = new LayoutParams(0, 1, 1f); sp.setMargins(dp(3), dp(6), dp(3), 0);
            stockGrid.addView(spacer, sp); stockColumn++;
        }
        colorSection(box, I18n.t("Couleurs bobines nouvelles"));
        LinearLayout grid = null;
        for (int i = 0; i < AcePhotoLogic.COLOR_CHOICES.length; i++) {
            if (i % 3 == 0) { grid = new LinearLayout(getContext()); grid.setOrientation(HORIZONTAL); box.addView(grid); }
            final String[] choice = AcePhotoLogic.COLOR_CHOICES[i];
            Button swatch = new Button(getContext());
            swatch.setText("●\n" + I18n.t(choice[0]));
            swatch.setAllCaps(false); swatch.setTextSize(11);
            int parsed = parseColor(choice[1]);
            swatch.setTextColor(Color.red(parsed) + Color.green(parsed) + Color.blue(parsed) > 430 ? Color.BLACK : Color.WHITE);
            GradientDrawable bg = new GradientDrawable(); bg.setColor(parsed); bg.setCornerRadius(dp(12));
            bg.setStroke(dp(1), Color.rgb(120,126,138)); swatch.setBackground(bg);
            swatch.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                executeSlotOverride(slot, choice[1], slot.material, I18n.t("Couleur"));
            }});
            LayoutParams gp = new LayoutParams(0, dp(58), 1f);
            gp.setMargins(dp(3), dp(3), dp(3), dp(3)); grid.addView(swatch, gp);
        }
        colorSection(box, I18n.t("Couleur personnalisée"));
        Button custom = new Button(getContext());
        custom.setText(I18n.t("Sélecteur / code couleur…")); custom.setAllCaps(false);
        custom.setTextColor(Color.WHITE); custom.setBackground(rounded(COLOR_EMERALD_DARK, 12));
        custom.setPadding(dp(14), dp(12), dp(14), dp(12));
        custom.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            if (holder[0] != null) holder[0].dismiss(); onCustomColorTap(slot);
        }});
        box.addView(custom);
        android.widget.ScrollView scroll = new android.widget.ScrollView(getContext());
        scroll.addView(box);
        holder[0] = new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Couleur de la bobine")).setView(scroll)
                .setNegativeButton(I18n.t("Annuler"), null).create();
        showDialog(holder[0]);
    }

    private void onCustomColorTap(final AceStateParser.Slot slot) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL); box.setPadding(dp(20), dp(10), dp(20), dp(8));
        final View preview = new View(getContext());
        final EditText input = new EditText(getContext());
        input.setHint("#RRGGBB"); input.setSingleLine(true);
        int initial = parseColor(slot.color); if (initial == 0) initial = COLOR_EMERALD;
        input.setText(String.format("#%06X", initial & 0xFFFFFF));
        final SeekBar[] bars = new SeekBar[3];
        final String[] names = {"R", "V", "B"};
        final int[] values = {Color.red(initial), Color.green(initial), Color.blue(initial)};
        final boolean[] syncing = {false};
        final Runnable refresh = new Runnable() { @Override public void run() {
            int color = Color.rgb(values[0], values[1], values[2]);
            GradientDrawable bg = new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(dp(14));
            bg.setStroke(dp(1), Color.rgb(150,156,168)); preview.setBackground(bg);
            if (!syncing[0]) { syncing[0] = true; input.setText(String.format("#%06X", color & 0xFFFFFF)); syncing[0] = false; }
        }};
        box.addView(preview, new LayoutParams(LayoutParams.MATCH_PARENT, dp(64)));
        for (int i = 0; i < 3; i++) {
            final int index = i;
            TextView label = new TextView(getContext()); label.setText(names[i]); label.setTextColor(COLOR_MUTED);
            box.addView(label);
            bars[i] = new SeekBar(getContext()); bars[i].setMax(255); bars[i].setProgress(values[i]);
            bars[i].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) { values[index] = progress; refresh.run(); }
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });
            box.addView(bars[i]);
        }
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            @Override public void onTextChanged(CharSequence s,int a,int b,int c) {
                if (syncing[0]) return;
                String normalized = AceStateParser.normalizeColor(s.toString().trim());
                if (!normalized.isEmpty()) {
                    int color = parseColor(normalized);
                    values[0]=Color.red(color); values[1]=Color.green(color); values[2]=Color.blue(color);
                    for (int i=0;i<3;i++) bars[i].setProgress(values[i]);
                    syncing[0]=true; refresh.run(); syncing[0]=false;
                }
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        box.addView(input);
        refresh.run();
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Couleur personnalisée"))
                .setMessage(I18n.t("Sélecteur ou code couleur hexadécimal, par exemple #E53935."))
                .setView(box).setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Appliquer"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String color = AceStateParser.normalizeColor(input.getText().toString().trim());
                        if (color.isEmpty()) color = String.format("#%02X%02X%02X", values[0], values[1], values[2]);
                        executeSlotOverride(slot, color, slot.material, I18n.t("Couleur"));
                    }
                }));
    }

    private void onMaterialTap(final AceStateParser.Slot slot) {
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Matériau de la bobine"))
                .setItems(AcePhotoLogic.MATERIAL_CHOICES,
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                executeSlotOverride(slot, slot.color,
                                        AcePhotoLogic.MATERIAL_CHOICES[which],
                                        I18n.t("Matériau"));
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null));
    }

    /**
     * Étiquette couleur/matériau via POST /multiace/api/slot-override
     * (étiquette seule, aucun mouvement). Succès seulement si l'état
     * relu confirme le changement ; sinon message honnête.
     */
    private void executeSlotOverride(final AceStateParser.Slot slot,
                                     final String colorHex,
                                     final String material,
                                     final String label) {
        executeSlotOverride(slot, colorHex, material, slot.brand,
                slot.subtype, label);
    }

    private void executeSlotOverride(final AceStateParser.Slot slot,
                                     final String colorHex,
                                     final String material,
                                     final String brand,
                                     final String subtype,
                                     final String label) {
        final String url = serverUrl;
        if (url == null || url.isEmpty() || commandInFlight) {
            toast(I18n.t("Adresse de l'imprimante non configurée."));
            return;
        }
        final String body;
        try {
            // Contrat exact decay71 : les six champs, marque et
            // sous-type actuels préservés (un champ omis efface).
            body = AcePhotoLogic.slotOverrideJson(slot.aceIndex,
                    slot.slotIndex, material, brand, subtype,
                    colorHex);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        commandInFlight = true;
        renderedSignature = null;
        render();
        toast(label + " : envoi…");
        new Thread(new Runnable() {
            @Override public void run() {
                String outcome;
                try {
                    postJson(ServerConfig.originOf(url)
                            + "/multiace/api/slot-override", body);
                    // Comme la page web : le moteur Klipper relit
                    // l'étiquette, sinon l'écran et les têtes gardent
                    // l'ancienne. Best effort, la relecture tranche.
                    try {
                        postGcode(ServerConfig.originOf(url),
                                AcePhotoLogic.REFRESH_OVERRIDES_COMMAND);
                    } catch (Exception ignored) {
                    }
                    // Vérification par relecture de l'état.
                    AceStateParser.State fresh = AceStateParser.parse(
                            httpGetText(freshStateUrl(url)));
                    AceStateParser.Slot updated = AceStateParser.findSlot(
                            fresh, slot.aceIndex, slot.slotIndex);
                    boolean colorOk = colorHex == null || colorHex.isEmpty()
                            || (updated != null && AceStateParser
                                    .normalizeColor(colorHex)
                                    .equalsIgnoreCase(updated.color));
                    boolean materialOk = material == null
                            || material.isEmpty() || (updated != null
                                    && material.equalsIgnoreCase(
                                            updated.material));
                    outcome = colorOk && materialOk
                            ? label + I18n.t(" mis à jour, page web MultiACE ")
                                    + I18n.t("synchronisée.")
                            : label + I18n.t(" envoyé, mais l'imprimante ne le ")
                                    + I18n.t("confirme pas encore. Vérifie dans ")
                                    + I18n.t("la page web MultiACE.");
                } catch (HttpStatusException e) {
                    outcome = label + I18n.t(" refusé par MultiACE (HTTP ")
                            + e.code + I18n.t("). Cette version du firmware ne ")
                            + I18n.t("permet peut-être pas de changer l'étiquette ")
                            + I18n.t("depuis l'application : utilise la page web ")
                            + "MultiACE ci-dessous.";
                } catch (Exception e) {
                    outcome = label + I18n.t(" : échec, imprimante injoignable.");
                }
                final String message = outcome;
                handler.post(new Runnable() {
                    @Override public void run() {
                        commandInFlight = false;
                        renderedSignature = null;
                        render();
                        toast(message);
                        if (running) {
                            fetchNow();
                        }
                    }
                });
            }
        }, "multiace-native-override").start();
    }

    private void postJson(String url, String json) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent",
                    "U1Home-Android/7.7");
            OutputStream output = connection.getOutputStream();
            output.write(json.getBytes("UTF-8"));
            output.close();
            int code = connection.getResponseCode();
            readBody(code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, "");
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    // ------------------------------------------------------------ Séchage

    private LinearLayout dryerRow(final AceStateParser.AceUnit ace) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams rowParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(12);
        row.setLayoutParams(rowParams);

        TextView state = new TextView(getContext());
        AceStateParser.Dryer dryer = ace.dryer;
        StringBuilder text = new StringBuilder(I18n.t("♨ Séchage : "));
        if (dryer.activeKnown && dryer.active) {
            text.append(I18n.t("en cours"));
            if (!Double.isNaN(dryer.temperature)) {
                text.append(" · ").append(Math.round(dryer.temperature))
                        .append(" °C");
                if (!Double.isNaN(dryer.target) && dryer.target > 0) {
                    text.append(" / ").append(Math.round(dryer.target))
                            .append(" °C");
                }
            }
            if (dryer.remainingSeconds > 0) {
                text.append(" · reste ")
                        .append(formatRemaining(dryer.remainingSeconds));
            }
        } else if (dryer.activeKnown) {
            text.append(I18n.t("arrêté"));
        } else {
            text.append(I18n.t("état inconnu"));
        }
        if (!Double.isNaN(ace.humidity)) {
            text.append(I18n.t(" · humidité "))
                    .append(Math.round(ace.humidity)).append(" %");
        }
        state.setText(text.toString());
        state.setTextColor(dryer.activeKnown && dryer.active
                ? COLOR_EMERALD : COLOR_MUTED);
        state.setTextSize(13);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(state, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        boolean active = dryer.activeKnown && dryer.active;
        Button button = actionButton(active ? I18n.t("Arrêter") : I18n.t("Démarrer"), !active);
        boolean enabled = !commandInFlight && !lastState.swapInProgress
                && (!ace.connectedKnown || ace.connected);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.45f);
        button.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (ace.dryer.activeKnown && ace.dryer.active) {
                    confirmDryStop(ace);
                } else {
                    onDryStartTap(ace);
                }
            }
        });
        row.addView(button);
        return row;
    }

    private void onDryStartTap(final AceStateParser.AceUnit ace) {
        final int[] temps = {45, 50, 55};
        CharSequence[] labels = new CharSequence[temps.length];
        for (int i = 0; i < temps.length; i++) {
            labels[i] = temps[i] + " °C";
        }
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Séchage ACE ") + display(ace.index)
                        + I18n.t(" : température"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog,
                                                  int which) {
                        onDryDurationTap(ace, temps[which]);
                    }
                })
                .setNegativeButton(I18n.t("Annuler"), null));
    }

    private void onDryDurationTap(final AceStateParser.AceUnit ace,
                                  final int tempC) {
        final int[] durations = {120, 240, 360};
        CharSequence[] labels = {I18n.t("2 heures"), I18n.t("4 heures"), I18n.t("6 heures")};
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Séchage à ") + tempC + I18n.t(" °C : durée"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog,
                                                  int which) {
                        confirmDryStart(ace, tempC, durations[which]);
                    }
                })
                .setNegativeButton(I18n.t("Annuler"), null));
    }

    private void confirmDryStart(AceStateParser.AceUnit ace, int tempC,
                                 int durationMinutes) {
        final String script;
        try {
            script = AcePhotoLogic.dryStartCommand(ace.index, tempC,
                    durationMinutes);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Démarrer le séchage ?"))
                .setMessage("ACE " + display(ace.index) + I18n.t(" à ") + tempC
                        + I18n.t(" °C pendant ") + (durationMinutes / 60)
                        + I18n.t(" heures. L'ACE va chauffer."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Oui, démarrer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                executeCommand(script, I18n.t("Séchage"));
                            }
                        }));
    }

    private void confirmDryStop(AceStateParser.AceUnit ace) {
        final String script;
        try {
            script = AcePhotoLogic.dryStopCommand(ace.index);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        showDialog(new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Arrêter le séchage ?"))
                .setMessage(I18n.t("Le séchage de l'ACE ") + display(ace.index)
                        + I18n.t(" sera arrêté."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Oui, arrêter"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                executeCommand(script, I18n.t("Arrêt séchage"));
                            }
                        }));
    }

    private static String timeLabel(long epochMs) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(epochMs);
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d",
                cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND));
    }

    // --------------------------------------------------------------- Rendu

    private void render() {
        // Mention de fraîcheur toujours à jour, même si le contenu
        // ne change pas ou si un panneau est ouvert : Fabrice voit
        // que l'onglet suit tout seul.
        if (lastOkAtMs > 0) {
            updatedText.setText((lastError.isEmpty()
                    ? I18n.t("Mis à jour à ") : I18n.t("Dernière info à "))
                    + timeLabel(lastOkAtMs));
        } else {
            updatedText.setText(serverUrl == null || serverUrl.isEmpty()
                    ? "" : "Actualisation…");
        }
        if (openDialogs > 0) {
            // Panneau bobine/séchage ouvert : ne pas reconstruire la
            // vue dessous (le refresh 3 s ne doit pas le perturber) ;
            // rendu rejoué à la fermeture du panneau.
            renderDeferred = true;
            return;
        }
        String signature = (lastState == null ? "none" : lastState.signature())
                + '|' + lastError + '|' + commandInFlight
                + '|' + printActive + '|' + activeHead;
        if (signature.equals(renderedSignature)) {
            return;
        }
        renderedSignature = signature;

        subtitleText.setText(lastState == null ? ""
                : AceStateParser.modeLabel(lastState.mode));

        if (lastState != null && lastState.swapInProgress) {
            bannerText.setText(I18n.t("Échange en cours")
                    + (lastState.swapPhase.isEmpty() ? ""
                            : " (" + lastState.swapPhase + ")")
                    + I18n.t(" — commandes désactivées."));
            bannerText.setVisibility(VISIBLE);
        } else if (!lastError.isEmpty() && lastState != null
                && lastState.hasData()) {
            bannerText.setText(lastError + (lastOkAtMs > 0
                    ? I18n.t(" Dernière info à ") + timeLabel(lastOkAtMs) + "."
                    : ""));
            bannerText.setVisibility(VISIBLE);
        } else {
            bannerText.setVisibility(GONE);
        }

        // Reconstruire les cartes ne doit pas faire sauter le
        // défilement quand une bobine change dans la page web.
        final android.widget.ScrollView scroll =
                getParent() instanceof android.widget.ScrollView
                        ? (android.widget.ScrollView) getParent() : null;
        final int scrollY = scroll == null ? 0 : scroll.getScrollY();
        content.removeAllViews();
        if (lastState == null || !lastState.hasData()) {
            content.addView(emptyCard());
            restoreScroll(scroll, scrollY);
            return;
        }
        if (lastState.aces.isEmpty()) {
            content.addView(infoCard(I18n.t("Aucune unité ACE détectée"),
                    I18n.t("Les têtes ci-dessus sont connues, mais aucune unité ")
                            + I18n.t("ACE n'est signalée. Vérifie le branchement ")
                            + I18n.t("USB et l'activation de multiACE.")));
        }
        for (AceStateParser.AceUnit ace : lastState.aces) {
            content.addView(aceCard(ace));
        }
        content.addView(sectionTitle(I18n.t("Têtes d'outil")));
        content.addView(headsGrid());
        restoreScroll(scroll, scrollY);
    }

    private void restoreScroll(
            final android.widget.ScrollView scroll, final int scrollY) {
        if (scroll == null || scrollY <= 0) {
            return;
        }
        scroll.post(new Runnable() {
            @Override public void run() {
                scroll.scrollTo(0, scrollY);
            }
        });
    }

    private LinearLayout emptyCard() {
        String title;
        String message;
        if (serverUrl == null || serverUrl.isEmpty()) {
            title = I18n.t("Adresse non configurée");
            message = I18n.t("Configure l'adresse de ton imprimante dans les ")
                    + I18n.t("réglages pour afficher l'état MultiACE.");
        } else if (!lastError.isEmpty()) {
            title = "MultiACE indisponible";
            message = lastError;
        } else if (lastState != null && lastState.parseOk) {
            title = I18n.t("Aucune unité ACE détectée");
            message = I18n.t("L'imprimante répond, mais ne signale aucune unité ")
                    + I18n.t("ACE ni tête. Vérifie le branchement USB et ")
                    + I18n.t("l'activation de multiACE.");
        } else {
            title = "Chargement…";
            message = I18n.t("Lecture de l'état MultiACE sur l'imprimante.");
        }
        LinearLayout card = infoCard(title, message);
        if (serverUrl != null && !serverUrl.isEmpty()) {
            Button retry = actionButton(I18n.t("Réessayer"), true);
            retry.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    fetchNow();
                }
            });
            LayoutParams params = new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(12);
            card.addView(retry, params);
        }
        return card;
    }

    private LinearLayout infoCard(String title, String message) {
        LinearLayout card = card();
        TextView titleView = new TextView(getContext());
        titleView.setText(title);
        titleView.setTextColor(COLOR_TEXT);
        titleView.setTextSize(16);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(titleView);
        TextView messageView = new TextView(getContext());
        messageView.setText(message);
        messageView.setTextColor(COLOR_MUTED);
        messageView.setTextSize(14);
        messageView.setPadding(0, dp(6), 0, 0);
        card.addView(messageView);
        LayoutParams params = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        card.setLayoutParams(params);
        return card;
    }

    /** Tetes T1-T4 alignees sur une seule ligne, avec image. */
    private LinearLayout headsGrid() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);
        for (int headIndex = 0; headIndex < 4; headIndex++) {
            LayoutParams params = new LayoutParams(0,
                    LayoutParams.WRAP_CONTENT, 1f);
            if (headIndex > 0) params.leftMargin = dp(6);
            row.addView(headCard(headIndex), params);
        }
        return row;
    }

    private LinearLayout headCard(final int headIndex) {
        AceStateParser.Toolhead head = lastState.toolheadAt(headIndex);
        boolean inAction = AcePhotoLogic.inAction(headIndex,
                printActive, activeHead);
        boolean hasFilament = head != null && head.hasFilament();
        int spoolColor = head == null ? 0 : parseColor(head.color);
        LinearLayout card = card();
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(COLOR_CARD);
        cardBg.setCornerRadius(dp(16));
        cardBg.setStroke(dp(inAction ? 2 : 1),
                inAction ? COLOR_EMERALD : COLOR_BORDER);
        card.setBackground(cardBg);
        card.setPadding(dp(6), dp(8), dp(6), dp(8));

        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(getContext());
        label.setText("T" + (headIndex + 1)
                + (inAction ? I18n.t(" · En action") : ""));
        label.setTextColor(inAction ? COLOR_EMERALD : COLOR_MUTED);
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(label, new LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        View dot = new View(getContext());
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(spoolColor != 0 && hasFilament
                ? spoolColor : Color.rgb(52, 57, 68));
        dotBg.setStroke(dp(1), Color.rgb(120, 126, 138));
        dot.setBackground(dotBg);
        top.addView(dot, new LayoutParams(dp(18), dp(18)));
        card.addView(top);

        ImageView image = new ImageView(getContext());
        Bitmap bitmap = toolheadBitmap(hasFilament && spoolColor != 0
                ? spoolColor : Color.rgb(120, 126, 138));
        if (bitmap != null) image.setImageBitmap(bitmap);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("T" + (headIndex + 1));
        LayoutParams imageParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(92));
        imageParams.topMargin = dp(4);
        card.addView(image, imageParams);

        TextView material = new TextView(getContext());
        material.setText(head == null ? "—"
                : !head.material.isEmpty()
                        ? head.material
                                + (head.brand.isEmpty() ? "" : " " + head.brand)
                        : hasFilament ? I18n.t("Filament chargé") : I18n.t("Vide"));
        material.setTextColor(COLOR_TEXT);
        material.setTextSize(12);
        material.setTypeface(Typeface.DEFAULT_BOLD);
        material.setPadding(0, dp(4), 0, 0);
        material.setGravity(Gravity.CENTER);
        material.setSingleLine(true);
        material.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(material);

        TextView source = new TextView(getContext());
        if (head != null && head.sourceAce >= 0 && head.sourceSlot >= 0) {
            source.setText("ACE " + display(head.sourceAce)
                    + I18n.t(" · emplacement ") + display(head.sourceSlot));
        } else if (hasFilament) {
            source.setText(I18n.t("Source inconnue"));
        } else {
            source.setText(I18n.t("Aucun filament"));
        }
        source.setTextColor(COLOR_MUTED);
        source.setTextSize(10);
        source.setPadding(0, dp(2), 0, dp(6));
        source.setGravity(Gravity.CENTER);
        source.setMinHeight(dp(28));
        card.addView(source);

        Button unload = actionButton(I18n.t("Décharger"), false);
        unload.setTextSize(11);
        unload.setPadding(dp(2), dp(6), dp(2), dp(6));
        boolean enabled = hasFilament && !commandInFlight
                && !lastState.swapInProgress;
        unload.setEnabled(enabled);
        unload.setAlpha(enabled ? 1f : 0.45f);
        unload.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                onUnloadTap(headIndex);
            }
        });
        card.addView(unload, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return card;
    }

    /** Dessin de tete recoloré, cache par couleur de tube. */
    private Bitmap toolheadBitmap(int tubeColor) {
        Bitmap bitmap = TOOLHEAD_CACHE.get(tubeColor);
        if (bitmap != null) {
            return bitmap;
        }
        if (toolheadBase == null) {
            toolheadBase = BitmapFactory.decodeResource(
                    getResources(), R.drawable.toolhead_dessin);
        }
        if (toolheadBase == null) {
            return null;
        }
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
        if (TOOLHEAD_CACHE.size() >= 24) {
            TOOLHEAD_CACHE.clear();
        }
        TOOLHEAD_CACHE.put(tubeColor, bitmap);
        return bitmap;
    }

    private LinearLayout aceCard(AceStateParser.AceUnit ace) {
        LinearLayout card = card();
        LayoutParams cardParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(14);
        card.setLayoutParams(cardParams);

        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(getContext());
        StringBuilder titleText = new StringBuilder("ACE ")
                .append(display(ace.index));
        if (!ace.name.isEmpty()) {
            titleText.append(" · ").append(ace.name);
        }
        title.setText(titleText.toString());
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView status = new TextView(getContext());
        if (ace.index == lastState.activeAceIndex) {
            status.setText("● Actif");
            status.setTextColor(COLOR_EMERALD);
        } else if (ace.connectedKnown && !ace.connected) {
            status.setText(I18n.t("Non connecté"));
            status.setTextColor(COLOR_RED);
        } else {
            status.setText(I18n.t("● Connecté"));
            status.setTextColor(COLOR_GREEN);
        }
        status.setTextSize(12);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(status);
        card.addView(header);

        String env = environmentLine(ace);
        if (!env.isEmpty()) {
            TextView envView = new TextView(getContext());
            envView.setText(env);
            envView.setTextColor(COLOR_MUTED);
            envView.setTextSize(13);
            envView.setPadding(0, dp(5), 0, 0);
            card.addView(envView);
        }

        if (ace.slots.isEmpty()) {
            TextView empty = new TextView(getContext());
            empty.setText(ace.connectedKnown && !ace.connected
                    ? I18n.t("Unité non connectée : aucun emplacement à afficher.")
                    : I18n.t("Aucun emplacement signalé par cette unité."));
            empty.setTextColor(COLOR_MUTED);
            empty.setTextSize(13);
            empty.setPadding(0, dp(10), 0, 0);
            card.addView(empty);
            card.addView(dryerRow(ace));
            return card;
        }
        final AceStateParser.AceUnit aceUnit = ace;
        AcePhotoView photo = new AcePhotoView(getContext());
        int[] headFed = {-1, -1, -1, -1};
        for (AceStateParser.Slot slot : ace.slots) {
            if (slot.slotIndex >= 0 && slot.slotIndex < 4) {
                headFed[slot.slotIndex] = lastState.headFedBy(
                        slot.aceIndex, slot.slotIndex);
            }
        }
        photo.setData(ace.slots, headFed, lastState.displayIndexBase,
                printActive, activeHead);
        photo.setListener(new AcePhotoView.Listener() {
            @Override public void onSpoolTap(int slotIndex) {
                AceStateParser.Slot slot = AceStateParser.findSlot(
                        lastState, aceUnit.index, slotIndex);
                if (slot != null) {
                    MultiAceNativeView.this.onSpoolTap(slot, aceUnit);
                } else {
                    toast("Emplacement " + (slotIndex + 1)
                            + I18n.t(" pas encore signalé par cet ACE."));
                }
            }
        });
        LayoutParams photoParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        photoParams.topMargin = dp(10);
        card.addView(photo, photoParams);
        card.addView(slotButtonsRow(ace, headFed));

        TextView hint = new TextView(getContext());
        hint.setText(I18n.t("Touches Charger/Décharger sous chaque bobine. ")
                + I18n.t("Touche une bobine sur la photo : couleur, matériau."));
        hint.setTextColor(COLOR_MUTED);
        hint.setTextSize(12);
        hint.setPadding(0, dp(8), 0, 0);
        card.addView(hint);
        card.addView(dryerRow(ace));
        return card;
    }

    /**
     * Touches Charger/Décharger visibles sous la photo, une par
     * emplacement S1..S4 alignée sous sa bobine (comme les boutons
     * Load de la page web). Même logique que le panneau bobine :
     * choix de tête, confirmations, garde-fous. État suivi par le
     * rafraîchissement automatique (rendu reconstruit à chaque
     * changement d'état, défilement et panneaux préservés).
     */
    private LinearLayout slotButtonsRow(
            final AceStateParser.AceUnit ace, int[] headFed) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        LayoutParams rowParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(10);
        row.setLayoutParams(rowParams);
        boolean connected = !ace.connectedKnown || ace.connected;
        for (int i = 0; i < 4; i++) {
            final int slotIndex = i;
            final AceStateParser.Slot slot = AceStateParser.findSlot(
                    lastState, ace.index, slotIndex);
            final int fedHead = headFed[i];
            AcePhotoLogic.SlotAction action = AcePhotoLogic.slotAction(
                    slot != null, slot != null && slot.isEmpty(), fedHead,
                    lastState.swapInProgress, commandInFlight, connected);
            Button button = new Button(getContext());
            button.setText(action.label);
            button.setAllCaps(false);
            button.setTextSize(11);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setSingleLine(true);
            button.setTextColor(action.enabled ? Color.rgb(4, 32, 22) : COLOR_MUTED);
            int bg = !action.enabled ? Color.rgb(35, 41, 52)
                    : action.kind == AcePhotoLogic.ACTION_UNLOAD
                            ? COLOR_EMERALD_DARK : COLOR_EMERALD;
            button.setBackground(rounded(bg, 10));
            button.setPadding(dp(2), dp(8), dp(2), dp(8));
            button.setMinHeight(dp(48));
            button.setMinWidth(0);
            button.setEnabled(action.enabled);
            button.setAlpha(action.enabled ? 1f : 0.55f);
            String description = "ACE " + display(ace.index)
                    + ", emplacement " + display(slotIndex) + " : "
                    + (action.enabled
                            ? action.label.replace("↓ ", "")
                                    .replace("↑ ", "")
                                    + (fedHead >= 0
                                            ? I18n.t(" la tête T") + (fedHead + 1)
                                            : "")
                            : action.reason);
            button.setContentDescription(description);
            if (action.enabled) {
                button.setOnClickListener(new OnClickListener() {
                    @Override public void onClick(View v) {
                        // État relu au moment du toucher, jamais
                        // l'ancien emplacement capturé au rendu.
                        AceStateParser.Slot current =
                                AceStateParser.findSlot(lastState,
                                        ace.index, slotIndex);
                        int currentFed = lastState == null ? -1
                                : lastState.headFedBy(ace.index, slotIndex);
                        if (current == null || current.isEmpty()) {
                            toast(I18n.t("Emplacement vide : rien à charger."));
                        } else if (currentFed >= 0) {
                            onUnloadTap(currentFed);
                        } else {
                            onLoadTap(current);
                        }
                    }
                });
            }
            LayoutParams params = new LayoutParams(0,
                    LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.leftMargin = dp(6);
            }
            row.addView(button, params);
        }
        return row;
    }

    private String environmentLine(AceStateParser.AceUnit ace) {
        StringBuilder sb = new StringBuilder();
        if (!Double.isNaN(ace.humidity)) {
            appendPart(sb, I18n.t("Humidité ") + Math.round(ace.humidity) + " %");
        }
        if (!Double.isNaN(ace.temperature)) {
            appendPart(sb, Math.round(ace.temperature) + " °C");
        }
        AceStateParser.Dryer dryer = ace.dryer;
        if (dryer.known) {
            if (dryer.activeKnown && dryer.active) {
                StringBuilder drying = new StringBuilder(I18n.t("Séchage actif"));
                if (!Double.isNaN(dryer.temperature)) {
                    drying.append(" · ").append(Math.round(dryer.temperature))
                            .append(" °C");
                    if (!Double.isNaN(dryer.target) && dryer.target > 0) {
                        drying.append(" / ").append(Math.round(dryer.target))
                                .append(" °C");
                    }
                } else if (!Double.isNaN(dryer.target) && dryer.target > 0) {
                    drying.append(" · cible ").append(Math.round(dryer.target))
                            .append(" °C");
                }
                if (dryer.remainingSeconds > 0) {
                    drying.append(" · reste ")
                            .append(formatRemaining(dryer.remainingSeconds));
                }
                appendPart(sb, drying.toString());
            } else if (dryer.activeKnown) {
                appendPart(sb, I18n.t("Séchage arrêté"));
            }
        }
        if (!ace.protocol.isEmpty()) {
            appendPart(sb, ace.protocol);
        }
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (sb.length() > 0) {
            sb.append("  •  ");
        }
        sb.append(part);
    }

    private static String formatRemaining(double seconds) {
        long minutes = Math.round(seconds / 60.0);
        if (minutes < 60) {
            return minutes + " min";
        }
        long hours = minutes / 60;
        long rest = minutes % 60;
        return hours + " h " + (rest < 10 ? "0" : "") + rest;
    }

    // ---------------------------------------------------------- Fabriques UI

    private TextView sectionTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(2), dp(16), dp(2), dp(8));
        return title;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), COLOR_BORDER);
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        return card;
    }

    private Button actionButton(String text, boolean primary) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.rgb(4, 32, 22) : Color.WHITE);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(rounded(primary ? COLOR_EMERALD
                : Color.rgb(52, 58, 70), 12));
        button.setPadding(dp(16), dp(10), dp(16), dp(10));
        button.setMinHeight(dp(44));
        return button;
    }

    private View colorDot(String color) {
        View dot = new View(getContext());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        int parsed = parseColor(color);
        bg.setColor(parsed == 0 ? COLOR_BORDER : parsed);
        bg.setStroke(dp(1), COLOR_BORDER);
        dot.setBackground(bg);
        dot.setContentDescription(I18n.t("Couleur ") + color);
        dot.setLayoutParams(new LayoutParams(dp(14), dp(14)));
        return dot;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
