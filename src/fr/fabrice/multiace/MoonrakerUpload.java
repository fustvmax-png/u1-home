package fr.fabrice.multiace;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Envoi G-code Moonraker (v9.2) : POST /server/files/upload.
 *
 * Correctif 9.2 : la 9.1 envoyait le corps en « chunked » sans
 * Content-Length (setChunkedStreamingMode). Le proxy/Moonraker de
 * la U1 refuse ce format pour un gros fichier (réponse HTTP
 * d'erreur, avalée par l'ancien code : « Envoi refusé par
 * l'imprimante » sans détail). Ici : longueur fixe annoncée
 * (setFixedLengthStreamingMode), champs root/print avant le
 * fichier, progression, et erreur HTTP détaillée en français
 * avec le message du serveur, sans adresse IP dans le diagnostic.
 */
final class MoonrakerUpload {

    interface Progress {
        void onProgress(int percent, long sentBytes, long totalBytes);
    }

    static final class Result {
        boolean ok;
        int httpCode;
        String serverMessage = "";
        String errorFr = "";
        String diagnostic = "";
    }

    private MoonrakerUpload() {
    }

    /** Nom sûr pour l'en-tête multipart : espaces gardés. */
    static String safeFilename(String name) {
        if (name == null) {
            return "modele.gcode";
        }
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c == '"' || c == '\r' || c == '\n' || c < 0x20) {
                continue;
            }
            sb.append(c);
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? "modele.gcode" : cleaned;
    }

    static byte[] multipartHead(String boundary, String filename)
            throws Exception {
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"root\"\r\n\r\n"
                + "gcodes\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"print\"\r\n\r\n"
                + "false\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\""
                + safeFilename(filename) + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        return head.getBytes("UTF-8");
    }

    static byte[] multipartTail(String boundary) throws Exception {
        return ("\r\n--" + boundary + "--\r\n").getBytes("UTF-8");
    }

    static long totalLength(String boundary, String filename, long fileBytes)
            throws Exception {
        return multipartHead(boundary, filename).length + fileBytes
                + multipartTail(boundary).length;
    }

    /** Message serveur Moonraker : {"error":{"message":"..."}} ou texte. */
    static String serverMessage(String body) {
        if (body == null) {
            return "";
        }
        Matcher m = Pattern.compile(
                "\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(body);
        if (m.find()) {
            return m.group(1).replace("\\\"", "\"")
                    .replace("\\\\", "\\").trim();
        }
        String text = body.replaceAll("<[^>]+>", " ")
                .replaceAll("\\s+", " ").trim();
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    /** Explication simple en français selon le code HTTP. */
    static String errorFr(int code, String serverMessage) {
        String base;
        if (code == 401 || code == 403) {
            base = I18n.t("Envoi refusé : l’imprimante demande une ")
                    + "autorisation (HTTP " + code + ").";
        } else if (code == 404) {
            base = I18n.t("Envoi refusé : service d’envoi introuvable sur ")
                    + I18n.t("l’imprimante (HTTP 404).");
        } else if (code == 411) {
            base = I18n.t("Envoi refusé : taille du fichier non annoncée ")
                    + I18n.t("(HTTP 411). Réessaie avec cette version.");
        } else if (code == 413) {
            base = I18n.t("Envoi refusé : fichier trop gros pour ")
                    + I18n.t("l’imprimante (HTTP 413).");
        } else if (code == 507) {
            base = I18n.t("Envoi refusé : plus de place sur l’imprimante ")
                    + I18n.t("(HTTP 507). Supprime de vieux fichiers.");
        } else if (code >= 500) {
            base = I18n.t("Envoi refusé : erreur de l’imprimante (HTTP ")
                    + code + ").";
        } else if (code > 0) {
            base = I18n.t("Envoi refusé par l’imprimante (HTTP ") + code + ").";
        } else {
            base = I18n.t("Envoi impossible : pas de réponse de l’imprimante.");
        }
        if (serverMessage != null && !serverMessage.isEmpty()) {
            base += I18n.t(" Message de l’imprimante : ") + serverMessage;
        }
        return base;
    }

    /** Diagnostic copiable, sans IP ni URL. */
    static String diagnostic(String filename, long fileBytes, int code,
            String serverMessage, String exception) {
        StringBuilder sb = new StringBuilder();
        sb.append(I18n.t("Diagnostic envoi G-code U1 Home 9.2\n"));
        sb.append(I18n.t("Fichier : ")).append(safeFilename(filename))
                .append(" (").append(fileBytes).append(" octets)\n");
        sb.append("HTTP : ").append(code).append('\n');
        if (serverMessage != null && !serverMessage.isEmpty()) {
            sb.append("Message serveur : ")
                    .append(stripAddresses(serverMessage)).append('\n');
        }
        if (exception != null && !exception.isEmpty()) {
            sb.append(I18n.t("Erreur : ")).append(stripAddresses(exception))
                    .append('\n');
        }
        return sb.toString();
    }

    static String stripAddresses(String text) {
        if (text == null) {
            return "";
        }
        return text
                .replaceAll("https?://\\S+", "[adresse]")
                .replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b",
                        "[adresse]");
    }

    static Result upload(String origin, File file, Progress progress)
            throws Exception {
        Result result = new Result();
        String boundary = "----U1Home"
                + Long.toHexString(System.nanoTime());
        byte[] head = multipartHead(boundary, file.getName());
        byte[] tail = multipartTail(boundary);
        long total = head.length + file.length() + tail.length;
        // Direct, jamais via un proxy : l'imprimante est en local
        // ou sur Tailscale.
        HttpURLConnection connection = (HttpURLConnection) new URL(
                origin + "/server/files/upload")
                .openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(10000);
        // Réponse seulement après réception + analyse du fichier :
        // large marge pour un G-code de plusieurs dizaines de Mo.
        connection.setReadTimeout(300000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setUseCaches(false);
        // Longueur fixe : pas de chunked (cause probable du refus 9.1).
        connection.setFixedLengthStreamingMode(total);
        connection.setRequestProperty("Content-Type",
                "multipart/form-data; boundary=" + boundary);
        OutputStream out = connection.getOutputStream();
        try {
            writeMultipartBody(out, head, tail, file, total, progress);
            out.close();
        } catch (java.io.IOException e) {
            throw new java.io.IOException(e.getMessage()
                    + " [total=" + total + " octets]", e);
        }
        int code = connection.getResponseCode();
        result.httpCode = code;
        String body = readBody(connection, code);
        connection.disconnect();
        result.serverMessage = serverMessage(body);
        result.ok = code >= 200 && code < 300;
        if (!result.ok) {
            result.errorFr = errorFr(code, result.serverMessage);
            result.diagnostic = diagnostic(file.getName(), file.length(),
                    code, result.serverMessage, "");
        }
        if (progress != null && result.ok) {
            progress.onProgress(100, total, total);
        }
        return result;
    }

    /**
     * Écrit le corps multipart en streaming (jamais tout en mémoire),
     * avec progression. Séparé pour être testable hors ligne.
     */
    static long writeMultipartBody(OutputStream out, byte[] head,
            byte[] tail, File file, long total, Progress progress)
            throws Exception {
        long sent = 0;
        int lastPercent = -1;
        out.write(head);
        sent += head.length;
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                sent += read;
                if (progress != null && total > 0) {
                    int percent = (int) (sent * 100 / total);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        progress.onProgress(percent, sent, total);
                    }
                }
            }
        } finally {
            in.close();
        }
        if (sent != head.length + file.length()) {
            throw new java.io.IOException(
                    I18n.t("Fichier modifié pendant l’envoi (") + sent + "/"
                            + total + " octets).");
        }
        out.write(tail);
        sent += tail.length;
        out.flush();
        return sent;
    }

    private static String readBody(HttpURLConnection connection, int code) {
        try {
            InputStream in = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            if (in == null) {
                return "";
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1
                    && out.size() < 64 * 1024) {
                out.write(buffer, 0, read);
            }
            in.close();
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
