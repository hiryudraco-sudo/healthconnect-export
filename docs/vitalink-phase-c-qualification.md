# Vitalink — Phase C, qualification PostgreSQL et archive distante

**État : phase C commencée, qualification technique isolée réussie ; intégration Supabase réelle NON autorisée.**

**Actualisation du 01/01/2027 — décision prioritaire :** création d'un **bucket Vitalink dédié** dans le **projet GCP existant `briefing-copilote`**, avec facturation commune. Cette décision **remplace** les passages antérieurs ci-dessous proposant un bucket partagé. Consulter [`docs/vitalink-phase-c-dedicated-gcs.md`](vitalink-phase-c-dedicated-gcs.md) pour le périmètre et les autorisations restant à qualifier. Les développements GCS content-addressed et PostgreSQL testés restent réutilisables ; la revue des buckets du briefing n'est plus un prérequis. Aucun bucket encore créé.

## Périmètre effectivement réalisé

- `postgres_ci_fixture.sql` : SQL expérimental pour **conteneur PostgreSQL 16 éphémère CI uniquement**, pas de migration Supabase. Une seule transaction par ingestion journalière, verrou `pg_advisory_xact_lock` par date, unicité métier (date + métrique), journal d'événements et des références d'archive.
- `postgres_ci_assertions.sql` : insertion initiale, export identique NOOP, révision ciblée, absence conservée, rejet de doublon et de provenance incohérente, rollback intégral, collision d'empreinte rejetée.
- `run_postgres_ci.sh` : deux processus `psql` concurrents sur la même journée, vérification d'une seule insertion canonique. Refuse toute base autre que `localhost/vitalink_phase_c_test`.
- `archive_gcs_candidate.py` : **adaptateur candidat** d'objets distants créés exclusivement (`if_generation_match=0`), stockage sous nom SHA-256, relecture et contrôle SHA-256 ; testé exclusivement sur faux bucket en mémoire. Aucun bucket ni accès GCP créés.

### Résultats

GitHub Actions utilise une base temporaire vierge, des données artificielles et aucun secret utilisateur. Suite transactionnelle PostgreSQL validée ; suite archive simulée validée. Les vérifications ne prouvent **pas** encore la compatibilité RLS/IAM ni l'écriture vers `public.metrics` du projet réel.

## Constat vérifié en lecture seule sur Supabase existant

- `public.metrics` : `id uuid` primaire, `measured_at timestamptz`, `metric_name text`, `value_numeric numeric`, `unit text`, `source_id uuid`, `metadata jsonb`, entre autres. **Aucune clé unique** sur le couple date/métrique/source.
- `public.sources` : `id uuid`, `source_type text`, `title`, `uri`, `captured_at`, `metadata`.
- Des mesures déclaratives `daily_steps` et `time_in_bed` existent et ne doivent jamais être modifiées par ce collecteur.
- Politique observée : `analytics_owner_read` en `SELECT` sur `public.metrics`. Les droits exacts d'une identité d'écriture machine doivent être qualifiés séparément ; **ne pas présumer qu'un client authentifié puisse écrire**.

## Proposition d'adaptation à l'existant — validation avant toute DDL

L'invariant doit être conservé : **un fait Zepp/jour/métrique doit correspondre à un seul identifiant `public.metrics.id`**, sans impact sur les entrées déclaratives.

Architecture minimale envisagée :

1. Schéma privé `vitalink_ingest`, non exposé directement à la Data API.
2. Table `metric_ledger` : `logical_key` unique, `metric_id` unique référençant `public.metrics.id`, `value_hash`, `revision`, date locale, version du contrat et dernier hash sémantique.
3. Table `ingestion_revisions` : un événement par archive brute horodatée, hash brut et sémantique, chemin d'objet immuable, état de contrôle ; une répétition doit être NOOP.
4. Table `metric_audit` : anciennes/nouvelles valeurs uniquement en cas de révision effective, sans séries brutes.
5. Fonction SQL interne **SECURITY INVOKER** ou transaction unique côté service, dédiée au rôle machine à privilèges minimaux : conserver la granularité des transactions et verrous par journée, ne jamais créer des lignes `daily_steps` génériques ni supprimer une métrique absente.
6. Rôle de service à définir avec droits explicites sur les seules ressources nécessaires, compte de service Cloud Run et Secret Manager ; pas de `service_role` dans l'APK ni de fonction `SECURITY DEFINER` ouverte.

Ce schéma **n'est pas créé** : une revue d'accès, de contrat et une approbation explicite doivent précéder toute migration ou droits de production.

## Archivage distant : choix encore ouvert

| Option | Avantage | Limite |
| --- | --- | --- |
| Google Drive, nouveaux fichiers nommés par hash | Réutilise Drive et évite un nouveau produit | Création concurrente non atomique ; versions historiques `keepForever=false`, relecture ancienne révision non garantie |
| Cloud Storage bucket privé, objet créé avec `if_generation_match=0` | Création conditionnelle atomique, checksum, droits distincts, éventuelle rétention | Nouveau stockage, coût et configuration IAM, localisation/souveraineté à valider |

Le prototype GCS se limite à l'interface : **aucun bucket créé ni donnée envoyée**. La franchise Always Free de Cloud Storage porte sur les régions américaines éligibles, pas sur un emplacement européen ; il ne faut donc pas supposer la gratuité si l'archivage est hébergé en Europe.

Pour une garantie d'immuabilité opérationnelle, le simple nom SHA-256 ne suffit pas : l'identité machine ne doit pas disposer de permission de suppression, et une politique de rétention peut être nécessaire. Chacune implique une décision de droits et de conservation.

