package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Écran miroir natif de l'imprimante (fonction « Remote Screen » du
 * firmware paxx12) : image 480×320 récupérée en continu depuis
 * /screen/snapshot (ETag/If-None-Match honorés, 304 = inchangé) et
 * tactile renvoyé par POST /screen/touch en coordonnées 480×320.
 *
 * Le polling ne tourne que quand start() a été appelé (onglet visible
 * et application au premier plan) ; stop() l'arrête proprement.
 */
final class RemoteScreenView extends FrameLayout {

    interface Listener {
        void onOpenFirmwareConfig();
    }

    private static final int COLOR_BG = Color.rgb(5, 6, 7);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(184, 189, 199);
    private static final int COLOR_ACCENT = Color.rgb(16, 185, 129); // vert emeraude

    /**
     * Cadence cible par défaut (onglet Écran) : ~5-6 images/s. Dans le
     * tableau de bord, MainActivity la ralentit (~1,4 img/s) pour ne
     * pas affamer caméra et données sur un lien lent (5G/Tailscale).
     */
    private volatile long framePeriodMs = 180;
    private static final long ERROR_PERIOD_MS = 2500;
    private static final long MOVE_THROTTLE_MS = 50;

    private final ImageView imageView;
    private final LinearLayout errorPanel;
    private final TextView errorTitle;
    private final TextView errorMessage;
    private final Button firmwareButton;
    private Listener listener;
    private String serverUrl;

    private volatile boolean running;
    private volatile int generation;
    private Thread pollThread;
    private volatile HttpURLConnection activeConnection;
    private String etag;
    private Bitmap currentBitmap;
    private int errorState; // 0 aucun, 1 non activé, 2 injoignable, 3 HTTP autre

    private ExecutorService touchExecutor;
    private boolean touching;
    private int lastTouchX;
    private int lastTouchY;
    private long lastMoveSentAt;

