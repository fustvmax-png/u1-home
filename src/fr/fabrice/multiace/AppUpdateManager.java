package fr.fabrice.multiace;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Mises à jour automatiques de U1 Home (v9.8) via les
 * releases publiques GitHub fustvmax-png/u1-home, sans
 * jeton. Vérification à chaque ouverture et retour au
 * premier plan, au plus une requête par heure (silencieuse
 * si le réseau échoue ou si tout est à jour), et bouton
 * manuel Plus → Vérifier les mises à jour. Une mise à jour
 * connue mais pas encore installée est reproposée au
 * démarrage suivant, même après « Plus tard » : le dialogue
 * ne bloque ni l'application ni une impression en cours.
 *
 * Si une version plus récente existe : dialogue avec les notes,
 * téléchargement de l'APK avec progression, puis installation
 * par-dessus (même signature) via l'installateur Android.
 * L'autorisation « installer des applications inconnues » est
 * guidée en français si Android la demande. Jamais de retour
 * en arrière, rien d'installé sans le toucher de l'utilisateur.
 */
final class AppUpdateManager {

    private static final String PREF_LAST_CHECK = "app_update_last_check";
    private static final String PREF_PENDING_APK = "app_update_pending_apk";
    // Mise à jour connue, pas encore installée (v9.8) : gardée
    // pour être reproposée au démarrage suivant sans attendre
    // la prochaine requête réseau.
    private static final String PREF_KNOWN_TAG = "app_update_known_tag";
    private static final String PREF_KNOWN_NAME = "app_update_known_name";
    private static final String PREF_KNOWN_NOTES = "app_update_known_notes";
    private static final String PREF_KNOWN_HTML = "app_update_known_html";
    private static final String PREF_KNOWN_APK_URL = "app_update_known_apk_url";
    private static final String PREF_KNOWN_APK_NAME = "app_update_known_apk_name";
    private static final String PREF_KNOWN_APK_SIZE = "app_update_known_apk_size";
    private static volatile boolean busy;
    // Tag déjà proposé depuis l'ouverture actuelle : évite de
    // remontrer le dialogue à chaque retour au premier plan
    // dans le même lancement, sans le masquer pour de bon.
    private static volatile String shownTagThisLaunch = "";

    private AppUpdateManager() {
    }

