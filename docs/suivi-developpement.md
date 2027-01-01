# Suivi du développement PIMSync

**Dernière mise à jour : 1er janvier 2027**

Ce document est la référence de l’avancement. Il est mis à jour à chaque livraison, avec le [journal des versions](../CHANGELOG.md).

## Résumé

PIMSync synchronise des contacts entre téléphones Android sans serveur : chaque téléphone écrit des opérations immuables dans son propre dossier, Syncthing-Fork réplique le dossier, et un synchroniseur relie le journal au compte Android **PIMSync**. Toutes les fiches du compte PIMSync sont synchronisées ; les autres comptes n'y entrent que par le déplacement ou l'import. La détection et la résolution des conflits de contacts fonctionnent ; la livraison du 16 novembre (APK 0.1.34) ajoute la fiabilité, la synchronisation régulière et les notifications ; elle reste à valider sur les téléphones.

## Validé sur deux téléphones

- Export d’un contact vCard vers le journal et lecture du contact répliqué.
- Compte PIMSync : création et modification de fiches de test, répliquées entre les appareils. La suppression n’a pas encore été validée de bout en bout.
- Détection d’un conflit de contact (même contact modifié sur les deux téléphones), affichage des deux versions avec leurs différences, résolution : le contact réapparaît sur les deux téléphones (APK 0.1.32).

## Livré le 16 novembre 2026 (APK 0.1.34), à valider

| Fonction | À vérifier sur les téléphones |
|---|---|
| Contact visible pendant un conflit | Après désinstallation/réinstallation avec un conflit ouvert, le contact reste présent après la première synchro. |
| Identifiant d’appareil `tel-xxxxxx` | Identifiant différent sur chaque téléphone après une installation neuve ; un identifiant enregistré est conservé. |
| Fichiers illisibles mis de côté | Message dans le résultat du sync ; la synchronisation continue. |
| Codec vCard corrigé | Un contact avec plusieurs types de téléphone et un libellé personnalisé garde ses types et libellés d’un téléphone à l’autre. |
| Bouton « Synchroniser maintenant » | La synchro démarre et le résultat s’actualise. |
| Synchronisation périodique (~15 min) | Une version déposée par Syncthing est prise en compte sans action, avec un délai pouvant dépasser 15 minutes. |
| Notification de conflit | Une notification à la détection ; aucune répétition au sync suivant ; elle disparaît après résolution ; un appui ouvre la liste. |

## Journal des essais et constats

