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
| Fiche d'appel | perdue | non, l'original est gardé (1) | non (1) |
| Identité et données d'autres applications | perdues | gardées telles quelles (2) | gardées telles quelles (2) |
| Libellés d'un autre compte (Google…) | perdus | deviennent des catégories | oui |
| Favori | au déplacement seulement | oui | oui |
| Appels envoyés à la messagerie | perdu | oui | oui, à la modification suivante de la fiche |
| Sonnerie | perdue au déplacement | oui | non : le fichier est sur le téléphone |
| SIM préférée d'un numéro | perdue | oui | non : propre au téléphone |
| Position dans les favoris | perdue | oui | non : propre au téléphone |
| Compteurs d'appels, présence en ligne | non | non (recalculés par Android) | non |

1. La fiche du contact ne contient qu'un numéro (DATA1) qui renvoie à une image rangée dans l'appli Téléphone de Google, illisible par les autres applis (d'après des extraits de son code décompilé ; Google ne le documente pas). D'après les essais du 31 décembre, l'appli Google n'en enregistre que sur un contact Google, ni local ni PIMSync. Ce numéro n'a pas de sens sur un autre téléphone. PIMSync laisse la ligne en place, ne supprime pas l'original et le signale. Si une image se trouvait dans la ligne, elle serait synchronisée.
2. Même réserve pour une ligne qui cite une adresse interne (`content://…`).

Favori et numéro par défaut déjà présents avant la mise à jour : chaque téléphone garde les siens, ils partent à la prochaine modification de la fiche.