## Décision de cible et jalon de finalisation technique — 31/12/2026

**Décision validée par l'utilisateur : Cloud Storage, réutilisation d'un bucket européen existant du briefing.** Aucun nouveau bucket. La qualification s'appuie sur le préfixe réservé `vitalink/sha256/` et conserve inchangés tous les objets et règles du briefing.

**Fonctionnalités candidates ajoutées et testées :**
- Modèle `public.metrics`/`public.sources` **reproduit en base éphémère**, avec colonnes et contraintes réelles, un registre `vitalink_ingest.metric_ledger`, un journal des révisions brutes et des modifications. Les mesures déclaratives `daily_steps`/`time_in_bed` servent de témoins de non-régression.
- Fonction PostgreSQL `SECURITY INVOKER` et rôle CI sans `DELETE`, politiques RLS de sélection/insertion/modification limitées aux lignes `zepp_*` dont `metadata.pipeline='vitalink'`, transaction verrouillée par jour et métadonnée de date locale. Tests : INSERT, NOOP, révision, rollback, protection déclarative, absence, conversion midi Europe/Paris → UTC.
- Archive GCS : `if_generation_match=0`, nom d'objet basé sur hash, relecture/checksum, test de corruption, tous exécutés sur fake bucket ; aucun octet personnel n'est transmis à GCP par cette suite.
- Préflight pur `gcs_preflight.py` : vérifie région européenne, Uniform Bucket Level Access, politique de rétention qui bloquerait la purge, versionnement et soft delete. **Ces caractéristiques du vrai bucket ne sont pas encore vérifiées**, faute d'accès GCP en lecture dans la session.
- Planificateur de cycle de vie `gcs_lifecycle_plan.py` : ajoute une règle ciblée `matchesPrefix=['vitalink/sha256/']` sans remplacer les règles du briefing, refuse les règles de purge contradictoires. **Aucune modification de configuration n'a été appliquée**.
- Politique candidate de durée `14 jours` en classe Standard (proposition technique, **pas durée de rétention autorisée**) : nécessite de mesurer le délai de reprise maximal, de vérifier les règles existantes (lock, soft-delete, versions) et de faire approuver explicitement la suppression.
- `archive_decision.py` : évite un nouvel objet GCS et une nouvelle écriture Supabase quand seule `metadata.export_timestamp` varie ; archiver les exports qui apportent une nouvelle empreinte sémantique. Les lectures du dernier état doivent être transactionnelles pour éviter le doublon en cas de concurrence.
- Le stockage canonique longitudinal est Supabase ; les copies JSON GCS sont **temporaires**, et les originaux Drive restent à traiter séparément par le chantier transverse de purge.

**Résultat de qualification et limites :** les tests sur PostgreSQL 16 et fake GCS valident la logique **isolée**. Ils ne constituent pas une vérification d'un bucket réel, de son identité de service, du GCS IAM, de la protection du périmètre briefing ni du rôle réel de Supabase. Ne pas annoncer la phase C comme mise en exploitation tant que ces tests ne sont pas faits.

### Derniers prérequis d'homologation d'infrastructure

1. Confirmer **le nom et la région du bucket européen existant** ; relever en lecture seule `location`, `storageClass`, uniform bucket-level access, `retentionPolicy`, versioning, soft delete et `lifecycle.rule`, sans secrets ni données des objets.
2. Approuver le préfixe Vitalink et les droits d'une identité dédiée : écriture conditionnelle + lecture limitée nécessaires, **pas de suppression** ; séparation des permissions du briefing, par exemple via managed folder et IAM ciblé si le bucket le permet.
3. Valider la durée de conservation des bruts (14 jours **proposés**) et le comportement de la purge ; si une règle GCS bucket déjà existante couvre les objets Vitalink, sa priorité et son interaction sont à vérifier. Réaliser un test de création / relecture / purge uniquement avec objet **synthétique**, après accord.
4. Valider explicitement toute **DDL Supabase** (`vitalink_ingest`, rôle et fonctions) ainsi que la première écriture dans la base réelle. Le SQL CI ne doit **jamais** être appliqué tel quel : il créerait des copies des tables `public`.
5. Qualifier la reprise après transaction échouée et journaliser un événement `committed` après succès, sans conserver durablement les fichiers bruts. Valider les dates de nuits chevauchant minuit avant exploitation.
6. Passage en phase D uniquement après lecture de l'état réel et feu vert de mise en service.

## Critères restants avant clôture phase C

- [x] Tester les transactions sur PostgreSQL 16 réel isolé.
- [x] Tester idempotence, concurrence, rollback, révision et absence.
- [x] Tester création conditionnelle distante via faux bucket.
- [ ] Construire une **adaptation isolée** à la forme exacte des tables `public.metrics`/`public.sources`, et tester un rôle machine restreint + RLS.
- [ ] Qualifier archive réellement distante et récupération de révisions sans écraser d'historique (accord préalable sur stockage et coûts).
- [ ] Geler les règles de date journalière (midi local stocké UTC), séances de sommeil traversant minuit et version sémantique.
- [ ] Obtenir validation explicite du schéma, des droits et des coûts avant de déployer ou écrire dans Supabase réel.
- [ ] Après ces validations seulement : qualification sur données réelles limitée, auditable, rollback/rétablissement et feu vert de mise en service.

**Interdictions à ce stade :** aucun DDL/DML de production, aucun nouveau bucket/service, aucune modification Drive, aucune fusion avec un collecteur opérationnel.