- **9 novembre 2026** — Un même contact modifié sur deux téléphones : chaque téléphone garde sa version, sans alerte. Comportement attendu à l’époque : le synchroniseur ignorait l’état de conflit.
- **11 novembre 2026** — APK 0.1.32 : écran de conflit conforme (deux versions, deux champs différents) et avertissement dans le résultat du sync. Après désinstallation puis réinstallation sur les deux téléphones, le contact en conflit avait disparu de Contacts : la désinstallation supprime le compte et ses fiches, et le synchroniseur ne recréait pas les fiches en conflit. Après résolution, le contact est réapparu sur les deux téléphones.
- **12 novembre 2026** — La mise à jour de l’APK par-dessus l’ancienne version échoue de façon répétée, ce qui oblige à désinstaller. Cause probable : signature différente d’une compilation à l’autre (non confirmée). Aucune notification de conflit n’existait encore. Aucune synchronisation n’est déclenchée à l’arrivée d’un fichier Syncthing : seuls les boutons, un choix de résolution ou une modification dans Contacts la lancent (corrigé par la synchronisation périodique, à valider).
- **12 novembre 2026** — La version 0.1.33 a été compilée sans que le lot 1 soit sur GitHub (renommage de la branche en `feature/claude-dev`) : le numéro augmente à chaque exécution, il ne prouve pas la présence d’une fonction.
- **16 novembre 2026** — Lots 1 et 2 envoyés sur `feature/claude-dev` (commit `a7545da`) ; compilation 34 réussie, APK 0.1.34. Aucun résultat d’essai sur téléphone n’a été communiqué à ce jour.
- **8 décembre 2026** — Mise à jour de la documentation de suivi (README, CHANGELOG, ce document, étude d’architecture).
- **8 décembre 2026** — Cause des désinstallations forcées identifiée : clé debug conservée seulement par le cache GitHub Actions (par branche, expiré après 7 jours). Signature fixe par les secrets du dépôt livrée (APK 0.1.35, empreinte vérifiée par la CI), à valider. APK renommée `PIMSync-0.1.N.apk` et publiée en pré-version sur la page Releases (0.1.36).
- **30 décembre 2026** — APK 0.2.50 : ajouter un mot de passe à un agenda existant échoue (permission manquante, corrigé dans la 0.2.52, à valider). Réglée sur 15 minutes, la synchro automatique affichait 22 minutes : Android traite 15 minutes comme un minimum et exige une connexion réseau pour lancer ces synchros. Son fonctionnement réel sur le téléphone reste à constater.
- **30 décembre 2026** — APK 0.2.52 : ajout d’un mot de passe sur l’agenda existant « Club ciné » essayé par Greg, réussi. Demandes : pouvoir retirer un mot de passe, clarifier « Oublier » et les droits (codé, à valider).
- **30 décembre 2026** — APK 0.2.54 : « tout semble ok » (Greg), sans détail par fonction. Demande : choisir par cases à cocher ce qui est sauvegardé et restauré (codé, à valider).
- **30 décembre 2026** — Lot 0.3 essayé hors téléphone avec deux téléphones simulés (faux fournisseur Contacts, dont un avec l'ancien code) : mise à jour, versions mélangées, photo, modification pendant la synchro, fusion, déplacement depuis Google, 400 contacts. Défaut confirmé dans l'ancien code : la rue arrivait comme boîte postale sur l'autre téléphone. Reste à essayer sur de vrais téléphones.
- **31 décembre 2026** — Greg, APK 0.3.58 : « Déplacer vers PIMSync » d'un contact local fonctionne, mais la fiche d'appel est perdue ; ajoutée ensuite sur la fiche PIMSync, elle n'arrive pas sur l'autre téléphone. Cause : ligne `vnd.android.cursor.item/calling_card`, inconnue de PIMSync et donc ignorée. Corrigé pour toutes les données (`docs/donnees-contact.md`), essayé hors téléphone (deux téléphones simulés, dont un en 0.3.58). À vérifier sur téléphone : où Google range l'image.
- **31 décembre 2026** — Greg, APK 0.3.60 : la fiche d'appel n'arrive pas sur l'autre téléphone et disparaît dès sa création sur un contact PIMSync. Même échec en mode avion, sur un nouveau contact PIMSync et sur un contact local ; cela ne marche que sur un contact Google. Ni la synchro ni la déclaration du compte PIMSync ne sont en cause. De plus, la fiche ne contient qu'un numéro interne, l'image est dans l'appli Téléphone de Google ; elle ne peut pas être synchronisée. Le diagnostic de contact échouait (code de réponse partagé avec la restauration), corrigé.
- **31 décembre 2026** — Greg, APK 0.3.60 : sa photo d'écran montre un contact PIMSync avec photo de profil, pseudo, relation et favori. Il s'agit sans doute du second téléphone (Greg ne l'a pas précisé, à confirmer). Déplacement d'un contact vers PIMSync essayé ensuite : « Ça a fonctionné ».
- **31 décembre 2026** — Demande de Greg : masquer les comptes d'applications dans « Déplacer vers PIMSync », avec une option pour les afficher, à livrer dans la 0.4. Codé, à valider.
- **1er janvier 2027** — Greg : l'application recrée un répertoire « PIMSync » dans celui qu'il a préparé. Corrigé, à valider : le sous-dossier s'appelle « data », et un bouton renomme les anciens.
- **1er janvier 2027** — Greg, APK 0.4.66 ou antérieure : « Déplacer vers PIMSync » d'un événement Google fonctionne. Google Agenda ne permet pas ce changement de compte lui-même. Demandes : recherche, prochains événements en premier, choix de l'agenda d'arrivée, et signes 👥 dans Agenda et Contacts (codé, essayé sur téléphones simulés, à valider).
- **1er janvier 2027** — Greg, APK 0.4.68 : dans Google Contacts, un carré noir remplace le logo et les deux comptes s'appellent « Appareil et PIMSync ». Corrigé, essayé sur téléphones simulés, à valider : logo sans fond et type de compte à part, titré « PIMSync Commun ».
- **1er janvier 2027** — Greg, APK 0.4.68 : le libellé « 👥 Partagé » ajouté à la main disparaît, et un proche ne sait ni s'il peut modifier un contact, ni que sa modification est effacée. Codé, essayé sur téléphones simulés, à valider : le libellé partage ou arrête le partage, le libellé du proche dit « lecture seule » ou « modifiable », et une notification signale une modification annulée.

## Décisions

- Architecture hybride : application autonome, moteur indépendant, adaptateurs Android séparés (voir [l’étude](etude-davx5-architecture.md)).
- Résolution d’un conflit : une nouvelle opération écrite par `upsert` ou `delete`, qui joint tout l’historique ; l’état d’un conflit est recalculé depuis le journal, sans second stockage.
- Identifiant d’appareil : `tel-` + six derniers caractères de l’identifiant Android, modifiable (le numéro de série n’est pas lisible par une application ordinaire).
- Notification : une fois par nouveau conflit, jamais en double.
- Signature fixe de l’APK : clé conservée dans les secrets GitHub du dépôt (8 décembre 2026), jamais dans le code. L’ancien cache de la clé debug était propre à chaque branche et expirait après 7 jours sans usage.
- Écran principal : proposition A choisie le 11 décembre 2026 (accueil en tableau de bord + onglets Journal et Réglages ; outils de test rangés dans Réglages).
- Export .vcf : tous les comptes par défaut (choix de Greg le 11 décembre 2026), ou PIMSync seul selon le réglage, en lecture seule.
- Sauvegarde automatique (30 décembre 2026) : une archive datée par appareil, hors du dossier Syncthing, 5 gardées. Mot de passe facultatif ; sans lui, tout est en clair, agendas privés déverrouillés compris (choix de Greg). Une restauration écrit de nouvelles opérations et n'efface rien ; le contenu de la sauvegarde (automatique ou immédiate) et celui de l'export se règlent séparément (demande de Greg) ; les contacts d'autres comptes ne reviennent jamais dans leur compte, ils sont copiés dans PIMSync si l'utilisateur les coche.
- Réglages (1er janvier 2027, demandes de Greg) : 5 lignes ouvrant chacune sa fenêtre ; imports et exports ensemble, seulement dans Réglages ; activation et gestion des agendas dans les onglets.
- Dossier choisi (1er janvier 2027) : les fichiers vont dans un sous-dossier « data » (choix de Greg), annoncé avant le choix du dossier (demande de Greg). L'ancien sous-dossier reste lu ; le ranger est toujours une action de l'utilisateur, car une version antérieure ne verrait plus les données.
- Branche de développement : `feature/claude-dev`.

## Feuille de route

| Priorité | Élément | État |
|---|---|---|
| 1 | Valider sur les deux téléphones les lots 1 et 2 (APK 0.1.34) | À faire |
| 2 | Signature fixe de l’APK (clé conservée dans les secrets du dépôt) pour mettre à jour sans désinstaller | Livré le 8 décembre, à valider (deux APK successives installées par-dessus) |
| 2 bis | Importer ou déplacer des contacts Google, SIM ou .vcf vers PIMSync (l’appli Contacts ne le permet pas vers un compte tiers) | Codé le 8 décembre sur `claude/project-thread-83b2rg`, pas encore publié |
| 2 ter | Conflits : afficher les champs différents au moment du choix ; accueil avec résumé de configuration ; sync au redémarrage ; exemption de veille | Codé le 8 décembre (PR 1), pas encore publié |
| 2 quater | Nouvel écran principal à onglets (proposition A), écran « Déplacer vers PIMSync », export .vcf manuel et automatique, raccourcis de l'icône | Codé le 11 décembre sur `claude/project-thread-cl99tp` (au-dessus de la PR 1), pas encore publié |
| 3 | Adresses : corriger le décalage rue / boîte postale / quartier dans le mappage Android | Codé le 30 décembre sur `claude/project-thread-dpt0nd`, à valider : lecture corrigée, adresses déjà décalées remises en ordre |
| 4 | Photos des contacts : les prendre en charge dans le codec et ne plus les effacer | Codé le 30 décembre, à valider : 400 pixels au plus ; surnom, relations, messagerie, autres dates et types de numéro aussi gardés |
| 5 | Lectures SAF : lire le journal une fois par synchronisation et garder un index | Codé le 30 décembre, à valider : une lecture par synchro, index gardé entre deux ouvertures |
| 6 | Verrou entre la synchronisation automatique et les écrans | Codé le 30 décembre, à valider (`JournalLock`) ; une fiche modifiée pendant la synchro n'est plus écrasée |
| 7 | Fusion champ par champ dans l’écran de conflit | Codé le 30 décembre, à valider (bouton « Combiner… ») |
| 8 | Lever la limite `pimsync-test-*` pour de vrais contacts | Codé le 30 décembre, à valider. Ce n'était qu'un préfixe interne, donné à toute fiche du compte PIMSync ; il est gardé à l'écriture pour les anciennes versions, `pimsync-contact-*` est déjà lu |
| 8 bis | Synchroniser toutes les données d'un contact Android (sauf l'image des fiches d'appel, hors d'accès) et ne jamais supprimer un original mal copié | Codé le 31 décembre sur `claude/project-thread-dpt0nd`, à valider |
| 8 ter | Partage avec les proches : dossier Commun, lecture seule, mots de passe de modification | Codé le 31 décembre sur `claude/project-thread-m9hd10`, à valider : à essayer avec un second dossier Syncthing |
| 9 | Étendre aux événements iCalendar, puis aux tâches | Agenda codé le 11 décembre sur `claude/project-thread-8hzni1` (calendrier PIMSync, synchro du journal, onglet Agenda, import/déplacement/export .ics), pas encore publié ; tâches à faire |
| 9 bis | Plusieurs agendas, mode par appareil, agenda privé chiffré, anniversaires (version 0.2) | Codé le 12 décembre sur `claude/project-thread-8hzni1`, à valider |
| 9 ter | Interface : onglet Contact, écran des agendas, réglages regroupés, fréquence de synchro, mot de passe après création, icône | Codé le 30 décembre sur `claude/project-thread-s1eapr` (au-dessus de la PR 3), à valider |
| 9 quater | Sauvegarde en archive (mot de passe facultatif, restauration), état de la synchro automatique | Codé le 30 décembre sur `claude/project-thread-s1eapr`, à valider |
| 10 | Chiffrement au repos des fichiers du journal | À décider |
| — | CI : le workflow n’exécute que les tests du moteur ; ajouter les tests du codec vCard (`:app:testDebugUnitTest`, sans bloquer l’APK) | À faire |

### Versions prévues (décidé avec Greg le 12 décembre 2026)

- **0.2** : agenda complet (calendrier synchronisé, plusieurs agendas, privé, anniversaires, .ics), puis validation sur deux téléphones.
- **0.3** : fiabilité et vrais contacts (priorités 3 à 8 : adresses, photos, index SAF, verrou, fusion, fin de `pimsync-test-*`).
- **0.4** (contenu choisi par Greg le 31 décembre 2026) : dossiers **Personnel** et **Commun** avec Syncthing, voir ci-dessous ; comptes d'applications masqués et diagnostic réparé. Codé, à valider.
- **Juste après** : tâches (VTODO, compatibles Tasks.org).
- **0.5** : Google Drive pour Personnel et Commun, avec mot de passe de lecture facultatif. À étudier : l'appli Drive Android ne garde pas de copie locale et ne laisse pas choisir un dossier entier (API Drive dans PIMSync, ou appli de synchro type FolderSync).
- **Ensuite** : chiffrement de tout le journal, publication depuis `main`.

### Personnel et Commun (modèle décrit par Greg le 30 décembre 2026, codé le 31, à valider)

- **Personnel** : un dossier par utilisateur, pour synchroniser ses propres appareils. C'est le dossier unique actuel, gardé tel quel (même journal, mêmes identifiants).
- **Commun** : un second partage Syncthing, distinct et hors de Personnel, choisi à part dans PIMSync, où chacun publie une copie tenue à jour des contacts et des agendas qu'il partage.
- **Lecture seule par défaut** : PIMSync ignore toute opération qui ne vient ni du propriétaire ni d'une personne ayant le mot de passe de modification. Le mode « lecture seule » actuel est un réglage local et n'y suffit pas.
- **Mot de passe de modification** (principe validé par Greg le 30 décembre 2026) : un par agenda partagé, un par personne pour l'ensemble de ses contacts. Une paire de clés par élément protégé, clé privée chiffrée par le mot de passe, clé publique lisible par tous. Chaque opération est signée, et ceux qui n'ont pas le mot de passe peuvent quand même vérifier la signature. Les opérations non autorisées sont écartées avant le moteur.
- **Mot de passe de lecture** : pour un agenda protégé, c'est son propre mot de passe, et un réglage dit s'il permet aussi de modifier (choix de Greg le 1er janvier 2027). Pour les contacts : pas fait, utile surtout avec Google Drive.
- **Ne plus partager** : retire l'élément à la prochaine synchro des autres ; l'historique du dossier et les copies déjà faites restent.
- **Doublons** : contact reconnu au numéro ou à l'e-mail, une seule fiche affichée (la sienne d'abord), sans fusion.
- **Un fichier illisible dans Commun ne doit pas bloquer la synchro de Personnel** (aujourd'hui, un fichier incomplet arrête tout le journal).
- **Passage** : Commun démarre vide, on y publie seulement ce qu'on coche ; aucun fichier existant n'est déplacé ni supprimé. Le dossier actuel n'est partagé qu'entre les appareils de Greg (confirmé le 30 décembre 2026) : aucun proche n'a reçu son historique.

- **Notes** : non partagées par défaut (choix de Greg le 31 décembre 2026), un réglage permet de les partager toutes.

Dans le code (0.4) :

- Journal de Commun : `data/devices/c-<hasard>/operations` dans le dossier choisi. Chaque opération porte une signature ECDSA P-256 et les opérations de Personnel dont elle vient (`proof.sources`). Un appareil qui ne les a pas encore reçues attend au lieu de republier une version ancienne.
- Personnel garde l'identité (`pimsync-commun-identity`, avec la clé privée) et les cases cochées (`pimsync-share-*`) : tous les appareils d'une personne signent pareil.
- Un proche qui a le mot de passe peut ajouter, modifier et supprimer des événements, et modifier des contacts, mais pas retirer un contact du partage.
- Agenda protégé (`SharedCalendar.isPrivate`) : publié avec le sel et le témoin de Personnel ; nom, couleur et événements chiffrés avec la même clé. S'il est modifiable, la clé privée de modification est chiffrée avec cette clé (`EditLock.usesReadKey`). Un appareil du propriétaire sans le mot de passe ne publie rien.
- La case cochée retient si l'agenda était protégé (`ShareMark.protected`). Si cela ne correspond plus, l'agenda n'est plus partagé : rien de protégé ne part en clair sans un nouvel accord.
- Droit par contact : la case (`ShareMark.editable`, `ShareMark.notes`) est dans Personnel ; un contact en lecture seule porte la ligne `X-PIMSYNC-READONLY:1`, signée par le propriétaire, et `SharedJournal` refuse alors les modifications des proches. Le mot de passe reste un par personne.
- Limites : qui connaît le mot de passe garde ce qu'il a déjà lu ; le nombre d'événements et l'heure des modifications restent visibles ; un mot de passe court peut être deviné par quelqu'un qui a le dossier.

## Questions ouvertes

- La notification peut-elle suffire sans notification périodique plus fréquente, compte tenu du délai minimal de 15 minutes d’Android ?
- Faut-il conserver l’identifiant modifiable à la main, ou le figer après la première ouverture ?

## Procédure de livraison

1. Préparer le lot, vérifier les tests du moteur.
2. Envoyer les fichiers sur `feature/claude-dev` en un seul commit pour ne lancer qu’une compilation.
3. Vérifier le run GitHub Actions, télécharger `PIMSync-0.1.N.apk` depuis la page Releases, installer sur les deux téléphones.
4. Noter les résultats dans le journal des essais et mettre à jour [CHANGELOG.md](../CHANGELOG.md), y compris le numéro de version testé.
