# Journal des versions PIMSync

Le numéro de version Android est `0.1.<numéro d’exécution GitHub Actions>`. Il augmente à chaque exécution du workflow, quel que soit le contenu : il identifie l’APK installée mais ne désigne pas une fonctionnalité. Chaque livraison ci-dessous indique donc le commit ou la date, et la version de l’APK lorsqu’elle a été testée.

Légende : **validée** = essayée sur deux téléphones ; **à valider** = livrée mais pas encore essayée sur les téléphones.

## Partager depuis l'appli Contacts, logo et compte « PIMSync Commun » (1er janvier 2027, à valider)

- **Libellé « 👥 Partagé »** : l'ajouter à un contact PIMSync dans l'appli Contacts le partage en lecture seule à la synchro suivante, l'enlever arrête le partage (demande de Greg). « Modifiable » et « Complet » se règlent toujours dans PIMSync, et un contact déjà partagé garde son réglage.
- Supprimer le libellé entier n'arrête aucun partage : il est refait. Le libellé existe dès que le partage est réglé, même sans contact partagé.

Retours de Greg sur la 0.4.68 : un carré noir à la place du logo et deux comptes PIMSync dans « Choisissez où enregistrer ce contact ».

- **Chez le proche** : le libellé du contact dit « Partagé par Greg · lecture seule » ou « Partagé par Greg · modifiable ». Il passe à « modifiable » une fois le mot de passe de modification saisi sur son téléphone.
- **Modification annulée** : une notification donne au proche le nom du contact et la raison (lecture seule, mot de passe pas saisi, suppression, note non partagée). Rien si seul un réglage du téléphone a changé.
- **Logo du compte** : sans fond, flèches et « PIM ». Google Contacts remplit l'icône d'une seule couleur, ce qui changeait le logo de l'application en carré noir.
- **« PIMSync Commun »** a son propre type de compte, donc son propre titre : « Appareil et PIMSync Commun ». Il reste visible même vide (choix de Greg). À la première synchro, ce que contenait l'ancien compte passe dans le nouveau, modifications non envoyées comprises, puis l'ancien disparaît.
- Un contact créé par erreur dans « PIMSync Commun » passe dans « PIMSync » à la synchro suivante, **sans être partagé**. Avant, il l'était, en lecture seule et sans la note.

## Signes de partage et déplacement d'événements (1er janvier 2027, APK 0.4.68, à valider)

- **Déplacer vers PIMSync** (agenda) : recherche par titre, prochains événements en premier, choix de l'agenda PIMSync d'arrivée parmi ceux qui sont modifiables sur ce téléphone.
- **👥 à côté du nom** dans l'appli Agenda du téléphone : agenda partagé avec les proches, cumulable avec 🔒. Affichage seul : le nom synchronisé et celui que voient les proches ne changent pas.
- **Libellé « 👥 Partagé »** sur les contacts partagés, dans l'appli Contacts. Il reste sur ce téléphone : ni journal, ni proches, ni export. L'ajouter ou le retirer à la main ne change pas le partage, la synchro le remet en accord.
- Le compte PIMSync porte le logo de l'application dans les réglages Android. Les applications Google dessinent elles-mêmes la pastille « P » : PIMSync ne peut pas la changer.
- Déplacement d'un événement Google vers PIMSync (0.4.66 et avant) : essayé par Greg, réussi.

## Partage réglé élément par élément (1er janvier 2027, APK 0.4.66, à valider)

Demandes de Greg.

- **Contacts partagés** : la liste des contacts PIMSync, avec un petit bouton à 4 positions chacun : non partagé, lecture seule, modifiable, complet (modifiable, avec la note). « Sélectionner plusieurs contacts » affiche des coches, puis le même bouton règle d'un coup les contacts cochés.
- Un seul mot de passe de modification pour tous les contacts « Modifiable » et « Complet ». Il est demandé la première fois et se règle dans la fenêtre « Contacts partagés ». Un contact en lecture seule ne se modifie pas, même avec ce mot de passe.
- **Agendas partagés** : une sous-fenêtre, avec le même bouton à 3 positions. 🔒 signale un agenda avec mot de passe.
- Ce que veut dire chaque bouton est expliqué dans « Aide et diagnostic ».
- **Partages existants** : rien ne change tant qu'on n'y touche pas. L'interrupteur commun « Avec leurs notes » disparaît.
- Tous les téléphones doivent avoir cette version : la 0.4.64 et les précédentes ignorent le réglage par contact.
- Essayé avec des téléphones simulés. Pas encore essayé sur de vrais téléphones.

