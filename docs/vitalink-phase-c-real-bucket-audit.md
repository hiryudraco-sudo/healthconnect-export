# Phase C — contrôle en lecture seule des buckets européens du briefing

**Statut :** script disponible, tests synthétiques en CI ; inspection du projet GCP réel **non exécutée depuis ChatGPT**. Ce document ne constitue pas un feu vert de déploiement.

## Buckets identifiés dans le dépôt du briefing

- `briefing-copilote-gmail-state-522755099589` : décrit dans `BRIEFING_GMAIL_G2.md` comme créé en `europe-west1`, classe `STANDARD`, Uniform Bucket-Level Access. **Configuration actuelle à revérifier.**
- `briefing-copilote-yahoo-state-522755099589` : nom présent dans `scripts/yahoo_cloud_gcs.py`; sa localisation et sa configuration actuelles ne sont pas établies.

Les comptes WIF GitHub existants ont des contraintes strictes sur `personal-watch-agent`, sa branche `main` et souvent un **workflow précis**, avec conditions IAM pouvant cibler un seul objet. Le dépôt Vitalink ne doit **pas** tenter de réutiliser ces droits ni élargir le périmètre du briefing sans approbation.

## Lecture sur GCP, sans donnée d'objet et sans modification

Dans un environnement avec `gcloud` authentifié (par exemple Cloud Shell), récupérer la branche PR #10 et exécuter :

```bash
python3 tools/vitalink_ingest/phase_c/audit_existing_gcs.py
```

Le script appelle exclusivement `gcloud storage buckets describe` et `gcloud storage buckets get-iam-policy` pour les deux buckets identifiés. Il ne consulte **aucun contenu d'objet** et ne modifie **ni bucket, ni IAM, ni lifecycle**.

Il affiche un rapport JSON réduit avec : région, classe, UBLA, prévention d'accès public, rétention, soft delete, versionnement, règles lifecycle et résumé des rôles IAM **sans identifiants de membres**. Son code de sortie `0` indique « candidats admissibles à une revue », **pas** « prêts pour Vitalink ». Un code `2` signale un blocage/une information insuffisante. Le défaut d'accès en lecture IAM est signalé sans élargir automatiquement les droits.

Ne pas publier ce rapport complet dans un dépôt public si les règles de sécurité internes ne le permettent pas.

## Critères impératifs avant l'essai synthétique

1. **Région européenne réellement confirmée** et classe compatible avec conservation temporaire.
2. **Bucket partagé** : aucune modification des objets, règles ou droits du briefing. Toute règle de cycle de vie proposée doit conserver les règles existantes et ne cibler que `vitalink/sha256/`.
3. **Principe du moindre privilège** : identité spécifique au traitement Vitalink, autorisée uniquement à créer un objet conditionnel et à le relire sur un périmètre isolé. Pas de suppression dans son rôle ; politique de purge séparée.
4. **Rétention courte** : 14 jours restent une *hypothèse*, non une durée approuvée ; vérifier soft delete, versioning, minimum de conservation et besoin réel de reprise.
5. Le gestionnaire de versions dans Cloud Storage n'est pas le coffre-fort définitif des données : Supabase conserve les agrégats canoniques, les JSON sont temporaires. La suppression des originaux Drive relève du chantier transverse de purge.
6. **Accords ultérieurs distincts** : changement IAM, objet synthétique sur bucket réel, suppression et schéma Supabase ne sont pas autorisés par cette qualification en lecture seule.

## Conclusion à renseigner après exécution réelle

- Nom du bucket retenu et région : **à vérifier**.
- Rétention / soft delete / versioning / lifecycle : **à vérifier**.
- IAM du briefing protégé et nouvelle identité Vitalink : **non qualifiée**.
- Coûts marginaux et durée autorisée : **non homologués**.
- Passage à l'essai sur **objet synthétique**, puis qualification Supabase réelle : **bloqué par ces validations**.

Aucun secret, aucune mesure de santé et aucun contenu d'objet ne sont nécessaires pour ce contrôle.
