# Bascule Node → Spring Boot — préparation lot 7

État au 24 décembre 2026 : **préparé, rien déployé, rien basculé.**
Node reste le backend de production. Aucun push, aucun service Render
créé, aucun secret touché dans ce lot.

## Ce qui a été vérifié en local (sans base, seed mémoire)

- Build `mvn -DskipTests package` : OK. Jar **25 Mo** (50 Mo avant nettoyage).
- 45 tests unitaires passés (lots 1 à 7, lanceur réflexion, Surefire
  absent du dépôt Maven hors ligne).
- Comparaison Node/Spring sur les mêmes requêtes, réponses identiques :
  `/site-content`, `/recipes` (50 recettes, mêmes champs et valeurs),
  `/community/profiles` (simple et paginé), `/auth/config`,
  erreurs 401 identiques sur `/profile`, `/favorites`, `/conversations`,
  `/notifications`, `/admin/users`, `/recipes/mine`.
- `/health` : Spring renvoie les mêmes champs que Node, plus
  `status` et `service` (sans danger pour le front).
- Référentiels `/categories`, `/countries`, `/diets`, `/allergens` :
  Spring seulement, le front ne les appelle pas, ils ne gênent pas.
- Anciens endpoints historiques (`/users`, `/steps`, `/ingredients`,
  `/favorite/check`, `/recipes/search`…) : supprimés, Spring répond
  403 vide, Node répondait 401 JSON. Le front ne les appelle jamais.
- CORS préflight `PATCH` avec `Authorization` + `X-Admin-Token` : OK
  des deux côtés (corrigé dans ce lot, `PATCH` manquait côté Spring).
- Traduction de recette portée dans ce lot :
  `POST /recipes/{id}/translate` et `/translate/report`, cache
  `cc_recipe_translations`, 501 honnête sans provider, comme Node.

## Mesures locales (machine bridée, pas Render)

- Spring, heap `-Xmx320m`, sans base : `/health` répond après
  **12,5 à 13,6 s**, mémoire RSS **221 à 224 Mo**.
- Node, sans base : 0,5 s, 65 Mo.
- Render Free = 512 Mo RAM, 0,1 CPU, sommeil après 15 min, réveil
  ~1 min annoncé. Les chiffres locaux ne prouvent pas Render :
  il faudra un service Render Free de test pour mesurer le vrai
  réveil et la RAM avant de décider. Deux services Free partagent
  les 750 h/mois : le service de test doit dormir, pas de ping.

## Nettoyage fait dans ce lot

- Supprimés : 10 anciens contrôleurs JPA, 15 entités, 15 repositories,
  `UsersService`, `TokenService`, `SecretGenerator`, vues JsonView,
  config SMTP et config secrets morte, tests correspondants.
  82 → 37 fichiers Java main. Sauvegarde avant nettoyage :
  `backups/chefcompass-backend-avant-lot7-2026-12-24.tar.gz`
  (dans `~/workspace/github/`, hors dépôt).
- Dépendances retirées : JPA/Hibernate, OAuth2/JWT, mail SMTP, Flyway.
  Ajoutée : `spring-boot-starter-jdbc` (JdbcTemplate sur `cc_*` JSONB).
- Variables mortes retirées de `.env.example` et `application.properties` :
  `JWT_SECRET`, `MAIL_HOST/PORT/USERNAME/PASSWORD`, `FLYWAY_ENABLED`,
  `JPA_SHOW_SQL`. Les sessions sont opaques, les e-mails partent en
  HTTPS Resend, comme Node.
- Dossier `k8s/` historique laissé en place, non utilisé par Render.

## Checklist bascule (à faire seulement après feu vert d'Arturo)

1. Décisions d'Arturo (voir plus bas) tranchées.
2. Sauvegarde Neon (branche ou copie) avant tout test d'écriture.
   Jamais d'écriture de test sur la base de production.
3. Créer le service Render Free de test Spring (Docker, ce dépôt),
   variables copiées depuis le service Node, `DB_URL` en format JDBC
   `jdbc:postgresql://…` (Node utilise `DATABASE_URL`, Spring non),
   `DB_USERNAME`/`DB_PASSWORD` séparés. Aucun secret dans le chat.
4. Pointer le service de test sur la copie Neon, pas la production.
5. Rejouer la comparaison Node/Spring sur la copie : lecture,
   inscription → e-mail → validation → connexion, recette ajoutée
   retrouvable, commentaire grossier bloqué, chat, Admin approuver /
   ban / suppression niveau 2 sur profil test uniquement.
6. Mesurer sur Render : démarrage à froid, RAM, `/health`, réveil
   après sommeil. Si instable en 512 Mo : rester Node ou payer,
   décision d'Arturo, aucun paiement sans feu vert.
7. Bascule : changer `apiBaseUrl` du front vers l'URL Spring,
   déployer Firebase, vérifier parcours réels mobile et desktop
   (clair/sombre, 2560×1080, chat, Admin).
8. Garder Node en réserve au moins 2 semaines, ne rien supprimer.

## Retour arrière

Remettre l'ancienne `apiBaseUrl` Node dans le front et redéployer
Firebase. Les tables `cc_*` JSONB sont lues telles quelles par les
deux backends : aucune migration de données à défaire. Les mots de
passe déjà re-hashés en BCrypt par Spring ne seraient plus lisibles
par Node (scrypt) : les comptes connectés pendant la fenêtre Spring
devraient réinitialiser leur mot de passe si on revient à Node.
Les sessions opaques, elles, sont compatibles dans les deux sens.

## Décisions qui restent à Arturo

1. **Réveil Render Free** : accepter ~1 min de réveil + démarrage JVM
   après 15 min sans trafic, ou rester Node en production et garder
   Spring en portfolio, ou payer un service (feu vert prix requis).
2. **Sessions** : déjà compatibles (même format opaque), pas de
   reconnexion globale nécessaire. Reste le point mots de passe
   BCrypt ci-dessus en cas de retour arrière.
3. **Schéma** : JSONB `cc_*` d'abord (fait, sûr) ou schéma relationnel
   propre ensuite pour le CV (travail et risque supplémentaires).
4. **Service de test Render** : feu vert pour le créer (gratuit,
   partage les 750 h) et pour copier les variables du service Node.
5. **Traduction** : brancher un provider gratuit (`TRANSLATION_URL`)
   ou laisser le 501 honnête, comme aujourd'hui côté Node.