## Partager un agenda protégé par mot de passe (1er janvier 2027, APK 0.4.64, à valider)

Retour de Greg : il fallait retirer le mot de passe d'un agenda pour le partager. Son choix : un seul mot de passe, et un réglage pour la modification.

- Un agenda protégé se partage **chiffré**, sans retirer son mot de passe. Les proches voient qu'un « Agenda protégé » existe, mais ni son nom ni ses événements, tant qu'ils n'ont pas saisi son mot de passe, une fois par téléphone.
- **« Modifiable par mes proches »** : désactivé au départ, le mot de passe permet seulement de lire. Activé, il permet aussi de modifier.
- **Fenêtre Partage regroupée** (demande de Greg) : mes contacts, mes agendas (une carte par agenda), ce que je reçois (une carte par personne), réglages du partage. Toutes les lignes restent visibles, grisées quand elles ne servent pas encore. « Modifiable par mes proches » est le même interrupteur partout.
- **Ajouter un mot de passe** à un agenda déjà partagé est possible (8 caractères au moins) : il reste partagé, chiffré. Ce qui avait déjà été partagé en clair reste dans l'historique du dossier.
- **Retirer le mot de passe** arrête le partage : le contenu ne part en clair que si on le repartage.
- Un agenda sans mot de passe garde l'ancien fonctionnement : lisible par tous dans Commun, avec un mot de passe de modification facultatif.
- Tous les téléphones, ceux des proches compris, doivent avoir cette version. La 0.4.62 affiche un agenda protégé vide et, sur un autre téléphone du propriétaire, le retire du partage à chaque synchro.
- Essayé avec des téléphones simulés. Pas encore essayé sur de vrais téléphones.

## Réglages réorganisés (1er janvier 2027, APK 0.4.64, à valider)

Demandes de Greg.

- Réglages devient une liste de 5 lignes, chacune avec sa fenêtre : Synchronisation, Partage, Import / export, Sauvegarde, Aide et diagnostic. Le bouton Retour d'Android revient à la liste.
- « Dossier Commun » devient « Partage » et ouvre la fenêtre de partage. S'il manque un réglage, un message dit lequel.
- Imports et exports .vcf et .ics sont ensemble, dans Réglages seulement. « Déplacer vers PIMSync » reste dans les onglets.
- L'activation des contacts et de l'agenda se fait dans leur onglet, par le bouton principal. Il propose d'abord le dossier Personnel s'il manque, et revient si le compte ou l'autorisation a été retiré dans Android.
- « Gérer les agendas » n'est que dans l'onglet Agenda.

## Sous-dossier « data » dans le dossier choisi (1er janvier 2027, APK 0.4.64, à valider)

Retour de Greg sur les dossiers : il prépare un dossier « PIMSync », et l'application en recréait un à l'intérieur.

- Le sous-dossier créé dans le dossier choisi, Personnel ou Commun, s'appelle maintenant « data » (choix de Greg).
- Un message l'annonce avant le choix : « Choisis un dossier ou crée-le ». Si le dossier contient déjà autre chose, une confirmation est demandée.
- **Dossiers existants** : ils continuent de fonctionner, les deux noms sont lus. « Ranger le dossier » renomme l'ancien sous-dossier en « data ». À faire depuis un seul téléphone, quand tous ont cette version : la 0.4.62 et les précédentes ne trouveraient plus les données.
- **Dossier neuf** : tous les téléphones doivent avoir cette version, pour la même raison.
- Personnel et Commun ne peuvent pas être confondus : chacun refuse un dossier qui contient le journal de l'autre.
- Essayé avec des téléphones simulés, y compris un rangement pendant que l'autre téléphone écrit encore dans l'ancien emplacement. Pas encore essayé sur de vrais téléphones.

## Version 0.4 : dossiers Personnel et Commun (31 décembre 2026, APK 0.4.62, à valider)