    RemoteScreenView(Context context, boolean showHint) {
        super(context);
        setBackgroundColor(COLOR_BG);

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        addView(column, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setBackgroundColor(Color.BLACK);
        imageView.setContentDescription(I18n.t("Écran de l'imprimante"));
        column.addView(imageView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        imageView.setOnTouchListener(new OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return handleTouch(event);
            }
        });

        if (showHint) {
            TextView hint = new TextView(context);
            hint.setText(I18n.t("Touchez l'écran pour contrôler l'imprimante"));
            hint.setTextColor(COLOR_MUTED);
            hint.setTextSize(12);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(dp(8), dp(6), dp(8), dp(6));
            column.addView(hint, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        errorPanel = new LinearLayout(context);
        errorPanel.setOrientation(LinearLayout.VERTICAL);
        errorPanel.setGravity(Gravity.CENTER);
        errorPanel.setBackgroundColor(COLOR_BG);
        errorPanel.setPadding(dp(28), dp(24), dp(28), dp(24));
        errorPanel.setVisibility(GONE);

        errorTitle = new TextView(context);
        errorTitle.setTextColor(COLOR_TEXT);
        errorTitle.setTextSize(18);
        errorTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        errorTitle.setGravity(Gravity.CENTER);
        errorPanel.addView(errorTitle);

        errorMessage = new TextView(context);
        errorMessage.setTextColor(COLOR_MUTED);
        errorMessage.setTextSize(14);
        errorMessage.setGravity(Gravity.CENTER);
        errorMessage.setPadding(0, dp(14), 0, dp(20));
        errorPanel.addView(errorMessage);

        firmwareButton = new Button(context);
        firmwareButton.setText(I18n.t("Ouvrir firmware-config"));
        firmwareButton.setAllCaps(false);
        firmwareButton.setTextColor(Color.rgb(4, 32, 22));
        firmwareButton.setBackgroundColor(COLOR_ACCENT);
        firmwareButton.setPadding(dp(22), dp(10), dp(22), dp(10));
        firmwareButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onOpenFirmwareConfig();
                }
            }
        });
        errorPanel.addView(firmwareButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        Button retryButton = new Button(context);
        retryButton.setText(I18n.t("Réessayer"));
        retryButton.setAllCaps(false);
        retryButton.setTextColor(COLOR_TEXT);
        retryButton.setBackgroundColor(Color.TRANSPARENT);
        retryButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { retry(); }
        });
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(8);
        errorPanel.addView(retryButton, retryParams);

        addView(errorPanel, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Période cible entre images (coordination des flux, voir ci-dessus). */
    void setFramePeriodMs(long periodMs) {
        framePeriodMs = Math.max(120L, periodMs);
    }

    void setServerUrl(String serverUrl) {
        if (serverUrl == null ? this.serverUrl != null
                : !serverUrl.equals(this.serverUrl)) {
            etag = null;
            errorState = 0;
        }
        this.serverUrl = serverUrl;
    }

    // ------------------------------------------------------------- Polling

    synchronized void start() {
        if (running || serverUrl == null) {
            return;
        }
        running = true;
        final int gen = ++generation;
        pollThread = new Thread(new Runnable() {
            @Override public void run() { pollLoop(gen); }
        }, "multiace-screen-mirror");
        pollThread.start();
    }

    synchronized void stop() {
        running = false;
        generation++;
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
        if (pollThread != null) {
            pollThread.interrupt();
            pollThread = null;
        }
    }

    /** Relance immédiate (bouton Réessayer / Recharger). */
    void retry() {
        etag = null;
        errorState = 0;
        stop();
        start();
    }

    private void pollLoop(int gen) {
        while (running && gen == generation) {
            long startedAt = System.currentTimeMillis();
            long period = fetchOnce(gen) ? framePeriodMs : ERROR_PERIOD_MS;
            long elapsed = System.currentTimeMillis() - startedAt;
            long sleep = period - elapsed;
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException e) {
                    if (!running || gen != generation) {
                        return;
                    }
                }
            }
        }
    }

    /** Une récupération d'image. Retourne true si l'écran répond. */
    private boolean fetchOnce(final int gen) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    ServerConfig.screenSnapshotUrl(serverUrl)).openConnection();
            activeConnection = connection;
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            if (etag != null) {
                connection.setRequestProperty("If-None-Match", etag);
            }
            int code = connection.getResponseCode();
            if (code == 304) {
                // Image inchangée : rien à redessiner.
                showError(0, null);
                return true;
            }
            if (code == 200) {
                String newEtag = connection.getHeaderField("ETag");
                byte[] bytes = readAll(connection.getInputStream());
                final Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bitmap == null) {
                    showError(3, I18n.t("Image de l'écran illisible."));
                    return false;
                }
                etag = newEtag;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != generation) {
                            bitmap.recycle();
                            return;
                        }
                        Bitmap previous = currentBitmap;
                        currentBitmap = bitmap;
                        imageView.setImageBitmap(bitmap);
                        if (previous != null && previous != bitmap) {
                            previous.recycle();
                        }
                    }
                });
                showError(0, null);
                return true;
            }
            if (code == 404 || code == 403) {
                showError(1, null);
                return false;
            }
            showError(3, I18n.t("Le serveur a répondu avec le code ") + code + ".");
            return false;
        } catch (Exception e) {
            if (!running || gen != generation) {
                return false;
            }
            // Distinguer imprimante injoignable et fonction non activée :
            // si l'imprimante répond sur sa page d'accueil, c'est
            // l'écran miroir qui n'est pas activé.
            if (errorState == 0) {
                showError(printerResponds() ? 1 : 2, null);
            }
            return false;
        } finally {
            if (activeConnection == connection) {
                activeConnection = null;
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private boolean printerResponds() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(
                    ServerConfig.printerHomeUrl(serverUrl)).openConnection();
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(2500);
            connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
            int code = connection.getResponseCode();
            return code >= 200 && code < 500;
        } catch (Exception e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void showError(final int state, final String detail) {
        if (state == errorState && state != 3) {
            return;
        }
        errorState = state;
        post(new Runnable() {
            @Override public void run() {
                if (state == 0) {
                    errorPanel.setVisibility(GONE);
                    return;
                }
                if (state == 1) {
                    errorTitle.setText(I18n.t("Écran miroir non activé"));
                    errorMessage.setText(I18n.t("L'imprimante répond, mais la fonction ")
                            + I18n.t("« Remote Screen » n'est pas activée.\n\n")
                            + I18n.t("Ouvre firmware-config, section Web, active ")
                            + I18n.t("« Remote Screen », puis redémarre l'imprimante. ")
                            + I18n.t("L'écran apparaîtra ici ensuite."));
                    firmwareButton.setVisibility(VISIBLE);
                } else if (state == 2) {
                    errorTitle.setText(I18n.t("Imprimante injoignable"));
                    errorMessage.setText(I18n.t("Impossible de joindre l'imprimante à ")
                            + I18n.t("l'adresse configurée. Vérifie qu'elle est allumée ")
                            + I18n.t("et que le téléphone est sur le même Wi-Fi ")
                            + I18n.t("(ou Tailscale connecté)."));
                    firmwareButton.setVisibility(GONE);
                } else {
                    errorTitle.setText(I18n.t("Écran miroir indisponible"));
                    errorMessage.setText(detail == null
                            ? I18n.t("Réponse inattendue de l'imprimante.") : detail);
                    firmwareButton.setVisibility(VISIBLE);
                }
                errorPanel.setVisibility(VISIBLE);
            }
        });
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        input.close();
        return output.toByteArray();
    }

    // -------------------------------------------------------------- Tactile

    private boolean handleTouch(MotionEvent event) {
        if (serverUrl == null || errorPanel.getVisibility() == VISIBLE) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            int[] point = ScreenMirrorMapper.map(
                    imageView.getWidth(), imageView.getHeight(),
                    event.getX(), event.getY());
            if (point == null) {
                touching = false;
                return true; // marge letterbox : ignorer
            }
            touching = true;
            lastTouchX = point[0];
            lastTouchY = point[1];
            lastMoveSentAt = System.currentTimeMillis();
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            sendTouch("down", point[0], point[1]);
            return true;
        }
        if (!touching) {
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int[] point = ScreenMirrorMapper.map(
                    imageView.getWidth(), imageView.getHeight(),
                    event.getX(), event.getY());
            if (point != null) {
                lastTouchX = point[0];
                lastTouchY = point[1];
                long now = System.currentTimeMillis();
                if (now - lastMoveSentAt >= MOVE_THROTTLE_MS) {
                    lastMoveSentAt = now;
                    sendTouch("move", point[0], point[1]);
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            int[] point = ScreenMirrorMapper.map(
                    imageView.getWidth(), imageView.getHeight(),
                    event.getX(), event.getY());
            if (point != null) {
                lastTouchX = point[0];
                lastTouchY = point[1];
            }
            // Toujours relâcher, même si le doigt finit hors image.
            sendTouch("up", lastTouchX, lastTouchY);
            touching = false;
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        return true;
    }

    private void sendTouch(final String action, final int x, final int y) {
        final String url = ServerConfig.screenTouchUrl(serverUrl, action, x, y);
        if (touchExecutor == null || touchExecutor.isShutdown()) {
            touchExecutor = Executors.newSingleThreadExecutor();
        }
        touchExecutor.execute(new Runnable() {
            @Override public void run() {
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) new URL(url).openConnection();
                    connection.setConnectTimeout(2500);
                    connection.setReadTimeout(2500);
                    connection.setRequestMethod("POST");
                    connection.setDoOutput(true);
                    connection.setRequestProperty("User-Agent", "U1Home-Android/4.2");
                    OutputStream output = connection.getOutputStream();
                    output.write(new byte[0]);
                    output.close();
                    InputStream input = connection.getResponseCode() >= 400
                            ? connection.getErrorStream()
                            : connection.getInputStream();
                    if (input != null) {
                        readAll(input);
                    }
                } catch (Exception ignored) {
                    // Un toucher perdu ne doit pas bloquer l'interface ;
                    // le prochain down/move/up resynchronise.
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        });
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        if (touchExecutor != null) {
            touchExecutor.shutdown();
            touchExecutor = null;
        }
        super.onDetachedFromWindow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
