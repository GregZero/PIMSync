# PIMSync — consignes pour Claude Code

Application Android (prototype) qui synchronise des contacts entre téléphones **sans serveur** : chaque téléphone écrit des opérations immuables dans son propre dossier, Syncthing-Fork réplique le dossier, un synchroniseur relie le journal au compte Android « PIMSync ». L'application ne contient pas Syncthing et ne le pilote pas.

L'utilisateur parle français : réponses, textes de l'interface, messages de commit et documentation en français.

## Lire en premier

1. `docs/suivi-developpement.md` : état, essais, décisions, feuille de route (référence de l'avancement).
2. `CHANGELOG.md` : journal des livraisons.
3. `docs/etude-davx5-architecture.md` : choix d'architecture (hybride, pas de fork DAVx⁵).

Ne lis pas tout le dépôt par défaut : va au fichier utile.

## Structure

- `engine/` : Kotlin pur, sans Android, tests JUnit 5 (`fr.pimsync.engine`). Opérations, vecteurs de version, conflits, politiques (mise à l'écart de fichiers, alertes, choix de la version affichée).
- `app/` : application Android (`fr.pimsync.prototype`). `MainActivity`, `PimSyncContactsSyncAdapter` (synchro Contacts), `SafOperationStore` (journal via SAF), `VCardCodec`, `VCardFileImport` (lecture des .vcf 2.1/3.0 reçus), `ContactImportUi`, `ContactMoveActivity` et `VCardImportActivity` (import vers PIMSync), `AppAccounts` (comptes d’applications, masqués dans « Déplacer »), `ContactExport` (export .vcf), `ContactInspector` (diagnostic : contenu technique d’un contact, sans les valeurs), agenda : `ICalendarCodec` (iCalendar), `PimSyncCalendar` (fournisseur Agenda), `PimSyncCalendarSyncAdapter`, `CalendarImport` (import .ics, déplacement), `CalendarExport` (export .ics), `CalendarBook` (agendas `pimsync-calendar-*`, chiffrement des agendas privés, charge utile), `CalendarSettings` (mode par appareil, clés), `CalendarManagerActivity`, `CalendarProtection` (ajout et retrait du mot de passe d’un agenda existant), `BirthdayCalendar`, `Backup` (sauvegarde automatique, mot de passe scellé), `BackupSources` (éléments cochés, autres comptes et agendas), `BackupArchive` (format .zip), `BackupRestore` (ce qu’une restauration écrit), `BackupUi`, partage avec les proches : `SharedKeys` (signature, mot de passe de modification), `SharedModel` (noms et contenus des objets), `SharedJournal` (opérations signées acceptées), `SharedPublisher` (Personnel vers Commun et retour), `SharedInbox` (reçu, doublons), `CommonFolder` (dossier, synchro), `SharedCalendarSync`, `LostEditNotifier` (modification d’un proche non gardée), `SharedActivity`, `SharedContactsActivity`, `OperationJson` (format des fichiers du journal), `UiKit` (éléments d’interface), `ContactConflictsUi`, `ConflictNotifier`, `PimSyncSchedule`, `Busy` (chenillard : lancer tout travail de fond par `Busy.thread`), `DeviceIdentity`. Tests unitaires JUnit 4 dans `app/src/test`.
- Journal : `data/devices/<identifiant>/operations/*.json` dans le dossier SAF Personnel ; `data/devices/c-<32 hexadécimaux>/operations/*.json` dans le dossier Commun. Jusqu’à la 0.4.62, `data` s’appelait `PIMSync` ou `PIMSync-Commun`, toujours lus (`SafOperationStore`) ; `FolderTidy` les renomme à la demande de l’utilisateur.

## Compilation et tests

- Versions : Kotlin 2.0.21, Gradle 8.9, Java 17, AGP 8.7.3, compileSdk 35, minSdk 23.
- Moteur : `gradle :engine:test`. Codec vCard : `gradle :app:testDebugUnitTest` (la CI ne l'exécute pas encore).
- L'APK se compile par la CI GitHub (`.github/workflows/android-build.yml`, qui lance `:engine:test :app:assembleDebug`). Ne suppose pas qu'un SDK Android est disponible en local. L'APK s'appelle `PIMSync-0.4.N.apk` ; chaque compilation signée de `feature/claude-dev` ou d'une branche `claude/*` la publie en pré-version `v0.4.N` sur la page Releases.
- Version affichée : `0.4.<numéro d’exécution CI>` (0.3 les 30 et 31 décembre 2026, 0.2 du 12 au 30 décembre 2026, 0.1 avant). Elle augmente à chaque exécution et ne prouve pas la présence d'une fonction.

## Règles de conception à ne pas casser

- L'horloge murale des téléphones ne décide jamais du gagnant : les conflits reposent sur les vecteurs de version. `createdAtMillis` est informatif.
- L'état de conflit est recalculé depuis le journal (`inspectAll`) : pas de second stockage.
- On résout un conflit en écrivant une nouvelle opération (`engine.upsert` ou `engine.delete`) qui joint tout l'historique. `upsertFromBase` ne résout pas un conflit.
- Le journal est append-only : ne jamais supprimer ni modifier une opération existante.
- Chaque téléphone n'écrit que dans son propre dossier. Deux appareils ne doivent jamais partager le même identifiant ; un identifiant déjà enregistré n'est jamais changé.
- Un fichier incomplet ou d'un schéma plus récent bloque l'écriture ; un fichier complet mais inutilisable depuis plus de 10 minutes est mis de côté.
- Périmètre : toutes les fiches du compte PIMSync (objets `pimsync-test-*`, préfixe historique gardé à l'écriture pour les versions antérieures à la 0.3 ; `PimSyncObjects.isContact`). Agenda : tous les événements du calendrier PIMSync (objets `pimsync-event-*`, décidé le 11 décembre 2026) ; les autres agendas ne sont lus que par le déplacement et l'export lancés par l'utilisateur. Ne jamais lire ni modifier les contacts Google, SIM ou appareil, sauf par l'import que l'utilisateur lance lui-même (`ContactImportUi`, décidé le 8 décembre 2026) : il lit les contacts qu'il coche et ne supprime l'original que s'il choisit « Déplacer », après la copie. Exception aussi : l'export .vcf (`ContactExport`), en lecture seule, couvre tous les comptes si le réglage « Contenu » le demande (décidé le 11 décembre 2026). Données de test fictives (`example.invalid`).
- Commun : rien n’y part sans une case cochée. Un agenda protégé n’y part que chiffré ; retirer son mot de passe arrête son partage (`ShareMark.covers`). Une opération sans signature valable du propriétaire, ou de son mot de passe de modification, est ignorée. Une erreur dans Commun ne bloque jamais Personnel. Ce qui vient des proches reste dans le compte « PIMSync Commun », de type `fr.pimsync.prototype.commun` (type de PIMSync jusqu’à la 0.4.68, vidé puis retiré par `CommonFolder.dropLegacyAccount`).
- Aucun secret ni clé dans le dépôt.

## Pièges connus

- Désinstaller l'application supprime le compte PIMSync et ses fiches locales (la synchro les recrée depuis le journal). La signature est fixée par les secrets `PIMSYNC_KEYSTORE_BASE64` et `PIMSYNC_KEYSTORE_PASSWORD` (alias `pimsync`) ; sans eux, l'APK de la CI a une clé temporaire et ne s'installe pas par-dessus.
- Aucun événement n'arrive quand Syncthing dépose un fichier : la synchro vient des boutons, d'une modification dans Contacts ou de la synchro périodique (réglable par téléphone dans `PimSyncSchedule`, 15 min par défaut, Android peut retarder et exige une connexion réseau).
- Format des fiches : `X-PIMSYNC-FORMAT:3`. Un champ ajouté demande un nouveau numéro de format et sa reprise dans `ContactPayload.complete`, sinon un téléphone resté en arrière l’efface partout. Favori et numéro par défaut : absents = « jamais dit », pas « retiré ».
- Fiche d’appel de Google : la ligne `calling_card` ne porte qu’un identifiant de l’appli Téléphone, pas l’image ; non synchronisable (`VCardCodec.isPortable`).
- Contenu binaire d’une ligne supplémentaire : fichiers `devices/<identifiant>/images/<sha256>.bin`, cités par la fiche (`ContactBlob`), écrits avant l’opération. SYNC2 `3w:` = image pas encore arrivée.
- Lire une fiche du journal par `ContactPayload.read`, jamais par `VCardCodec.decode` seul : les versions antérieures à la 0.3 (sans ligne `X-PIMSYNC-FORMAT`) décalaient les adresses et perdaient photo, surnom et types de numéro.
- `SYNC1` d'une fiche : version du journal ; `SYNC2` : format connu de ce téléphone (`2:`, `3:`) et empreinte de la vignette, pour ne pas recompresser une photo inchangée.
- Signes de partage (👥 dans le nom affiché d’un agenda, libellé « 👥 Partagé » d’un contact, repéré par `Groups.SYNC1`) : posés par la synchro sur ce téléphone, jamais dans le journal, chez les proches ni dans un export. `RawContacts.SYNC3` retient le groupe où PIMSync a rangé la fiche : l’écart avec le libellé est un geste de l’utilisateur (partager, arrêter). Toute réécriture des lignes d’une fiche remet `SYNC3` à null dans le même lot.
- Google Contacts remplit l’icône de compte d’une seule couleur (elle doit rester sans fond) et titre un compte du libellé de son type, pas de son nom.
- Non synchronisés, car propres au téléphone : sonnerie, SIM préférée, position des favoris, lignes citant une adresse `content://`. Inventaire : `docs/donnees-contact.md`.
- Toute écriture au journal passe par `JournalLock.write`, avec un `SnapshotStore` par action.

## Méthode de travail

- Branche de développement : `feature/claude-dev`. Ne pas toucher à `main` sans demande. Une demande de fusion se fait par *pull request*.
- Un seul commit par lot pour ne lancer qu'une compilation ; `[skip ci]` dans le message pour les commits de documentation seule.
- À chaque livraison : mettre à jour `CHANGELOG.md` (version d'APK testée) et `docs/suivi-developpement.md` (journal des essais, feuille de route). Ne marquer « validé » que ce que l'utilisateur a essayé sur ses téléphones.
- Ajouter des tests pour toute logique du moteur ou du codec.
- L'utilisateur veut économiser ses crédits : demande avant toute action coûteuse (grande exploration, nombreuses compilations), lis des extraits plutôt que des fichiers entiers.
- Si tu n'as pas pu compiler ou tester quelque chose, dis-le explicitement.