- **Deux dossiers** : le dossier actuel devient « Personnel », sans rien déplacer. « Commun » est un second dossier Syncthing, facultatif, choisi dans « Partager avec mes proches ». PIMSync refuse un dossier Commun placé dans Personnel, et l'inverse.
- **Partager** : on coche des contacts et des agendas. Une copie part dans Commun et reste à jour. Décocher la retire chez les proches à leur prochaine synchro ; l'historique du dossier et les copies déjà faites restent.
- **Lecture seule par défaut** : un changement fait sans autorisation est annulé à la synchro suivante. Un mot de passe de modification (8 caractères au moins) peut être donné : un par agenda, un par personne pour tous ses contacts. Les changements d'un proche reviennent dans Personnel ; deux changements croisés donnent un conflit à régler, rien n'est perdu.
- **Reçu** : fiches et agendas des proches vont dans un compte Android à part, « PIMSync Commun ». Une fiche que l'on a déjà (même mobile ou même e-mail) n'est pas affichée en double.
- **Non partagés** : notes (sauf réglage), libellés, favoris, numéro par défaut, données d'autres applications. Un agenda privé ne peut pas être partagé sans retirer son mot de passe (possible depuis, voir plus haut).
- **Commun illisible ou incomplet** : la synchro de Personnel continue.
- **Limites** : le mot de passe n'empêche pas de lire, ni d'effacer des fichiers dans un dossier Syncthing. Une sauvegarde sans mot de passe contient la clé qui signe les partages : la garder dans un endroit sûr.
- Deux versions identiques d'un même élément ne comptent plus comme un conflit. Une restauration ne repartage jamais ce qui a été décoché depuis.
- 13 tests ajoutés. Parcours complet essayé avec trois faux téléphones et deux personnes ; rien n'a encore été essayé sur de vrais téléphones.

## Comptes d'applications, fiche d'appel et diagnostic de contact (31 décembre 2026, première APK 0.4, à valider)

- **Déplacer vers PIMSync** : les comptes d'applications (WhatsApp, Signal, Telegram…) sont masqués, car ils ne contiennent que les raccourcis de ces applications. Une case permet de les afficher, avec le nom de l'application au lieu d'un numéro (demande de Greg).
- **Fiche d'appel non synchronisable** : le contact ne contient qu'un numéro interne, l'image est rangée dans l'appli Téléphone de Google, hors d'accès des autres applis. « Déplacer » garde donc l'original et le signale. Ce qui est écrit plus bas sur la synchro des fiches d'appel ne vaut que si Google met un jour l'image dans le contact.
- L'appli Google n'enregistre une fiche d'appel que sur un contact Google : ni sur un contact PIMSync, ni sur un contact local (essais de Greg).
- « Voir comment Android range un contact » affichait « Restauration impossible » : le contact choisi était pris pour une sauvegarde à restaurer. Aucune donnée n'a été modifiée, la lecture échouait avant toute écriture.
- Le diagnostic indique aussi si la fiche PIMSync attend d'être envoyée.

## Toutes les données d'un contact (31 décembre 2026, APK 0.3.60, à valider)

Retour de Greg sur l'APK 0.3.58 : « Déplacer vers PIMSync » fonctionne, mais la fiche d'appel du contact a été perdue, et une fiche d'appel ajoutée ensuite n'arrivait pas sur l'autre téléphone. Inventaire complet : `docs/donnees-contact.md`.

- **Synchronisés en plus** : fiche d'appel, favori, numéro et e-mail par défaut, prononciation du nom, détails de société (bureau, description…), « appels vers la messagerie », et toute donnée d'une autre application, gardée telle quelle.
- **Déplacer** : la copie est relue et comparée à l'original. S'il manque quelque chose, l'original n'est pas supprimé et l'écran dit quoi. Les libellés d'un autre compte deviennent des catégories ; la sonnerie et la SIM préférée suivent, car on reste sur le même téléphone.
- **Images des fiches d'appel** : gardées sans perte, un seul fichier par image dans le dossier partagé, comprises dans la sauvegarde.
- **Mise à jour** : une fiche d'appel ajoutée avec la 0.3.58 est envoyée à la première synchro. Un téléphone resté en 0.3.58 ne l'affiche pas, mais ne l'efface pas ailleurs.
- **Contacts** propose plus de champs pour un contact PIMSync : surnom, messagerie, relation, SIP, télécopie, pager…
- **Diagnostic** : « Voir comment Android range un contact » liste les types de données et leurs tailles, jamais les valeurs.
- 9 tests ajoutés. L'emplacement exact de l'image d'une fiche d'appel n'est pas documenté par Google : à confirmer sur téléphone.

