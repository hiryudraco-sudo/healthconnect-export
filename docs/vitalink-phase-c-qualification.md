# Vitalink — Phase C, qualification PostgreSQL et archive distante

**État : phase C commencée, qualification technique isolée réussie ; intégration Supabase réelle NON autorisée.**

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
