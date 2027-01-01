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

## Préparation exécutable du provisionnement (01/01/2027)

Script versionné : `tools/vitalink_ingest/phase_c/provision_dedicated_gcs.py`.

Il ne crée **rien** sans argument explicite `--apply`. Avant de proposer une création, il vérifie :
- le projet `briefing-copilote` et le numéro `522755099589` avec `gcloud projects describe` ;
- l'existence du nom de bucket. S'il existe déjà, contrôle sa région, sa classe, Uniform Bucket Level Access et Public Access Prevention, **sans le modifier** ;
- si le contrôle ne retourne pas une absence explicite (404), ne tente aucune création.

Pour un opérateur authentifié dans **Google Cloud Shell**, après consultation du code de la branche PR #10 :

```bash
python3 tools/vitalink_ingest/phase_c/provision_dedicated_gcs.py
# Lire le résultat. Puis, une fois les préconditions acceptées :
python3 tools/vitalink_ingest/phase_c/provision_dedicated_gcs.py --apply
```

L'option `--apply` crée **seulement** le bucket dans `europe-west1`, en classe Standard, avec prévention d'accès public et contrôle uniforme des accès. Elle ne crée **aucun rôle IAM, objet de test, règle de cycle de vie, suppression ou accès Supabase**. Le provisionnement ne peut pas être exécuté par l'agent tant qu'aucun connecteur GCP disposant des droits nécessaires n'est disponible.

**Attention :** la création standard de Cloud Storage active par défaut une politique de **soft delete de 7 jours**. Le script ne la modifie pas sans validation spécifique. De même, aucune rétention de 14 jours ni suppression automatique n'est appliquée à ce stade. Ne pas stocker de JSON de santé avant validation des droits, du cycle de vie et de la persistance.

## Provisionnement proposé (NON exécuté)

Avant création : vérifier existence du nom, région/projet de facturation, quotas et droits GCP de l'opérateur. Déployer séparément la configuration du bucket puis le compte de service et ses droits après revue. **Ne pas donner les rôles `storage.admin` ou `storage.objectAdmin` au collecteur.** Toute configuration de suppression doit être validée avant application.

Le travail préalable sur l'audit des buckets existants reste un élément documentaire utile pour le briefing, mais **il n'est plus un prérequis à la création du bucket Vitalink**.

## Étape suivante — Compte de service Vitalink et droits minimaux (01/01/2027)

Script préparé : `tools/vitalink_ingest/phase_c/provision_vitalink_identity.py`, testé sur scénarios synthétiques en CI. **Aucun accès GCP direct disponible depuis ChatGPT : le script n'a pas été exécuté sur le projet réel.**