## Version 0.3 : fiabilité et vrais contacts (30 décembre 2026, APK 0.3.58, à valider)

- **Adresses** : la rue arrivait comme boîte postale sur l'autre téléphone. C'est corrigé, et les adresses déjà décalées sont remises en ordre à la première synchro.
- **Photos** : synchronisées (400 pixels au plus, environ 60 Ko au maximum) et comprises dans l'export .vcf et la sauvegarde. Une photo inchangée n'est pas recompressée.
- **Champs gardés** : surnom, relations, messagerie, SIP, autres dates, organisations supplémentaires, types précis de numéro (télécopie, principal…), libellé d'adresse. Une fiche sans nom reste sans nom.
- **Conflits** : bouton **Combiner…** pour choisir champ par champ, avec une proposition déjà cochée ; « Tout garder » réunit les numéros, adresses, notes…
- **Rapidité** : le journal est lu une seule fois par synchro, et un index évite de rouvrir les fichiers après un redémarrage de l'appli. Essai hors téléphone avec 400 contacts : aucun fichier rouvert.
- **Fiabilité** : une seule écriture à la fois dans l'appli ; une fiche modifiée pendant la synchro n'est plus écrasée ; marquer un favori ne crée plus de nouvelle version.
- **Première synchro après la mise à jour** : rien n'est supprimé. Chaque téléphone envoie les photos et les champs qu'il est seul à posséder. Une modification faite sur l'autre téléphone et pas encore synchronisée peut donner un conflit, à combiner.
- **Téléphone resté sur l'ancienne version** : il continue de synchroniser, sans afficher les photos, et ses modifications ne les effacent pas ailleurs.
- Numérotation : l'APK passe en `0.3.N` (`PIMSync-0.3.N.apk`, pré-versions `v0.3.N`).
- La limite `pimsync-test-*` n'était qu'un préfixe interne : toute fiche du compte PIMSync était déjà partagée. Les textes « de test » sont retirés. Les contacts Google, SIM et téléphone n'entrent dans PIMSync que si on les y déplace.
- Non synchronisés : favoris, sonnerie, numéro par défaut, prononciation du nom.
- 18 tests ajoutés (moteur et fiches).

## Choix du contenu de la sauvegarde et de la restauration (30 décembre 2026, APK 0.2.56, à valider)

- **Contenu de la sauvegarde** : une fenêtre à cases à cocher (contacts PIMSync, agendas PIMSync, réglages, puis chaque autre compte et chaque autre agenda), valable pour la sauvegarde automatique et pour « Sauvegarder maintenant ». Tout est coché au départ.
- L'export manuel garde ses interrupteurs « Inclure tous… » ; les deux réglages sont indépendants.
- L'écran précise que renommer une archive permet de la garder au-delà des 5 dernières.
- **Que restaurer ?** La même fenêtre, selon le contenu de l'archive. Seuls les contacts et agendas PIMSync sont cochés au départ.
- Un autre compte coché est **copié dans PIMSync**, donc sur tous les appareils ; rien n'est écrit dans Google, WhatsApp ou la SIM. Les contacts déjà présents (même nom et un numéro ou une adresse en commun) et les événements déjà connus sont ignorés.
- Archive : `contacts.vcf` et `agendas.ics` ne contiennent plus que PIMSync, chaque autre compte ou agenda a son fichier. Les archives de la 0.2.54 restent lisibles ; leurs autres comptes y sont réunis en une seule case.

## Sauvegarde en archive et état de la synchro automatique (30 décembre 2026, APK 0.2.54, à valider)

