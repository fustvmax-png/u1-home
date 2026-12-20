package fr.fabrice.multiace;

/**
 * Tests hors ligne de l'onglet MultiACE en photo (v7.4, rendu
 * opaque v7.5) : zones tactiles, couleurs pleines sans mélange
 * avec la photo, ordre S1..S4 / ACE 1..2, étiquettes, commandes
 * de séchage, corps JSON de l'override couleur/matériau.
 */
public final class AcePhotoTest {

    private static int checks = 0;
    private static int failures = 0;

    public static void main(String[] args) {
        zones();
        rendering();
        ordering();
        touchSimulation();
        labels();
        inActionOnlyActiveHead();
        dryerCommands();
        overrideJson();
        choices();
        webSync();
        quantity();
        slotActions();
        panelActions();
        spoolBinding();
        System.out.println(checks + " vérifications, " + failures + " échec(s)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void zones() {
        for (int i = 0; i < 4; i++) {
            check("centre bobine " + i,
                    AcePhotoLogic.slotAt(AcePhotoLogic.SPOOL_CENTER_X[i],
                            0.33f) == i);
        }
        check("gauche hors bobines", AcePhotoLogic.slotAt(0.02f, 0.33f) == -1);
        check("droite hors bobines", AcePhotoLogic.slotAt(0.98f, 0.33f) == -1);
        check("au-dessus", AcePhotoLogic.slotAt(0.39f, 0.02f) == -1);
        check("en dessous", AcePhotoLogic.slotAt(0.39f, 0.85f) == -1);
        check("étiquette touchable",
                AcePhotoLogic.slotAt(AcePhotoLogic.SPOOL_CENTER_X[2],
                        0.56f) == 2);
        check("bord gauche bobine 1", AcePhotoLogic.slotAt(0.10f, 0.33f) == 0);
        check("bord droit bobine 4", AcePhotoLogic.slotAt(0.92f, 0.33f) == 3);
        check("aucun trou entre bobines",
                AcePhotoLogic.slotAt(0.307f, 0.33f) == 0
                        && AcePhotoLogic.slotAt(0.309f, 0.33f) == 1
                        && AcePhotoLogic.slotAt(0.512f, 0.33f) == 1
                        && AcePhotoLogic.slotAt(0.514f, 0.33f) == 2
                        && AcePhotoLogic.slotAt(0.709f, 0.33f) == 2
                        && AcePhotoLogic.slotAt(0.711f, 0.33f) == 3);
        check("zones distinctes croissantes",
                AcePhotoLogic.SPOOL_CENTER_X[0] < AcePhotoLogic.SPOOL_CENTER_X[1]
                        && AcePhotoLogic.SPOOL_CENTER_X[1]
                                < AcePhotoLogic.SPOOL_CENTER_X[2]
                        && AcePhotoLogic.SPOOL_CENTER_X[2]
                                < AcePhotoLogic.SPOOL_CENTER_X[3]);
        boolean baysOk = true;
        boolean spoolsInBays = true;
        for (int i = 0; i < 4; i++) {
            baysOk = baysOk && AcePhotoLogic.BAY_LEFT[i]
                    < AcePhotoLogic.BAY_RIGHT[i]
                    && (i == 0 || AcePhotoLogic.BAY_RIGHT[i - 1]
                            <= AcePhotoLogic.BAY_LEFT[i]);
            spoolsInBays = spoolsInBays
                    && AcePhotoLogic.SPOOL_LEFT[i] > AcePhotoLogic.BAY_LEFT[i]
                    && AcePhotoLogic.SPOOL_RIGHT[i]
                            < AcePhotoLogic.BAY_RIGHT[i]
                    && AcePhotoLogic.SPOOL_CENTER_X[i]
                            > AcePhotoLogic.SPOOL_LEFT[i]
                    && AcePhotoLogic.SPOOL_CENTER_X[i]
                            < AcePhotoLogic.SPOOL_RIGHT[i];
        }
        check("compartiments ordonnés sans chevauchement", baysOk);
        check("bobines dans leurs compartiments", spoolsInBays);
        check("fond couvre les reflets d'exemple",
                AcePhotoLogic.BAY_TOP < AcePhotoLogic.SPOOL_TOP
                        && AcePhotoLogic.BAY_BOTTOM
                                >= AcePhotoLogic.SPOOL_BOTTOM);
    }

    private static void rendering() {
        check("rendu toujours opaque", AcePhotoLogic.RENDER_ALPHA == 255);
        // Couleurs exactes de Fabrice (captures 2026-12-18) : le
        // rendu doit rendre la couleur lue, jamais un mélange avec
        // le rouge/bleu d'exemple de la photo.
        check("vert vif sur rouge d'exemple reste vert vif",
                AcePhotoLogic.renderRgb(false, "#43D13D") == 0x43D13D);
        check("vert foncé sur bleu d'exemple reste vert foncé",
                AcePhotoLogic.renderRgb(false, "#14532D") == 0x14532D);
        check("beige sur bleu d'exemple reste beige",
                AcePhotoLogic.renderRgb(false, "#D7B899") == 0xD7B899);
        check("gris ACE1 S1", AcePhotoLogic.renderRgb(false, "#8A8D91")
                == 0x8A8D91);
        check("blanc ACE1 S2", AcePhotoLogic.renderRgb(false, "#FFFFFF")
                == 0xFFFFFF);
        check("noir ACE2 S1", AcePhotoLogic.renderRgb(false, "#1A1A1A")
                == 0x1A1A1A);
        check("rouge ACE2 S3", AcePhotoLogic.renderRgb(false, "#E53935")
                == 0xE53935);
        check("vide = intérieur sombre, pas de bobine",
                AcePhotoLogic.renderKind(true, "#E53935")
                        == AcePhotoLogic.RENDER_EMPTY
                        && AcePhotoLogic.renderRgb(true, "#E53935")
                                == AcePhotoLogic.EMPTY_RGB);
        check("couleur inconnue = gris neutre",
                AcePhotoLogic.renderKind(false, "")
                        == AcePhotoLogic.RENDER_UNKNOWN
                        && AcePhotoLogic.renderRgb(false, "rouge")
                                == AcePhotoLogic.UNKNOWN_RGB);
        check("couleur connue", AcePhotoLogic.renderKind(false, "#43A047")
                == AcePhotoLogic.RENDER_KNOWN);
    }

    private static void ordering() {
        // JSON volontairement mélangé : l'affichage doit rester
        // ACE 1 puis ACE 2, S1..S4 de gauche à droite.
        String json = "{\"aces\":["
                + "{\"index\":1,\"slots\":["
                + "{\"index\":3,\"color\":\"#D7B899\"},"
                + "{\"index\":0,\"color\":\"#1A1A1A\"},"
                + "{\"index\":2,\"color\":\"#E53935\"},"
                + "{\"index\":1,\"state\":\"empty\"}]},"
                + "{\"index\":0,\"slots\":["
                + "{\"index\":2,\"color\":\"#43D13D\"},"
                + "{\"index\":0,\"color\":\"#8A8D91\"},"
                + "{\"index\":3,\"color\":\"#14532D\"},"
                + "{\"index\":1,\"color\":\"#FFFFFF\"}]}]}";
        AceStateParser.State state = AceStateParser.parse(json);
        check("ACE triés 1 puis 2", state.aces.size() == 2
                && state.aces.get(0).index == 0
                && state.aces.get(1).index == 1);
        boolean slotsOk = state.aces.size() == 2;
        for (AceStateParser.AceUnit ace : state.aces) {
            slotsOk = slotsOk && ace.slots.size() == 4;
            for (int i = 0; i < ace.slots.size(); i++) {
                slotsOk = slotsOk && ace.slots.get(i).slotIndex == i;
            }
        }
        check("emplacements triés S1..S4", slotsOk);
        check("ACE1 couleurs dans l'ordre",
                "#8A8D91".equals(state.aces.get(0).slots.get(0).color)
                        && "#FFFFFF".equals(
                                state.aces.get(0).slots.get(1).color)
                        && "#43D13D".equals(
                                state.aces.get(0).slots.get(2).color)
                        && "#14532D".equals(
                                state.aces.get(0).slots.get(3).color));
        check("ACE2 vide en S2", state.aces.get(1).slots.get(1).isEmpty());
    }

    private static void touchSimulation() {
        // Séquence DOWN -> UP sur chaque bobine et chaque étiquette,
        // y compris l'emplacement vide ACE2 S2 (indice 1).
        for (int i = 0; i < 4; i++) {
            AcePhotoLogic.TouchTracker tracker =
                    new AcePhotoLogic.TouchTracker();
            float cx = AcePhotoLogic.SPOOL_CENTER_X[i];
            check("DOWN surligne bobine " + i, tracker.onDown(cx, 0.33f) == i
                    && tracker.pressedSlot() == i);
            check("UP ouvre bobine " + i, tracker.onUp(cx, 0.33f) == i);
            AcePhotoLogic.TouchTracker labelTracker =
                    new AcePhotoLogic.TouchTracker();
            check("DOWN étiquette " + i, labelTracker.onDown(cx, 0.56f) == i);
            check("UP étiquette ouvre " + i, labelTracker.onUp(cx, 0.56f) == i);
        }
        AcePhotoLogic.TouchTracker slide = new AcePhotoLogic.TouchTracker();
        slide.onDown(AcePhotoLogic.SPOOL_CENTER_X[0], 0.33f);
        check("glissement vers autre bobine annule",
                slide.onUp(AcePhotoLogic.SPOOL_CENTER_X[2], 0.33f) == -1);
        AcePhotoLogic.TouchTracker outside = new AcePhotoLogic.TouchTracker();
        check("DOWN hors zone", outside.onDown(0.02f, 0.33f) == -1);
        check("UP hors zone n'ouvre rien", outside.onUp(0.02f, 0.33f) == -1);
        AcePhotoLogic.TouchTracker cancel = new AcePhotoLogic.TouchTracker();
        cancel.onDown(AcePhotoLogic.SPOOL_CENTER_X[1], 0.33f);
        cancel.onCancel();
        check("CANCEL n'ouvre rien",
                cancel.onUp(AcePhotoLogic.SPOOL_CENTER_X[1], 0.33f) == -1);
    }

    private static void labels() {
        check("étiquette tête", "T3 · PETG".equals(
                AcePhotoLogic.spoolLabel(3, "PETG", false, 2)));
        check("étiquette emplacement", "2 · PLA".equals(
                AcePhotoLogic.spoolLabel(2, "PLA", false, -1)));
        check("étiquette vide", "4 · Vide".equals(
                AcePhotoLogic.spoolLabel(4, "", true, -1)));
        check("étiquette sans matériau", "T1".equals(
                AcePhotoLogic.spoolLabel(1, "", false, 0)));
        check("étiquette couleur inconnue",
                "2 · PLA · Couleur ?".equals(AcePhotoLogic.spoolLabel(
                        2, "PLA", false, -1, true)));
    }

    private static void inActionOnlyActiveHead() {
        // Capture Fabrice : gris chargé T1, vert foncé chargé T4,
        // impression verte seule (tête active T3 par exemple).
        check("gris T1 charge pas en action",
                !AcePhotoLogic.inAction(0, true, 2));
        check("vert fonce T4 charge pas en action",
                !AcePhotoLogic.inAction(3, true, 2));
        check("tete active en action",
                AcePhotoLogic.inAction(2, true, 2));
        check("hors impression aucun en action",
                !AcePhotoLogic.inAction(2, false, 2));
        check("bobine non chargee jamais en action",
                !AcePhotoLogic.inAction(-1, true, 2));
        check("badge T conserve hors action",
                AcePhotoLogic.spoolLabel(1, "PLA", false, 0)
                        .startsWith("T1")
                        && AcePhotoLogic.spoolLabel(4, "PLA", false, 3)
                                .startsWith("T4"));
    }

    private static void dryerCommands() {
        check("ACE_DRY", "ACE_DRY ACE=0 TEMP=50 DURATION=240".equals(
                AcePhotoLogic.dryStartCommand(0, 50, 240)));
        check("ACE_DRY ace 1", "ACE_DRY ACE=1 TEMP=45 DURATION=120".equals(
                AcePhotoLogic.dryStartCommand(1, 45, 120)));
        check("ACE_STOP_DRYING", "ACE_STOP_DRYING ACE=1".equals(
                AcePhotoLogic.dryStopCommand(1)));
        check("température trop haute refusée", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.dryStartCommand(0, 90, 240);
            }
        }));
        check("durée absurde refusée", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.dryStartCommand(0, 50, 5000);
            }
        }));
        check("ace hors limites refusé", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.dryStopCommand(9);
            }
        }));
    }

    private static void overrideJson() {
        // Contrat exact decay71/multiACE (SlotOverride, main.py) :
        // six champs toujours, indices 0-based, couleur #rrggbb.
        check("override complet exact",
                ("{\"ace\":0,\"slot\":2,\"material\":\"PETG\","
                        + "\"brand\":\"Anycubic\",\"subtype\":\"Matte\","
                        + "\"color\":\"#e53935\"}").equals(
                        AcePhotoLogic.slotOverrideJson(0, 2, "PETG",
                                "Anycubic", "Matte", "#E53935")));
        check("override couleur seule préserve le reste",
                ("{\"ace\":1,\"slot\":0,\"material\":\"PLA\","
                        + "\"brand\":\"B\",\"subtype\":\"\","
                        + "\"color\":\"#1e88e5\"}").equals(
                        AcePhotoLogic.slotOverrideJson(1, 0, "PLA", "B",
                                "", "1E88E5")));
        check("override champs vides envoyés vides, jamais omis",
                ("{\"ace\":0,\"slot\":3,\"material\":\"TPU\","
                        + "\"brand\":\"\",\"subtype\":\"\","
                        + "\"color\":\"\"}").equals(
                        AcePhotoLogic.slotOverrideJson(0, 3, "TPU", null,
                                null, "")));
        check("override couleur illisible -> vide",
                AcePhotoLogic.slotOverrideJson(0, 1, "PLA", "", "",
                        "rouge").contains("\"color\":\"\""));
        check("override échappement",
                AcePhotoLogic.slotOverrideJson(0, 0, "A\"B", "", "", "")
                        .contains("A\\\"B"));
        check("macro refresh comme la page web",
                "MULTIACE_REFRESH_OVERRIDES".equals(
                        AcePhotoLogic.REFRESH_OVERRIDES_COMMAND));
        check("override slot hors limites refusé", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.slotOverrideJson(0, 7, "PLA", "", "",
                        "#FFFFFF");
            }
        }));
        check("override ace hors limites refusé", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.slotOverrideJson(9, 0, "PLA", "", "",
                        "#FFFFFF");
            }
        }));
        // Quantité bobine liée.
        check("commande poids exacte",
                "ACE_SPOOL_SET ID=12 WEIGHT=942".equals(
                        AcePhotoLogic.spoolWeightCommand("12", 942)));
        check("poids sans bobine refusé", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.spoolWeightCommand("", 500);
            }
        }));
        check("poids hors limites refusé", throwsIae(new Runnable() {
            @Override public void run() {
                AcePhotoLogic.spoolWeightCommand("3", 10001);
            }
        }));
    }

    private static void panelActions() {
        java.util.List<AcePhotoLogic.PanelAction> a =
                AcePhotoLogic.panelActions(false, -1, false, true, true);
        check("panneau ordre Charger/Décharger/Modifier",
                a.size() == 5
                        && a.get(0).kind == AcePhotoLogic.PANEL_LOAD
                        && a.get(1).kind == AcePhotoLogic.PANEL_UNLOAD
                        && a.get(2).kind == AcePhotoLogic.PANEL_COLOR
                        && a.get(3).kind == AcePhotoLogic.PANEL_MATERIAL
                        && a.get(4).kind == AcePhotoLogic.PANEL_QUANTITY);
        check("panneau présent non chargé",
                a.get(0).enabled && !a.get(1).enabled
                        && "pas chargée".equals(a.get(1).reason)
                        && a.get(2).enabled && a.get(4).enabled);
        java.util.List<AcePhotoLogic.PanelAction> fed =
                AcePhotoLogic.panelActions(false, 0, false, true, true);
        check("panneau en action T1",
                !fed.get(0).enabled
                        && fed.get(0).reason.contains("T1")
                        && fed.get(1).enabled
                        && fed.get(1).label.contains("Décharger T1"));
        java.util.List<AcePhotoLogic.PanelAction> empty =
                AcePhotoLogic.panelActions(true, -1, false, true, false);
        boolean allOff = true;
        for (AcePhotoLogic.PanelAction action : empty) {
            allOff &= !action.enabled && !action.reason.isEmpty();
        }
        check("panneau vide tout grisé avec raison", allOff);
        java.util.List<AcePhotoLogic.PanelAction> swap =
                AcePhotoLogic.panelActions(false, 0, true, true, false);
        check("panneau échange bloque charge/décharge, pas modifier",
                !swap.get(0).enabled && !swap.get(1).enabled
                        && swap.get(2).enabled && !swap.get(4).enabled
                        && swap.get(4).reason.contains("bobine"));
        java.util.List<AcePhotoLogic.PanelAction> off =
                AcePhotoLogic.panelActions(false, -1, false, false, true);
        check("panneau ACE déconnecté",
                !off.get(0).enabled && off.get(2).enabled);
    }

    private static void spoolBinding() {
        // Forme réelle /multiace/api/state : spools + spool_binding.
        String json = "{\"aces\":[{\"idx\":0,\"connected\":true,"
                + "\"slots\":[{\"idx\":1,\"state\":\"ready\","
                + "\"material\":\"PLA\",\"color\":\"#ffffff\","
                + "\"source\":\"override\"}]}],"
                + "\"spools\":{\"7\":{\"material\":\"PETG\","
                + "\"vendor\":\"Marque\",\"weight_g\":942.0}},"
                + "\"spool_binding\":{\"0_1\":\"7\"}}";
        AceStateParser.State state = AceStateParser.parse(json);
        AceStateParser.Slot slot = AceStateParser.findSlot(state, 0, 1);
        check("liaison bobine résolue", slot != null
                && "7".equals(slot.spoolId));
        check("quantité depuis weight_g", slot != null
                && Math.round(slot.remainingGrams) == 942
                && Math.round(slot.remainingPercent) == 94);
        java.util.List<AceStateParser.Slot> inv =
                AceStateParser.extractTspools(json.replace(
                "\"spool_binding\":{\"0_1\":\"7\"}",
                "\"spool_binding\":{\"0_1\":\"7\"},\"x\":1"));
        check("inventaire spools complet", inv.size() == 1
                && inv.get(0).aceIndex == 0 && inv.get(0).slotIndex == 1
                && Math.round(inv.get(0).remainingGrams) == 942);
        check("identité serveur jamais écrasée par la bobine",
                slot != null && "PLA".equals(slot.material)
                        && "Marque".equals(slot.brand));
    }

    private static void choices() {
        boolean colorsOk = AcePhotoLogic.COLOR_CHOICES.length >= 10;
        for (String[] choice : AcePhotoLogic.COLOR_CHOICES) {
            colorsOk = colorsOk && !AceStateParser
                    .normalizeColor(choice[1]).isEmpty()
                    && !choice[0].isEmpty();
        }
        check("palette couleurs valides", colorsOk);
        check("matériaux courants",
                AcePhotoLogic.MATERIAL_CHOICES.length >= 8
                        && "PLA".equals(AcePhotoLogic.MATERIAL_CHOICES[0]));
    }

    /**
     * v7.6 : un changement fait dans la page web (bobine liée /
     * override) doit être récupéré à la relecture suivante, même
     * si les champs de premier niveau gardent l'ancienne identité
     * RFID, et doit changer la signature (donc redessiner).
     */
    private static void webSync() {
        String before = "{\"aces\":[{\"idx\":0,\"slots\":["
                + "{\"idx\":0,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#8A8D91\"},"
                + "{\"idx\":1,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#FFFFFF\",\"remaining_percent\":94,"
                + "\"remaining_g\":942},"
                + "{\"idx\":2,\"state\":\"empty\"},"
                + "{\"idx\":3,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#1B5E20\"}]}],\"toolheads\":[]}";
        // Page web : S1 rebobiné en PETG rouge via bobine liée,
        // S2 quantité corrigée, S3 reçoit une bobine bleue,
        // S4 retirée (vide). Premier niveau S1 inchangé (RFID).
        String after = "{\"aces\":[{\"idx\":0,\"slots\":["
                + "{\"idx\":0,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#8A8D91\",\"spool\":{\"material\":\"PETG\","
                + "\"color\":\"#E53935\",\"remaining_percent\":61,"
                + "\"remaining_g\":610}},"
                + "{\"idx\":1,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"color\":\"#FFFFFF\",\"remaining_percent\":90,"
                + "\"remaining_g\":900},"
                + "{\"idx\":2,\"state\":\"ready\","
                + "\"override\":{\"material\":\"PLA\","
                + "\"color\":\"#1E88E5\"}},"
                + "{\"idx\":3,\"state\":\"empty\","
                + "\"spool\":{\"remaining_percent\":12,"
                + "\"remaining_g\":120}}]}],\"toolheads\":[]}";
        AceStateParser.State a = AceStateParser.parse(before);
        AceStateParser.State b = AceStateParser.parse(after);
        AceStateParser.Slot s1 = AceStateParser.findSlot(b, 0, 0);
        check("web : bobine liée gagne sur RFID",
                s1 != null && "PETG".equals(s1.material)
                        && "#E53935".equals(s1.color));
        check("web : quantité de la bobine liée",
                s1 != null && Math.round(s1.remainingPercent) == 61
                        && Math.round(s1.remainingGrams) == 610);
        AceStateParser.Slot s2 = AceStateParser.findSlot(b, 0, 1);
        check("web : quantité corrigée relue",
                s2 != null && Math.round(s2.remainingPercent) == 90
                        && Math.round(s2.remainingGrams) == 900);
        AceStateParser.Slot s3 = AceStateParser.findSlot(b, 0, 2);
        check("web : ajout bobine via override",
                s3 != null && !s3.isEmpty()
                        && "#1E88E5".equals(s3.color));
        AceStateParser.Slot s4 = AceStateParser.findSlot(b, 0, 3);
        check("web : retrait = vide sans quantité",
                s4 != null && s4.isEmpty()
                        && Double.isNaN(s4.remainingPercent)
                        && Double.isNaN(s4.remainingGrams));
        check("web : signature change -> redessin",
                !a.signature().equals(b.signature()));
        check("web : même état, même signature",
                b.signature().equals(
                        AceStateParser.parse(after).signature()));
        // Anti-cache : l'URL d'état change à chaque lecture.
        String u1 = AceStateParser.cacheBusted(
                "http://192.168.1.50/multiace/api/state", 123456L);
        check("anti-cache : paramètre présent",
                u1.endsWith("/multiace/api/state?_=123456"));
        check("anti-cache : URL déjà paramétrée",
                AceStateParser.cacheBusted("http://h/x?a=1", 7L)
                        .endsWith("?a=1&_=7"));
    }

    /**
     * v7.7 : touches Charger/Décharger visibles sous la photo,
     * une par emplacement, état selon bobine présente / en
     * action / vide, garde-fous et anti-double-tap.
     */
    private static void slotActions() {
        // Bobine présente, pas chargée : Charger actif.
        AcePhotoLogic.SlotAction load = AcePhotoLogic.slotAction(
                true, false, -1, false, false, true);
        check("touche Charger présente et active",
                load.kind == AcePhotoLogic.ACTION_LOAD && load.enabled
                        && load.label.contains("Charger"));
        // Bobine en action (alimente T1) : Décharger actif.
        AcePhotoLogic.SlotAction unload = AcePhotoLogic.slotAction(
                true, false, 0, false, false, true);
        check("touche Décharger pour la bobine en action",
                unload.kind == AcePhotoLogic.ACTION_UNLOAD && unload.enabled
                        && unload.label.contains("Décharger"));
        // Emplacement vide (ACE2 S2 de Fabrice) : grisé, raison.
        AcePhotoLogic.SlotAction empty = AcePhotoLogic.slotAction(
                true, true, -1, false, false, true);
        check("touche vide désactivée avec raison",
                empty.kind == AcePhotoLogic.ACTION_NONE && !empty.enabled
                        && "Vide".equals(empty.label)
                        && !empty.reason.isEmpty());
        // Emplacement non signalé : aucune commande possible.
        AcePhotoLogic.SlotAction absent = AcePhotoLogic.slotAction(
                false, false, -1, false, false, true);
        check("touche absente désactivée",
                absent.kind == AcePhotoLogic.ACTION_NONE
                        && !absent.enabled);
        // Garde-fous : échange en cours, commande en cours, ACE
        // déconnecté désactivent sans changer le libellé.
        check("échange en cours désactive Charger",
                !AcePhotoLogic.slotAction(true, false, -1, true,
                        false, true).enabled);
        check("commande en cours désactive Décharger",
                !AcePhotoLogic.slotAction(true, false, 2, false,
                        true, true).enabled);
        check("ACE déconnecté désactive Charger",
                !AcePhotoLogic.slotAction(true, false, -1, false,
                        false, false).enabled);
        check("libellé conservé pendant un échange",
                AcePhotoLogic.slotAction(true, false, 0, true,
                        false, true).label.contains("Décharger"));
        // Scénario Fabrice : ACE1 T1 en action + 3 Charger,
        // ACE2 noir Charger, vide, rouge Charger, beige Charger.
        int[] fedAce1 = {0, -1, -1, -1};
        boolean[] emptyAce2 = {false, true, false, false};
        boolean scenario = true;
        for (int i = 0; i < 4; i++) {
            AcePhotoLogic.SlotAction a = AcePhotoLogic.slotAction(
                    true, false, fedAce1[i], false, false, true);
            scenario = scenario && a.enabled
                    && a.kind == (i == 0 ? AcePhotoLogic.ACTION_UNLOAD
                            : AcePhotoLogic.ACTION_LOAD);
            AcePhotoLogic.SlotAction b = AcePhotoLogic.slotAction(
                    true, emptyAce2[i], -1, false, false, true);
            scenario = scenario && (emptyAce2[i]
                    ? !b.enabled : b.enabled
                            && b.kind == AcePhotoLogic.ACTION_LOAD);
        }
        check("scénario touches ACE1/ACE2 de Fabrice", scenario);
        // Anti-double-tap.
        check("premier toucher accepté",
                AcePhotoLogic.tapAccepted(0, 10000));
        check("double toucher immédiat ignoré",
                !AcePhotoLogic.tapAccepted(10000, 10300));
        check("toucher après la fenêtre accepté",
                AcePhotoLogic.tapAccepted(10000,
                        10000 + AcePhotoLogic.TAP_DEBOUNCE_MS));
        // Commandes inchangées derrière les touches.
        check("commande charger derrière la touche",
                "ACE_LOAD_HEAD HEAD=0 ACE=0 SLOT=2".equals(
                        AceStateParser.loadCommand(0, 0, 2)));
        check("commande décharger derrière la touche",
                "ACE_UNLOAD_HEAD HEAD=0".equals(
                        AceStateParser.unloadCommand(0)));
    }

    private static void quantity() {
        check("quantité % prioritaire", "94 %".equals(
                AcePhotoLogic.quantityLabel(94, 942)));
        check("quantité grammes seuls", "942 g".equals(
                AcePhotoLogic.quantityLabel(Double.NaN, 942)));
        check("quantité inconnue = rien", "".equals(
                AcePhotoLogic.quantityLabel(Double.NaN, Double.NaN)));
        check("nom bobine simple", "Generic Basic".equals(
                AcePhotoLogic.spoolName("Generic", "Basic", "PLA")));
        check("nom bobine marque", "Polymaker Basic".equals(
                AcePhotoLogic.spoolName("Polymaker", "Basic", "PLA")));
        check("quantité détail panneau", "94 % · 942 g".equals(
                AcePhotoLogic.quantityDetail(94, 942)));
        check("étiquette avec quantité % et g", "2 · PLA · 94 % · 942 g".equals(
                AcePhotoLogic.spoolLabel(2, "PLA", false, -1, false,
                        94, 942)));
        check("étiquette vide sans quantité", "4 · Vide".equals(
                AcePhotoLogic.spoolLabel(4, "PLA", true, -1, false,
                        12, 120)));
        // Formes tolérées : fraction 0..1, quantité nichée,
        // pourcentage déduit restant/total.
        String json = "{\"aces\":[{\"idx\":1,\"slots\":["
                + "{\"idx\":0,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"remaining_fraction\":0.23,\"remaining_g\":230},"
                + "{\"idx\":1,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"spool\":{\"remaining\":{\"percent\":50,"
                + "\"grams\":500}}},"
                + "{\"idx\":2,\"state\":\"ready\",\"material\":\"PLA\","
                + "\"remaining_g\":250,\"initial_g\":1000},"
                + "{\"idx\":3,\"state\":\"ready\",\"material\":\"PLA\"}"
                + "]}],\"toolheads\":[]}";
        AceStateParser.State st = AceStateParser.parse(json);
        AceStateParser.Slot q1 = AceStateParser.findSlot(st, 1, 0);
        check("quantité fraction 0..1",
                q1 != null && Math.round(q1.remainingPercent) == 23);
        AceStateParser.Slot q2 = AceStateParser.findSlot(st, 1, 1);
        check("quantité nichée remaining{}",
                q2 != null && Math.round(q2.remainingPercent) == 50
                        && Math.round(q2.remainingGrams) == 500);
        AceStateParser.Slot q3 = AceStateParser.findSlot(st, 1, 2);
        check("quantité % déduit restant/total",
                q3 != null && Math.round(q3.remainingPercent) == 25);
        AceStateParser.Slot q4 = AceStateParser.findSlot(st, 1, 3);
        check("quantité absente = NaN, rien d'inventé",
                q4 != null && Double.isNaN(q4.remainingPercent)
                        && Double.isNaN(q4.remainingGrams));
    }

    private static boolean throwsIae(Runnable runnable) {
        try {
            runnable.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
