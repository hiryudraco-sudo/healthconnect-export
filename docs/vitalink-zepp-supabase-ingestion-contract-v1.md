# Vitalink → Copilote Supabase — contrat d'ingestion C1 (phase A)

**État :** contrat candidat documenté, NON déployé.  
**Date :** 2026-12-29. **Cible :** exports JSON de Vitalink 1.14, source Santé Connect/Zepp, fuseau `Europe/Paris`.  
**Pilote :** branche documentaire dédiée. Le contrat **ne donne aucune autorisation d'écrire** dans Supabase, Drive ou de créer des ressources GCP.

## 1. Responsabilités et frontières

`Amazfit/Zepp → Health Connect → Vitalink JSON → Google Drive (archive immuable par révision) → Cloud Run collecteur → Supabase public.metrics / public.sources → Analyses`.

- Vitalink : collecte, sélection stricte Zepp, sérialisation des données observées.
- Drive : conserver les **octets originaux** de chaque version et leur hash SHA-256 ; une révision ne doit pas faire disparaître son prédécesseur.
- Collecteur : lecture seule en phase B ; après recette spécifique et autorisation d'écrire, validation, calculs déterministes, rapprochement transactionnel, audit.
- Supabase : agrégats canoniques **distincts des saisies utilisateur** ; pas de stockage brut haute fréquence par défaut.
- ChatGPT/Notion : analyse et suivi de décisions, hors chemin critique.
- Secret Supabase : jamais dans APK/Drive/Notion/logs ; Workload Identity ou Secret Manager + privilèges minimaux.

## 2. Contrat source JSON

Obligatoires :
- `date` : ISO `YYYY-MM-DD` ; **date locale du jour exporté**, pas l'horodatage de collecte et pas forcément la date de début d'une nuit.
- `metadata.app_version` : version Vitalink ; phase B accepte uniquement `1.14` et les versions explicitement homologuées ; toute nouvelle version non testée = **quarantaine**, non suppression.
- `metadata.export_timestamp` : horodatage ISO 8601 avec fuseau *si fourni* ; l'actuelle chaîne `2026-12-29T22:10:27.034459` est sans offset : l'interpréter comme heure locale `metadata.timezone`, sans supposer UTC.
- `metadata.timezone` : exactement `Europe/Paris` en V1.
- `provenance.selection_mode` : `explicit`.
- `provenance.selected_source` : `com.huami.watch.hmwatchmanager`.
- `provenance.sources_by_type` : pour chaque section retenue, liste non vide avec exclusivement le package Zepp.
- Toutes les mesures individuelles avec `source` (FC, HRV, SpO2...) doivent avoir la même source ; le nombre de mesures peut différer de `records_count` en cas de plafonnement de l'export.
- Sections optionnelles : `steps`, `heart_rate`, `heart_rate_variability_rmssd`, `sleep`, `respiratory_rate`, `resting_heart_rate`, `oxygen_saturation`, `distance`, `calories`, etc.

**Trois états distincts** : champ absent (pas de nouvelle information), section présente mais sans données (anomalie de forme ou couverture à vérifier), section présente avec valeur (candidate). `0` n'est jamais assimilé à « absent ». Tout champ inconnu est toléré dans le JSON source mais ignoré et signalé avant éventuelle homologation.

## 3. Catalogue V1 — noms de mesures réservés au flux appareil

Les noms ci-dessous sont **nouveaux** et volontairement préfixés `zepp_` afin de préserver `daily_steps`, `time_in_bed`, `fatigue` et `stress` existants.

