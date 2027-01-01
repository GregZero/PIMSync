# PIMSync — prototype SAF et moteur d’opérations

Cette application utilise le dossier local Personnel sélectionné avec SAF. Elle ne communique pas avec Syncthing-Fork et ne démarre aucun service Syncthing : c’est Syncthing-Fork qui réplique le dossier entre les téléphones. Elle synchronise les contacts du compte Android **PIMSync** avec un journal d’opérations immuables, puis détecte, affiche et permet de résoudre les conflits. Les contacts des autres comptes (Google, SIM, appareil) ne sont jamais lus ni modifiés. Un second dossier facultatif, Commun, sert à partager des contacts et des agendas choisis avec ses proches (voir `docs/suivi-developpement.md`).

L’avancement détaillé, les essais réalisés et la feuille de route sont dans [docs/suivi-developpement.md](docs/suivi-developpement.md). Le [journal des versions](CHANGELOG.md) liste les livraisons.

## Compilation sur GitHub

Le workflow **Build Android prototype** se lance à chaque envoi de code et demande de fusion. Il exécute les tests du moteur, compile l’APK Android et publie l’artefact `pimsync-prototype-<numéro>` pendant 14 jours. Le numéro de compilation GitHub apparaît dans le nom de l’artefact et dans la version Android (par exemple `0.1.42`), ce qui permet d’identifier l’APK installée.

L’étude DAVx⁵ et le choix d’architecture proposé sont documentés dans [docs/etude-davx5-architecture.md](docs/etude-davx5-architecture.md).

L’application propose maintenant un compte de synchronisation Contacts Android **PIMSync**. Elle synchronise les contacts du journal avec les fiches du compte PIMSync et renvoie au journal les créations, modifications et suppressions faites dans ce compte. Les comptes Google, SIM et appareil ne sont pas parcourus. Le test de compte crée des données fictives (`example.invalid`) et n’importe aucun contact personnel.

Pour l’essai ciblé, active **Activer le compte de contacts PIMSync et synchroniser** sur les deux téléphones, puis autorise l’accès Contacts. Crée un contact fictif sur A et attends Syncthing. Sur B, retouche le bouton d’activation/synchronisation pour relire le dossier partagé, puis vérifie dans l’application Contacts que PIMSync apparaît comme compte de stockage. Le parcours guidé décrit aussi la création d’une seconde fiche fictive depuis Contacts en choisissant PIMSync.

## Synchronisation et conflits de contacts (livraison du 16 novembre 2026, APK 0.1.34, à valider sur les téléphones)

- **Quand la synchronisation se lance :** avec **Synchroniser maintenant**, avec **Activer le compte PIMSync et synchroniser**, après le choix d’une version dans l’écran des conflits, souvent peu après une modification dans Contacts, et automatiquement environ toutes les 15 minutes. Android peut retarder ce délai. **Afficher le résultat du dernier sync** ne lance rien : il affiche seulement le dernier résultat enregistré.
- **Conflit :** si le même contact est modifié sur deux téléphones à partir de la même version, les deux versions restent dans le journal. Le résultat du sync affiche « ATTENTION : N conflit(s) » et une notification est envoyée une fois par nouveau conflit (autorisation de notification demandée sur Android 13 et plus).
- **Pendant le conflit,** le contact reste visible dans Contacts : chaque téléphone garde sa version, ou en reçoit une (celle de l’appareil, sinon la plus récente) s’il n’en a pas.
- **Résolution :** **Résoudre les conflits de contacts** liste les conflits, compare les versions champ par champ, puis écrit la version choisie, ou la suppression, comme une nouvelle opération. Les anciennes versions restent dans le journal. Les deux téléphones se mettent à jour à la synchronisation suivante.
- **Fichiers du journal illisibles :** un fichier complet mais inutilisable depuis plus de 10 minutes est mis de côté et signalé dans le résultat du sync. Un fichier incomplet ou écrit par une version plus récente de PIMSync bloque la synchronisation tant qu’il n’est pas lisible.

### Limites connues

- Seules les fiches du compte PIMSync sont synchronisées ; celles de Google, de la SIM ou du téléphone n'y entrent que si l'utilisateur les copie ou les déplace.
- Les photos des contacts ne sont pas prises en charge et sont effacées à chaque mise à jour reçue.
- Le mappage des champs d’adresse reste à vérifier (la rue risque d’apparaître dans le champ « boîte postale » sur l’autre téléphone).
- La mise à jour de l’APK par-dessus l’ancienne version échoue tant que la signature n’est pas fixée. Désinstaller l’application supprime le compte PIMSync et ses fiches locales ; la synchronisation les recrée à partir du journal.

Les tests guidés permettent de reprendre directement à l’étape « écran et contacts » sans créer de session ni rejouer les essais de synchronisation. Les résultats précédents sont conservés dans le compte-rendu et chaque nouvelle validation indique la version de l’application.

## Essai sur Android

1. Téléchargez l’artefact depuis une exécution réussie dans GitHub Actions, décompressez-le, puis installez l’APK.
2. Sur chaque téléphone, choisissez le même dossier local déjà synchronisé. À la première ouverture, chaque appareil reçoit un identifiant `tel-` suivi de six caractères de son identifiant Android. Il reste modifiable, mais deux appareils ne doivent jamais partager le même identifiant.
3. Vérifiez le test de fichiers SAF. Il crée, lit et modifie un fichier temporaire, tente de le renommer, puis le supprime dans `PIMSync/prototype-tests/<identifiant>/`.
4. Suivez dans l’application le **Parcours guidé — essai sur deux téléphones**. Il explique la préparation, la création et la lecture d’une note, les modifications hors ligne concurrentes, la résolution et le conflit suppression/modification.
5. Créez un code de session sur le premier téléphone et recopiez-le sur le second. Chaque session utilise un identifiant de note distinct ; aucun ancien journal n’est effacé.
6. À la fin, touchez **Copier mon compte-rendu à coller dans le chat** sur chaque téléphone et collez les deux rapports dans la conversation. L’avancement et les résultats notés sont conservés localement sur chaque téléphone.

Les opérations de chaque session restent des fichiers JSON immuables dans `data/devices/<identifiant>/operations/`, dans le dossier choisi. Un nouveau code de session isole l’essai sans supprimer ces fichiers ni les anciens marqueurs de suppression.

Pour vérifier un conflit, créez d’abord une note de base et attendez qu’elle soit répliquée sur les deux appareils. Déconnectez temporairement les appareils de Syncthing-Fork, enregistrez un texte différent sur chacun, puis reconnectez-les. Après réplication, actualisez l’état sur l’un des téléphones : les deux versions doivent rester visibles. Une nouvelle note enregistrée après lecture du conflit le résout explicitement avec le texte saisi.

Les actions de suppression écrivent un marqueur de suppression (tombstone) au lieu d’effacer les opérations précédentes. Une suppression et une modification faites hors ligne doivent apparaître ensemble comme conflit.

Les modifications de fichier restent dans un dossier d’essai. Les modifications de la note fictive restent dans le journal PIMSync. Les fournisseurs Android d’agenda, tâches et notes ne sont pas utilisés à cette étape.

## Versions de compilation

- Android Gradle Plugin 8.7.3, Gradle 8.9 et Java 17
- Kotlin 2.0.21, SDK de compilation 35, Android minimum 6.0 (API 23)
