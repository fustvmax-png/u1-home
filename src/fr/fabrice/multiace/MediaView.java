package fr.fabrice.multiace;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Écran « Photos et timelapses » (v5.0, menu Plus) : bouton photo,
 * réglage du timelapse automatique, liste des sessions avec
 * vignettes, lecture / partage / assemblage / suppression.
 */
final class MediaView extends ScrollView {

    interface Listener {
        void onPhotoTap();
    }

    private static final int COLOR_BG = Color.rgb(5, 6, 7);
    private static final int COLOR_CARD = Color.rgb(23, 26, 33);
    private static final int COLOR_CARD_BORDER = Color.rgb(38, 42, 52);
    private static final int COLOR_TEXT = Color.rgb(242, 243, 245);
    private static final int COLOR_MUTED = Color.rgb(160, 166, 178);
    private static final int COLOR_BLUE = Color.rgb(47, 123, 255);
    private static final int COLOR_ORANGE = Color.rgb(255, 138, 61);
    private static final int COLOR_GREEN = Color.rgb(46, 204, 113);
    private static final int COLOR_RED = Color.rgb(220, 38, 38);

    private final LinearLayout content;
    private final LinearLayout sessionsBox;
    private final Switch timelapseSwitch;
    private final Button intervalButton;
    private Listener listener;
    private boolean assembling;

    MediaView(Context context) {
        super(context);
        setFillViewport(true);
        setBackgroundColor(COLOR_BG);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(24));
        addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText(I18n.t("Photos et timelapses"));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        TextView intro = mutedText(I18n.t("La photo enregistre l'image de la caméra ")
                + I18n.t("dans ta galerie (album U1 Home) et peut être ")
                + I18n.t("partagée. Le timelapse capture une image pendant ")
                + I18n.t("l'impression et assemble une vidéo MP4 à la fin, ")
                + I18n.t("copiée dans la galerie (Movies/U1 Home)."));
        intro.setPadding(0, dp(8), 0, dp(4));
        content.addView(intro);

