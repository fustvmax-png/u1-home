# U1 Home

Application Android **non officielle** pour piloter une **Snapmaker U1** avec le firmware étendu paxx12 et MultiACE, depuis un téléphone Android (Android 8.0 ou plus récent, processeur arm64 pour le slicer intégré).

> Snapmaker, OrcaSlicer et MakerWorld sont des marques de leurs propriétaires respectifs. Cette application n'est ni affiliée à Snapmaker, ni approuvée par Snapmaker.

Elle ne contient l'adresse d'aucune imprimante : chacun configure la sienne au premier lancement, et les réglages restent sur son propre téléphone.

| Accueil | Trancher | MultiACE | Fichiers |
| :---: | :---: | :---: | :---: |
| <img src="docs/captures/01-accueil.png" width="220" alt="Accueil"> | <img src="docs/captures/02-trancher.png" width="220" alt="Trancher"> | <img src="docs/captures/03-multiace.png" width="220" alt="MultiACE"> | <img src="docs/captures/04-fichiers.png" width="220" alt="Fichiers"> |

## Télécharger

La version **10.1** est disponible dans les Releases GitHub :

https://github.com/fustvmax-png/u1-home/releases/tag/v10.1

Télécharge le fichier `U1Home101.apk` dans les Assets de la release.

**Nouveau 10.1** : les modèles lourds jusqu'à 6 millions de triangles sont acceptés au tranchage (avant : refus au-delà de 2 millions), avec avertissement, contrôle de la mémoire libre et annulation possible. Le tranchage peut être long : garder l'application ouverte.

**10.0** : les cartes des têtes T1-T4 de l'Accueil ne clignotent plus à chaque rafraîchissement.

**9.9** : les gros modèles MakerWorld (plus de 60 Mo) sont convertis et préparés au tranchage en flux, sans charger la géométrie en mémoire (correction du plantage mémoire sur les gros 3MF).

**Navigation** : Accueil / Fichiers / MultiACE / **Trancher** (MakerWorld → U1 en accès direct) / Plus. La caméra reste sur l'Accueil (WebRTC, plein écran et photo au toucher de la carte).

**Mises à jour automatiques** : à partir de la 9.5, l'application vérifie toute seule les nouvelles versions publiées ici (à chaque ouverture, au plus une vérification par heure, ou à tout moment dans Plus → Vérifier les mises à jour ; une mise à jour pas encore installée est reproposée au démarrage suivant) et propose de les télécharger et de les installer en un toucher.

## Installation

1. Ouvre le fichier `U1Home101.apk` sur ton téléphone.
2. Android demandera d'autoriser l'installation depuis cette source (l'application ne vient pas du Play Store) : accepte.
3. Ouvre U1 Home.
4. Entre l'adresse IP de **ta** Snapmaker U1, puis touche « Tester et enregistrer ».
   - À la maison, sur le même Wi-Fi : son adresse locale, par exemple `192.168.1.50`.
   - À distance, via Tailscale : son adresse Tailscale, par exemple `100.64.0.10`. Installe d'abord Tailscale, connecte-toi à ton compte et autorise le VPN une première fois ; ensuite U1 Home demandera à Tailscale de se connecter toute seule à l'ouverture (réglable dans les Réglages).

Les mises à jour s'installent par-dessus, sans désinstaller : profils, réglages et fichiers sont conservés.

## Ce que fait l'application

- **Accueil** : état de l'imprimante, caméra en direct (WebRTC), têtes T1-T4 en dessin aux vraies couleurs de bobine, températures, progression et temps restant, Pause / Annuler / arrêt d'urgence avec confirmation, écran miroir tactile.
- **Fichiers** : fichiers de l'imprimante avec vignettes, lancement confirmé, suppression même pendant une impression (sauf le fichier en cours).
- **MultiACE** : photo du vrai ACE Pro, bobines aux vraies couleurs synchronisées dans les deux sens avec la page web MultiACE, Charger / Décharger / Modifier couleur-matériau-quantité, séchage. Charger/Décharger par tête pour les utilisateurs sans ACE.
- **MakerWorld → U1** (dans Plus) : récupérer un modèle MakerWorld avec son profil d'impression, le convertir pour la U1 (4 couleurs maximum), le trancher **dans l'application** avec le moteur Snapmaker Orca intégré, aperçu 3D du fichier tranché tournable au doigt avec curseur de couches, miniature image dans le G-code, envoi et impression après confirmation « Plateau libre et propre ? ». **Couleurs avant impression** : chaque couleur du projet s'affecte à une tête T1-T4 précise (bobine ACE réelle affichée, avertissement si absente ou mauvaise matière) avant tranchage ; changer une tête sur un G-code déjà tranché impose de re-trancher. **Lumière** : allumée automatiquement au lancement d'une impression depuis l'application (désactivable dans Plus → Réglages).
- **Plus** : historique des impressions (suppression un par un, compteurs d'entretien préservés), entretien, alerte firmware paxx12 (releases et build de développement, sans installation automatique), **vérification des mises à jour de l'application**, photo caméra, timelapse activable, notifications d'impression activables, widgets caméra et Impression.

> ⚠️ **Slicer intégré expérimental — testé en impression par [@Brunofly51](https://github.com/Brunofly51), petites modifications à venir**
>
> Le tranchage dans l'application (MakerWorld → U1) reste **expérimental**. Le **19 décembre 2026**, il a été **testé en impression réelle par [@Brunofly51](https://github.com/Brunofly51)** : le parcours MakerWorld → conversion → tranchage dans l'application → impression est **fonctionnel** (première couche propre, vignette visible sur l'écran de la U1). De **petites modifications restent encore à apporter après son impression**.
>
> Le **multicolore (2 à 4 couleurs) n'a pas encore été testé en impression réelle**. Commence par une **petite pièce**, reste à côté de l'imprimante et **surveille la première couche**. Utilisation à tes risques : vérifie l'aperçu des couches avant d'envoyer, et en cas de doute, tranche avec ton slicer habituel sur ordinateur.

Testé en impression terminée par [@Brunofly51](https://github.com/Brunofly51) :

<img src="docs/bruno-romy.jpg" width="220" alt="Romy imprimé par Bruno">

Merci à [@pick-fly](https://github.com/pick-fly) qui participe aux améliorations, notamment la modification pour les gros fichiers MakerWorld qui ne passaient pas (conversion en flux des modèles lourds, v9.9).

## Sources et licence

Le moteur de tranchage intégré est le moteur Snapmaker Orca porté en Android par le projet libre « Your One Slicer for Android », sous licence **GNU AGPL-3.0**. Voir `LICENSE` et `SOURCES-AGPL.txt` pour le texte complet et les adresses des sources correspondantes au tag exact utilisé.

Ce dépôt contient les sources texte de U1 Home 9.9 (code Java, tests, profils, manifeste, script de construction). Les images binaires (`res/`) et la bibliothèque native du slicer (`jniLibs/`, binaire non modifié de la release v5.0.15 de Your One Slicer) ne sont pas dans ce dépôt : le connecteur utilisé pour la première publication n'accepte que des fichiers texte UTF-8. L'APK publié contient tout.

## Construire

`build.sh` construit sans Gradle ni Android Studio (JDK 17 + plateforme Android 35, téléchargés au besoin). La clé de signature et son mot de passe ne sont **pas** dans ce dépôt : fournis ton propre `multiace.keystore` et la variable d'environnement `KEYSTORE_PASS`. Une APK signée avec une autre clé ne s'installera pas par-dessus l'APK officiel de ce dépôt
