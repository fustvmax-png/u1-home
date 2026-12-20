package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Onglet Historique natif : dernières impressions Moonraker
 * (GET /server/history/list?limit=50&order=desc), cartes sombres avec
 * fichier, statut traduit, durée, dates de début/fin et filament.
 *
 * Intégration : constructeur (Context), setServerUrl(String),
 * start() quand l'onglet devient visible (charge/actualise),
 * stop() quand il est masqué (coupe le GET en vol). refresh()
 * optionnel. Aucun polling : un chargement par affichage.
 */
final class HistoryView extends LinearLayout {

    private static final int COLOR_BG = Color.rgb(11, 13, 16);        // #0B0D10
    private static final int COLOR_CARD = Color.rgb(23, 27, 33);      // #171B21
    private static final int COLOR_CARD_BORDER = Color.rgb(38, 43, 53);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude
    private static final int COLOR_GREEN = Color.rgb(16, 185, 129);
    private static final int COLOR_WARNING = Color.rgb(255, 138, 61);
    private static final int COLOR_RED = Color.rgb(220, 38, 38);

    private static final int MAX_HISTORY_BYTES = 2 * 1024 * 1024;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService network =
            Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "multiace-history");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private final TextView subtitleText;
    private final LinearLayout listContainer;
    private final ScrollView scrollView;
    private final LinearLayout loadingLayout;
    private final LinearLayout errorLayout;
    private final TextView errorText;
    private final TextView emptyText;

    private String serverUrl;
    private boolean running;
    private volatile int generation;
    private volatile HttpURLConnection currentGet;
    private boolean hasLoaded;
    private java.util.List<HistoryParser.Job> currentJobs;
    private boolean deleting;

    HistoryView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(COLOR_BG);
        setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText(I18n.t("Historique"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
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
        subtitleText.setText(I18n.t("Dernières impressions"));
        subtitleText.setTextColor(COLOR_MUTED);
        subtitleText.setTextSize(13);
        subtitleText.setPadding(dp(2), dp(2), dp(2), dp(10));
        addView(subtitleText);

        FrameLayout content = new FrameLayout(context);
        scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(COLOR_BG);
        listContainer = new LinearLayout(context);
        listContainer.setOrientation(VERTICAL);
        listContainer.setPadding(0, 0, 0, dp(6));
        scrollView.addView(listContainer, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        content.addView(scrollView, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        loadingLayout = new LinearLayout(context);
        loadingLayout.setOrientation(VERTICAL);
        loadingLayout.setGravity(Gravity.CENTER);
        loadingLayout.addView(new ProgressBar(context));
        TextView loadingText = new TextView(context);
        loadingText.setText(I18n.t("Chargement de l’historique…"));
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
        emptyText.setText(I18n.t("Aucune impression dans l’historique."));
        emptyText.setTextColor(COLOR_MUTED);
        emptyText.setTextSize(15);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyText.setVisibility(GONE);
        content.addView(emptyText, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // ------------------------------------------------------------ API parent

    void setServerUrl(String serverUrl) {
        if (serverUrl == null ? this.serverUrl == null
                : serverUrl.equals(this.serverUrl)) {
            return;
        }
        this.serverUrl = serverUrl;
        generation++;
        hasLoaded = false;
        listContainer.removeAllViews();
        if (running) {
            load();
        }
    }

    /** Onglet visible : (re)charge l'historique. */
    void start() {
        if (running) {
            return;
        }
        running = true;
        load();
    }

    /** Onglet masqué : plus aucun chargement, GET en vol coupé. */
    void stop() {
        running = false;
        generation++;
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
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            showError(I18n.t("Adresse de l’imprimante non configurée.\n")
                    + I18n.t("Renseignez-la dans les Réglages."));
            return;
        }
        final int gen = ++generation;
        if (!hasLoaded) {
            showLoading();
        }
        network.execute(new Runnable() {
            @Override public void run() {
                try {
                    String json = httpGetText(origin
                                    + "/server/history/list?limit=50&order=desc",
                            MAX_HISTORY_BYTES, 8000);
                    final List<HistoryParser.Job> jobs = HistoryParser.parse(json);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (gen != generation || !running) {
                                return;
                            }
                            hasLoaded = true;
                            render(jobs);
                        }
                    });
                } catch (Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (gen != generation || !running) {
                                return;
                            }
                            if (hasLoaded) {
                                Toast.makeText(getContext(),
                                        "Actualisation impossible : "
                                                + I18n.t("imprimante injoignable."),
                                        Toast.LENGTH_LONG).show();
                            } else {
                                showError(I18n.t("Impossible de charger l’historique.\n")
                                        + I18n.t("Vérifiez la connexion à l’imprimante, ")
                                        + I18n.t("puis réessayez."));
                            }
                        }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------ Rendu

    private void render(List<HistoryParser.Job> jobs) {
        currentJobs = jobs;
        String subtitle = jobs.isEmpty() ? I18n.t("Dernières impressions")
                : jobs.size() + (jobs.size() != 1
                        ? I18n.t(" dernières impressions") : I18n.t(" dernière impression"));
        PrinterProfiles.Profile profile =
                PrinterProfiles.active(getContext());
        if (profile != null) {
            String kept = MaintenanceLogic.countersKeptLabel(
                    MaintenanceStore.load(getContext(), profile));
            if (!kept.isEmpty()) {
                subtitle += "\n" + kept;
            }
        }
        subtitleText.setText(subtitle);
        listContainer.removeAllViews();
        for (HistoryParser.Job job : jobs) {
            LayoutParams params = new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(10);
            listContainer.addView(buildCard(job), params);
        }
        loadingLayout.setVisibility(GONE);
        errorLayout.setVisibility(GONE);
        emptyText.setVisibility(jobs.isEmpty() ? VISIBLE : GONE);
        scrollView.setVisibility(jobs.isEmpty() ? GONE : VISIBLE);
    }

    private View buildCard(HistoryParser.Job job) {
        Context context = getContext();
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(VERTICAL);
        root.setBackground(rounded(COLOR_CARD, 16, true));
        root.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(context);
        name.setText(job.filename.isEmpty()
                ? I18n.t("Fichier inconnu") : job.displayName());
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(15);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams nameParams = new LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f);
        nameParams.rightMargin = dp(10);
        topRow.addView(name, nameParams);

        TextView status = new TextView(context);
        status.setText(job.statusLabel());
        status.setTextColor(statusColor(job.status));
        status.setTextSize(12);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setBackground(rounded(Color.rgb(35, 40, 51), 10, false));
        status.setPadding(dp(9), dp(3), dp(9), dp(3));
        topRow.addView(status);
        root.addView(topRow);

        TextView dates = new TextView(context);
        StringBuilder datesText = new StringBuilder(I18n.t("Début : "))
                .append(FilesParser.formatDate(job.startTimeSeconds));
        if (job.endTimeSeconds > 0) {
            datesText.append(I18n.t("  •  Fin : "))
                    .append(FilesParser.formatDate(job.endTimeSeconds));
        }
        dates.setText(datesText.toString());
        dates.setTextColor(COLOR_MUTED);
        dates.setTextSize(13);
        dates.setPadding(0, dp(6), 0, 0);
        root.addView(dates);

        StringBuilder details = new StringBuilder(I18n.t("Durée : "))
                .append(HistoryParser.formatDuration(job.durationSeconds(
                        System.currentTimeMillis() / 1000.0)));
        if (job.filamentUsedMm > 0) {
            details.append("  •  Filament : ")
                    .append(FilesParser.formatFilament(job.filamentUsedMm));
        }
        TextView detailsText = new TextView(context);
        detailsText.setText(details.toString());
        detailsText.setTextColor(COLOR_MUTED);
        detailsText.setTextSize(13);
        detailsText.setPadding(0, dp(3), 0, 0);
        root.addView(detailsText);

        // Suppression UN PAR UN (demande Fabrice 19/12) : bouton
        // visible sur chaque entrée terminée ; en cours protégée.
        final HistoryParser.Job cardJob = job;
        Button deleteButton = new Button(context);
        deleteButton.setAllCaps(false);
        deleteButton.setTextSize(13);
        deleteButton.setPadding(dp(14), dp(6), dp(14), dp(6));
        if (job.canDelete()) {
            deleteButton.setText(I18n.t("Supprimer"));
            deleteButton.setTextColor(COLOR_RED);
            deleteButton.setEnabled(!deleting);
            deleteButton.setBackground(rounded(COLOR_CARD, 12, true));
            deleteButton.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View view) {
                    confirmDelete(cardJob);
                }
            });
        } else {
            deleteButton.setText(job.isActive()
                    ? I18n.t("En cours : protégée") : "Suppression indisponible");
            deleteButton.setTextColor(COLOR_MUTED);
            deleteButton.setEnabled(false);
            deleteButton.setBackground(rounded(COLOR_CARD, 12, true));
        }
        LayoutParams deleteParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        deleteParams.topMargin = dp(10);
        deleteParams.gravity = Gravity.END;
        root.addView(deleteButton, deleteParams);
        return root;
    }

    /** Confirmation avant suppression d'UNE entrée d'historique. */
    private void confirmDelete(final HistoryParser.Job job) {
        if (deleting || !job.canDelete()) {
            return;
        }
        String name = job.filename.isEmpty()
                ? I18n.t("Fichier inconnu") : job.displayName();
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Supprimer cette entrée ?"))
                .setMessage(name + I18n.t("\n\nSeule cette ligne de ")
                        + I18n.t("l’historique sera supprimée, une par une. ")
                        + I18n.t("Le fichier G-code reste sur l’imprimante. ")
                        + I18n.t("Les compteurs d’heures et d’impressions ")
                        + I18n.t("ne bougeront pas. ")
                        + I18n.t("Cette action est irréversible."))
                .setNegativeButton(I18n.t("Annuler"), null)
                .setPositiveButton(I18n.t("Supprimer"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface dialog, int which) {
                                deleteJob(job);
                            }
                        })
                .show();
    }

    /** DELETE Moonraker d'un seul job, puis liste rafraîchie. */
    private void deleteJob(final HistoryParser.Job job) {
        final String origin = serverUrl == null
                ? "" : ServerConfig.originOf(serverUrl);
        if (origin.isEmpty() || deleting || !job.canDelete()) {
            return;
        }
        deleting = true;
        final PrinterProfiles.Profile profile =
                PrinterProfiles.active(getContext());
        final String profileId = profile != null
                && origin.equals(ServerConfig.originOf(profile.url))
                ? profile.id : null;
        if (currentJobs != null) {
            render(currentJobs);
        }
        network.execute(new Runnable() {
            @Override public void run() {
                boolean success = false;
                String failure = null;
                try {
                    int code = httpDelete(origin
                            + HistoryParser.deletePath(job));
                    success = code >= 200 && code < 300;
                    if (success && profileId != null) {
                        // Compteurs conservés : contribution de
                        // l'entrée gardée localement, après DELETE
                        // confirmé seulement (jamais si échec).
                        MaintenanceStore.recordDeletedHistory(
                                getContext().getApplicationContext(),
                                profileId, job);
                    }
                    if (!success) {
                        failure = I18n.t("Suppression refusée par l’imprimante ")
                                + "(HTTP " + code + ").";
                    }
                } catch (Exception e) {
                    failure = I18n.t("Échec de la suppression : ")
                            + I18n.t("imprimante injoignable.");
                }
                final boolean ok = success;
                final String failureMessage = failure;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        deleting = false;
                        if (ok) {
                            if (currentJobs != null) {
                                currentJobs.remove(job);
                                render(currentJobs);
                            }
                            Toast.makeText(getContext(),
                                    I18n.t("Entrée supprimée de l’historique."),
                                    Toast.LENGTH_SHORT).show();
                            if (running) {
                                load();
                            }
                        } else {
                            if (currentJobs != null) {
                                render(currentJobs);
                            }
                            Toast.makeText(getContext(), failureMessage,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    /** DELETE sans corps ; jamais coupé par stop() (action confirmée). */
    private int httpDelete(String url) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setRequestMethod("DELETE");
            connection.setRequestProperty("User-Agent",
                    "U1Home-Android/7.13");
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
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

    private int statusColor(String status) {
        if (status == null) {
            return COLOR_MUTED;
        }
        String normalized = status.trim().toLowerCase(java.util.Locale.ROOT);
        if ("completed".equals(normalized) || "complete".equals(normalized)) {
            return COLOR_GREEN;
        }
        if ("error".equals(normalized)) {
            return COLOR_RED;
        }
        if ("cancelled".equals(normalized) || "canceled".equals(normalized)
                || normalized.startsWith("klippy")
                || "server_exit".equals(normalized)) {
            return COLOR_WARNING;
        }
        if ("in_progress".equals(normalized) || "printing".equals(normalized)
                || "paused".equals(normalized)) {
            return COLOR_EMERALD;
        }
        return COLOR_MUTED;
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

    // ------------------------------------------------------------ HTTP

    private String httpGetText(String url, int maxBytes, int readTimeoutMs)
            throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            currentGet = connection;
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
            return new String(output.toByteArray(), "UTF-8");
        } finally {
            if (currentGet == connection) {
                currentGet = null;
            }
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