- **Sauvegarde** : une archive datée `PIMSync-sauvegarde-<appareil>-<date>.zip` remplace les deux fichiers .vcf et .ics réécrits à chaque fois. Elle contient `contacts.vcf`, `agendas.ics`, l'historique du journal et les réglages de PIMSync. Les 5 dernières de chaque appareil sont gardées. **Sauvegarder maintenant** lance une sauvegarde à la demande ; l'export manuel ne change pas.
- **Mot de passe facultatif** (désactivé par défaut) : archive chiffrée en AES-256, lisible avec 7-Zip. Elle contient alors aussi les clés des agendas privés. Le mot de passe est gardé sur le téléphone, scellé par une clé Android ; s'il devient illisible, la sauvegarde s'arrête au lieu d'écrire en clair. Les noms des fichiers de l'archive restent visibles.
- **Restaurer une sauvegarde** : ajoute ce qui manque, sans rien effacer. En option : revenir sur ce qui a été modifié ou supprimé depuis, et reprendre les réglages. Les éléments en conflit sont laissés tels quels. Ni le nom de l'appareil ni les dossiers ne sont repris.
- **Synchro automatique** : Contact et Agenda affichent l'heure de la dernière synchro lancée par Android seul, ou ce qui la bloque (coupée dans Android ou pour le compte, économie de batterie), avec un accès au réglage. « il y a X min » avance maintenant quand l'écran reste ouvert.
- **Retirer un mot de passe** d'un agenda, sur tous les appareils : ses événements sont réécrits en clair, après un avertissement. Si un autre appareil envoie encore un événement chiffré, l'écran propose de terminer le retrait. Un nouveau mot de passe peut être remis ensuite ; les téléphones qui gardent l'ancien doivent saisir le nouveau.
- « Oublier le mot de passe sur ce téléphone » s'appelle **Verrouiller sur ce téléphone**, avec son effet expliqué. Les choix modifiable, lecture seule et masqué précisent « dans les applications du téléphone ».
- La signification de PIMSync (*Personal Information Manager Sync*) est écrite en haut, à côté de la version.
- Bibliothèque ajoutée : zip4j 2.11.5 (licence Apache 2.0).

## Correctif du mot de passe, chenillard et rapidité (30 décembre 2026, APK 0.2.52, à valider)