        Button photoButton = primaryButton(I18n.t("Prendre une photo"));
        photoButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) {
                    listener.onPhotoTap();
                }
            }
        });
        LinearLayout.LayoutParams photoParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        photoParams.topMargin = dp(10);
        content.addView(photoButton, photoParams);

        LinearLayout settingsCard = card();
        timelapseSwitch = new Switch(context);
        timelapseSwitch.setText(I18n.t("Timelapse automatique"));
        timelapseSwitch.setTextColor(COLOR_TEXT);
        timelapseSwitch.setTextSize(15);
        timelapseSwitch.setChecked(TimelapseManager.isEnabled(context));
        timelapseSwitch.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton button, boolean checked) {
                        TimelapseManager.setEnabled(getContext(), checked);
                        if (checked) {
                            PrintMonitorService.startIfEnabled(getContext());
                        }
                        Toast.makeText(getContext(), checked
                                        ? I18n.t("Timelapse activé : capture pendant ")
                                                + I18n.t("les impressions.")
                                        : I18n.t("Timelapse désactivé."),
                                Toast.LENGTH_LONG).show();
                    }
                });
        settingsCard.addView(timelapseSwitch);
        intervalButton = secondaryButton("");
        intervalButton.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                showIntervalChoice();
            }
        });
        LinearLayout.LayoutParams intervalParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        intervalParams.topMargin = dp(8);
        settingsCard.addView(intervalButton, intervalParams);
        TextView limits = mutedText(I18n.t("Le téléphone doit rester joignable à ")
                + I18n.t("l'imprimante pendant l'impression (même Wi-Fi ou ")
                + I18n.t("Tailscale connecté). Une notification discrète de ")
                + I18n.t("surveillance reste affichée ; Android peut limiter ")
                + I18n.t("ce service à environ 6 h par jour, relancé à ")
                + I18n.t("l'ouverture de l'application. Plafond ")
                + TimelapsePolicy.MAX_FRAMES + I18n.t(" images par impression, ")
                + I18n.t("images temporaires supprimées après assemblage."));
        limits.setTextSize(12);
        limits.setPadding(0, dp(8), 0, 0);
        settingsCard.addView(limits);
        addCard(settingsCard);

        TextView listTitle = sectionTitle("Timelapses");
        listTitle.setPadding(dp(2), dp(16), dp(2), dp(4));
        content.addView(listTitle);
        sessionsBox = new LinearLayout(context);
        sessionsBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(sessionsBox);
        updateIntervalButton();
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void start() {
        timelapseSwitch.setChecked(TimelapseManager.isEnabled(getContext()));
        updateIntervalButton();
        refresh();
    }

    void refresh() {
        sessionsBox.removeAllViews();
        List<TimelapseManager.Session> sessions =
                TimelapseManager.listSessions(getContext());
        if (sessions.isEmpty()) {
            TextView empty = mutedText(I18n.t("Aucun timelapse pour le moment. ")
                    + I18n.t("Active le timelapse automatique puis lance une ")
                    + I18n.t("impression : la vidéo apparaîtra ici à la fin."));
            empty.setPadding(dp(2), dp(8), dp(2), dp(8));
            sessionsBox.addView(empty);
            return;
        }
        for (TimelapseManager.Session session : sessions) {
            sessionsBox.addView(sessionCard(session));
        }
    }

    private View sessionCard(final TimelapseManager.Session session) {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);

        ImageView thumb = new ImageView(getContext());
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Color.BLACK);
        Bitmap bitmap = thumbnail(session);
        if (bitmap != null) {
            thumb.setImageBitmap(bitmap);
        }
        row.addView(thumb, new LinearLayout.LayoutParams(dp(96), dp(64)));

        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView name = new TextView(getContext());
        name.setText(session.displayTitle());
        name.setTextColor(COLOR_TEXT);
        name.setTextSize(14);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(name);
        TextView detail = mutedText(detailText(session));
        detail.setTextSize(12);
        detail.setPadding(0, dp(4), 0, 0);
        texts.addView(detail);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row);

        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(10), 0, 0);
        if (session.isDone()) {
            buttons.addView(actionButton(I18n.t("Lire"), new OnClickListener() {
                @Override public void onClick(View v) {
                    play(session);
                }
            }));
            buttons.addView(actionButton(I18n.t("Partager"), new OnClickListener() {
                @Override public void onClick(View v) {
                    share(session);
                }
            }));
        } else if (TimelapsePolicy.canAssemble(session.frameCount)) {
            buttons.addView(actionButton(assembling
                    ? "Assemblage…" : I18n.t("Assembler la vidéo"),
                    new OnClickListener() {
                        @Override public void onClick(View v) {
                            assemble(session);
                        }
                    }));
        }
        buttons.addView(actionButton(I18n.t("Supprimer"), new OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete(session);
            }
        }));
        card.addView(buttons);
        return cardWithMargin(card);
    }

    private String detailText(TimelapseManager.Session session) {
        StringBuilder text = new StringBuilder();
        text.append(new SimpleDateFormat("d MMM yyyy, HH:mm", I18n.locale())
                .format(new Date(session.startedAtMillis)));
        if (!session.profileName.isEmpty()) {
            text.append(" · ").append(session.profileName);
        }
        text.append("\n");
        if (session.isDone()) {
            File video = TimelapseManager.videoFile(getContext(), session);
            text.append(I18n.t("Vidéo prête"));
            if (video.isFile()) {
                text.append(" · ").append(formatSize(video.length()));
            }
            text.append(I18n.t(" · aussi dans la galerie"));
        } else if (session.isRecording()) {
            text.append(I18n.t("Capture en cours · ")).append(session.frameCount)
                    .append(I18n.t(" image(s), toutes les "))
                    .append(TimelapsePolicy.intervalLabel(session.intervalSeconds));
            if (TimelapsePolicy.isFrameCapReached(session.frameCount)) {
                text.append(" · plafond atteint");
            }
        } else {
            text.append(I18n.t("Échec · ")).append(session.frameCount)
                    .append(I18n.t(" image(s) conservée(s)"));
            if (!session.error.isEmpty()) {
                text.append("\n").append(session.error);
            }
        }
        return text.toString();
    }

    private Bitmap thumbnail(TimelapseManager.Session session) {
        try {
            if (session.isDone()) {
                File video = TimelapseManager.videoFile(getContext(), session);
                if (video.isFile()) {
                    MediaMetadataRetriever retriever =
                            new MediaMetadataRetriever();
                    retriever.setDataSource(video.getAbsolutePath());
                    Bitmap frame = retriever.getFrameAtTime(0);
                    retriever.release();
                    if (frame != null) {
                        return frame;
                    }
                }
            }
            File first = TimelapseManager.firstFrameFile(getContext(), session);
            if (first != null && first.isFile()) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 4;
                return BitmapFactory.decodeFile(first.getAbsolutePath(), options);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void play(TimelapseManager.Session session) {
        try {
            Uri uri = TimelapseManager.videoUri(getContext(), session);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "video/mp4");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getContext().startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(getContext(),
                    I18n.t("Aucune application pour lire la vidéo."),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void share(TimelapseManager.Session session) {
        try {
            Uri uri = TimelapseManager.videoUri(getContext(), session);
            getContext().startActivity(CameraMedia.shareIntent(uri, "video/mp4",
                    "Timelapse " + session.displayTitle()));
        } catch (Exception e) {
            Toast.makeText(getContext(), "Partage impossible.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void assemble(final TimelapseManager.Session session) {
        if (assembling) {
            return;
        }
        assembling = true;
        refresh();
        final Context appContext = getContext().getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                final TimelapseManager.Session result =
                        TimelapseManager.assemble(appContext, session.id);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override public void run() {
                        assembling = false;
                        Toast.makeText(getContext(),
                                result != null && result.isDone()
                                        ? I18n.t("Timelapse assemblé et copié ")
                                                + I18n.t("dans la galerie.")
                                        : "Assemblage impossible, images "
                                                + I18n.t("conservées."),
                                Toast.LENGTH_LONG).show();
                        refresh();
                    }
                });
            }
        }, "timelapse-assemble").start();
    }

    private void confirmDelete(final TimelapseManager.Session session) {
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Supprimer ce timelapse ?"))
                .setMessage(session.displayTitle()
                        + I18n.t("\nLa vidéo et les images de cette session ")
                        + I18n.t("seront supprimées de l'application. La copie ")
                        + I18n.t("dans la galerie, si elle existe, est conservée."))
                .setNegativeButton(I18n.t("Non"), null)
                .setPositiveButton(I18n.t("Supprimer"),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface dialog,
                                    int which) {
                                TimelapseManager.deleteSession(
                                        getContext(), session.id);
                                refresh();
                            }
                        })
                .show();
    }

    private void showIntervalChoice() {
        final String[] labels = TimelapseManager.intervalLabels();
        int checked = TimelapseManager.intervalChoiceIndex(
                TimelapseManager.intervalSeconds(getContext()));
        new AlertDialog.Builder(getContext())
                .setTitle(I18n.t("Intervalle de capture"))
                .setSingleChoiceItems(labels, checked,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface dialog,
                                    int which) {
                                TimelapseManager.setIntervalSeconds(getContext(),
                                        TimelapsePolicy.INTERVAL_CHOICES_SECONDS[which]);
                                updateIntervalButton();
                                dialog.dismiss();
                            }
                        })
                .setNegativeButton(I18n.t("Annuler"), null)
                .show();
    }

    private void updateIntervalButton() {
        intervalButton.setText(I18n.t("Intervalle : toutes les ")
                + TimelapsePolicy.intervalLabel(
                        TimelapseManager.intervalSeconds(getContext())));
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " o";
        }
        if (bytes < 1024 * 1024) {
            return Math.round(bytes / 1024.0) + " Ko";
        }
        return String.format(I18n.locale(), "%.1f Mo", bytes / 1048576.0);
    }

    // ------------------------------------------------------------ Fabriques

    private TextView mutedText(String text) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextColor(COLOR_MUTED);
        view.setTextSize(13);
        return view;
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(getContext());
        title.setText(text);
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), COLOR_CARD_BORDER);
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        return card;
    }

    private void addCard(View card) {
        content.addView(cardWithMargin(card));
    }

    private View cardWithMargin(View card) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        card.setLayoutParams(params);
        return card;
    }

    private Button primaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_BLUE);
        bg.setCornerRadius(dp(12));
        button.setBackground(bg);
        button.setPadding(dp(16), dp(12), dp(16), dp(12));
        return button;
    }

    private Button secondaryButton(String text) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(COLOR_TEXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(31, 41, 55));
        bg.setCornerRadius(dp(12));
        button.setBackground(bg);
        button.setPadding(dp(16), dp(10), dp(16), dp(10));
        return button;
    }

    private Button actionButton(String text, OnClickListener listener) {
        Button button = secondaryButton(text);
        button.setTextSize(13);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        params.rightMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
