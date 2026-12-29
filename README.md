# Chefs' Compass — Backend Spring Boot

Je reprends ici l'API de [Chefs' Compass](https://chef-compass.fr/) en
Java 17 et Spring Boot 3.1.1. Je garde les mêmes chemins et les mêmes
réponses JSON que mon backend Node, pour que le site fonctionne pareil
avec l'un ou l'autre.

Pour le moment, le site en ligne tourne encore sur Node. Cette version
Spring Boot tourne en service de test gratuit sur Render, avec les
50 recettes, et je la compare à Node avant de décider d'une bascule.
Je ne basculerai pas tant que je n'aurai pas testé sur une copie de la
base et vérifié les parcours complets : inscription, e-mail, validation,
connexion, recette ajoutée et retrouvée.

Ce que j'ai déjà repris de Node :

- les comptes : inscription avec vérification e-mail, connexion, sessions
  révocables, mot de passe oublié, Google et reCAPTCHA si je les configure ;
- les profils, les recettes, les favoris, les commentaires et les avis,
  avec la modération des photos ;
- les discussions, les demandes de connexion, les notifications et
  l'alerte quand un membre se connecte depuis un nouvel appareil ;
- l'administration : membres, rôles, sanctions avec motif, annonces,
  textes du site et modèles d'e-mails modifiables, file de modération ;
- les e-mails en français, anglais et espagnol, envoyés avec Resend ;
- la traduction des recettes et des messages, si je branche un service
  de traduction.

Je lis les mêmes tables PostgreSQL que Node, sans migration de données.
Les mots de passe Node sont vérifiés puis re-hachés en BCrypt à la
connexion. Le détail de ma checklist de bascule est dans `BASCULE.md`.

## Lancer en local

Prérequis : JDK 17, Maven, PostgreSQL avec le schéma déjà créé.

```bash
cp .env.example .env        # remplir les valeurs, ne jamais committer .env
export $(grep -v '^#' .env | xargs)
mvn spring-boot:run
```

L'API écoute sur le port **3000** par défaut (`PORT` pour changer).
Contrôle rapide : `GET http://localhost:3000/health`
→ `{"ok":true,"status":"ok","recipes":50,...}` (même forme que Node)

Compiler sans lancer :

```bash
mvn -DskipTests package
```

Docker (même image que pour Render) :

```bash
docker build -t chefs-compass-backend .
docker run --env-file .env -p 3000:3000 chefs-compass-backend
```

L'image ne contient aucun secret : tout passe par les variables
d'environnement. Le heap Java est plafonné à 320 Mo pour Render Free.

## Variables d'environnement

| Variable | Rôle |
|---|---|
| `DB_URL` | URL JDBC PostgreSQL, ex. `jdbc:postgresql://localhost:5432/chefcompass` |
| `DB_USERNAME` / `DB_PASSWORD` | Identifiants PostgreSQL |
| `DB_POOL_SIZE` | Taille du pool de connexions (défaut 5) |
| `ADMIN_EMAIL` | E-mail promu admin après vérification e-mail |
| `ADMIN_TOKEN` | Jeton technique Admin optionnel, comme Node, jamais affiché |
| `RESEND_API_KEY` / `MAIL_FROM` | Envoi e-mails auth via Resend HTTPS |
| `GOOGLE_CLIENT_ID` | Connexion Google si configurée |
| `RECAPTCHA_SECRET` / `RECAPTCHA_SITE_KEY` | reCAPTCHA inscription si configuré |
| `IMAGE_MODERATION_URL` / `IMAGE_MODERATION_API_KEY` | Reconnaissance IA photo si configurée, sinon modération manuelle |
| `IMAGE_MODERATION_THRESHOLD` | Seuil IA photo, défaut 0.7 |
| `MODERATION_WEBHOOK_URL` | Webhook notification admin si configuré |
| `TRANSLATION_URL` / `TRANSLATION_API_KEY` | Traduction messages si provider configuré, sinon 501 |
| `IP_GEO_URL` | Lieu approximatif appareils, `{ip}` dans l'URL, `off` pour désactiver |
| `ADMIN_NOTIFICATION_EMAIL` | Boîte des alertes modération, repli `ADMIN_EMAIL` |
| `PORT` | Port HTTP (défaut 3000) |
| `LOG_LEVEL` | Logs, optionnel |
| `CORS_ALLOWED_ORIGINS` | Origines autorisées, séparées par des virgules |
| `FRONTEND_BASE_URL` | Base des liens e-mail |

`.env.example` liste les variables sans aucune vraie valeur.
`application.properties` ne contient que des `${VAR}`.

## Endpoints actuels

Auth `GET /auth/config`, `POST /auth/register|verify-email|
resend-verification|forgot-password|reset-password|login|google|logout|
request-password-change`, `GET /auth/session|sessions`,
`DELETE /auth/sessions/{id}`.
Compte `GET|PUT|DELETE /profile`, `POST /profile/pause|resume|presence`,
`GET /profile/blocks`, `POST /users/{id}/block|unblock`,
`DELETE /account`, présence `POST /presence/heartbeat|offline`,
`GET /presence`.
Recettes `GET /recipes` (viewer-aware), `GET /recipes/mine`,
`POST /recipes`, `PUT|DELETE /recipes/{id}` (suppression = demande
niveau 2, rien supprimé sans confirmation admin),
`POST /moderation/image`, favoris `GET|POST /favorites`,
`DELETE /favorites/{id}`.
Commentaires `GET|POST /recipes/{id}/comments|reviews`,
`POST /comments|reviews/{id}/report`, `DELETE /comments|reviews/{id}`
(demande niveau 2), `POST /deletions/request`.
Social `GET /conversations`, `POST /conversations/requests|share-recipe`,
`POST /conversations/{id}/approve|reject|read|preferences`,
`PATCH /conversations/{id}/replyable`, `DELETE /conversations/{id}`,
`GET|POST /conversations/{id}/messages`, `GET /friends`,
`DELETE /friends/{id}`, `POST /messages/{id}/reaction|pin|hide|forward|translate|report`,
`DELETE /messages/{id}` (direct seulement pour le propre message admin,
sinon demande niveau 2), notifications `GET /notifications`,
`POST /notifications/preferences|read-all`, `POST /notifications/{id}/read`,
appareils `GET /auth/sessions`, `DELETE /auth/sessions/{id}`,
`POST /auth/sessions/revoke-others`.
Public `GET /health`, `/site-content`, `/community/profiles`,
référentiels `GET /allergens|/categories|/countries|/diets`,
traduction `POST /recipes/{id}/translate|/translate/report`.
Admin `GET|POST /admin/users`, `POST /admin/test-profile`,
`PATCH /admin/users/{id}/role`, `POST /admin/users/{id}/ban|unban|pause|resume|message`,
`DELETE /admin/users/{id}` et `/admin/users/{id}/photo` (demandes niveau 2),
`POST /admin/announcement|blank-email`,
`POST /admin/recipes/bulk-preview|bulk-apply|export|import-preview|import-apply`,
`PATCH /admin/reviews|comments/{id}`, `GET|PUT|DELETE /admin/site-content`,
`GET|PUT|DELETE /admin/email-templates`, `POST /admin/email-templates/test`,
`GET /admin/moderation/queue`,
`POST /admin/moderation/profiles|content|images/{id}/approve|reject`,
`GET /admin/deletion-history`, confirmation `GET|POST /deletions/confirm`.

## Limites connues

- **Pas encore testé sur une copie de la base** : jusqu'ici, je compare
  Node et Spring en local, sans base. Je ferai ce test avant toute
  bascule, voir `BASCULE.md`.
- **Traduction** : le code est prêt pour les recettes et les messages,
  mais je n'ai pas encore branché de service de traduction. Sans
  `TRANSLATION_URL`, l'API répond 501, comme Node.
- **Tests** : 45 tests passent sans base. Le test complet
  `ApiApplicationTests` exige une base et les variables d'environnement,
  je le relance avec `mvn test` quand Maven peut joindre son dépôt.
- **Retour arrière mots de passe** : un compte connecté sous Spring
  passe en BCrypt, illisible par Node en cas de retour arrière
  (réinitialisation nécessaire). Sessions compatibles des deux côtés.

## Licence

Tous droits réservés — Arturo Pimentel Rojas. Voir `LICENSE`.