- APK 0.2.50 : ajouter un mot de passe échouait toujours (« no permission to read the sync stats »). Il manquait la permission `READ_SYNC_STATS`, accordée d'office par Android. L'erreur survenait avant toute écriture : aucun agenda n'a été modifié.
- **Chenillard** : une barre animée et un texte (« Création de l'agenda… », « Synchronisation des contacts… ») s'affichent sous le titre pendant toute action ou synchro ; les boutons réagissent dès l'appui.
- **Rapidité** : chaque action relisait tout le journal, fichier par fichier. Le dossier est maintenant lu en une requête par répertoire, et les opérations déjà lues restent en mémoire tant que l'appli tourne. Sur un journal d'essai de 200 opérations : 829 requêtes et 203 ouvertures de fichiers avant, 7 et 4 après, avec le même résultat. La première lecture après l'ouverture de l'appli reste la plus longue.
- Un dossier partagé qui ne répond pas donne une erreur, au lieu d'être pris pour un journal vide.
- L'export automatique s'appelle **Sauvegarde automatique**. Les interrupteurs « Inclure tous les comptes / agendas » précisent qu'ils valent pour la sauvegarde et l'export manuel ; les fichiers ne sont pas chiffrés, agendas privés déverrouillés compris (décision de Greg : les laisser inclus).
- Les APK de test des branches de travail `claude/*` sont publiées sur la page Releases, comme celles de `feature/claude-dev` : elles n'expirent plus après 14 jours.
- Barre d'état : l'heure et les icônes du téléphone étaient blanches sur fond clair, elles sont maintenant sombres.
- Le chiffrement est isolé dans `CalendarProtection`, avec 3 tests (agenda existant, conflit, interruption puis reprise).

## Interface et réglages (30 décembre 2026, APK 0.2.50, à valider)

- L'onglet **Accueil** s'appelle **Contact** ; son compteur et son bandeau de conflits ne concernent plus que les contacts (ceux de l'agenda sont dans l'onglet Agenda).
- La version est affichée en haut, à côté de PIMSync.
- **Gérer les agendas** devient un écran complet : liste avec couleur et état en clair, page par agenda (nom, pastilles de couleur, droits expliqués sur ce téléphone, mot de passe, suppression). **Afficher les anniversaires** est un interrupteur ; l'accès aux contacts est demandé au besoin.
- **Mot de passe après création** : un agenda existant (sauf « PIMSync », cible des imports) peut devenir privé. Ses événements sont réécrits chiffrés ; les anciennes versions en clair restent dans l'historique du journal. Refusé tant qu'il reste des conflits ou des modifications locales non envoyées.
- **Fréquence de synchronisation** réglable par téléphone, commune aux contacts et aux agendas : 15 ou 30 minutes, 1 h, 6 h, une fois par jour, ou manuelle.
- **Réglages** regroupés : Toutes les synchros, Contact, Agenda, Diagnostic. Le contenu des exports se choisit avec des interrupteurs.
- **Icône** de l'application : le nom PIMSync entre deux flèches (adaptative, avec version monochrome pour les icônes à thème).
- Correctif : importer ou déplacer des événements est refusé si l'agenda « PIMSync » est masqué ou en lecture seule ici ; la synchro les aurait retirés sans les envoyer, alors qu'un déplacement avait déjà supprimé l'original.

## Version 0.2 : plusieurs agendas, agendas privés, anniversaires (12 décembre 2026, non publié, à valider)

- Numérotation : l'APK passe en `0.2.N` (`PIMSync-0.2.N.apk`, pré-versions `v0.2.N`).
- **Plusieurs agendas** nommés librement (« Agenda Greg », « Club ciné »…), décrits dans le journal (objets `pimsync-calendar-*`) et créés sur tous les appareils ; nom et couleur modifiables partout. L'agenda d'origine reste « PIMSync ». Un événement porte son agenda (`X-PIMSYNC-CALENDAR`) : le changer d'agenda dans l'appli Agenda le déplace partout.
- **Mode par appareil** (réglage local, non synchronisé) : modifiable, lecture seule (les modifications locales sont annulées) ou masqué (le calendrier est retiré de ce téléphone).
- **Agenda privé** : choisi à la création avec un mot de passe. Les événements sont chiffrés dans le journal (PBKDF2 + AES-GCM) ; seuls les appareils où le mot de passe a été saisi les affichent. Le nom de l'agenda reste lisible. Mot de passe non récupérable ; la clé dérivée est gardée dans les préférences privées de l'appli.
- **Anniversaires** : agenda local en lecture seule, recalculé à chaque synchro de l'agenda depuis les dates de naissance de tous les contacts (une entrée par personne, répétée chaque année). Désactivé par défaut.
- Écran **Gérer les agendas** (onglet Agenda) : créer, renommer, couleur, mode sur cet appareil, mot de passe, supprimer partout, anniversaires.
- 8 tests de plus (charge utile, chiffrement, dates de naissance) ; compilation vérifiée hors Android Studio, 30 tests de l'app passés en local. L'APK reste à compiler par la CI.

## Agenda PIMSync (11 décembre 2026, APK 0.1.46, à valider)

- Nouveau calendrier **PIMSync** sur le compte PIMSync, visible dans Google Agenda, Samsung Agenda ou Etar ; on y crée, modifie et supprime des événements comme dans un agenda Google. Pas de CalDAV : la synchro passe par le journal Syncthing, comme les contacts.
- Synchroniseur Agenda : une opération par série d'événements (objet `pimsync-event-*`, charge utile iCalendar). Champs : titre, lieu, description, début/fin, journée entière, fuseau horaire, répétition (RRULE), occurrences retirées (EXDATE), occurrences modifiées ou annulées, rappels, disponibilité, statut. Tout le calendrier PIMSync est synchronisé (pas de limite `pimsync-test-*`). Non pris en charge : invités, RDATE, couleur par événement.
- Conflits d'agenda : mêmes règles et même écran que pour les contacts (comparaison champ par champ), notification commune.
- Nouvel onglet **Agenda** : état, nombre d'événements et de conflits, Synchroniser / Activer l'agenda, Déplacer vers PIMSync (depuis un autre agenda, copie ou déplacement), Nouvel événement, Importer un .ics (aussi par « Ouvrir avec » ou « Partager »), Exporter en .ics.
- Export .ics : tous les agendas (par défaut) ou agenda PIMSync seul ; l'export automatique suit la période et le dossier de l'export .vcf et écrit `PIMSync-agenda-<appareil>.ics`.
- Le compte s'appelle désormais « PIMSync » (au lieu de « PIMSync — contacts de test »).
- 6 tests du codec iCalendar. Compilation de l'app vérifiée hors Android Studio et tests de l'app passés en local (22) ; l'APK reste à compiler par la CI. Inclut tout le travail Contacts non publié (PR 1 et 2).

## Nouvel écran principal et export .vcf (11 décembre 2026, non publié, à valider)

- Écran principal refait (proposition A validée par Greg) : trois onglets **Accueil**, **Journal**, **Réglages**.
- Accueil : carte d'état (synchronisé / échec / configuration à faire, heure du dernier sync, nombre de contacts PIMSync et de conflits) avec un gros bouton **Synchroniser maintenant**, bandeau orange « N conflits à régler » quand il y en a, puis les actions : Déplacer vers PIMSync, Nouveau contact PIMSync, Importer un fichier .vcf, Exporter en .vcf. L'état se met à jour seul à la fin d'un sync.
- Réglages : identifiant, dossier, activation du compte, veille, export, et une section « Diagnostic et outils de test » (le contact fictif et le diagnostic d'écriture y sont rangés).
- Messages affichés dans un bandeau au-dessus des onglets (toucher pour fermer).
- Nouvel écran **Déplacer vers PIMSync** (remplace les fenêtres successives) : puces de compte source (Google, SIM, Téléphone, Fichier .vcf), recherche, cases à cocher, « Tout sélectionner », case « Retirer de … après la copie » (cochée par défaut, confirmation avant suppression).
- **Export .vcf** : tous les contacts dans un seul fichier (vCard 3.0, sans les photos). Réglage « Contenu » : tous les comptes (Google, SIM, téléphone…, par défaut) ou compte PIMSync seul ; une personne présente dans plusieurs comptes n'est exportée qu'une fois (fiche PIMSync, sinon Google, sinon une autre). Manuel (choix du fichier) ou automatique (désactivé, chaque jour, chaque semaine, chaque mois) : après un sync réussi, si la période est écoulée, le fichier `PIMSync-contacts-<appareil>.vcf` est réécrit dans un dossier choisi, à garder hors du dossier Syncthing.
- Raccourcis par appui long sur l'icône (Android 7.1 et plus) : **Synchroniser** et **Déplacer**.
- Inclut aussi le correctif « compte PIMSync modifiable dans Contacts » (branche `claude/project-thread-mym35j` : services sans permission `BIND_*`, schéma `contacts.xml` aligné sur DAVx⁵), pour tout tester avec une seule APK.
- 6 tests unitaires (période d'export, relecture du fichier exporté, une fiche par personne). Compilation vérifiée hors Android Studio et tests de l'app passés en local (20) ; l'APK reste à compiler par la CI.

## Import de contacts, conflits plus lisibles, démarrage (non publié, à valider)

- Cause : l'appli Contacts (Google, Samsung) ne propose pas les comptes tiers comme destination de « Déplacer » ; le compte PIMSync était pourtant bien inscriptible.
- Nouveau bouton **Importer ou déplacer des contacts (Google, SIM…) vers PIMSync** : choix du compte source, contacts à cocher (« Tout cocher »), puis **Copier** ou **Déplacer** (l'original n'est supprimé qu'après la copie). Les groupes du compte source ne sont pas repris.
- PIMSync apparaît dans **Partager** pour les fichiers .vcf (un ou plusieurs contacts, vCard 2.1 ou 3.0, QUOTED-PRINTABLE) : confirmation puis ajout au compte PIMSync.
- Les fiches importées partent au journal au sync suivant, lancé automatiquement. 4 tests unitaires pour la lecture des .vcf.
- Conflits : dans « Quelle version conserver ? » et dans la confirmation, chaque version affiche les champs qui diffèrent avec sa valeur (« (vide) » si absente).
- Accueil : une fois configuré, résumé (appareil, dossier, dernier sync) et réglages repliés sous « Modifier la configuration ». L'identifiant et le dossier restaient déjà enregistrés ; seule une désinstallation les efface.
- Sync relancé au redémarrage du téléphone et après une mise à jour de l'appli (`BootReceiver`).
- Bouton « Empêcher Android de mettre PIMSync en veille » (exemption d'optimisation de batterie).

## Signature fixe et publication de l’APK (8 décembre 2026, à valider)

APK : **0.1.35** (signature fixe, empreinte SHA-256 `d259b3ba…4921d9` vérifiée par la CI), puis **0.1.36** (nom et publication).

- Cause des désinstallations forcées : la clé debug n’était conservée que par un cache GitHub Actions, propre à chaque branche et effacé après 7 jours sans usage. Une nouvelle clé était donc régulièrement générée et Android refusait la mise à jour.
- Correction : clé fixe stockée dans les secrets du dépôt (`PIMSYNC_KEYSTORE_BASE64`, `PIMSYNC_KEYSTORE_PASSWORD`), décodée par le workflow et utilisée par `app/build.gradle.kts`. Le workflow affiche l’empreinte SHA-256 du certificat de l’APK. Sans les secrets, l’APK est signée avec une clé temporaire et un avertissement apparaît.
- APK nommée `PIMSync-0.1.N.apk` (artefact `PIMSync-0.1.N`) ; chaque compilation de `feature/claude-dev` signée avec la clé fixe crée une pré-version `v0.1.N` sur la page Releases, APK téléchargeable sans zip.
- Une dernière désinstallation est nécessaire pour passer à la nouvelle clé ; les APK suivantes doivent s’installer par-dessus.

## Livraison du 16 novembre 2026 — lots 1 et 2 (commit `a7545da`, à valider)

APK : **0.1.34** (compilation GitHub Actions réussie). Les résultats d’essais sur les téléphones n’ont pas encore été consignés.

Note : la compilation 33 (12 novembre, branche renommée `feature/claude-dev`) contient encore le code de la livraison du 11 novembre, sans les lots 1 et 2.

### Lot 1 — fiabilité
- Un contact en conflit reste visible dans Contacts : un téléphone qui n’en a pas de copie locale en reçoit une (sa propre version, sinon la plus récente). Aucune version n’est perdue.
- Identifiant d’appareil : un identifiant enregistré n’est jamais modifié ; sinon `tel-` + six derniers caractères de l’identifiant Android (aléatoire si Android n’en fournit pas). Fini la valeur par défaut `telephone-a`.
- Fichiers du journal illisibles : mise de côté après 10 minutes pour un fichier complet mais inutilisable, signalée dans le résultat du sync ; les fichiers incomplets ou d’une version plus récente continuent de bloquer, avec un message plus clair.
- Codec vCard : types multiples (`TYPE=CELL;TYPE=VOICE`) reconnus, retours chariot dans les notes, libellés personnalisés contenant `:`, `;` ou des guillemets. 10 tests unitaires.

### Lot 2 — suivi des conflits
- Bouton **Synchroniser maintenant**.
- Synchronisation périodique d’environ 15 minutes, programmée à l’activation du compte et au lancement.
- Notification de conflit, une fois par nouveau conflit, avec ouverture de la liste des conflits ; demande d’autorisation sur Android 13 et plus.
- Tests du moteur : résolution, choix des versions affichées, politique de mise à l’écart, suggestion d’identifiant, décisions de notification.

## Livraison du 11 novembre 2026 — interface de conflits de contacts (commit `01f8aa3`)

APK testée : **0.1.32** (compilation 32) — validée. La compilation 33 reprend le même code après le renommage de la branche.

- Bouton **Résoudre les conflits de contacts** : liste, comparaison des versions champ par champ (champs différents marqués ≠), choix d’une version ou de la suppression avec confirmation.
- La résolution écrit une nouvelle opération qui remplace toutes les versions concurrentes ; les anciennes restent dans le journal.
- Le résultat du sync affiche « ATTENTION : N conflit(s) de contact à résoudre ».
- Résultat des essais : deux versions affichées avec leurs différences ; après résolution, le contact réapparaît sur les deux téléphones.

## État de départ — version 0.1.29

- Moteur d’opérations immuables avec vecteurs de version, conflits conservés, marqueurs de suppression.
- Accès SAF au dossier synchronisé par Syncthing-Fork.
- Compte Android PIMSync et synchroniseur Contacts bidirectionnel limité aux objets `pimsync-test-*`.
- Conflits de contacts détectés par le moteur mais non signalés à l’utilisateur.
