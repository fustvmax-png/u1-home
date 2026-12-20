package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Contrôles rapides compacts du tableau de bord : rangée
 * d'icônes (Lumière / Ventilateurs / Températures) ouvrant des
 * panneaux de réglages. Lumière,
 * ventilateurs commandables et températures (buse active + plateau),
 * découverts via /printer/objects/list puis suivis via
 * /printer/objects/query (~3 s, visible seulement, single-flight).
 *
 * Aucune commande sans action explicite : interrupteur pour la
 * lumière, curseur relâché pour un ventilateur, boutons +/- puis
 * « Envoyer » et confirmation pour un chauffage (renforcée si une
 * impression est en cours, print_stats revérifié juste avant).
 * Bornes sûres : buse 0-300 °C, plateau 0-110 °C, ventilateurs
 * 0-100 %. Commandes Klipper standard selon l'objet découvert
 * (voir QuickControlsLogic), via POST /printer/gcode/script?script=...
 *
 * Intégration : constructeur Context (activité), setServerUrl(url),
 * start() quand le tableau de bord est visible, stop() sinon.
 * Si aucun objet commandable n'est trouvé, un message propre
 * l'explique et la section températures reste affichée.
 */
final class QuickControlsView extends LinearLayout {

    private static final int COLOR_BG = Color.rgb(11, 13, 16);       // #0B0D10
    private static final int COLOR_CARD = Color.rgb(23, 27, 33);     // #171B21
    private static final int COLOR_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_WARNING = Color.rgb(255, 138, 61);

    private static final long POLL_PERIOD_MS = 3000;

    private final TextView bannerText;
    private final TextView lightStateText;
    private final TextView fanStateText;
    private final TextView tempStateText;
    private final LinearLayout lightPanelContent;
    private final LinearLayout fanPanelContent;
    private final LinearLayout tempPanelContent;
    private final HeaterControl nozzleControl;
    private final HeaterControl bedControl;

    private volatile String serverUrl;
    private volatile boolean running;
    private volatile int generation;
    private final AtomicBoolean fetchInFlight = new AtomicBoolean(false);
    private volatile HttpURLConnection activeConnection;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private QuickControlsLogic.Discovery discovery;
    private QuickControlsLogic.Snapshot snapshot;
    private String builtSignature = null;
    private String lastError = "";
    private boolean applyingState;
    private String draggingFanObject = null;
    private boolean heaterCommandInFlight;

    private final Map<String, Switch> lightSwitches = new LinkedHashMap<>();
    private final Map<String, SeekBar> fanSliders = new LinkedHashMap<>();
    private final Map<String, TextView> fanValueTexts = new LinkedHashMap<>();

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

    /** Ligne de chauffage : valeur actuelle, cible +/- , envoi confirmé. */
    private final class HeaterControl {
        final boolean bed;
        final LinearLayout root;
        final TextView labelText;
        final TextView currentText;
        final TextView targetText;
        final Button minusButton;
        final Button plusButton;
        final Button offButton;
        final Button sendButton;
        String heaterName = "";
        int pendingTarget = -1;        // -1 : pas encore de cible connue
        boolean dirty;                 // cible modifiée, pas encore envoyée

