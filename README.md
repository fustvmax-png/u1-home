# U1 Home

**[Français](#français) · [English](#english)**

<table>
<tr>
<td align="center"><img src="docs/captures/01-accueil.png" width="220" alt="Accueil / Home"><br>Accueil / Home</td>
<td align="center"><img src="docs/captures/02-trancher.png" width="220" alt="Trancher / Slice"><br>Trancher / Slice</td>
<td align="center"><img src="docs/captures/03-multiace.png" width="220" alt="MultiACE"><br>MultiACE</td>
<td align="center"><img src="docs/captures/04-fichiers.png" width="220" alt="Fichiers / Files"><br>Fichiers / Files</td>
</tr>
</table>

## Français

Application Android **non officielle** pour piloter une **Snapmaker U1** avec le firmware étendu paxx12 et MultiACE, depuis un téléphone Android (Android 8.0 ou plus récent, processeur arm64 pour le slicer intégré).

> Snapmaker, OrcaSlicer et MakerWorld sont des marques de leurs propriétaires respectifs. Cette application n'est ni affiliée à Snapmaker, ni approuvée par Snapmaker.

Elle ne contient l'adresse d'aucune imprimante : chacun configure la sienne au premier lancement, et les réglages restent sur son propre téléphone.

### Télécharger

La version **10.4** est disponible dans les Releases GitHub :

https://github.com/fustvmax-png/u1-home/releases/tag/v10.4

Deux fichiers au choix dans les Assets de la release, même application :

- **Français** : https://github.com/fustvmax-png/u1-home/releases/download/v10.4/U1Home104FR.apk
- **English** : https://github.com/fustvmax-png/u1-home/releases/download/v10.4/U1Home104EN.apk

**Nouveau 10.4** : après le tranchage, le choix Envoyer/Imprimer s'affiche sans relire tout le G-code (métadonnées tête+queue seulement, aperçu 3D seulement sur demande et échantillonné, plus de fermeture sur gros fichier). **10.3** : couleurs comptées par plateau choisi (projet 8 couleurs, plateau 3 couleurs = tranchage normal, sans fusion) ; plateau de plus de 4 couleurs : choisis une bobine ACE par couleur, les échanges de bobine sont insérés dans le G-code, fusion seulement si même bobine. lecture des gros fichiers MakerWorld/3MF beaucoup plus rapide (chemin rapide configs + miniatures sans décompresser la géométrie lourde, analyse couleurs/plateaux complète en arrière-plan avec progression %, une seule passe ZIP, résumé et miniatures en cache par fichier) ; placement des objets avant tranchage en vue dessus du plateau 270 x 270 (toucher/glisser, limites du plateau, avertissement de collision, déplacement appliqué à la reconversion du 3MF) ; miniature/image du projet/recolorée et miniature embarquée dans le G-code correspondent au plateau choisi tranché, jamais au plateau 1 par défaut. Aperçu 3D du G-code corrigé pour les projets multicolores multi-objets : tous les outils/objets restent visibles après échantillonnage (par outil), les couleurs sombres comme le noir choisi sont rendues visibles sur le fond sombre, le cadrage suit les bornes réelles pièces + tour de purge, et la miniature recolorée ignore les emplacements de filaments inutilisés (les pièces rouges ne ressortent plus blanches quand T1 noir et T4 beige sont choisis). Correction couleurs par plateau pour tout projet importé (MakerWorld/3MF/STL/G-code) : si l'attribution des couleurs aux plateaux est incomplète (peinture, parties, slice_info périmé), aucune couleur n'est masquée, la liste et les pastilles restent complètes, et la miniature se recolore avec les seules couleurs du plateau choisi, chaque couleur vers sa bobine. Correction couleurs source blanches/doublons : quand un projet déclare ses filaments en blanc ou en doublon alors que les objets sont rouge/blanc/jaune, les vraies couleurs sont déduites des matériaux/peinture 3MF, de slice_info, des JSON de plateau et des zones dominantes de la miniature du plateau ; pastilles, codes et recoloration suivent ces vraies couleurs, sans écraser les couleurs déclarées distinctes. **10.2** : dans **Couleurs avant impression**, la couleur choisie s'affiche en grosse pastille avec son nom/code (tête T1-T4 en petit dessous), un seul bloc avant de trancher, toucher la pastille ou **Bobine ACE** (ou **Bobine déclarée** sans ACE) pour choisir parmi les bobines disponibles : tous les emplacements de tous les ACE détectés (1 ou plusieurs), bobine déjà chargée affectée à sa tête, bobine libre choisie sans chargement immédiat (affectation planifiée « chargement automatique au lancement ») pour préparer et envoyer un fichier en attente même pendant une impression ; au lancement (Trancher ou Fichiers), les bobines choisies sont chargées automatiquement une par une sur leurs têtes, avec déchargement de l'ancienne bobine si la tête est occupée et confirmation dans l'état MultiACE, et l'impression ne part pas si un chargement échoue ; bouton séparé **Charger maintenant** hors impression conservé. Sans ACE, pas de chargement automatique : les bobines déclarées doivent déjà être chargées à la main, et une tête utilisée vide ou non déclarée bloque le lancement avec un message clair. **Image du projet** affichée à côté d'un aperçu recoloré selon les bobines sélectionnées, mis à jour à chaque choix (aperçu couches du G-code recoloré aussi). **Projets multi-plateaux** : choix du plateau à trancher avec miniature, nom, objets et couleurs utilisées recalculées par plateau, ou tous les plateaux tranchés un par un (un G-code par plateau). Les filaments seulement déclarés mais non utilisés par le modèle (objets/peinture/plaques) sont retirés de la conversion et de la liste des couleurs, indices et peinture remappés ; l'avertissement « plus de 4 » ne compte que les couleurs réellement utilisées ; en cas de doute sur la lecture d'un projet (peinture, objets, plateaux), aucune couleur n'est masquée ni retirée. Le badge **En action** et le cadre orange ne concernent que la bobine de la tête active pendant une impression ; les autres bobines chargées gardent leur badge T1-T4. Application aussi **bilingue français / anglais**. Chaque fichier démarre dans sa langue (FR ou EN), et la langue peut ensuite être changée dans Plus → Réglages → Langue (Auto / Français / English), widgets et notifications compris. Les mises à jour automatiques téléchargent le fichier de la langue active. L'aperçu recoloré segmente par teinte : bleu, rouge, blanc et beige ombrés restent sur leur couleur (zones blanches inchangées comprises), et les pastilles du modèle montrent les vraies couleurs des codes RRGGBBAA. Les compteurs et rappels d'entretien sont conservés par imprimante à travers les mises à jour (migration des anciennes clés, dernier « Fait » jamais réinitialisé).

**10.1** : les modèles lourds jusqu'à 6 millions de triangles sont acceptés au tranchage, avec avertissement, contrôle de la mémoire libre et annulation possible. Le tranchage peut être long : garder l'application ouverte.

**10.0** : les cartes des têtes T1-T4 de l'Accueil ne clignotent plus à chaque rafraîchissement.

**9.9** : les gros modèles MakerWorld (plus de 60 Mo) sont convertis et préparés au tranchage en flux, sans charger la géométrie en mémoire.

**Navigation** : Accueil / Fichiers / MultiACE / **Trancher** (MakerWorld → U1 en accès direct) / Plus. La caméra reste sur l'Accueil (WebRTC, plein écran et photo au toucher de la carte).

**Mises à jour automatiques** : l'application vérifie toute seule les nouvelles versions publiées ici (à chaque ouverture, au plus une vérification par heure, ou à tout moment dans Plus → Vérifier les mises à jour ; une mise à jour pas encore installée est reproposée au démarrage suivant) et propose de les télécharger et de les installer en un toucher.

### Installation

1. Ouvre le fichier `U1Home103FR.apk` (ou `U1Home103EN.apk` pour l'anglais) sur ton téléphone.
2. Android demandera d'autoriser l'installation depuis cette source (l'application ne vient pas du Play Store) : accepte.
3. Ouvre U1 Home.
4. Entre l'adresse IP de **ta** Snapmaker U1, puis touche « Tester et enregistrer ».
   - À la maison, sur le même Wi-Fi : son adresse locale, par exemple `192.168.1.50`.
   - À distance, via Tailscale : son adresse Tailscale, par exemple `100.64.0.10`. Installe d'abord Tailscale, connecte-toi à ton compte et autorise le VPN une première fois ; ensuite U1 Home demandera à Tailscale de se connecter toute seule à l'ouverture (réglable dans les Réglages).

Les mises à jour s'installent par-dessus, sans désinstaller : profils, réglages et fichiers sont conservés.

### Ce que fait l'application

- **Accueil** : état de l'imprimante, caméra en direct (WebRTC), têtes T1-T4 en dessin aux vraies couleurs de bobine, températures, progression et temps restant, Pause / Annuler / arrêt d'urgence avec confirmation, écran miroir tactile.
- **Fichiers** : fichiers de l'imprimante avec vignettes, lancement confirmé, suppression même pendant une impression (sauf le fichier en cours).
- **MultiACE** : photo du vrai ACE Pro, bobines aux vraies couleurs synchronisées dans les deux sens avec la page web MultiACE, Charger / Décharger / Modifier couleur-matériau-quantité, séchage. Charger/Décharger par tête pour les utilisateurs sans ACE.
- **MakerWorld → U1** (onglet Trancher) : récupérer un modèle MakerWorld avec son profil d'impression, le convertir pour la U1 (4 couleurs maximum), le trancher **dans l'application** avec le moteur Snapmaker Orca intégré, aperçu 3D du fichier tranché tournable au doigt avec curseur de couches, miniature image dans le G-code, envoi et impression après confirmation « Plateau libre et propre ? ». **Couleurs avant impression** : chaque couleur du projet s'affecte à une tête T1-T4 précise ou se choisit parmi les bobines disponibles des ACE détectés (1 ou plusieurs ; sans ACE, bobines déclarées T1-T4), avertissement si absente ou mauvaise matière avant tranchage ; changer une tête sur un G-code déjà tranché impose de re-trancher. **Lumière** : allumée automatiquement au lancement d'une impression depuis l'application (désactivable dans Plus → Réglages).
- **Plus** : historique des impressions (suppression un par un, compteurs d'entretien préservés), entretien, alerte firmware paxx12 (releases et build de développement, sans installation automatique), **vérification des mises à jour de l'application**, photo caméra, timelapse activable, notifications d'impression activables, widgets caméra et Impression.

> ⚠️ **Slicer intégré expérimental — testé en impression par [@Brunofly51](https://github.com/Brunofly51), petites modifications à venir**
>
> Le tranchage dans l'application (MakerWorld → U1) reste **expérimental**. Le **19 décembre 2026**, il a été **testé en impression réelle par [@Brunofly51](https://github.com/Brunofly51)** : le parcours MakerWorld → conversion → tranchage dans l'application → impression est **fonctionnel** (première couche propre, vignette visible sur l'écran de la U1). De **petites modifications restent encore à apporter après son impression**.
>
> Le **multicolore (2 à 4 couleurs) n'a pas encore été testé en impression réelle**. Commence par une **petite pièce**, reste à côté de l'imprimante et **surveille la première couche**. Utilisation à tes risques : vérifie l'aperçu des couches avant d'envoyer, et en cas de doute, tranche avec ton slicer habituel sur ordinateur.

Testé en impression terminée par [@Brunofly51](https://github.com/Brunofly51) :

<img src="docs/bruno-romy.jpg" width="220" alt="Romy imprimé par Bruno">

Merci à [@pick-fly](https://github.com/pick-fly) qui participe aux améliorations, notamment la modification pour les gros fichiers MakerWorld qui ne passaient pas (conversion en flux des modèles lourds, v9.9).

### Sources et licence

Le moteur de tranchage intégré est le moteur Snapmaker Orca porté en Android par le projet libre « Your One Slicer for Android », sous licence **GNU AGPL-3.0**. Voir `LICENSE` et `SOURCES-AGPL.txt` pour le texte complet et les adresses des sources correspondantes au tag exact utilisé.

Ce dépôt contient les sources texte de U1 Home (code Java, tests, profils, manifeste, script de construction). Les images binaires (`res/`) et la bibliothèque native du slicer (`jniLibs/`, binaire non modifié de la release v5.0.15 de Your One Slicer) ne sont pas dans ce dépôt. L'APK publié contient tout.

### Construire

`build.sh` construit sans Gradle ni Android Studio (JDK 17 + plateforme Android 35, téléchargés au besoin). La clé de signature et son mot de passe ne sont **pas** dans ce dépôt : fournis ton propre `multiace.keystore` et la variable d'environnement `KEYSTORE_PASS`. Une APK signée avec une autre clé ne s'installera pas par-dessus l'APK officiel de ce dépôt.

---

## English

Unofficial Android app to control a **Snapmaker U1** running the paxx12 extended firmware with MultiACE, from an Android phone (Android 8.0 or newer, arm64 processor for the built-in slicer).

> Snapmaker, OrcaSlicer and MakerWorld are trademarks of their respective owners. This app is not affiliated with or endorsed by Snapmaker.

It contains no printer address: everyone configures their own printer on first launch, and settings stay on their own phone.

### Download

Version **10.4** is available in the GitHub Releases:

https://github.com/fustvmax-png/u1-home/releases/tag/v10.4

Two files to choose from in the release Assets, same app:

- **English**: https://github.com/fustvmax-png/u1-home/releases/download/v10.4/U1Home104EN.apk
- **Français**: https://github.com/fustvmax-png/u1-home/releases/download/v10.4/U1Home104FR.apk

**New in 10.4**: after slicing, the Send/Print choice appears without re-reading the whole G-code (head+tail metadata only, 3D preview only on demand and sampled, no more closing on large files). **10.3**: colors counted per selected plate (8-color project, 3-color plate = normal slicing, no merging); plate with more than 4 colors: choose one ACE spool per color, spool swaps are inserted into the G-code, merging only for the same spool. much faster reading of large MakerWorld/3MF files (fast path with configs + thumbnails without decompressing heavy geometry, full colour/plate analysis in the background with % progress, single ZIP pass, per-file summary and thumbnail cache); object placement before slicing in a top view of the 270 x 270 plate (touch/drag, plate limits, collision warning, move applied when reconverting the 3MF); project/recoloured image and the thumbnail embedded in the G-code match the chosen sliced plate, never plate 1 by default. G-code 3D preview fixed for multicolour multi-object projects: every tool/object stays visible after sampling (per tool), dark colours such as chosen black are made visible on the dark background, framing follows the real part + prime-tower bounds, and the recoloured thumbnail ignores unused filament slots (red parts no longer come out white when black T1 and beige T4 are chosen). Per-plate colour fix for any imported project (MakerWorld/3MF/STL/G-code): if colour-to-plate attribution is incomplete (painting, parts, stale slice_info), no colour is hidden, the list and swatches stay complete, and the thumbnail is recoloured with only the chosen plate's colours, each colour to its spool. White/duplicate source-colour fix: when a project declares its filaments as white or duplicated while the objects are red/white/yellow, the true colours are inferred from 3MF materials/painting, slice_info, plate JSON files and the dominant areas of the plate thumbnail; swatches, codes and recolouring follow those true colours, without overwriting distinct declared colours. **10.2**: in **Colors before printing**, the chosen color is shown as a large swatch with its name/code (T1-T4 toolhead in small text below), a single block before slicing, tap the swatch or **ACE spool** (or **Declared spool** without an ACE) to choose from the available spools: every slot of every detected ACE unit (one or several), an already loaded spool is assigned to its toolhead, a free spool is chosen without loading it right away (planned assignment, “automatic loading at start”) so a file can be prepared and queued even during a print; at start (Slice or Files), chosen spools are loaded automatically one by one onto their toolheads, unloading the old spool first if the toolhead is occupied and confirming in the MultiACE state, and the print does not start if a load fails; a separate **Load now** button when idle is kept. Without an ACE, no automatic loading: declared spools must already be hand-loaded, and a used toolhead that is empty or undeclared blocks the start with a clear message. **Project image** shown next to a preview recolored with the selected spools, updated on every choice (the G-code layer preview is recolored too). **Multi-plate projects**: choose the plate to slice with thumbnail, name, objects and used colors recomputed per plate, or slice all plates one by one (one G-code per plate). Filaments that are only declared but not used by the model (objects/painting/plates) are removed from conversion and the color list, with indexes and painting remapped; the “more than 4” warning only counts colors actually used; if a project cannot be read with certainty (painting, objects, plates), no color is hidden or removed. The **In action** badge and orange frame only mark the active toolhead spool during a print; other loaded spools keep their T1-T4 badge. The app is also **bilingual French / English**. Each file starts in its own language (EN or FR), and the language can then be changed in More → Settings → Language (Auto / Français / English), including widgets and notifications. Automatic updates download the file matching the active language. The recolored preview segments by hue: shaded blue, red, white and beige stay on their own color (including unchanged white areas), and model swatches show the true colors of RRGGBBAA codes. Maintenance counters and reminders are kept per printer across updates (old keys migrated, last “Done” never reset).

**10.1**: heavy models up to 6 million triangles are accepted for slicing, with a warning, free-memory check and cancellation. Slicing can take a while: keep the app open.

**10.0**: the T1-T4 toolhead cards on the Home screen no longer flicker on every refresh.

**9.9**: large MakerWorld models (over 60 MB) are converted and prepared for slicing as a stream, without loading the geometry into memory.

**Navigation**: Home / Files / MultiACE / **Slice** (direct MakerWorld → U1 access) / More. The camera stays on the Home screen (WebRTC, full screen and photo by tapping the card).

**Automatic updates**: the app checks for new versions published here on its own (on every launch, at most one check per hour, or anytime in More → Check for updates; an update not yet installed is offered again on the next launch) and offers to download and install them in one tap.

### Installation

1. Open the `U1Home103EN.apk` file (or `U1Home103FR.apk` for French) on your phone.
2. Android will ask you to allow installing from this source (the app does not come from the Play Store): accept.
3. Open U1 Home.
4. Enter the IP address of **your** Snapmaker U1, then tap "Test and save".
   - At home, on the same Wi-Fi: its local address, for example `192.168.1.50`.
   - Remotely, via Tailscale: its Tailscale address, for example `100.64.0.10`. First install Tailscale, sign in to your account and allow the VPN once; after that, U1 Home will ask Tailscale to connect by itself on launch (adjustable in Settings).

Updates install over the previous version, without uninstalling: profiles, settings and files are kept.

### What the app does

- **Home**: printer status, live camera (WebRTC), T1-T4 toolheads drawn with the real spool colors, temperatures, progress and remaining time, Pause / Cancel / emergency stop with confirmation, touch screen mirroring.
- **Files**: printer files with thumbnails, confirmed start, deletion even during a print (except the file being printed).
- **MultiACE**: photo of the real ACE Pro, spools in their real colors synced both ways with the MultiACE web page, Load / Unload / Edit color-material-quantity, drying. Per-toolhead load/unload for users without an ACE.
- **MakerWorld → U1** (Slice tab): fetch a MakerWorld model with its print profile, convert it for the U1 (up to 4 colors), slice it **inside the app** with the built-in Snapmaker Orca engine, 3D preview of the sliced file you can rotate with your finger with a layer slider, thumbnail image inside the G-code, upload and print after the "Bed clear and clean?" confirmation. **Colors before printing**: each project color is assigned to a specific T1-T4 toolhead or chosen from the available spools of the detected ACE units (one or several; without an ACE, declared T1-T4 spools), warning if missing or wrong material before slicing; changing a toolhead on an already sliced G-code requires re-slicing. **Light**: turned on automatically when starting a print from the app (can be disabled in More → Settings).
- **More**: print history (delete one by one, maintenance counters preserved), maintenance, paxx12 firmware alerts (releases and development build, no automatic installation), **app update check**, camera photo, optional timelapse, optional print notifications, camera and Print widgets.

> ⚠️ **Experimental built-in slicer — print-tested by [@Brunofly51](https://github.com/Brunofly51), small changes still to come**
>
> Slicing inside the app (MakerWorld → U1) remains **experimental**. On **19 December 2026**, it was **tested in a real print by [@Brunofly51](https://github.com/Brunofly51)**: the MakerWorld → conversion → in-app slicing → printing flow **works** (clean first layer, thumbnail visible on the U1 screen). **Small changes still remain to be made after his print**.
>
> **Multi-color (2 to 4 colors) has not yet been tested in a real print**. Start with a **small part**, stay next to the printer and **watch the first layer**. Use at your own risk: check the layer preview before sending, and if in doubt, slice with your usual slicer on a computer.

Tested in a finished print by [@Brunofly51](https://github.com/Brunofly51):

<img src="docs/bruno-romy.jpg" width="220" alt="Romy printed by Bruno">

Thanks to [@pick-fly](https://github.com/pick-fly) who contributes to the improvements, notably the change for large MakerWorld files that did not go through (streaming conversion of heavy models, v9.9).

### Sources and license

The built-in slicing engine is the Snapmaker Orca engine ported to Android by the free project "Your One Slicer for Android", under the **GNU AGPL-3.0** license. See `LICENSE` and `SOURCES-AGPL.txt` for the full text and the addresses of the corresponding sources at the exact tag used.

This repository contains the text sources of U1 Home (Java code, tests, profiles, manifest, build script). The binary images (`res/`) and the native slicer library (`jniLibs/`, unmodified binary from Your One Slicer release v5.0.15) are not in this repository. The published APK contains everything.

### Building

`build.sh` builds without Gradle or Android Studio (JDK 17 + Android 35 platform, downloaded if needed). The signing key and its password are **not** in this repository: provide your own `multiace.keystore` and the `KEYSTORE_PASS` environment variable. An APK signed with a different key will not install over this repository's official APK.
