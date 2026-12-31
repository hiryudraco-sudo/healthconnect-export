# Vitalink — décision de provisionnement GCS (01/01/2027)

## Décision validée

Créer **un bucket Cloud Storage dédié à Vitalink**, dans **le projet GCP existant `briefing-copilote`** (numéro `522755099589`), rattaché à son **compte de facturation existant**. Cette décision **remplace** le choix du 31/12/2026 de partager un bucket avec le briefing.

**Objectif :** isolation stricte des droits, des règles de rétention, des risques de suppression et des données personnelles du briefing. Aucun nouveau projet ni compte de facturation ; aucun changement aux buckets ou WIF du briefing.

## Spécification de création candidate

| Attribut | Cible |
| --- | --- |
| Projet | `briefing-copilote` |
| Bucket | `briefing-copilote-vitalink-522755099589` **nom proposé, disponibilité non vérifiée** |
| Région | `europe-west1` (Belgique), à confirmer avant création |
| Classe | `STANDARD` |
| Accès public | `publicAccessPrevention=enforced` |
| Uniform Bucket-Level Access | Activé |
| Versioning | Désactivé (objets adressés par leur empreinte) |
| Chemin d'objets | `vitalink/sha256/<prefix>/<sha256>` |
| Création | Conditionnelle `if_generation_match=0`, puis relecture/checksum |
| Identité machine | Service account Vitalink dédié, **sans accès à aucun bucket du briefing** |
| Droit de suppression du collecteur | Aucun |
| Rétention | **14 jours proposés seulement** ; durée non encore approuvée |
| Soft delete | À décider explicitement avant application, en cohérence avec la minimisation des données |
| Lifecycle | Uniquement sur ce bucket, sans impact sur le briefing |
| Journalisation | Statuts, SHA, erreurs, tailles ; aucun contenu JSON dans les logs |

**Décision à ne pas confondre avec une approbation :** le bucket dédié et le projet commun sont validés ; la durée de conservation, la suppression différée, les permissions effectives, les noms de ressources, les opérations de purge et la DDL Supabase restent soumis à qualification/approbation.

## Provisionnement proposé (NON exécuté)

Avant création : vérifier existence du nom, région/projet de facturation, quotas et droits GCP de l'opérateur. Déployer séparément la configuration du bucket puis le compte de service et ses droits après revue. **Ne pas donner les rôles `storage.admin` ou `storage.objectAdmin` au collecteur.** Toute configuration de suppression doit être validée avant application.

Le travail préalable sur l'audit des buckets existants reste un élément documentaire utile pour le briefing, mais **il n'est plus un prérequis à la création du bucket Vitalink**.

## Gates de qualification

1. Vérifier la connexion GCP et la disponibilité du nom proposé dans le projet commun.
2. Confirmer les paramètres région/stockage/sécurité et la politique de rétention ; coût et risque de persistance résiduelle acceptés.
3. Créer le bucket et l'identité machine à droits minimaux (après revue IAM).
4. Tester avec **objet JSON synthétique** : création conditionnelle, relecture SHA-256, reprise après erreur, aucun droit sur les buckets du briefing.
5. Contrôler le cycle de vie, les éventuelles copies supplémentaires et la suppression effective sur un objet synthétique seulement après validation.
6. Finaliser le schéma/permissions Supabase par un accord explicite distinct ; déploiement Cloud Run + Scheduler dans une phase ultérieure.

Aucun bucket, objet, compte de service ni permission n'a été créé par cette mise à jour documentaire. Aucune donnée personnelle n'est enregistrée ici.
