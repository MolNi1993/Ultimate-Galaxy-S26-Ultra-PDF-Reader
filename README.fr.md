<p align="center">
  <img src="docs/icon.png" width="112" alt="Icône de l'application Ultimate Galaxy S26 Ultra PDF Reader">
</p>

<h1 align="center">Ultimate Galaxy S26 Ultra PDF Reader</h1>

<p align="center">
  <b>Un lecteur PDF dans lequel le stylet surligne directement dans un mode lecture à mise en page fluide – et, tout autour, une boîte à outils complète pour annoter, signer, caviarder, modifier les pages et convertir.</b><br>
  Mode lecture · Surlignage au stylet · Annoter, signer, caviarder · Fonctionne hors ligne
</p>

<p align="center">
  <a href="LICENSE"><img alt="Licence : GPL-3.0-or-later" src="https://img.shields.io/badge/License-GPL--3.0--or--later-blue"></a>
  <img alt="Android 10+" src="https://img.shields.io/badge/Android-10%2B-3DDC84">
  <a href="../../releases/latest"><img alt="Version 48.0.0" src="https://img.shields.io/badge/Version-48.0.0-success"></a>
  <img alt="Internet uniquement pour la traduction et l'assistant IA" src="https://img.shields.io/badge/Internet-only%20for%20translation%20%26%20AI-lightgrey">
</p>

<p align="center">
  <a href="README.md">English</a> ·
  <b>Français</b> ·
  <a href="README.de.md">Deutsch</a> ·
  <a href="README.ru.md">Русский</a> ·
  <a href="README.zh.md">中文</a> ·
  <a href="README.hi.md">हिन्दी</a>
</p>

---

La plupart des applications PDF offrent soit un mode lecture confortable, soit le surlignage – mais dès que le texte est remis en page pour s'adapter à l'écran, le stylet ne fonctionne plus. Cette application a été écrite pour combler ce manque : le texte s'écoule comme dans un livre électronique, le stylet le surligne, et chaque surlignage est enregistré comme une annotation PDF ordinaire que tout autre programme PDF affiche au bon endroit. Autour de ce cœur s'est construit, au fil de 48 versions, un atelier PDF complet. Sur l'appareil, l'application s'appelle **PDF Reader Ultimate**.

**Téléchargement :** l'APK se trouve sur la [page des versions](../../releases/latest). Nécessite Android 10 ou une version ultérieure.

## Captures d'écran

<table>
  <tr>
    <td><img src="docs/screenshots/fr/01_reading.png" width="200" alt="Mode lecture avec des surlignages de plusieurs couleurs"></td>
    <td><img src="docs/screenshots/fr/02_page.png" width="200" alt="Vue page avec des formes, une zone de texte et des surlignages"></td>
    <td><img src="docs/screenshots/fr/03b_tool_help.png" width="200" alt="Explication intégrée de l'outil Surligneur"></td>
    <td><img src="docs/screenshots/fr/03_tools.png" width="200" alt="Liste de tous les outils avec une courte description"></td>
  </tr>
  <tr>
    <td align="center">Mode lecture : le stylet surligne le texte remis en page</td>
    <td align="center">Vue page : les mêmes surlignages, avec en plus des formes et du texte</td>
    <td align="center">Chaque outil s'explique lui-même</td>
    <td align="center">Aperçu de tous les outils</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/fr/04_pages.png" width="200" alt="Organisateur de pages avec couleurs par chapitre"></td>
    <td><img src="docs/screenshots/fr/05_outline.png" width="200" alt="Panneau du plan avec couleurs par chapitre"></td>
    <td><img src="docs/screenshots/fr/06_fill_sign.png" width="200" alt="Barre d'outils Remplir et signer en vue page"></td>
    <td><img src="docs/screenshots/fr/12_convert.png" width="200" alt="Boîte de dialogue de conversion de pages en Word"></td>
  </tr>
  <tr>
    <td align="center">Organiser les pages, colorées par chapitre</td>
    <td align="center">Plan (signets PDF)</td>
    <td align="center">Barre d'outils Remplir et signer</td>
    <td align="center">Conversion sur l'appareil</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/fr/07_start.png" width="200" alt="Écran d'accueil avec les fichiers récents"></td>
    <td><img src="docs/screenshots/fr/11_toolbox.png" width="200" alt="Boîte à outils avec les outils de document"></td>
    <td><img src="docs/screenshots/fr/09_settings.png" width="200" alt="Vue d'ensemble des paramètres"></td>
    <td><img src="docs/screenshots/fr/10_language.png" width="200" alt="Choix de la langue au premier démarrage"></td>
  </tr>
  <tr>
    <td align="center">Écran d'accueil</td>
    <td align="center">Boîte à outils</td>
    <td align="center">Paramètres avec recherche</td>
    <td align="center">Onze langues d'interface</td>
  </tr>
