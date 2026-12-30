# Vitalink → Supabase C1 — simulation locale (phase B, sans écriture)

Le programme `dry_run.py` est une **préparation de lignes SQL conceptuelles** ; il n'importe rien.
Il ne possède ni client Supabase, ni accès Drive, ni appel réseau, ni clé d'API.

Depuis la racine du dépôt :

```bash
python3 tools/vitalink_ingest/dry_run.py /chemin/prive/health_2026-12-29.json --level P1 --out /chemin/prive/plan_2026-12-29.json
python3 -m unittest discover -v -s tools/vitalink_ingest -p 'test_*.py'
```

**Attention :** ne pas committer le résultat, qui contient des valeurs physiologiques personnelles. Ne pas le transmettre à un service d'analyse externe sans nécessité. Un rapport anonymisé d'exécution pourra être ajouté dans un second temps (seulement comptes de contrôles, statuts et métriques concernées).

Sortie : `status: "DRY_RUN_ONLY"`, `writes_performed: 0`, `metric_plan[]`, `raw_sha256`, `semantic_sha256`, `warnings[]`.

- Empreinte brute SHA-256 : identifie précisément les octets et la révision sauvegardée.
- Empreinte sémantique SHA-256 : sur le JSON complet à l'exception de `metadata.export_timestamp`, avec clés JSON triées. Deux réexports ne modifiant que l'horodatage sont équivalents, donc NOOP métier. Si une valeur ou un relevé individuel varie, l'empreinte change.
- `logical_key` : `vitalink:zepp:{date}:{metric}:v1` — candidat de clé métier. Ce n'est pas encore une contrainte unique SQL.
- Seuls les champs présents deviennent des candidats ; une absence n'efface jamais un ancien enregistrement.
- En cas d'erreur sur la source, la date, la version ou le sommeil, le programme met le fichier en quarantaine (code de sortie 2).
- L'analyse actuelle considère l'HRV comme une moyenne **journalière**, pas nocturne.
- Calorie/poids/distance ne sont pas inclus dans le plan P1/P2 ; distance reste un sujet P3 non qualifié.
- Le mode local n'implémente pas encore : téléchargement OAuth Drive, archive immuable, comparaison avec une table de ledger, verrou transactionnel SQL, ni déploiement GCP. Ces points exigent une recette et, pour toute écriture réelle/DDL, une autorisation distincte.

L'étape suivante est la validation des copies et révisions Drive (IDs, champs revisions, comportement overwrite), puis une simulation en lecture seule contre Supabase avec une politique d'idempotence transactionnelle. Il ne faut pas activer les écritures Supabase sur la base de cette première simulation.
