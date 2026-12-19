package fr.fabrice.multiace;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests hors ligne envoi Moonraker (v9.2) : corps multipart
 * capturé (gros fichier, nom avec espaces), longueur fixe exacte
 * sans chunked, erreur HTTP détaillée sans IP. Le bac à sable de
 * construction bloque le TCP Java : pas de faux serveur socket,
 * le corps testé est exactement celui écrit sur la connexion.
 */
public final class MoonrakerUploadTest {

    private static int checks;
    private static int failures;

    public static void main(String[] args) throws Exception {
        testMultipartShape();
        testUploadLargeWithSpaces();
        testErrorDetailed();
        testDiagnosticNoIp();
        System.out.println("MoonrakerUploadTest: " + checks
                + " verifications, " + failures + " echec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void testMultipartShape() throws Exception {
        byte[] head = MoonrakerUpload.multipartHead("BOUND",
                "Loup 15 cm.gcode");
        String text = new String(head, StandardCharsets.UTF_8);
        check(text.contains("name=\"root\""), "champ root");
        check(text.contains("gcodes"), "root=gcodes");
        check(text.contains("name=\"print\""), "champ print");
        check(text.contains("filename=\"Loup 15 cm.gcode\""),
                "nom avec espaces garde");
        check(text.indexOf("root") < text.indexOf("name=\"file\""),
                "root avant fichier");
        check(MoonrakerUpload.totalLength("BOUND", "Loup 15 cm.gcode",
                1000) == head.length + 1000
                + MoonrakerUpload.multipartTail("BOUND").length,
                "longueur totale exacte");
        check("a b.gcode".equals(
                MoonrakerUpload.safeFilename("/tmp/a b.gcode")),
                "chemin retire, espaces gardes");
        check(!MoonrakerUpload.safeFilename("x\"\r\n.gcode")
                .contains("\""), "guillemets retires");
    }

    private static File tempGcode(String name, int bytes)
            throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"),
                "moonraker-upload-test");
        dir.mkdirs();
        File file = new File(dir, name);
        OutputStream out = new FileOutputStream(file);
        byte[] chunk = "G1 X10 Y10 E1\n".getBytes(StandardCharsets.UTF_8);
        int written = 0;
        while (written < bytes) {
            out.write(chunk);
            written += chunk.length;
        }
        out.close();
        return file;
    }

    /**
     * Corps multipart complet capturé en mémoire (le bac à sable de
     * construction bloque le TCP Java, donc pas de faux serveur
     * socket ici) : gros fichier, nom avec espaces, longueur exacte
     * annoncée, progression.
     */
    private static void testUploadLargeWithSpaces() throws Exception {
        File file = tempGcode("Loup 15 cm.gcode", 5 * 1024 * 1024);
        String boundary = "----SnapmakerHomeTest";
        byte[] head = MoonrakerUpload.multipartHead(boundary,
                file.getName());
        byte[] tail = MoonrakerUpload.multipartTail(boundary);
        long total = MoonrakerUpload.totalLength(boundary,
                file.getName(), file.length());
        final ByteArrayOutputStream captured =
                new ByteArrayOutputStream();
        final AtomicInteger lastPercent = new AtomicInteger(-1);
        long sent = MoonrakerUpload.writeMultipartBody(captured, head,
                tail, file, total, new MoonrakerUpload.Progress() {
                    @Override public void onProgress(int percent,
                            long sentBytes, long totalBytes) {
                        lastPercent.set(percent);
                    }
                });
        check(sent == total, "octets envoyes = longueur annoncee");
        check(captured.size() == total,
                "corps complet: " + captured.size());
        String bodyHead = new String(captured.toByteArray(), 0, 1024,
                StandardCharsets.UTF_8);
        check(bodyHead.contains("filename=\"Loup 15 cm.gcode\""),
                "multipart: nom avec espaces");
        check(bodyHead.contains("name=\"root\"")
                && bodyHead.indexOf("root")
                        < bodyHead.indexOf("name=\"file\""),
                "root avant fichier");
        String bodyTail = new String(captured.toByteArray(),
                captured.size() - 64, 64, StandardCharsets.UTF_8);
        check(bodyTail.contains("--" + boundary + "--"),
                "frontiere finale presente");
        check(lastPercent.get() >= 99,
                "progression quasi 100 %: " + lastPercent.get());
        file.delete();
    }

    private static void testErrorDetailed() {
        String message = MoonrakerUpload.serverMessage(
                "{\"error\":{\"code\":413,\"message\":"
                        + "\"File too large\"}}");
        check("File too large".equals(message), "message serveur parse");
        String error = MoonrakerUpload.errorFr(413, message);
        check(error.contains("413") && error.contains("trop gros"),
                "erreur francaise detaillee: " + error);
        check(error.contains("File too large"),
                "message serveur repris");
        String diag = MoonrakerUpload.diagnostic("Loup 15 cm.gcode",
                48400000, 413, message, "");
        check(diag.contains("413"), "diagnostic code");
    }

    private static void testDiagnosticNoIp() {
        String diag = MoonrakerUpload.diagnostic("Loup 15 cm.gcode",
                48400000, 0, "",
                "failed to connect to /100.64.0.99 (port 80)");
        check(!diag.contains("100.64"), "diagnostic sans IP");
        check(diag.contains("[adresse]"), "adresse masquee");
        check(MoonrakerUpload.errorFr(411, "").contains("411"),
                "message 411");
        check("File too large".equals(MoonrakerUpload.serverMessage(
                "{\"error\":{\"message\":\"File too large\"}}")),
                "parse message Moonraker");
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("ECHEC: " + label);
        }
    }
}