    static String currentVersion(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.isEmpty()) {
                return info.versionName;
            }
        } catch (Exception ignored) {
        }
        return "10.4";
    }

    /**
     * Ouverture / retour au premier plan (v9.8) : si une mise
     * à jour connue attend, la proposer tout de suite (une fois
     * par lancement) ; sinon vérifier sur le réseau au plus
     * une fois par heure. Tout échec reste silencieux.
     */
    static void maybeCheckOnStartup(final Activity activity) {
        String current = currentVersion(activity);
        AppUpdateLogic.Release known = loadKnown(activity);
        if (known != null && !AppUpdateLogic.isNewer(known.tag, current)) {
            // Installée entre-temps (ou release retirée) : oublier.
            clearKnown(activity);
            known = null;
        }
        if (known != null && AppUpdateLogic.shouldProposeKnown(
                known.tag, current, shownTagThisLaunch)) {
            shownTagThisLaunch = known.tag;
            showUpdateDialog(activity, known, current);
            return;
        }
        long last = activity.getSharedPreferences(
                ServerConfig.PREFS, Context.MODE_PRIVATE)
                .getLong(PREF_LAST_CHECK, 0);
        if (!AppUpdateLogic.shouldCheck(last, System.currentTimeMillis())) {
            return;
        }
        check(activity, false);
    }

    private static AppUpdateLogic.Release loadKnown(Activity activity) {
        android.content.SharedPreferences prefs =
                activity.getSharedPreferences(ServerConfig.PREFS,
                        Context.MODE_PRIVATE);
        String tag = prefs.getString(PREF_KNOWN_TAG, "");
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        AppUpdateLogic.Release release = new AppUpdateLogic.Release();
        release.tag = tag;
        release.name = prefs.getString(PREF_KNOWN_NAME, "");
        release.notes = prefs.getString(PREF_KNOWN_NOTES, "");
        release.htmlUrl = prefs.getString(PREF_KNOWN_HTML, "");
        release.apkUrl = prefs.getString(PREF_KNOWN_APK_URL, "");
        release.apkName = prefs.getString(PREF_KNOWN_APK_NAME, "");
        release.apkSize = prefs.getLong(PREF_KNOWN_APK_SIZE, -1);
        return release;
    }

    private static void saveKnown(Activity activity,
            AppUpdateLogic.Release release) {
        activity.getSharedPreferences(ServerConfig.PREFS,
                Context.MODE_PRIVATE).edit()
                .putString(PREF_KNOWN_TAG, release.tag)
                .putString(PREF_KNOWN_NAME, release.name)
                .putString(PREF_KNOWN_NOTES, release.notes)
                .putString(PREF_KNOWN_HTML, release.htmlUrl)
                .putString(PREF_KNOWN_APK_URL, release.apkUrl)
                .putString(PREF_KNOWN_APK_NAME, release.apkName)
                .putLong(PREF_KNOWN_APK_SIZE, release.apkSize)
                .apply();
    }

    private static void clearKnown(Activity activity) {
        activity.getSharedPreferences(ServerConfig.PREFS,
                Context.MODE_PRIVATE).edit()
                .remove(PREF_KNOWN_TAG).remove(PREF_KNOWN_NAME)
                .remove(PREF_KNOWN_NOTES).remove(PREF_KNOWN_HTML)
                .remove(PREF_KNOWN_APK_URL).remove(PREF_KNOWN_APK_NAME)
                .remove(PREF_KNOWN_APK_SIZE)
                .apply();
    }

    /** Bouton manuel : toujours vérifier, toujours répondre. */
    static void checkManually(Activity activity) {
        check(activity, true);
    }

    private static void check(final Activity activity,
                              final boolean manual) {
        if (busy) {
            if (manual) {
                toast(activity, I18n.t("Vérification déjà en cours…"));
            }
            return;
        }
        busy = true;
        activity.getSharedPreferences(ServerConfig.PREFS,
                Context.MODE_PRIVATE).edit()
                .putLong(PREF_LAST_CHECK, System.currentTimeMillis())
                .apply();
        if (manual) {
            toast(activity, I18n.t("Vérification des mises à jour…"));
        }
        new Thread(new Runnable() {
            @Override public void run() {
                int code = -1;
                String body = "";
                try {
                    HttpURLConnection connection = (HttpURLConnection)
                            new URL(AppUpdateLogic.LATEST_RELEASE_URL)
                                    .openConnection();
                    connection.setConnectTimeout(10000);
                    connection.setReadTimeout(15000);
                    connection.setRequestProperty("Accept",
                            "application/vnd.github+json");
                    connection.setRequestProperty("User-Agent",
                            "U1Home");
                    code = connection.getResponseCode();
                    if (code == 200) {
                        body = readAll(connection.getInputStream());
                    }
                    connection.disconnect();
                } catch (Exception ignored) {
                    code = -1;
                }
                final int finalCode = code;
                final String finalBody = body;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        onCheckResult(activity, manual, finalCode,
                                finalBody);
                    }
                });
            }
        }, "app-update-check").start();
    }

    private static void onCheckResult(Activity activity, boolean manual,
                                      int code, String body) {
        if (activity.isFinishing()) {
            return;
        }
        String current = currentVersion(activity);
        // 404 : aucune release publiée pour l'instant → à jour.
        if (code == 404) {
            clearKnown(activity);
            if (manual) {
                showMessage(activity, I18n.t("Mises à jour"),
                        I18n.t("Tu es à jour : version ") + current + ".");
            }
            return;
        }
        if (code != 200) {
            if (manual) {
                showMessage(activity, I18n.t("Mises à jour"),
                        I18n.t("Impossible de vérifier pour le moment ")
                                + I18n.t("(pas de réseau ou GitHub injoignable). ")
                                + I18n.t("Réessaie plus tard."));
            }
            return;
        }
        AppUpdateLogic.Release release = AppUpdateLogic.parseRelease(body);
        if (release == null
                || !AppUpdateLogic.isNewer(release.tag, current)) {
            clearKnown(activity);
            if (manual) {
                showMessage(activity, I18n.t("Mises à jour"),
                        I18n.t("Tu es à jour : version ") + current + ".");
            }
            return;
        }
        saveKnown(activity, release);
        if (manual || AppUpdateLogic.shouldProposeKnown(
                release.tag, current, shownTagThisLaunch)) {
            shownTagThisLaunch = release.tag;
            showUpdateDialog(activity, release, current);
        }
    }

    private static void showUpdateDialog(final Activity activity,
            final AppUpdateLogic.Release release, String current) {
        StringBuilder message = new StringBuilder();
        message.append("Version ").append(release.versionLabel())
                .append(I18n.t(" disponible (tu as la ")).append(current)
                .append(").");
        if (!release.notes.isEmpty()) {
            message.append("\n\n").append(release.notes);
        }
        message.append(I18n.t("\n\nTes réglages et profils seront conservés."));
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(I18n.t("Nouvelle version de U1 Home"))
                .setMessage(message.toString())
                .setNegativeButton(I18n.t("Plus tard"), null)
                .setCancelable(true);
        if (!release.apkUrl.isEmpty()) {
            builder.setPositiveButton(I18n.t("Télécharger et installer"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(
                                DialogInterface dialog, int which) {
                            downloadAndInstall(activity, release);
                        }
                    });
        } else if (!release.htmlUrl.isEmpty()) {
            builder.setPositiveButton(I18n.t("Ouvrir GitHub"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(
                                DialogInterface dialog, int which) {
                            try {
                                activity.startActivity(new Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(release.htmlUrl)));
                            } catch (Exception ignored) {
                                toast(activity,
                                        "Impossible d'ouvrir GitHub.");
                            }
                        }
                    });
        }
        builder.show();
    }

    private static void downloadAndInstall(final Activity activity,
            final AppUpdateLogic.Release release) {
        if (busy) {
            return;
        }
        busy = true;
        final ProgressBar bar = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        final TextView label = new TextView(activity);
        label.setText(I18n.t("Téléchargement de la version ")
                + release.versionLabel() + "… 0 %");
        int pad = (int) (20 * activity.getResources()
                .getDisplayMetrics().density);
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(pad, pad, pad, pad);
        layout.addView(label);
        layout.addView(bar);
        final boolean[] cancelled = {false};
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(I18n.t("Mise à jour"))
                .setView(layout)
                .setCancelable(false)
                .setNegativeButton(I18n.t("Annuler"),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    DialogInterface d, int which) {
                                cancelled[0] = true;
                            }
                        })
                .show();
        new Thread(new Runnable() {
            @Override public void run() {
                File target = null;
                String error = null;
                try {
                    File dir = new File(activity.getFilesDir(), "updates");
                    if (!dir.exists()) {
                        dir.mkdirs();
                    }
                    target = new File(dir, release.apkName);
                    HttpURLConnection connection = (HttpURLConnection)
                            new URL(release.apkUrl).openConnection();
                    connection.setConnectTimeout(15000);
                    connection.setReadTimeout(60000);
                    connection.setRequestProperty("User-Agent",
                            "U1Home");
                    connection.setInstanceFollowRedirects(true);
                    int code = connection.getResponseCode();
                    if (code != 200) {
                        throw new java.io.IOException("HTTP " + code);
                    }
                    long total = connection.getContentLengthLong();
                    if (total <= 0) {
                        total = release.apkSize;
                    }
                    InputStream in = connection.getInputStream();
                    FileOutputStream out = new FileOutputStream(target);
                    byte[] buffer = new byte[65536];
                    long done = 0;
                    int lastPercent = -1;
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (cancelled[0]) {
                            out.close();
                            in.close();
                            connection.disconnect();
                            target.delete();
                            finishDownload(activity, dialog, null, null);
                            return;
                        }
                        out.write(buffer, 0, read);
                        done += read;
                        if (total > 0) {
                            final int percent = (int) Math.min(100,
                                    done * 100 / total);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                new Handler(Looper.getMainLooper())
                                        .post(new Runnable() {
                                    @Override public void run() {
                                        bar.setProgress(percent);
                                        label.setText(I18n.t("Téléchargement de la ")
                                                + "version "
                                                + release.versionLabel()
                                                + "… " + percent + " %");
                                    }
                                });
                            }
                        }
                    }
                    out.flush();
                    out.close();
                    in.close();
                    connection.disconnect();
                    if (target.length() < 100000) {
                        throw new java.io.IOException(I18n.t("fichier trop petit"));
                    }
                } catch (Exception e) {
                    error = I18n.t("Téléchargement impossible pour le moment. ")
                            + I18n.t("Vérifie ta connexion et réessaie.");
                    if (target != null) {
                        target.delete();
                        target = null;
                    }
                }
                finishDownload(activity, dialog, target, error);
            }
        }, "app-update-download").start();
    }

    private static void finishDownload(final Activity activity,
            final AlertDialog dialog, final File apk,
            final String error) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                busy = false;
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
                if (activity.isFinishing()) {
                    return;
                }
                if (error != null) {
                    showMessage(activity, I18n.t("Mise à jour"), error);
                } else if (apk != null) {
                    installApk(activity, apk);
                }
            }
        });
    }

    private static void installApk(final Activity activity,
                                   final File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager()
                        .canRequestPackageInstalls()) {
            activity.getSharedPreferences(ServerConfig.PREFS,
                    Context.MODE_PRIVATE).edit()
                    .putString(PREF_PENDING_APK, apk.getAbsolutePath())
                    .apply();
            new AlertDialog.Builder(activity)
                    .setTitle(I18n.t("Une autorisation à donner"))
                    .setMessage(I18n.t("Android demande ton accord pour que ")
                            + I18n.t("U1 Home installe sa mise à jour.\n\n")
                            + I18n.t("Touche « Ouvrir les réglages », active ")
                            + I18n.t("« Autoriser depuis cette source », puis ")
                            + "reviens ici : l'installation partira "
                            + "toute seule.")
                    .setPositiveButton(I18n.t("Ouvrir les réglages"),
                            new DialogInterface.OnClickListener() {
                                @Override public void onClick(
                                        DialogInterface dialog, int which) {
                                    try {
                                        Intent intent = new Intent(
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.parse("package:"
                                                        + activity
                                                                .getPackageName()));
                                        activity.startActivity(intent);
                                    } catch (Exception ignored) {
                                        toast(activity, I18n.t("Ouvre Réglages → ")
                                                + "Applications → U1 "
                                                + I18n.t("Home → Installer des ")
                                                + "applications inconnues.");
                                    }
                                }
                            })
                    .setNegativeButton(I18n.t("Plus tard"), null)
                    .show();
            return;
        }
        launchInstaller(activity, apk);
    }

    /**
     * Retour des réglages « sources inconnues » : si une mise à
     * jour téléchargée attend et que l'autorisation est là,
     * lancer l'installation une seule fois.
     */
    static void maybeInstallPending(Activity activity) {
        String path = activity.getSharedPreferences(ServerConfig.PREFS,
                Context.MODE_PRIVATE).getString(PREF_PENDING_APK, "");
        if (path == null || path.isEmpty()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager()
                        .canRequestPackageInstalls()) {
            return;
        }
        activity.getSharedPreferences(ServerConfig.PREFS,
                Context.MODE_PRIVATE).edit()
                .remove(PREF_PENDING_APK).apply();
        File apk = new File(path);
        if (apk.isFile()) {
            launchInstaller(activity, apk);
        }
    }

    private static void launchInstaller(Activity activity, File apk) {
        try {
            Uri uri = ShareFileProvider.uriFor(activity, apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri,
                    "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            showMessage(activity, I18n.t("Mise à jour"),
                    I18n.t("L'installation n'a pas pu démarrer. Réessaie via ")
                            + I18n.t("Plus → Vérifier les mises à jour."));
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > 2 * 1024 * 1024) {
                break;
            }
        }
        in.close();
        return out.toString("UTF-8");
    }

    private static void showMessage(Activity activity, String title,
                                    String message) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private static void toast(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }
}