Il cible uniquement :
- Compte de service : `vitalink-ingest@briefing-copilote.iam.gserviceaccount.com`, sans génération de clé JSON.
- Bucket **exclusif** : `briefing-copilote-vitalink-522755099589`.
- Rôles sur ce seul bucket : `roles/storage.objectCreator` (création de nouveaux objets, sans remplacement/suppression) et `roles/storage.objectViewer` (relecture et contrôle SHA-256).
- Aucune attribution de rôle au projet, aucun droit `storage.objects.delete`, aucun droit sur les buckets du briefing, aucune modification de leur configuration.
- Vérification préalable du projet ID/numéro, du bucket, de la sécurité GCS, des permissions au niveau projet (refuser si l'identité est déjà membre de rôles de projet) et de la politique IAM du bucket Vitalink. Refus si lecture ambiguë, permissions supplémentaires ou configuration inattendue.
- Par défaut, **lecture seule**. La création du compte et les deux attributions IAM ne sont faites que sur `--apply`. Une nouvelle exécution après réussite doit rester sans modification.

Dans Cloud Shell, **sur la branche courante PR #10**, exécuter :

```bash
git pull --ff-only
python3 tools/vitalink_ingest/phase_c/provision_vitalink_identity.py
# Lire la proposition avant application :
python3 tools/vitalink_ingest/phase_c/provision_vitalink_identity.py --apply
```

Ne pas transmettre de clés d'identité ni de politique IAM complète. Le script affiche uniquement compte, bucket, rôles ciblés et résultat. En cas d'erreur, vérifier l'état par commandes en lecture seule et ne pas relancer `--apply` sans diagnostic. L'authentification future de Cloud Run se fera par identité de service attachée, pas par clé JSON. Les tests de création/relecture d'objet **synthétique** restent un jalon distinct ; ne pas exporter de données de santé dans le bucket tant que la recette complète et la politique de rétention ne sont pas validées.

## Qualification fonctionnelle GCS avec l'identité Vitalink (01/01/2027)

Outil livré : `tools/vitalink_ingest/phase_c/qualify_gcs_synthetic.py`.
Il **n'utilise pas les droits de ton compte utilisateur** pour les opérations d'objet : les commandes `gcloud` reçoivent le drapeau `--impersonate-service-account=vitalink-ingest@briefing-copilote.iam.gserviceaccount.com`, sans clé JSON ni changement durable de compte. Précondition : ton compte Cloud Shell doit disposer du droit d'émettre un jeton temporaire pour cette identité (`iam.serviceAccounts.getAccessToken`, généralement via `roles/iam.serviceAccountTokenCreator` ciblé sur le service account). **Ce rôle n'a pas été attribué par l'agent et son éventuelle création nécessiterait une validation spécifique.**

Depuis Cloud Shell, après `cd ~/healthconnect-export && git pull --ff-only` :

```bash
# Étape 1 — lecture seule, vérification des permissions effectives.
python3 tools/vitalink_ingest/phase_c/qualify_gcs_synthetic.py

# Étape 2 — SEULEMENT si le statut est READY_FOR_SYNTHETIC_TEST.
python3 tools/vitalink_ingest/phase_c/qualify_gcs_synthetic.py --apply
```

La commande vérifie `storage.objects.create`, `storage.objects.get`, l'absence de `storage.objects.delete` et de privilèges administratifs sur le bucket Vitalink, et signale tout droit inattendu sur les deux buckets du briefing. Elle ne liste ni ne lit leurs objets. Un refus 403 sur ces buckets n'est pas présenté comme preuve absolue d'une absence de tout droit ; les IAM restent à recouper.

En mode `--apply`, un unique fichier **synthétique constant** (`{"fixture":"vitalink-phase-c","synthetic":true,"date":"2027-01-01"}`) est créé sous `vitalink/qualification/sha256/<sha256>` avec `--if-generation-match=0`. La relecture SHA-256 est vérifiée puis une seconde création doit échouer sur précondition 412. **Aucune suppression n'est tentée**, même pour vérifier l'interdiction de suppression, et aucune nouvelle règle de cycle de vie n'est appliquée. Cet objet artificiel reste présent jusqu'à une purge autorisée ultérieure ; le script n'est pas à relancer en mode `--apply` sur un objet déjà existant.

La suite GitHub Actions teste la logique avec processus simulés et **ne touche pas à GCP**. Seul le retour Cloud Shell pourra qualifier les permissions réelles. Un échec d'impersonation bloque la recette et ne doit pas conduire à utiliser l'identité utilisateur (plus privilégiée) à la place.

## Gates de qualification

1. Vérifier la connexion GCP et la disponibilité du nom proposé dans le projet commun.
2. Confirmer les paramètres région/stockage/sécurité et la politique de rétention ; coût et risque de persistance résiduelle acceptés.
3. Créer le bucket et l'identité machine à droits minimaux (après revue IAM).
4. Tester avec **objet JSON synthétique** : création conditionnelle, relecture SHA-256, reprise après erreur, aucun droit sur les buckets du briefing.
5. Contrôler le cycle de vie, les éventuelles copies supplémentaires et la suppression effective sur un objet synthétique seulement après validation.
6. Finaliser le schéma/permissions Supabase par un accord explicite distinct ; déploiement Cloud Run + Scheduler dans une phase ultérieure.

Aucun bucket, objet, compte de service ni permission n'a été créé par cette mise à jour documentaire. Aucune donnée personnelle n'est enregistrée ici.