| métrique Supabase proposée | JSON source / formule | unité | politique | qualité |
| --- | --- | --- | --- | --- |
| `zepp_daily_steps` | `steps.total_steps` | `steps` | P1 | 0 entier ; évaluer couverture |
| `zepp_sleep_asleep_minutes` | `sleep.sleep_duration_minutes` | `min` | P1 | ne pas utiliser `total_duration_minutes` |
| `zepp_sleep_session_minutes` | `sleep.total_duration_minutes` | `min` | P1 | comprend l'éveil |
| `zepp_sleep_light_minutes` | `sleep.sleep_stages["Light sleep"]` | `min` | P1 | total des stades à contrôler |
| `zepp_sleep_deep_minutes` | `sleep.sleep_stages["Deep sleep"]` | `min` | P1 | idem |
| `zepp_sleep_rem_minutes` | `sleep.sleep_stages["REM sleep"]` | `min` | P1 | idem |
| `zepp_sleep_awake_minutes` | `sleep.sleep_stages["Awake"]` | `min` | P1 | ne pas confondre avec sommeil |
| `zepp_hrv_rmssd_mean_ms` | `heart_rate_variability_rmssd.avg_rmssd_ms` | `ms` | P1 provisoire | moyenne **de toutes les mesures disponibles**, pas automatiquement moyenne nocturne |
| `zepp_hrv_rmssd_samples` | `heart_rate_variability_rmssd.records_count` | `count` | P1 technique | couverture / qualité |
| `zepp_resting_hr_mean_bpm` | `resting_heart_rate.avg_bpm` | `bpm` | P1 provisoire | moyenne de valeurs publiées, pas la valeur propriétaire Zepp forcément |
| `zepp_resting_hr_samples` | `resting_heart_rate.records_count` | `count` | P1 technique | quelques relevés peuvent être insuffisants |
| `zepp_daily_hr_mean_bpm` | `heart_rate.avg_bpm` | `bpm` | P2 | moyenne publiée, pas un indicateur nocturne |
| `zepp_daily_hr_samples` | `heart_rate.records_count` | `count` | P2 technique | couverture |
| `zepp_spo2_mean_pct` | `oxygen_saturation.percentage` | `%` | P2 | moyenne journalière, pas nocturne |
| `zepp_spo2_samples` | `oxygen_saturation.records_count` | `count` | P2 technique | couverture |
| `zepp_resp_rate_mean_bpm` | `respiratory_rate.rate` | `breaths/min` | P2 | moyenne journalière, pas nocturne |
| `zepp_resp_rate_samples` | `respiratory_rate.records_count` | `count` | P2 technique | couverture |
| `zepp_daily_distance_m` | `distance.total_distance_meters` | `m` | P3 indicative, désactivée initialement | non assimilée GPS |

**Exclus V1 :** `calories`, `active_calories`, `weight`, `exercises`, tout score propriétaire de stress/HybridCharge, métriques déclaratives. Ne jamais en dériver des calories alimentaires ou un diagnostic médical. Éviter les doublons en n'écrivant pas `daily_steps` issu du journal.

**HRV nocturne :** non homologuée en V1 : le JSON fournit la série HRV mais pas les limites précises d'endormissement/éveil par session ni la segmentation des stades. La moyenne journalière 28,88 ms ne doit pas être nommée « nocturne » sans règle de jointure aux horaires de sommeil validée.

## 4. Invariants et validation