        HeaterControl(boolean isBed) {
            bed = isBed;
            root = new LinearLayout(getContext());
            root.setOrientation(VERTICAL);
            root.setPadding(0, dp(10), 0, dp(4));

            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            labelText = new TextView(getContext());
            labelText.setText(bed ? I18n.t("Plateau") : "Buse active");
            labelText.setTextColor(COLOR_MUTED);
            labelText.setTextSize(14);
            top.addView(labelText,
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            currentText = new TextView(getContext());
            currentText.setText("—");
            currentText.setTextColor(COLOR_TEXT);
            currentText.setTextSize(16);
            currentText.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(currentText);
            root.addView(top);

            // Deux rangées : − cible + puis Éteindre / Envoyer en
            // pleine largeur. Aucun bouton coupé en portrait.
            LinearLayout controls = new LinearLayout(getContext());
            controls.setOrientation(HORIZONTAL);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            controls.setPadding(0, dp(8), 0, 0);
            minusButton = smallButton("−");
            minusButton.setContentDescription(bed
                    ? I18n.t("Diminuer la cible du plateau")
                    : I18n.t("Diminuer la cible de la buse"));
            minusButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    step(-QuickControlsLogic.TEMP_STEP_C);
                }
            });
            controls.addView(minusButton, new LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f));
            targetText = new TextView(getContext());
            targetText.setText("— °C");
            targetText.setTextColor(COLOR_TEXT);
            targetText.setTextSize(18);
            targetText.setTypeface(Typeface.DEFAULT_BOLD);
            targetText.setGravity(Gravity.CENTER);
            controls.addView(targetText,
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f));
            plusButton = smallButton("+");
            plusButton.setContentDescription(bed
                    ? I18n.t("Augmenter la cible du plateau")
                    : I18n.t("Augmenter la cible de la buse"));
            plusButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    step(QuickControlsLogic.TEMP_STEP_C);
                }
            });
            controls.addView(plusButton, new LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f));
            root.addView(controls);

            LinearLayout actions = new LinearLayout(getContext());
            actions.setOrientation(HORIZONTAL);
            actions.setPadding(0, dp(8), 0, 0);
            offButton = smallButton(I18n.t("Éteindre"));
            offButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    setPending(0);
                }
            });
            actions.addView(offButton, new LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f));
            sendButton = smallButton(I18n.t("Envoyer"));
            sendButton.setBackground(rounded(COLOR_EMERALD, 12));
            sendButton.setTextColor(Color.rgb(4, 32, 22));
            sendButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    confirmHeater(HeaterControl.this);
                }
            });
            LayoutParams sendParams = new LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f);
            sendParams.leftMargin = dp(8);
            actions.addView(sendButton, sendParams);
            root.addView(actions);
            refreshEnabled();
        }

        void step(int delta) {
            if (pendingTarget < 0) {
                return;
            }
            setPending(QuickControlsLogic.stepTarget(pendingTarget, delta,
                    QuickControlsLogic.minTargetFor(heaterName),
                    QuickControlsLogic.maxTargetFor(heaterName)));
        }

        void setPending(int celsius) {
            if (heaterName.isEmpty()) {
                return;
            }
            pendingTarget = QuickControlsLogic.clampTargetFor(
                    heaterName, celsius);
            dirty = true;
            refreshTexts();
            refreshEnabled();
        }

        /** Suit l'état lu tant que l'utilisateur n'a rien modifié. */
        void applySnapshot(String name, double temperature, double target) {
            boolean heaterChanged = !name.equals(heaterName);
            heaterName = name;
            if (heaterChanged) {
                dirty = false;
                pendingTarget = -1;
            }
            currentText.setText(Double.isNaN(temperature) ? "—"
                    : Math.round(temperature) + " °C"
                            + (!Double.isNaN(target) && target > 0
                                    ? " / cible " + Math.round(target) + " °C"
                                    : ""));
            if (!dirty && !Double.isNaN(target)) {
                pendingTarget = QuickControlsLogic.clampTargetFor(
                        heaterName, (int) Math.round(target));
            }
            refreshTexts();
            refreshEnabled();
        }

        void refreshTexts() {
            targetText.setText(pendingTarget < 0 ? "— °C"
                    : pendingTarget + " °C" + (dirty ? " *" : ""));
            targetText.setTextColor(dirty ? COLOR_WARNING : COLOR_TEXT);
        }

        void refreshEnabled() {
            boolean known = !heaterName.isEmpty() && pendingTarget >= 0;
            minusButton.setEnabled(known && pendingTarget
                    > QuickControlsLogic.minTargetFor(heaterName));
            plusButton.setEnabled(known && pendingTarget
                    < QuickControlsLogic.maxTargetFor(heaterName));
            offButton.setEnabled(known && pendingTarget != 0);
            sendButton.setEnabled(known && dirty && !heaterCommandInFlight);
            float alpha = known ? 1f : 0.45f;
            minusButton.setAlpha(minusButton.isEnabled() ? 1f : 0.45f);
            plusButton.setAlpha(plusButton.isEnabled() ? 1f : 0.45f);
            offButton.setAlpha(offButton.isEnabled() ? 1f : 0.45f);
            sendButton.setAlpha(sendButton.isEnabled() ? 1f : 0.45f);
            root.setAlpha(alpha);
        }

        String displayName() {
            if (bed) {
                return I18n.t("le plateau");
            }
            String label = QuickControlsLogic.nozzleLabel(heaterName);
            return I18n.t("la buse active") + (label.isEmpty() ? "" : " (" + label + ")");
        }
    }

    QuickControlsView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(COLOR_BG);

        bannerText = new TextView(context);
        bannerText.setTextColor(COLOR_WARNING);
        bannerText.setTextSize(13);
        bannerText.setVisibility(GONE);
        bannerText.setPadding(dp(2), 0, dp(2), dp(8));
        addView(bannerText);

        // Panneaux (contenus réutilisés, affichés en dialogue au tap).
        lightPanelContent = new LinearLayout(context);
        lightPanelContent.setOrientation(VERTICAL);
        fanPanelContent = new LinearLayout(context);
        fanPanelContent.setOrientation(VERTICAL);
        tempPanelContent = new LinearLayout(context);
        tempPanelContent.setOrientation(VERTICAL);
        nozzleControl = new HeaterControl(false);
        tempPanelContent.addView(nozzleControl.root);
        bedControl = new HeaterControl(true);
        tempPanelContent.addView(bedControl.root);
        TextView hint = new TextView(context);
        hint.setText(I18n.t("Cible modifiée par +/− (pas de ")
                + QuickControlsLogic.TEMP_STEP_C + I18n.t(" °C), puis « Envoyer » ")
                + I18n.t("et confirmation. Bornes : buse ")
                + QuickControlsLogic.NOZZLE_MAX_C + I18n.t(" °C, plateau ")
                + QuickControlsLogic.BED_MAX_C + " °C max.");
        hint.setTextColor(COLOR_MUTED);
        hint.setTextSize(11);
        hint.setPadding(0, dp(8), 0, 0);
        tempPanelContent.addView(hint);

        // Rangée compacte d'icônes : le tableau de bord reste court,
        // un tap ouvre le panneau correspondant.
        LinearLayout iconRow = new LinearLayout(context);
        iconRow.setOrientation(HORIZONTAL);
        lightStateText = new TextView(context);
        fanStateText = new TextView(context);
        tempStateText = new TextView(context);
        iconRow.addView(iconCard(R.drawable.ic_qc_light, I18n.t("Lumière"),
                lightStateText, new OnClickListener() {
                    @Override public void onClick(View v) {
                        showPanel(I18n.t("Éclairage"), lightPanelContent);
                    }
                }), iconCardParams(0));
        iconRow.addView(iconCard(R.drawable.ic_qc_fan, I18n.t("Ventilateurs"),
                fanStateText, new OnClickListener() {
                    @Override public void onClick(View v) {
                        showPanel(I18n.t("Ventilateurs"), fanPanelContent);
                    }
                }), iconCardParams(dp(10)));
        iconRow.addView(iconCard(R.drawable.ic_qc_temp, I18n.t("Températures"),
                tempStateText, new OnClickListener() {
                    @Override public void onClick(View v) {
                        showPanel(I18n.t("Températures"), tempPanelContent);
                    }
                }), iconCardParams(dp(10)));
        addView(iconRow, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        render();
    }

    private LayoutParams iconCardParams(int leftMargin) {
        LayoutParams params = new LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f);
        params.leftMargin = leftMargin;
        return params;
    }

    /** Carte tactile compacte : icône, libellé, état en dessous. */
    private LinearLayout iconCard(int iconRes, String label,
                                  TextView stateText,
                                  OnClickListener onClick) {
        LinearLayout card = card();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(8), dp(14), dp(8), dp(12));
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription(label);
        card.setOnClickListener(onClick);
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(iconRes);
        icon.setColorFilter(COLOR_EMERALD);
        card.addView(icon, new LayoutParams(dp(30), dp(30)));
        TextView labelText = new TextView(getContext());
        labelText.setText(label);
        labelText.setTextColor(COLOR_TEXT);
        labelText.setTextSize(13);
        labelText.setTypeface(Typeface.DEFAULT_BOLD);
        labelText.setGravity(Gravity.CENTER);
        labelText.setSingleLine(true);
        labelText.setPadding(0, dp(8), 0, 0);
        card.addView(labelText);
        stateText.setText("—");
        stateText.setTextColor(COLOR_MUTED);
        stateText.setTextSize(11);
        stateText.setGravity(Gravity.CENTER);
        stateText.setSingleLine(true);
        stateText.setPadding(0, dp(2), 0, 0);
        card.addView(stateText);
        return card;
    }

    /** Ouvre un panneau de réglages en dialogue défilant. */
    private void showPanel(String title, LinearLayout content) {
        ViewGroup parent = (ViewGroup) content.getParent();
        if (parent != null) {
            parent.removeView(content);
        }
        ScrollView scroll = new ScrollView(getContext());
        scroll.setBackgroundColor(COLOR_BG);
        content.setPadding(dp(20), dp(8), dp(20), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        try {
            new AlertDialog.Builder(getContext())
                    .setTitle(title)
                    .setView(scroll)
                    .setPositiveButton(I18n.t("Fermer"), null)
                    .show();
        } catch (Exception e) {
            toast(I18n.t("Impossible d'ouvrir le panneau ") + title + ".");
        }
        if (running) {
            fetchNow();
        }
    }

    /** États affichés sous les icônes du tableau de bord. */
    private void updateIconStates() {
        if (discovery == null) {
            lightStateText.setText("…");
            fanStateText.setText("…");
            tempStateText.setText("…");
            return;
        }
        if (discovery.lights.isEmpty()) {
            lightStateText.setText(I18n.t("Non détectée"));
        } else if (snapshot == null) {
            lightStateText.setText("—");
        } else {
            boolean anyOn = false;
            boolean known = false;
            for (QuickControlsLogic.Light light : discovery.lights) {
                Boolean on = snapshot.lightOn.get(light.objectName);
                if (on != null) {
                    known = true;
                    anyOn = anyOn || on;
                }
            }
            lightStateText.setText(!known ? "—" : anyOn ? I18n.t("Allumée") : I18n.t("Éteinte"));
        }
        if (discovery.fans.isEmpty()) {
            fanStateText.setText(I18n.t("Non détectés"));
        } else {
            int max = -1;
            if (snapshot != null) {
                for (QuickControlsLogic.Fan fan : discovery.fans) {
                    Integer percent = snapshot.fanPercent.get(fan.objectName);
                    if (percent != null && percent > max) {
                        max = percent;
                    }
                }
            }
            fanStateText.setText(discovery.fans.size()
                    + (discovery.fans.size() > 1 ? " ventilateurs" : I18n.t(" ventilateur"))
                    + (max >= 0 ? " • max " + max + " %" : ""));
        }
        if (snapshot == null) {
            tempStateText.setText("—");
        } else {
            String nozzle = QuickControlsLogic.activeNozzle(discovery, snapshot);
            double nozzleTemp = snapshot.temperatureOf(nozzle);
            double bedTemp = snapshot.temperatureOf("heater_bed");
            tempStateText.setText(
                    (Double.isNaN(nozzleTemp) ? "—" : Math.round(nozzleTemp) + "°")
                            + " / "
                            + (Double.isNaN(bedTemp) ? "—" : Math.round(bedTemp) + "°"));
        }
    }

    void setServerUrl(String url) {
        boolean changed = url == null ? serverUrl != null
                : !url.equals(serverUrl);
        serverUrl = url;
        if (changed) {
            generation++;
            discovery = null;
            snapshot = null;
            builtSignature = null;
            lastError = "";
            nozzleControl.applySnapshot("", Double.NaN, Double.NaN);
            bedControl.applySnapshot("", Double.NaN, Double.NaN);
            render();
            if (running) {
                fetchNow();
            }
        }
    }

    /** Démarre découverte + suivi (tableau de bord visible). */
    void start() {
        if (running) {
            return;
        }
        running = true;
        generation++;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    /** Arrête le suivi et coupe la requête en vol. */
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
            return; // single-flight
        }
        final int gen = generation;
        final boolean needDiscovery = discovery == null;
        new Thread(new Runnable() {
            @Override public void run() {
                QuickControlsLogic.Discovery found = discovery;
                QuickControlsLogic.Snapshot read = null;
                String error = "";
                try {
                    String origin = ServerConfig.originOf(url);
                    if (needDiscovery) {
                        String listJson = httpGetText(
                                ServerConfig.objectsListUrl(url));
                        found = QuickControlsLogic.discoverFromListJson(listJson);
                    }
                    String queryJson = httpGetText(
                            QuickControlsLogic.objectsQueryUrl(
                                    origin, found.queryObjects()));
                    read = QuickControlsLogic.parseQueryJson(queryJson, found);
                    if (!read.parseOk) {
                        error = I18n.t("État des contrôles illisible.");
                        read = null;
                    }
                } catch (HttpStatusException e) {
                    error = I18n.t("Imprimante : réponse HTTP ") + e.code + ".";
                } catch (Exception e) {
                    error = I18n.t("Imprimante injoignable pour les contrôles rapides.");
                }
                fetchInFlight.set(false);
                final QuickControlsLogic.Discovery resultDiscovery = found;
                final QuickControlsLogic.Snapshot resultSnapshot = read;
                final String resultError = error;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) {
                            return;
                        }
                        if (resultDiscovery != null) {
                            discovery = resultDiscovery;
                        }
                        if (resultSnapshot != null) {
                            snapshot = resultSnapshot;
                        }
                        lastError = resultError;
                        render();
                    }
                });
            }
        }, "multiace-quick-controls").start();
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

    private String httpGetText(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            activeConnection = connection;
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(4000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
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

    private void postGcode(String script) throws Exception {
        String url = serverUrl;
        if (url == null) {
            throw new IllegalStateException(I18n.t("Adresse non configurée"));
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    AceStateParser.gcodeScriptUrl(
                            ServerConfig.originOf(url), script))
                    .openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(10000);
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

    /** Envoi simple (lumière/ventilateur) : échec signalé, puis resync. */
    private void sendSimpleCommand(final String script, final String label) {
        new Thread(new Runnable() {
            @Override public void run() {
                String error = "";
                try {
                    postGcode(script);
                } catch (HttpStatusException e) {
                    String detail = AceStateParser.errorMessage(e.body);
                    error = label + I18n.t(" : refusé (HTTP ") + e.code + ")"
                            + (detail.isEmpty() ? "." : " — " + truncate(detail));
                } catch (Exception e) {
                    error = label + I18n.t(" : échec, imprimante injoignable.");
                }
                final String message = error;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (!message.isEmpty()) {
                            toast(message);
                        }
                        if (running) {
                            handler.postDelayed(new Runnable() {
                                @Override public void run() {
                                    fetchNow();
                                }
                            }, 500);
                        }
                    }
                });
            }
        }, "multiace-quick-command").start();
    }

    // ----------------------------------------------------------- Chauffage

    private void confirmHeater(final HeaterControl control) {
        if (control.heaterName.isEmpty() || control.pendingTarget < 0
                || !control.dirty || heaterCommandInFlight) {
            return;
        }
        final String script;
        try {
            script = QuickControlsLogic.heaterCommand(
                    control.heaterName, control.pendingTarget);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        final String url = serverUrl;
        if (url == null || url.isEmpty()) {
            toast(I18n.t("Adresse de l'imprimante non configurée."));
            return;
        }
        final int target = control.pendingTarget;
        // Confirmation renforcée si impression : print_stats revérifié
        // juste avant le dialogue, état inconnu = avertissement aussi.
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
                        String message = target == 0
                                ? I18n.t("Éteindre le chauffage de ")
                                        + control.displayName() + " ?"
                                : I18n.t("Chauffer ") + control.displayName()
                                        + I18n.t(" à ") + target + I18n.t(" °C ?");
                        String positive = target == 0
                                ? I18n.t("Oui, éteindre") : I18n.t("Oui, chauffer");
                        if (AceStateParser.isPrintActive(state)) {
                            message = I18n.t("⚠ Impression en cours")
                                    + ("paused".equals(state)
                                            ? I18n.t(" (en pause)") : "")
                                    + I18n.t(" : changer une température peut ")
                                    + I18n.t("perturber l'impression.\n\n") + message;
                            positive = I18n.t("Oui, malgré l'impression");
                        } else if (state.isEmpty()) {
                            message = I18n.t("⚠ État d'impression inconnu ")
                                    + I18n.t("(imprimante injoignable ?).\n\n")
                                    + message;
                        }
                        try {
                            new AlertDialog.Builder(getContext())
                                    .setTitle(I18n.t("Température"))
                                    .setMessage(message)
                                    .setNegativeButton(I18n.t("Annuler"), null)
                                    .setPositiveButton(positive,
                                            new DialogInterface.OnClickListener() {
                                                @Override public void onClick(
                                                        DialogInterface dialog,
                                                        int which) {
                                                    executeHeater(control,
                                                            script, target);
                                                }
                                            })
                                    .show();
                        } catch (Exception e) {
                            toast(I18n.t("Impossible d'afficher la confirmation."));
                        }
                    }
                });
            }
        }, "multiace-quick-printcheck").start();
    }

    private void executeHeater(final HeaterControl control,
                               final String script, final int target) {
        heaterCommandInFlight = true;
        nozzleControl.refreshEnabled();
        bedControl.refreshEnabled();
        new Thread(new Runnable() {
            @Override public void run() {
                String message;
                boolean success = false;
                try {
                    postGcode(script);
                    success = true;
                    message = target == 0
                            ? I18n.t("Chauffage de ") + control.displayName()
                                    + I18n.t(" éteint.")
                            : "Cible " + target + I18n.t(" °C envoyée pour ")
                                    + control.displayName() + ".";
                } catch (HttpStatusException e) {
                    String detail = AceStateParser.errorMessage(e.body);
                    message = I18n.t("Température refusée (HTTP ") + e.code + ")"
                            + (detail.isEmpty() ? "." : " — " + truncate(detail));
                } catch (Exception e) {
                    message = I18n.t("Température : échec, imprimante injoignable.");
                }
                final boolean ok = success;
                final String toastMessage = message;
                handler.post(new Runnable() {
                    @Override public void run() {
                        heaterCommandInFlight = false;
                        if (ok) {
                            control.dirty = false;
                            control.refreshTexts();
                        }
                        nozzleControl.refreshEnabled();
                        bedControl.refreshEnabled();
                        toast(toastMessage);
                        if (running) {
                            fetchNow();
                        }
                    }
                });
            }
        }, "multiace-quick-heater").start();
    }

    private void toast(String message) {
        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
    }

    private static String truncate(String text) {
        return text.length() <= 160 ? text : text.substring(0, 157) + "…";
    }

    // --------------------------------------------------------------- Rendu

    private void render() {
        if (!lastError.isEmpty()) {
            bannerText.setText(lastError);
            bannerText.setVisibility(VISIBLE);
        } else {
            bannerText.setVisibility(GONE);
        }

        String signature = discovery == null ? "none" : discovery.signature();
        if (!signature.equals(builtSignature)) {
            builtSignature = signature;
            buildDynamicControls();
        }
        applySnapshotToControls();
        updateIconStates();
    }

    private void buildDynamicControls() {
        lightPanelContent.removeAllViews();
        fanPanelContent.removeAllViews();
        lightSwitches.clear();
        fanSliders.clear();
        fanValueTexts.clear();

        if (discovery == null) {
            String message = serverUrl == null
                    ? I18n.t("Configure l'adresse de ton imprimante pour les ")
                            + I18n.t("contrôles rapides.")
                    : I18n.t("Recherche des objets commandables sur l'imprimante…");
            lightPanelContent.addView(infoText(message));
            fanPanelContent.addView(infoText(message));
            return;
        }
        if (discovery.lights.isEmpty()) {
            lightPanelContent.addView(infoText(
                    I18n.t("Aucun éclairage commandable détecté sur cette ")
                            + "imprimante."));
        } else {
            for (final QuickControlsLogic.Light light : discovery.lights) {
                lightPanelContent.addView(lightRow(light));
            }
        }
        if (discovery.fans.isEmpty()) {
            fanPanelContent.addView(infoText(
                    I18n.t("Aucun ventilateur commandable détecté sur cette ")
                            + "imprimante."));
        } else {
            for (final QuickControlsLogic.Fan fan : discovery.fans) {
                fanPanelContent.addView(fanRow(fan));
            }
            TextView hint = infoText(I18n.t("Glisse un curseur puis relâche ")
                    + I18n.t("pour envoyer la vitesse."));
            hint.setPadding(0, dp(10), 0, 0);
            fanPanelContent.addView(hint);
        }
    }

    private TextView infoText(String text) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextColor(COLOR_MUTED);
        view.setTextSize(13);
        view.setPadding(dp(2), dp(2), dp(2), dp(4));
        return view;
    }

    private LinearLayout lightRow(final QuickControlsLogic.Light light) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(2));

        TextView label = new TextView(getContext());
        label.setText(light.label);
        label.setTextColor(COLOR_TEXT);
        label.setTextSize(15);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(getContext());
        toggle.setContentDescription(light.label);
        toggle.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button,
                            boolean isChecked) {
                        if (applyingState) {
                            return; // état lu, pas une action utilisateur
                        }
                        try {
                            sendSimpleCommand(
                                    QuickControlsLogic.lightCommand(
                                            light, isChecked),
                                    light.label);
                        } catch (IllegalArgumentException e) {
                            toast(e.getMessage());
                        }
                    }
                });
        lightSwitches.put(light.objectName, toggle);
        row.addView(toggle);
        return row;
    }

    private LinearLayout fanRow(final QuickControlsLogic.Fan fan) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(VERTICAL);
        row.setPadding(0, dp(8), 0, dp(2));

        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(getContext());
        label.setText(fan.label);
        label.setTextColor(COLOR_TEXT);
        label.setTextSize(15);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView value = new TextView(getContext());
        value.setText("— %");
        value.setTextColor(COLOR_TEXT);
        value.setTextSize(15);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(value);
        row.addView(top);
        fanValueTexts.put(fan.objectName, value);

        SeekBar slider = new SeekBar(getContext());
        slider.setMax(100);
        slider.setContentDescription(fan.label);
        slider.setProgressTintList(ColorStateList.valueOf(COLOR_EMERALD));
        slider.setThumbTintList(ColorStateList.valueOf(COLOR_EMERALD));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar,
                                                    int progress,
                                                    boolean fromUser) {
                if (fromUser) {
                    TextView valueText = fanValueTexts.get(fan.objectName);
                    if (valueText != null) {
                        valueText.setText(progress + " %");
                    }
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                draggingFanObject = fan.objectName;
            }

            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                draggingFanObject = null;
                int percent = QuickControlsLogic.clampPercent(
                        seekBar.getProgress());
                try {
                    sendSimpleCommand(
                            QuickControlsLogic.fanCommand(fan, percent),
                            fan.label);
                } catch (IllegalArgumentException e) {
                    toast(e.getMessage());
                }
            }
        });
        fanSliders.put(fan.objectName, slider);
        row.addView(slider, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void applySnapshotToControls() {
        applyingState = true;
        try {
            if (discovery != null && snapshot != null) {
                for (Map.Entry<String, Switch> entry : lightSwitches.entrySet()) {
                    Boolean on = snapshot.lightOn.get(entry.getKey());
                    if (on != null) {
                        entry.getValue().setChecked(on);
                    }
                }
                for (Map.Entry<String, SeekBar> entry : fanSliders.entrySet()) {
                    if (entry.getKey().equals(draggingFanObject)) {
                        continue; // ne pas lutter avec le doigt
                    }
                    Integer percent = snapshot.fanPercent.get(entry.getKey());
                    if (percent != null) {
                        entry.getValue().setProgress(percent);
                        TextView value = fanValueTexts.get(entry.getKey());
                        if (value != null) {
                            value.setText(percent + " %");
                        }
                    }
                }
                String nozzle = QuickControlsLogic.activeNozzle(
                        discovery, snapshot);
                nozzleControl.labelText.setText("Buse active"
                        + (nozzle.isEmpty() ? ""
                                : " (" + QuickControlsLogic.nozzleLabel(nozzle)
                                        + ")"));
                nozzleControl.applySnapshot(nozzle,
                        snapshot.temperatureOf(nozzle),
                        snapshot.targetOf(nozzle));
                bedControl.applySnapshot(
                        discovery.hasBed ? "heater_bed" : "",
                        snapshot.temperatureOf("heater_bed"),
                        snapshot.targetOf("heater_bed"));
            }
        } finally {
            applyingState = false;
        }
    }

    // ---------------------------------------------------------- Fabriques UI

    private TextView cardTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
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

    private Button smallButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(rounded(Color.rgb(35, 41, 52), 12));
        button.setPadding(dp(14), dp(9), dp(14), dp(9));
        button.setMinHeight(dp(44));
        button.setMinWidth(dp(48));
        return button;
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