</table>

## Sommaire

- [Aperçu](#aperçu)
- [Deux vues pour chaque document](#deux-vues-pour-chaque-document)
- [Surlignage](#surlignage)
- [Barres d'outils](#barres-doutils)
- [Menu de sélection et menus rapides](#menu-de-sélection-et-menus-rapides)
- [Pages et structure du document](#pages-et-structure-du-document)
- [Exportation](#exportation)
- [Recherche, navigation et lecture à voix haute](#recherche-navigation-et-lecture-à-voix-haute)
- [Fichiers et écran d'accueil](#fichiers-et-écran-daccueil)
- [Traduction et assistant IA](#traduction-et-assistant-ia)
- [Modules complémentaires](#modules-complémentaires)
- [Paramètres](#paramètres)
- [Langues](#langues)
- [Confidentialité et autorisations](#confidentialité-et-autorisations)
- [Bon à savoir](#bon-à-savoir)
- [Installation](#installation)
- [Compiler depuis les sources](#compiler-depuis-les-sources)
- [Traductions](#traductions)
- [Licence](#licence)

## Aperçu

- **Mode lecture avec surlignage au stylet.** Le texte est remis en page pour l'écran ; le stylet surligne, le doigt fait défiler.
- **De véritables annotations PDF.** Surlignages, soulignements, textes barrés, notes, formes, champs de formulaire et signatures sont écrits dans le PDF de façon standard, et non dans un fichier annexe.
- **Plus de 60 outils répartis en douze barres d'outils**, toutes réorganisables, ancrables sur n'importe quel bord de l'écran ou remplaçables par vos propres barres.
- **Édition des pages et de la structure :** déplacer, pivoter, supprimer, extraire, insérer et rogner des pages ; modifier le plan ; fusionner des PDF ; pièces jointes, métadonnées, protection par mot de passe.
- **Véritable caviardage :** le texte noirci est supprimé du fichier.
- **Conversion sur l'appareil :** PDF vers Word, PowerPoint, Excel, JPG, PNG, PDF/A et HTML ; images vers PDF ; DjVu vers PDF.
- **Aides en ligne facultatives :** traduction du texte sélectionné et assistant IA qui répond aux questions sur le document avec des références de page. Rien n'est envoyé tant que vous ne les utilisez pas.
- **Hors ligne, sans publicité, sans compte, sans pistage, sans services Google Play.**
- **Onze langues d'interface,** une présentation au premier démarrage et une page d'aide intégrée.

## Deux vues pour chaque document

Un bouton dans la barre supérieure permet de passer d'une vue à l'autre. La position dans le document est conservée.

### Mode lecture

- L'application lit les caractères du PDF avec leurs positions, reconstruit les lignes et les paragraphes et reconnaît les titres, le corps du texte et les petits caractères. Le gras, l'italique, le texte en couleur, les encadrés et les passages barrés sont conservés.
- La police, la taille de police, l'interligne, les marges et la justification sont réglables ; le mode de couleur est clair, sombre ou sépia. Deux doigts modifient la taille de la police.
- Les images du PDF apparaissent à leur place dans le texte – en taille d'origine, ajustées ou sous forme de miniature dépliable – et s'ouvrent en plein écran avec zoom.
- Le mode lecture est préparé en arrière-plan avec un indicateur de progression, puis enregistré : un document s'ouvre ainsi instantanément la fois suivante.
- Corrections pour les PDF difficiles : espaces manquants entre les mots (fréquents dans les sorties LaTeX), PDF exportés depuis des applications de prise de notes, très gros livres numérisés.
- Les PDF sans couche de texte (simples numérisations) s'ouvrent directement en vue page.

### Vue page

- Les pages d'origine : page simple, double page, ou double page avec couverture ; défilement continu ou page par page ; zoom ; plein écran.
- Mode de couleur clair, sombre ou sépia également pour les pages.
- Les calques du PDF (groupes de contenu facultatifs) peuvent être affichés et masqués.
- Plusieurs documents restent ouverts dans des onglets. Les onglets survivent à un redémarrage de l'application et disposent d'une vue d'ensemble avec aperçus.

## Surlignage

Le surlignage fonctionne de la même manière dans les deux vues et produit les mêmes annotations.

- **Mode Trait :** tracez le stylet sur le texte et il est surligné aussitôt. Les limites de mots et la ponctuation sont incluses automatiquement.
- **Mode Poignées :** touchez un mot, touchez de nouveau pour la phrase, encore une fois pour le paragraphe ; faites glisser les poignées (avec une loupe) pour ajuster ; puis validez.
- **Sans stylet :** appuyez longuement sur un mot, ajustez la sélection, choisissez « Surligner ». Les appareils sans stylet sont détectés ; le doigt dessine alors tandis que deux doigts font défiler.
- Surlignage, soulignement, barré et soulignement ondulé dans n'importe quelle couleur et opacité ; quatre styles enregistrés par outil.
- Un surlignage de la même couleur fusionne avec son voisin ; une couleur différente recolore la zone de chevauchement.
- Le texte surligné est enregistré comme note de l'annotation, de sorte que les exportations et les autres programmes peuvent lister ce qui a été surligné.
- Toucher un surlignage ouvre son menu : couleur, type, note, copier, lecture à voix haute, rechercher, traduire, supprimer.
- La gomme supprime de nouveau les surlignages.
- **Bouton du stylet :** maintenez-le enfoncé ou appuyez brièvement pour déclencher une action de votre choix – gomme, défilement, copie, traduction, recherche web et autres.
- Rejet de la paume tant que le stylet est proche de l'écran.
- Les surlignages créés dans d'autres programmes PDF sont lus et peuvent être modifiés.

## Barres d'outils

La vue page (et, pour les outils de texte, le mode lecture) dispose de douze barres d'outils. Choisissez-en une à partir du titre en haut. Chaque barre d'outils est modifiable – ajouter, retirer et réordonner des outils –, ancrable en haut, en bas, à gauche ou à droite, et inversable en miroir. Vous pouvez créer vos propres barres d'outils ; « Favoris » rassemble vos outils les plus utilisés et « Toutes » affiche tout. Chaque outil mémorise quatre préréglages (styles), affichés dans une seconde barre tant que l'outil est actif.

### Annoter

- **Stylo intelligent :** un seul outil pour deux usages – un trait sur du texte devient un surlignage, un trait ailleurs reste un dessin.
- **Surligneur intelligent :** surligne le texte et fonctionne aussi sur les numérisations sans couche de texte.
- **Surligneur, souligner, barrer, soulignement ondulé.**
- **Surligneur à main levée :** un trait large et semi-transparent, indépendant du texte.
- **Note** (note adhésive) avec de nombreuses icônes et couleurs.
- **Texte libre** et **insérer du texte**, avec ou sans carte de saisie ; polices, taille, couleur, alignement.
- Repères **d'insertion / de remplacement de texte** pour la relecture.
- **Légende :** une zone de texte avec une flèche qui pointe vers un élément.
- **Gomme** pour des objets entiers et **gomme pixel** pour des parties d'un trait à main levée.

### Dessiner

- **Stylo** sensible à la pression ; l'épaisseur du trait et l'opacité changent en direct.
- **Rectangle, ellipse, polygone, nuage, ligne, flèche, polyligne.**
- Style de ligne plein, en pointillés ou bordure en nuage ; dix types d'extrémités de ligne ; couleur de remplissage.
- Chaque objet peut ensuite être sélectionné : déplacer, redimensionner, modifier le style, dupliquer, positionner au millimètre près.

### Remplir et signer

- **Signature :** dessinez-la ou saisissez-la ; les signatures enregistrées sont disponibles pour le document suivant.
- **Texte** pour les formulaires sans véritables champs, y compris du **texte avec espacement des caractères** pour les cases à une lettre par cellule.
- **Coche, croix, point.**
- **Date** avec calendrier et choix de formats de date.
- **Tampons :** tampons standard et les vôtres.
- Les champs de formulaire existants du PDF se remplissent directement.

### Préparer le formulaire

- Créez de véritables champs de formulaire (AcroForm) : **champ de texte, case à cocher, bouton radio, liste de choix** (déroulante ou liste) et **champ de signature**.
- **Détecter les champs de formulaire :** l'application repère les lignes d'écriture, les rangées en pointillés et les cases sur la page, et propose des champs correspondants.
- Les champs s'alignent sur les lignes de texte ; nom, apparence et options sont modifiables.

### Insérer

- **Image** depuis la galerie ou les fichiers.
- **Lien** vers une page web ou vers une page du document ; **lien texte** qui colore un texte existant et le rend cliquable.
- **Pièce jointe** (icône de trombone sur la page).
- **Enregistrer un audio** et l'associer à un endroit du document ; **bouton audio** qui lit un enregistrement intégré.
- **Appareil photo :** photographiez une page papier et insérez-la après la page actuelle.
- **Texte directement sur la page.**

### Mesurer

- **Distance, périmètre et surface** avec unité et échelle.

### Stylos

- Une barre d'outils de stylos et de surligneurs prêts à l'emploi, pour passer rapidement de l'un à l'autre en écrivant.

### Caviarder

- **Caviardage de texte, caviardage de zone, caviardage de page** et **caviardage par recherche** (toutes les occurrences d'un terme recherché en une fois).
- Les caviardages sont d'abord marqués et peuvent être vérifiés. Seul **Appliquer** supprime le contenu – le texte est alors effacé du fichier, et non simplement recouvert.

### Convertir

- **PDF vers Word, PowerPoint, Excel, JPG, PNG, PDF/A-2b et HTML,** pour toutes les pages ou une plage de pages.
- **Capture :** enregistrez un rectangle, une forme libre ou une image intégrée au format JPEG.
- Tout s'exécute sur l'appareil. Le texte, les titres, les mises en valeur et les images sont conservés ; les mises en page complexes sont simplifiées.

### Explication

- Une barre d'outils qui ne modifie rien : touchez un outil et une carte explique ce qu'il fait, comment l'utiliser, quels réglages il propose, un conseil, et dans quelles barres d'outils on le trouve.
- « Aperçu de tous les outils » liste chaque outil par barre d'outils avec une description d'une ligne.

## Menu de sélection et menus rapides

- Le texte sélectionné propose : copier, surligner, souligner, barrer, recherche web, caviarder, lecture à voix haute, rechercher dans le document, traduire, « Résumer (IA) », « Demander à l'IA » et envoi du texte vers une autre application.
- Le menu de sélection et le menu étendu (⋮) peuvent être composés librement – séparément pour la vue page et le mode lecture.
- Toucher une annotation ouvre un menu rapide : style, note, copier, dupliquer, position, supprimer.
- Une flèche d'annulation et une flèche de rétablissement couvrent tout : annotations, dessins, champs de formulaire, opérations sur les pages.

## Pages et structure du document

- **Organiser les pages :** miniatures avec annotations et couleurs par chapitre. Déplacer par glisser-déposer, pivoter, supprimer, dupliquer, extraire dans un nouveau PDF, insérer (pages vierges, pages d'un autre PDF, images), rogner et définir des étiquettes de page.
- **Plan (signets PDF) :** modifier l'arborescence, déplacer et imbriquer des entrées, couleurs par chapitre, trier, modèles de titres, destinations au milieu d'une page. Des chapitres entiers peuvent être exportés en PDF, supprimés avec leurs pages, ou voir leurs pages retirées.
- **Fusionner** plusieurs PDF avec un ordre libre et cinq façons de construire le plan commun.
- **Intégrer les annotations** (aplatir) et **réduire la taille du fichier.**
- **Pièces jointes :** lister, lire (audio), exporter, ajouter, renommer, trier et supprimer les fichiers intégrés.
- **Métadonnées :** afficher, modifier et supprimer, y compris XMP.
- **PDF sécurisé :** protection par mot de passe avec AES-256 ; modifier ou supprimer le mot de passe.
- Les **fichiers DjVu** s'ouvrent comme des PDF. Les **images** deviennent un PDF.
- Enregistrement automatique, copie de sauvegarde facultative et récupération des modifications non enregistrées après un plantage. Si le fichier est modifié par une autre application, il est rechargé.

## Exportation

- **Exporter les surlignages en PDF :** tous les passages surlignés d'un document dans un document à part, regroupés par chapitre, avec filtres de couleur, barres de couleur et options de mise en page – un extrait prêt à l'emploi de ce que vous avez marqué.
- Exporter les annotations sous forme de liste, exporter uniquement les pages annotées, exporter les pièces jointes.
- Exporter le texte du mode lecture en Word ou en HTML.
- Partager, imprimer et « Ouvrir avec » depuis le menu.

## Recherche, navigation et lecture à voix haute

- Recherche plein texte insensible à la casse et aux accents ; liste des résultats avec contexte ; historique des recherches.
- Aller à la page, signets personnels, panneau du plan, aperçu des pages.
- **Lecture à voix haute** avec le moteur vocal de l'appareil – hors ligne, avec choix de la langue et de la vitesse d'élocution.
- Garder l'écran allumé ; plein écran en touchant le milieu de la page.

## Fichiers et écran d'accueil

- Écran d'accueil avec **Récents**, **Favoris** (fichiers et dossiers), **Tous les fichiers** (liste ou grille, recherche, tri, filtre) et **Traités**.
- **Boîte à outils :** partez de la tâche plutôt que du fichier – afficher et commenter, signer, convertir en PDF, fusionner, extraire des pages et modifier les pages, diviser, remplir un formulaire, caviarder, intégrer les annotations, numéroter les pages, modifier le plan, exporter les pièces jointes, sécuriser, imprimer, métadonnées, plan automatique, interroger le document.
- Ouvrez des PDF depuis d'autres applications via « Ouvrir avec » ou « Partager ».

## Traduction et assistant IA

Les deux sont facultatifs et nécessitent une connexion Internet. Seul le texte est envoyé, jamais le fichier.

- **Traduire** le texte sélectionné dans l'application : Google Translate, DeepL ou Mistral, avec une chaîne de repli automatique ; langue cible au choix.
- **Assistant IA** avec votre propre clé API gratuite de Mistral ou de Google Gemini. Le fournisseur et le modèle sont choisis automatiquement ou fixés ; si un fournisseur refuse, l'autre prend le relais ; les messages d'erreur indiquent ce qui ne va pas.
  - **Interroger le document :** un panneau sur la moitié inférieure de l'écran ; portée au choix (document, chapitre, page, sélection) ; les réponses comportent des références de page sur lesquelles on peut toucher ; historique par document ; enregistrement d'une réponse sous forme de note.
  - **Résumer sous forme de note :** un chapitre, une section, une page ou le texte sélectionné – ou tous les chapitres d'un même niveau en une seule fois.
  - **Créer le plan automatiquement :** les titres sont reconnus hors ligne d'après la police et la numérotation ; l'IA peut éventuellement les mettre en ordre ; le résultat s'ouvre comme brouillon dans l'éditeur du plan.

## Modules complémentaires

Deux groupes de fonctions spécialisées sont désactivés après l'installation et peuvent être activés sous Paramètres › Personnalisation › Modules complémentaires.

- **Outils d'apprentissage des langues :** un surligneur de vocabulaire qui écrit la forme de base du mot surligné dans la note (pour le français, à partir d'une liste intégrée d'environ 250 000 formes de mots), un surligneur de citations qui enregistre le texte surligné lui-même, un surligneur d'expressions pour les locutions, la conversion de surlignages existants entre ces types, et des encadrés avec une **solution masquée** révélée en touchant – utile pour les cahiers d'exercices.
- **Envoyer le PDF à des applications d'IA :** transmettez le PDF ouvert, ou ses annotations, à ChatGPT, Claude ou Gemini avec une consigne que vous avez enregistrée.

## Paramètres

Les paramètres sont regroupés et consultables par recherche : Général · Personnalisation · Affichage · Onglets · Annotations · Plan · Stylet · Paramètres de partage · Traduire · Assistant IA · Lecture à voix haute · Journal de débogage. Un journal de débogage peut être écrit à la demande et reste sur l'appareil.

## Langues

Anglais, allemand, chinois (simplifié), hindi, espagnol, français, arabe, bengali, portugais (Brésil), russe et ourdou – environ 2 290 textes chacune. L'application démarre en anglais et demande la langue au premier démarrage ; elle peut être modifiée ensuite sous Paramètres › Général. Une présentation de cinq pages et la page d'aide (écran d'accueil › ⋮ › Aide et aperçu des fonctions) expliquent où se trouve chaque chose.

## Confidentialité et autorisations

- Sans publicité, sans compte, sans analyse d'usage, sans services Google Play.
- **Internet :** utilisé uniquement lorsque vous traduisez du texte, utilisez l'assistant IA ou recherchez une forme de mot. Seul le texte est envoyé.
- **Microphone :** uniquement pour « Enregistrer un audio ».
- **Accès à tous les fichiers** (facultatif) : uniquement pour l'explorateur de fichiers intégré. Sans cet accès, les fichiers sont ouverts via le sélecteur de fichiers du système.
- Les clés API que vous saisissez ne sont enregistrées que sur l'appareil.

## Bon à savoir

- Pas de reconnaissance de texte (OCR) : les PDF numérisés sans couche de texte n'ont pas de mode lecture.
- Les fonctions du stylet ont été développées pour le Galaxy S26 Ultra et son S Pen. L'application fonctionne sur d'autres appareils sous Android 10 ou version ultérieure, avec d'autres stylets et avec le doigt, mais y a été moins testée.
- Les traductions ont été réalisées avec une aide automatique et n'ont pas été relues par des locuteurs natifs. Les corrections sont les bienvenues – voir [tools/i18n/README.md](tools/i18n/README.md).
- Arabe et ourdou : les textes s'écrivent de droite à gauche ; la disposition des barres d'outils n'est pas inversée en miroir.
- Le texte que l'application écrit dans les pages PDF (tampons, en-têtes des exportations) apparaît en anglais pour les langues à écriture non latine, car les polices intégrées ne couvrent que l'écriture latine.
- La recherche de forme de base des outils d'apprentissage des langues n'existe que pour le français.
- Les conversions vers les formats Office simplifient les mises en page complexes.
- L'outil appareil photo prend des photos isolées avec l'application photo de l'appareil. Un scanner de documents avec détection des bords n'est pas inclus (voir Licence).
- Les commentaires dans le code source et le journal de débogage sont en allemand.

## Installation

Téléchargez l'APK depuis la [page des versions](../../releases/latest) et ouvrez-le sur l'appareil. Android demande une fois l'autorisation d'installer des applications depuis cette source.

## Compiler depuis les sources

Prérequis : JDK 17 ou version ultérieure, Android SDK (plateforme 35, build-tools 35.0.0), NDK 27.2.12479018 et CMake 3.22.1 pour la bibliothèque DjVu.

```
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # Robolectric tests
```

Pour une version de production signée, placez un keystore et un fichier `signing.properties` dans un dossier `signing/` à la racine du projet (Git l'ignore), puis exécutez `./gradlew :app:assembleRelease` :

```
storeFile=my-key.jks
storePassword=…
keyAlias=…
keyPassword=…
```

`edition.properties` définit le nom de l'application, l'identifiant d'application, la langue de démarrage, si la langue est demandée au premier démarrage, si les modules complémentaires démarrent activés, et si le scanner de documents des services Google Play est intégré (`playServicesScanner`, désactivé par défaut).

Le code est en Kotlin avec des vues Android : `core/` contient la logique PDF (mode lecture, annotations, pages, caviardage, formulaires, exportation), `io/` la session de document, les paramètres et les clients en ligne, `ui/` les écrans et les outils, `i18n/` la traduction à l'exécution. La lecture et l'écriture des PDF utilisent PdfBox-Android, les images de pages proviennent du moteur de rendu PDF d'Android, et les fichiers DjVu sont lus avec DjVuLibre (C++).

## Traductions

Les textes de l'interface sont écrits en allemand dans le code source et traduits à l'exécution à partir de tables situées dans `app/src/main/assets/i18n/`. La manière de corriger une traduction ou d'ajouter une langue est décrite dans [tools/i18n/README.md](tools/i18n/README.md).

## Licence

Copyright © 2026 les auteurs de PDF Reader Ultimate.

Ce programme est un logiciel libre : vous pouvez le redistribuer et/ou le modifier selon les termes de la **GNU General Public License** telle que publiée par la Free Software Foundation, soit dans la version 3 de la licence, soit (à votre choix) dans toute version ultérieure. Il est distribué dans l'espoir qu'il sera utile, mais SANS AUCUNE GARANTIE. Voir [LICENSE](LICENSE).

Il contient DjVuLibre (GPL-2.0-or-later), PdfBox-Android (Apache-2.0), les polices Liberation (SIL OFL 1.1) et une liste de formes de mots français (ODbL 1.0) ; les détails figurent dans [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Le scanner de documents des services Google Play est une bibliothèque propriétaire. Il ne fait donc partie ni de la version par défaut ni de l'APK publié. Les versions compilées avec `playServicesScanner=true` sont destinées à un usage personnel.

Samsung, Galaxy et S Pen sont des marques de Samsung Electronics Co., Ltd. Ce projet est indépendant et n'est ni affilié à Samsung ni approuvé par Samsung.