1. Parser strictement JSON UTF-8 ; limite de taille configurable, hash SHA-256 des **octets source**. Toute valeur numérique doit être finie (`NaN/Inf` interdits).
2. `date` non future, `metadata.timezone` validé, format horodatages contrôlé ; instants des lectures sur le jour local attendu, sinon alerte (nuit chevauchant deux dates : règle d'attribution explicitement à examiner).
3. Rejet/quarantaine du **fichier entier** pour une source non explicitement Zepp, une provenance d'un autre package sur un type exploité, une version non homologuée ou des erreurs structurelles majeures.
4. Si `sleep` présent : `sleep_duration_minutes` non nul (Vitalink >=1.14), stade léger/profond/REM entier non négatif ; vérifier `sleep_duration_minutes == somme(stades sommeil)` ; `total_duration_minutes >= sleep_duration_minutes` ; `somme(stades) <= total_duration_minutes` sous réserve d'arrondis. Ne jamais inférer un stade manquant à partir de la différence.
5. Pour `steps` : entier >= 0 ; `records_count >=0`. Pour HRV : min <= moyenne <= max, valeurs plausibles sans seuil clinique de rejet définitif, `records_count >= 0`; si `len(readings)` connu, il peut être **inférieur** à `records_count` (limite 2000).
6. Plages de qualité : signaler, ne pas rejeter automatiquement, valeurs physiologiques inattendues, couverture faible ou décalage entre séries et agrégats ; ne pas calculer des moyennes nocturnes si segments de sommeil absents.
7. Les données manquantes ne provoquent **ni suppression ni remplacement par zéro** d'une valeur existante. Les révisions d'une valeur valide existante sont auditées.
8. Le contrat doit traiter la date DST avec `zoneinfo Europe/Paris`, jamais comme journée fixe de 24 h.

## 5. Politique de révision/idempotence (conception, non encore déployée)

- Identifiant d'événement logique : `vitalink:zepp:{local_date}:{metric_name}:v1` et **empreinte** SHA-256 des octets JSON pour la version d'export.
- Même empreinte + même version de transformation : `NOOP`. Même clé + nouvelle empreinte : comparer valeurs et qualité puis réviser **seulement les métriques présentes** ; historiser old/new, motif, timestamp, version.
- Plusieurs exports au même nom, réécrits dans Drive : ne jamais écraser l'archive sans versionner les révisions (Drive file ID + revision ID, ou copie immutable explicite).
- `public.metrics` ne possède actuellement **aucune unique key** métier : seule `id` est unique. Une `INSERT ... ON CONFLICT(metric_name, measured_at)` **n'est pas valable** aujourd'hui. La phase B doit simuler, la phase C définir une stratégie transactionnelle sûre (table de ledger dédiée/contrainte/index unique filtré, ou RPC verrouillée) soumise à autorisation avant DDL.
- `public.sources` n'a pas non plus de clé métier unique. Réutilisation de la source à déterminer par source_key contrôlée, sans produire de nouvelles sources à chaque fichier.
- `measured_at` : horodatage canonique du jour, par exemple midi **heure locale Europe/Paris**, stocké en `timestamptz`; `metadata.measurement_date` garde la date locale d'origine et `metadata.time_precision="date_only"`. Le choix exact est à figer avant les écritures.
- `metadata` des mesures : `pipeline="vitalink"`, `source_package`, `measurement_date`, `source_sha256`, `transform_version`, `source_file_ref`, `quality_status`, `quality_evidence`, `write_operation_key`. Aucune série brute dans `metadata`.

## 6. Risques déjà constatés dans Supabase

- `public.metrics` contient des mesures déclaratives `daily_steps`, `time_in_bed` avec `source_id IS NULL`. **Elles ne seront jamais écrasées** par les métriques `zepp_*`.
- Pas de contrainte d'unicité sur `metric_name+measured_at+source_id` ; nécessité d'une stratégie de transaction et de reprise, démontrée par tests en phase C.
- `public.sources` contient déjà des types hétérogènes ; créer un type technique distinct seulement au stade des écritures après approbation.
- Source Drive : à valider **effectivement** avant phase B (dossier, compte, chemin, fichier-révision, droits de lecture et export de 05:00).
- Le JSON source n'a pas encore `schema_version` ; versionner l'**enveloppe d'ingestion** côté collecteur `contract_version="vitalink-zepp-daily-v1"` sans imposer immédiatement une modification APK.

## 7. Recette et critères de sortie phase A / entrée phase B

- [x] Inspecter le JSON manuel 28/12/2026, Vitalink 1.14, source Zepp explicite (9 types).
- [x] Lire le schéma réel `public.metrics`/`public.sources` et les index, en lecture seule.
- [x] Identifier collision `daily_steps` et absence d'unicité.
- [x] Décrire catalogue V1 et exclusions, contrôles et stratégie de révision candidate.
- [x] Réception de l'export automatique du 30/12 à ~05:03 (export du 29/12) et comparaison du fichier Drive du 28/12 avec le manuel Vitalink 1.14 du 29/12 à 22:10 : toutes sections métier identiques, seule `metadata.export_timestamp` change.
- [ ] Décider comment acquérir des références Drive immuables/révisions et tester les droits d'accès du collecteur.
- [ ] Décider la clé métier et l'horodatage canonique ; soumettre toute DDL ou première écriture réelle à accord spécifique.
- [ ] Vérifier la décomposition d'une nuit franchissant minuit sur plusieurs exemples avant agrégats « nocturnes ».
- [ ] Geler/valider le contrat après confrontation à l'export automatique, puis basculer en phase B **lecture seule**.

### Contrôle nocturne du 30/12/2026 — preuve de conformité

- Drive : `health_2026-12-29.json` créé à 05:03:15 Europe/Paris ; `health_2026-12-28.json` modifié à 05:03:13.
- Export automatique `1.14` : date du 29/12, 9 sections Zepp explicites, 4 372 pas, sommeil 415 min hors éveil et 419 min session (273 léger, 52 profond, 90 REM, 4 éveil), HRV 349 valeurs à 30,959885 ms de moyenne ; cohérence interne validée.
- Export du 28/12 sur Drive après réexport : 12 171 pas, sommeil 433/474 min, HRV 367 valeurs, moyenne 28,8801089918 ms ; **identique à l'export manuel de production à l'exception de l'horodatage `metadata.export_timestamp`**. Les sommes de stades et moyennes recalculées concordent.
- **Risque d'idempotence démontré** : le SHA-256 des fichiers JSON entiers change sur un export équivalent du seul fait de l'horodatage. Définir une empreinte sémantique calculée après suppression des métadonnées volatiles, et conserver séparément le SHA-256 brut pour preuve et audit. On ne doit pas interpréter le changement de timestamp comme une révision physiologique.
- Les fichiers du 23 au 28/12 ont également été mis à jour vers 05:03 ; les anciens contenus ne sont pas prouvés archivés de façon immuable. Le collecteur devra capturer les révisions (ou une copie append-only) avant tout remplacement.
- Ce contrôle valide la chaîne nocturne et le contenu du 28/29, mais **ne prouve pas** la pérennité de l'archive Drive ni la concordance du 29 avec les écrans Zepp.

### Vérification effective des révisions Drive (30/12/2026)

- `health_2026-12-28.json` : **3 révisions détectées** le 29/12 à 07:23, le 29/12 à 22:10 et le 30/12 à 05:03 (heure Europe/Paris). Tailles : 252610, 164996, 164996 octets.
- `health_2026-12-29.json` : 1 révision, créée le 30/12 à 05:03.
- Dans les métadonnées Drive, les **3 révisions du 28/12 sont `keepForever=false`** : existence aujourd'hui ≠ garantie de conservation à long terme.
- Les tentatives de lecture des révisions antérieures par le connecteur ont échoué (`No supported mimetype returned for revision`). On ne peut donc pas affirmer que le contenu précédent est restaurable avec nos outils actuels.
- **Arbitrage technique retenu pour la proposition : archive append-only** : lors de la découverte d'une version, enregistrer une copie immuable distincte (`date + SHA256 brut`), vérifiée par relecture/checksum ; en cas de réexport ne pas supprimer l'ancienne. Éviter la création de copies réelles avant une autorisation spécifique de traitement des données de santé.
- Journal/ledger doit référencer le **Drive file ID**, éventuellement le revision ID, le hash brut, le hash sémantique, la date d'observation et le statut ; la liste `revisions.list` est une source d'information, **pas** un substitut à l'archive.
- Une revision ne changeant que `metadata.export_timestamp` est un **nouvel objet d'archive** mais un **NOOP métier Supabase**. Une variation physiologique entraîne un examen qualité et une réconciliation auditée.

### Réconciliation locale avec exports réels et Supabase (31/12/2026)

**Qualification indépendante en lecture seule :** un contrôleur local reproduisant les règles C1 a examiné les deux versions de production `1.14` du 28/12 (manuel et automatique) et le 29/12, sans écrire de données et sans publier les fichiers bruts.

- **Trois JSON de production acceptés**, chacun avec **17 agrégats candidats** P1/P2. Validation des champs, des 9 provenances Zepp explicites, des stades de sommeil, du nombre de relevés et des moyennes recalculées de FC/HRV : **0 rejet et 0 avertissement** dans les fichiers vérifiés.
- **Idempotence métier prouvée** pour deux versions du 28/12 : hash SHA-256 brut différent, hash sémantique identique : `fb27f82bf4cee2f6b46a62dc9e36d23235ac995b2c9d72e7952f92ee51b93f22`. Ce hash identifie une version précise et ne doit pas être utilisé comme secret. Le 29/12 possède un hash sémantique distinct. Les sorties de hash n'exposent pas les séries personnelles.
- Relecture Supabase `public.metrics` : mesures déclaratives `daily_steps` et `time_in_bed` existent déjà pour les 28/12 et 29/12. Les pas appareil divergent légèrement des déclarations sur ces deux dates ; il n'y a aucune raison de remplacer les lignes déclaratives existantes. Les durées `time_in_bed` désignent un intervalle approximatif au lit, pas du sommeil effectif ; **pas de comparaison d'égalité** avec le sommeil `zepp_sleep_asleep_minutes`.
- Aucune ligne `zepp_*` déjà présente sur ces deux dates dans la requête de contrôle, donc la première simulation de publication doit construire des **INSERT candidats** (et pas des UPDATE), avec contrôles de collision. Ne pas présumer l'absence globale de doublons pour d'autres jours.
- Une série de lecture HRV horodatée ne constitue pas à elle seule une session de sommeil ni la certitude d'une moyenne nocturne : en V1, la moyenne garde la qualification *journalière observée*.
- Limite du contrôle : la qualification sur fichiers réels a exécuté un script de vérification local conforme aux règles C1, **pas un déploiement ni un test end-to-end du binaire GitHub connecté à Drive et Supabase**. Le script C1 reste validé par ses tests synthétiques automatisés. Il faudra faire tourner exactement le CLI C1 avec ces mêmes fichiers sur l'environnement d'exécution avant de clore B.

**Décision candidate pour la phase C :** clé logique journalière `vitalink:zepp:YYYY-MM-DD:metric_name:v1`, `measured_at` positionné à midi Europe/Paris puis converti en UTC, `metadata.measurement_date` conservée pour restitution en fuseau utilisateur. Ne pas mettre en œuvre l'unicité sans validation du schéma et stratégie de transaction/ledger.

### Résultat qualification CLI exact + simulations d'atomicité et d'archives (31/12/2026)

- **CLI exact de GitHub** : le fichier `tools/vitalink_ingest/dry_run.py` a été copié byte pour byte et comparé à son SHA Git blob `67ab68ce51def0b60e90fc6e7c8a287b8e25f77d`. Exécution réelle réussie sur les deux versions Vitalink 1.14 du 28/12 et celle du 29/12, 17 métriques candidates/fichier, 0 avertissement, 0 écriture. Hash sémantique du 28/12 identique (`fb27f82bf4cee2f6b46a62dc9e36d23235ac995b2c9d72e7952f92ee51b93f22`) alors que les hash bruts diffèrent ; le 29/12 est distinct.
- **Qualification transactionnelle synthétique** : `tools/vitalink_ingest/reconcile_sim.py` et tests SQLite isolés, utilisant une clé unique logique uniquement dans le modèle simulé : INSERT initial ; NOOP sur réexport ; révision sélective de la métrique modifiée ; métrique absente conservée ; rollback intégral d'un lot invalide ; deux travailleurs concurrents pour un même jour n'insèrent qu'une version canonique. **Aucune DDL/DML Supabase** n'a été exécutée.
- **Qualification archive immuable synthétique** : `archive_sim.py` et tests sur répertoire local temporaire, objets adressés par SHA-256, création exclusive, relecture/checksum, conservation de l'ancienne version et détection de corruption. **Aucun fichier Drive ajouté ni modifié**.
- CI tests synthétiques sur GitHub : [workflow C1 du 31/12](https://github.com/hiryudraco-sudo/healthconnect-export/actions/runs/53002610489) **réussi**. Les essais sont reproductibles sans secret.
- **Limite majeure** : SQLite + archive locale démontrent des propriétés du **prototype**, pas du schéma PostgreSQL, du stockage Drive ni des éventuelles exécutions concurrentes Cloud Run. La phase C doit qualifier les mêmes invariants avec mécanisme transactionnel PostgreSQL concret et archive distante, après validation séparée des droits et modifications éventuelles du schéma.
- **Décision technique candidate** : séparer empreinte brute (archive), empreinte sémantique (variation du fichier métier) et empreinte par métrique (mise à jour seulement si valeur/unité changent). Garder un journal audit pour toute révision effective.

## 8. Prototype phase B — simulateur local sans écriture (30/12/2026)

- Livré : `tools/vitalink_ingest/dry_run.py`, README d'utilisation, 10 tests synthétiques et workflow CI `vitalink-ingestion-contract.yml`.
- Couvre la validation de version 1.14, date locale, horodatage, provenance explicite Zepp, cohérence du sommeil réel/veille et relevés source, champ absent versus zéro, métriques préfixées `zepp_*`, plan de lignes avec clés logiques, SHA-256 brut distinct du SHA-256 sémantique excluant `metadata.export_timestamp`.
- Contrôle automatique des cas de test sur GitHub Actions : [suite C1](https://github.com/hiryudraco-sudo/healthconnect-export/actions/workflows/vitalink-ingestion-contract.yml). Aucune connexion réseau ni clé Supabase, aucun upload Drive, aucune écriture GCP/Supabase.
- Sortie contenant des agrégats personnels : **à conserver localement, jamais committer**.
- Statut : outil de préparation **phase B commencée**. Simulations réelles par téléchargement Drive / comparaison lecture seule Supabase et gestion d'archives immuables encore à réaliser ; aucune clôture de A/B anticipée.

## 8. Jeux d'essai phase B/C à créer

Un jeu **synthétique**, sans données personnelles, devra couvrir : source Google Fit mélangée, champ absent, zéro valide, doublon exact, réexport tardif révisé, heure d'été/hiver, données de nuit entre deux dates, compte HRV > échantillons, 2 exports concurrents de la même date, source sans provenance, version inconnue, sommeil 474/433, JSON tronqué et collision avec `daily_steps` déclaré.

**Décision de sécurité :** aucune écriture Supabase, aucune création de schéma, aucun service Cloud Run/Job/Scheduler et aucun mouvement de fichier dans ce lot documentaire.
