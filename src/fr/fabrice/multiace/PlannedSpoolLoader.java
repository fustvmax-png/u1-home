package fr.fabrice.multiace;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Chargement automatique des bobines planifiées au lancement
 * d'une impression (v10.2, demande Fabrice).
 *
 * Avant POST /printer/print/start, hors impression/pause, chaque
 * bobine choisie est chargée sur sa tête, une par une : si la
 * tête est occupée par une autre bobine, on la décharge d'abord
 * (ACE_UNLOAD_HEAD), on attend la confirmation dans l'état
 * MultiACE, puis on charge la bonne bobine (ACE_LOAD_HEAD) et on
 * attend aussi sa confirmation. Tout échec (état inconnu,
 * impression en cours, bobine absente, confirmation absente)
 * annule le lancement avec un message clair : on ne lance jamais
 * avec de mauvaises bobines.
 */
final class PlannedSpoolLoader {

    interface Progress {
        void onProgress(String message);
    }

    static final class Result {
        boolean ok;
        String error = "";
        int loadedCount;
        int unloadedCount;
    }

    /** Attente max de confirmation d'un chargement/déchargement. */
    static final long CONFIRM_TIMEOUT_MS = 240000L;
    static final long POLL_MS = 2000L;

    private PlannedSpoolLoader() {
    }

    /**
     * Plan de chargement dédupliqué, logique pure testable :
     * même bobine/même tête en double = une seule fois ; même
     * tête avec deux bobines différentes, ou même bobine pour
     * deux têtes = conflit (retourne null, voir conflictText).
     */
    static List<ColorAssignmentLogic.PlannedSpool> loadPlan(
            ColorAssignmentLogic.PlannedSpool[] planned) {
        List<ColorAssignmentLogic.PlannedSpool> plan =
                new ArrayList<>();
        if (planned == null) {
            return plan;
        }
        for (ColorAssignmentLogic.PlannedSpool spool : planned) {
            if (spool == null) {
                continue;
            }
            boolean duplicate = false;
            for (ColorAssignmentLogic.PlannedSpool kept : plan) {
                if (kept.aceIndex == spool.aceIndex
                        && kept.slotIndex == spool.slotIndex
                        && kept.targetHead == spool.targetHead) {
                    duplicate = true;
                    break;
                }
                if (kept.targetHead == spool.targetHead
                        || (kept.aceIndex == spool.aceIndex
                                && kept.slotIndex == spool.slotIndex)) {
                    return null;
                }
            }
            if (!duplicate) {
                plan.add(spool);
            }
        }
        return plan;
    }

    static boolean hasPlanned(
            ColorAssignmentLogic.PlannedSpool[] planned) {
        if (planned == null) {
            return false;
        }
        for (ColorAssignmentLogic.PlannedSpool spool : planned) {
            if (spool != null) {
                return true;
            }
        }
        return false;
    }

    /** Confirmation état ACE : cette bobine alimente cette tête. */
    static boolean isConfirmed(AceStateParser.State state,
                               ColorAssignmentLogic.PlannedSpool spool) {
        return state != null && state.hasData() && spool != null
                && state.headFedBy(spool.aceIndex, spool.slotIndex)
                        == spool.targetHead;
    }

    /** Une autre bobine ACE alimente-t-elle cette tête ? */
    static boolean headOccupiedByOther(
            AceStateParser.State state,
            ColorAssignmentLogic.PlannedSpool spool) {
        if (state == null || spool == null) {
            return false;
        }
        AceStateParser.Toolhead head = state.toolheadAt(spool.targetHead);
        return head != null && head.sourceAce >= 0
                && head.sourceSlot >= 0
                && !(head.sourceAce == spool.aceIndex
                        && head.sourceSlot == spool.slotIndex);
    }

    /** Confirmation déchargement : plus de source ACE sur la tête. */
    static boolean isUnloaded(AceStateParser.State state, int headIndex) {
        if (state == null || !state.hasData()) {
            return false;
        }
        AceStateParser.Toolhead head = state.toolheadAt(headIndex);
        if (head == null) {
            return true;
        }
        return head.sourceAce < 0 || head.sourceSlot < 0;
    }

