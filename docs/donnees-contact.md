# Données d'un contact Android et ce que PIMSync en fait

Établi le 31 décembre 2026 d'après le code source public de Contacts (AOSP, `ContactsContract` et `ContactsProvider2`). « 0.3.58 » : version essayée par Greg ; « Suivante » : lot « Toutes les données d'un contact ».

| Donnée | 0.3.58 | Suivante, au déplacement | Suivante, à la synchro |
|---|---|---|---|
| Nom, prénom, préfixe, suffixe | oui | oui | oui |
| Prononciation du nom | perdue | oui | oui |
| Téléphones, e-mails, types et libellés | oui | oui | oui |
| Numéro ou e-mail par défaut | perdu | oui | oui |
| Nom affiché d'un e-mail | perdu | oui | oui |
| Adresses | oui | oui | oui |
| Société, service, fonction | oui | oui | oui |
| Bureau, description du poste, symbole | perdus | oui | oui |
| Anniversaire, autres dates | oui | oui | oui |
| Notes, sites web | oui | oui | oui |
| Surnom, relation, messagerie, SIP | oui | oui | oui |
| Photo de profil | 400 px au plus | 400 px au plus | 400 px au plus |
| Fiche d'appel | perdue | oui, sans perte (1) | oui, sans perte (1) |
| Identité et données d'autres applications | perdues | gardées telles quelles (2) | gardées telles quelles (2) |
| Libellés d'un autre compte (Google…) | perdus | deviennent des catégories | oui |
| Favori | au déplacement seulement | oui | oui |
| Appels envoyés à la messagerie | perdu | oui | oui, à la modification suivante de la fiche |
| Sonnerie | perdue au déplacement | oui | non : le fichier est sur le téléphone |
| SIM préférée d'un numéro | perdue | oui | non : propre au téléphone |
| Position dans les favoris | perdue | oui | non : propre au téléphone |
| Compteurs d'appels, présence en ligne | non | non (recalculés par Android) | non |

1. Google ne documente pas où il range l'image. Si elle est dans la fiche, elle suit. Si la fiche ne contient qu'une adresse interne au téléphone, elle ne peut pas suivre : l'original n'est alors pas supprimé et la ligne locale n'est jamais effacée.
2. Même réserve pour une ligne qui cite une adresse interne (`content://…`).

Favori et numéro par défaut déjà présents avant la mise à jour : chaque téléphone garde les siens, ils partent à la prochaine modification de la fiche.