    /**
     * Charge toutes les bobines planifiées, séquentiellement.
     * À appeler depuis un thread d'arrière-plan, avant le
     * lancement. Ne lance rien lui-même.
     */
    static Result loadAll(String serverUrl,
                          ColorAssignmentLogic.PlannedSpool[] planned,
                          Progress progress) {
        Result result = new Result();
        List<ColorAssignmentLogic.PlannedSpool> plan = loadPlan(planned);
        if (plan == null) {
            result.error = I18n.t("Bobines choisies en conflit ")
                    + I18n.t("(même tête ou même bobine deux fois) : ")
                    + I18n.t("impression non lancée. Rechoisis les ")
                    + I18n.t("couleurs avant de lancer.");
            return result;
        }
        if (plan.isEmpty()) {
            result.ok = true;
            return result;
        }
        String origin = ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            result.error = I18n.t("Aucune imprimante configurée : ")
                    + I18n.t("impression non lancée.");
            return result;
        }
        try {
            for (ColorAssignmentLogic.PlannedSpool spool : plan) {
                String error = loadOne(origin, spool, progress, result);
                if (error != null) {
                    result.error = error;
                    return result;
                }
            }
            result.ok = true;
            return result;
        } catch (Exception e) {
            result.error = I18n.t("Chargement automatique des bobines ")
                    + I18n.t("impossible : impression non lancée. ")
                    + MoonrakerUpload.stripAddresses(
                            String.valueOf(e.getMessage()));
            return result;
        }
    }

    /** Première bobine par tête seulement (mode virtuel). */
    static List<ColorAssignmentLogic.PlannedSpool> initialPlan(
            ColorAssignmentLogic.PlannedSpool[] planned) {
        List<ColorAssignmentLogic.PlannedSpool> plan =
                new ArrayList<>();
        boolean[] headSeen = new boolean[4];
        if (planned != null) {
            for (ColorAssignmentLogic.PlannedSpool spool : planned) {
                if (spool != null && spool.targetHead >= 0
                        && spool.targetHead < 4
                        && !headSeen[spool.targetHead]) {
                    headSeen[spool.targetHead] = true;
                    plan.add(spool);
                }
            }
        }
        return plan;
    }

    private static Result loadInitial(String serverUrl,
            ColorAssignmentLogic.PlannedSpool[] planned,
            Progress progress) {
        Result result = new Result();
        String origin = ServerConfig.originOf(serverUrl);
        try {
            for (ColorAssignmentLogic.PlannedSpool spool
                    : initialPlan(planned)) {
                String error = loadOne(origin, spool, progress, result);
                if (error != null) {
                    result.error = error;
                    return result;
                }
            }
            result.ok = true;
            return result;
        } catch (Exception e) {
            result.error = I18n.t("Chargement automatique des bobines ")
                    + I18n.t("impossible : impression non lancée. ")
                    + MoonrakerUpload.stripAddresses(
                            String.valueOf(e.getMessage()));
            return result;
        }
    }

    /**
     * Préparation complète avant lancement, selon le matériel :
     * ACE détecté = décharge/charge automatique des bobines
     * planifiées ; sans ACE = aucun chargement automatique, les
     * bobines déclarées doivent déjà être chargées à la main sur
     * les têtes utilisées, sinon lancement bloqué.
     */
    static Result prepareBeforeStart(
            String serverUrl,
            ColorAssignmentLogic.PlannedSpool[] planned,
            int[] wantedHeads, boolean[] usedSlots,
            String[] declaredColors, String[] declaredMaterials,
            Progress progress) {
        Result result = new Result();
        String origin = ServerConfig.originOf(serverUrl);
        if (origin.isEmpty()) {
            result.error = I18n.t("Aucune imprimante configurée : ")
                    + I18n.t("impression non lancée.");
            return result;
        }
        String guard = printGuard(origin);
        if (guard != null) {
            result.error = guard;
            return result;
        }
        AceStateParser.State aceState = fetchAceState(origin);
        if (ColorAssignmentLogic.hasAce(aceState)) {
            // G-code multi-couleurs virtuel : seule la première
            // bobine de chaque tête est chargée avant départ,
            // les échanges suivants sont dans le G-code
            // (ACE_UNLOAD_HEAD / ACE_LOAD_HEAD).
            if (wantedHeads != null && wantedHeads.length > 4) {
                return loadInitial(origin, planned, progress);
            }
            return loadAll(origin, planned, progress);
        }
        // Sans ACE : pas de chargement automatique possible.
        if (hasPlanned(planned)) {
            StringBuilder heads = new StringBuilder();
            for (ColorAssignmentLogic.PlannedSpool spool
                    : loadPlan(planned) == null
                            ? new ArrayList<ColorAssignmentLogic.PlannedSpool>()
                            : loadPlan(planned)) {
                if (heads.length() > 0) {
                    heads.append(", ");
                }
                heads.append('T').append(spool.targetHead + 1);
            }
            result.error = I18n.t("ACE non détecté : chargement ")
                    + I18n.t("automatique impossible. Charge les ")
                    + I18n.t("bobines à la main sur ")
                    + (heads.length() == 0 ? I18n.t("les têtes")
                            : heads.toString())
                    + I18n.t(" avant de lancer : impression ")
                    + I18n.t("non lancée.");
            return result;
        }
        if (wantedHeads == null || wantedHeads.length == 0) {
            // Têtes utilisées inconnues (fichier non préparé par
            // l'application) : rien à vérifier ici.
            result.ok = true;
            return result;
        }
        PrinterStatus printer = fetchPrinterStatus(origin, aceState);
        if (printer == null) {
            result.error = I18n.t("État des têtes illisible sans ")
                    + I18n.t("ACE : impression non lancée par ")
                    + I18n.t("prudence. Vérifie les bobines ")
                    + I18n.t("déclarées/chargées à la main.");
            return result;
        }
        ColorAssignmentLogic.HeadSpool[] heads =
                ColorAssignmentLogic.resolveHeadsAll(
                        aceState, printer, declaredColors,
                        declaredMaterials);
        java.util.List<Integer> missing =
                ColorAssignmentLogic.manualMissingHeads(
                        heads, wantedHeads, usedSlots);
        if (!missing.isEmpty()) {
            result.error =
                    ColorAssignmentLogic.manualMissingText(missing);
            return result;
        }
        result.ok = true;
        return result;
    }

    private static PrinterStatus fetchPrinterStatus(
            String origin, AceStateParser.State aceState) {
        try {
            String json = httpGet(origin
                    + "/printer/objects/query?print_stats=state"
                    + "&print_task_config"
                    + "&extruder&extruder1&extruder2&extruder3");
            PrinterStatus status =
                    PrinterStatus.fromMoonrakerJson(json);
            return status;
        } catch (Exception e) {
            return null;
        }
    }

    /** Une bobine : décharger l'occupante si besoin, puis charger. */
    private static String loadOne(
            String origin, ColorAssignmentLogic.PlannedSpool spool,
            Progress progress, Result result) throws Exception {
        String guard = printGuard(origin);
        if (guard != null) {
            return guard;
        }
        AceStateParser.State state = fetchAceState(origin);
        if (state == null || !state.hasData()) {
            return I18n.t("État MultiACE illisible : chargement ")
                    + I18n.t("automatique impossible, impression ")
                    + I18n.t("non lancée.");
        }
        if (isConfirmed(state, spool)) {
            return null;
        }
        int fedHead = state.headFedBy(spool.aceIndex, spool.slotIndex);
        if (fedHead >= 0 && fedHead != spool.targetHead) {
            return I18n.t("La bobine choisie (")
                    + spool.label(state)
                    + I18n.t(") est déjà chargée sur T")
                    + (fedHead + 1)
                    + I18n.t(", pas sur T") + (spool.targetHead + 1)
                    + I18n.t(" : impression non lancée.");
        }
        String slotError = slotUnavailable(state, spool);
        if (slotError != null) {
            return slotError;
        }
        if (!AceStateParser.candidateHeads(
                state, spool.aceIndex, spool.slotIndex)
                .contains(spool.targetHead)) {
            return I18n.t("Cette bobine (") + spool.label(state)
                    + I18n.t(") ne peut pas alimenter T")
                    + (spool.targetHead + 1)
                    + I18n.t(" avec le câblage ACE actuel : ")
                    + I18n.t("impression non lancée.");
        }
        // Tête occupée par une autre bobine : décharger d'abord,
        // attendre la confirmation, seulement ensuite charger.
        if (headOccupiedByOther(state, spool)) {
            if (progress != null) {
                progress.onProgress(I18n.t("Déchargement de T")
                        + (spool.targetHead + 1)
                        + I18n.t(" avant chargement automatique…"));
            }
            guard = printGuard(origin);
            if (guard != null) {
                return guard;
            }
            postScript(origin, AceStateParser.unloadCommand(
                    spool.targetHead));
            result.unloadedCount++;
            if (!waitFor(origin, spool, false)) {
                return I18n.t("Déchargement de T")
                        + (spool.targetHead + 1)
                        + I18n.t(" non confirmé : impression ")
                        + I18n.t("non lancée. Vérifie l'état ")
                        + I18n.t("MultiACE avant de réessayer.");
            }
            state = fetchAceState(origin);
            if (state != null && isConfirmed(state, spool)) {
                return null;
            }
            if (state != null && state.hasData()) {
                slotError = slotUnavailable(state, spool);
                if (slotError != null) {
                    return slotError;
                }
            }
        }
        if (progress != null) {
            progress.onProgress(I18n.t("Chargement automatique : ")
                    + spool.label(state)
                    + I18n.t(" sur T") + (spool.targetHead + 1) + "…");
        }
        guard = printGuard(origin);
        if (guard != null) {
            return guard;
        }
        postScript(origin, AceStateParser.loadCommand(
                spool.targetHead, spool.aceIndex, spool.slotIndex));
        if (!waitFor(origin, spool, true)) {
            return I18n.t("Chargement de la bobine choisie (")
                    + spool.label(state)
                    + I18n.t(") sur T") + (spool.targetHead + 1)
                    + I18n.t(" non confirmé : impression non ")
                    + I18n.t("lancée. Vérifie l'état MultiACE ")
                    + I18n.t("avant de réessayer.");
        }
        result.loadedCount++;
        return null;
    }

    private static String slotUnavailable(
            AceStateParser.State state,
            ColorAssignmentLogic.PlannedSpool spool) {
        for (ColorAssignmentLogic.AvailableSpool choice
                : ColorAssignmentLogic.availableSpools(
                        state, spool.targetHead)) {
            if (choice.slot.aceIndex == spool.aceIndex
                    && choice.slot.slotIndex == spool.slotIndex) {
                if (!choice.slot.isOccupied()) {
                    return I18n.t("La bobine choisie (")
                            + spool.label(state)
                            + I18n.t(") n'est plus dans l'ACE : ")
                            + I18n.t("impression non lancée.");
                }
                if (choice.aceConnectedKnown && !choice.aceConnected) {
                    return I18n.t("L'ACE de la bobine choisie (")
                            + spool.label(state)
                            + I18n.t(") n'est pas connecté : ")
                            + I18n.t("impression non lancée.");
                }
                return null;
            }
        }
        return I18n.t("La bobine choisie (") + spool.label(state)
                + I18n.t(") est introuvable dans l'état MultiACE : ")
                + I18n.t("impression non lancée.");
    }

    /** null si lancement/chargement permis, sinon message clair. */
    private static String printGuard(String origin) {
        String printState;
        try {
            String json = httpGet(origin
                    + "/printer/objects/query?print_stats=state");
            printState = AceStateParser.parsePrintState(json);
        } catch (Exception e) {
            printState = "";
        }
        if (printState.isEmpty()) {
            return I18n.t("État de l'imprimante inconnu : ")
                    + I18n.t("chargement automatique et impression ")
                    + I18n.t("non lancés par prudence.");
        }
        if (AceStateParser.isPrintActive(printState)) {
            return I18n.t("Une impression est en cours")
                    + ("paused".equals(printState)
                            ? I18n.t(" (en pause)") : "")
                    + I18n.t(" : chargement automatique refusé, ")
                    + I18n.t("impression non lancée.");
        }
        return null;
    }

    /**
     * Attend la confirmation dans l'état MultiACE (chargée sur la
     * tête si loaded=true, déchargée de la tête sinon), échange
     * terminé. Relit aussi l'état d'impression : si une impression
     * démarre entre-temps, on arrête d'attendre en échec.
     */
    private static boolean waitFor(
            String origin, ColorAssignmentLogic.PlannedSpool spool,
            boolean loaded) throws Exception {
        long deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MS);
            AceStateParser.State state = fetchAceState(origin);
            if (state == null || !state.hasData()
                    || state.swapInProgress) {
                continue;
            }
            if (loaded ? isConfirmed(state, spool)
                    : isUnloaded(state, spool.targetHead)) {
                return true;
            }
        }
        return false;
    }

    private static AceStateParser.State fetchAceState(String origin) {
        try {
            String json = httpGet(AceStateParser.cacheBusted(
                    origin + "/multiace/api/state",
                    System.currentTimeMillis()));
            return AceStateParser.parse(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(8000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        connection.setRequestProperty("User-Agent", "U1Home-Android/10.3");
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            return readBody(connection.getInputStream());
        } finally {
            connection.disconnect();
        }
    }

    /** POST G-code, réponse longue (dé/chargement ACE). */
    private static void postScript(String origin, String script)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
                AceStateParser.gcodeScriptUrl(origin, script))
                .openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(300000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("User-Agent", "U1Home-Android/10.3");
        try {
            OutputStream out = connection.getOutputStream();
            out.write(new byte[0]);
            out.close();
            int code = connection.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String body = in == null ? "" : readBody(in);
            if (code < 200 || code >= 300) {
                String detail = AceStateParser.errorMessage(body);
                throw new IllegalStateException("HTTP " + code
                        + (detail.isEmpty() ? "" : " — " + detail));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readBody(InputStream in) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
            if (buffer.size() > 1024 * 1024) {
                break;
            }
        }
        in.close();
        return buffer.toString("UTF-8");
    }
}
