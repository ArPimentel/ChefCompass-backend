# Chefs' Compass — Backend Spring Boot

Site en ligne : https://chef-compass.fr/ — API REST de Chefs' Compass en Java 17 / Spring Boot 3.1.1 :
mêmes chemins et mêmes réponses JSON que le backend Node, tables
`cc_*` JSONB lues telles quelles, sessions opaques révocables,
mots de passe BCrypt (scrypt Node accepté puis re-hashé).

> État au 25 décembre 2026 — **Spring Boot de test en ligne sur Render, bascule pas encore faite**.
> Le site en ligne tourne encore sur le backend Node.js.
> Ce projet Spring Boot est la base complète reprise pour la migration,
> il tourne en **service de test gratuit sur Render** (health OK, 50 recettes) et ne remplace pas encore la production.
> Plan complet : `plan-migration-spring-boot-chefs-compass.md`.
> Checklist bascule, mesures et décisions restantes : `BASCULE.md`.
>
> Lot 7 fait (préparation seulement) : anciens endpoints JPA/JWT/SMTP
> supprimés (82 → 37 fichiers Java, jar 50 → 25 Mo), traduction de
> recette portée (`POST /recipes/{id}/translate|/translate/report`),
> CORS `PATCH` + `X-Admin-Token` corrigé, comparaison locale
> Node/Spring identique sur lecture publique, `/auth/config` et
> erreurs 401, démarrage local sans base 12,5–13,6 s et 221–224 Mo
> RSS en heap 320 Mo (machine bridée, pas Render). Service Render de test créé le 24 décembre 2026, aucune bascule, Node reste en production.
>
> Lot 1 fait : `GET /health`, `/site-content`, `/recipes`,
> `/community/profiles` et référentiels (`/categories`, `/countries`,
> `/diets`, `/allergens`) lisent les tables `cc_*` JSONB de Neon,
> sans migration de données. Base absente = recettes de référence
> en mémoire, comme Node.
>
> Lot 6 fait : design e-mails complet Chefs' Compass FR/EN/ES porté de
> Node (`EmailDesign` : modèle premium tableaux + styles inline, texte +
> HTML, échappement systématique) pour vérification, bienvenue, reset,
> mot de passe modifié, suppression de compte, annonce et modèles
> éditables Admin (ban, profil, photo, e-mail type, suppression par
> l'administration avec motif) ; e-mail admin français simple dans le
> même design (suppression niveau 2 avec motif et lien 1 h, nouveau
> membre, photos à vérifier, signalements) ; sanctions commentaire
> (avertissement, silence 24 h, suspension 7 jours) par modèles par
> défaut rendus en design ; retour après fin de suspension :
> réactivation automatique + notification `profile-unbanned` + e-mail
> `unbanned` une seule fois ; alerte nouvel appareil à la connexion
> (empreinte stable hashée, une seule fois par appareil, jamais à
> l'amorçage, détails appareil/navigateur/lieu approximatif/date,
> jamais d'IP, échec d'envoi jamais bloquant). Envoi Resend HTTPS
> texte + HTML. Aucun envoi réel en test.
>
> Lot 5 fait : Admin complet compatible Angular/Node (membres, création,
> profil test réservé aux e-mails de test, rôles, ban/déban avec motif et
> durée, pause/reprise, photo et profil en suppression niveau 2, édition
> commentaire/étoiles), message admin direct, annonce aux profils complets,
> e-mail type vide aux membres approuvés, recettes en lot avec
> aperçu/annuler côté front/appliquer transactionnel + export/import JSON,
> contenu du site et modèles e-mails éditables avec envoi test, file de
> modération profils/contenu/images (modérateur limité à la file),
> historique permanent des suppressions et confirmation niveau 2
> (lien 1 h usage unique, mot de passe admin + `SUPPRIMER`, motif et
> e-mail à la personne). Rôles vérifiés côté serveur ; `ADMIN_TOKEN`
> optionnel comme Node, session admin réelle exigée pour les envois et
> les contenus. >
> Lot 4 fait : amis et demandes de connexion, conversations et
> messages complets (réponse citée, réactions, épingler, masquer,
> transférer, traduire si provider configuré sinon 501 honnête,
> signaler, partage de recette unitaire/en lot avec presets FR/EN/ES,
> préférences épingler/sourdine/supprimer pour soi, lu/non-lu),
> fil direct admin invisible non répondable par défaut + mode
> répondable, notification admin seule sans fil, notifications
> (catégories, sourdine, son/volume/vibration, lu/tout lu),
> présence heartbeat/offline et appareils connectés regroupés
> (détection Xiaomi sur preuve, lieu approximatif en-têtes ou
> service gratuit, révocation par groupe et des autres appareils).
> Mêmes chemins et réponses JSON que Node, tables `cc_*` JSONB.
>
> Lot 3 fait : profil (bio ≥ 30 + spécialité, photo en modération),
> pause/reprise avec déconnexion complète, présence heartbeat/offline,
> blocages, recettes membre créer/modifier (validation serveur complète,
> photo en modération, jamais publiée automatiquement sans provider IA),
> favoris, commentaires/avis avec filtre langage grossier FR/EN/ES et
> sanctions progressives, signalements, suppression de compte
> (recettes supprimées ou anonymisées), demande de suppression
> niveau 2 par e-mail admin, changement de mot de passe depuis le profil.
> Mêmes chemins et mêmes réponses JSON que Node, tables `cc_*` JSONB.
>
> Lot 2 fait : inscription avec vérification e-mail obligatoire
> (Resend, refus honnête sans clé), renvoi avec cooldown 60 s,
> connexion (ancien scrypt Node vérifié puis re-hash BCrypt),
> sessions opaques révocables 90 jours / 10 max compatibles Angular,
> logout, liste/révocation des sessions, mot de passe oublié/reset,
> Google et reCAPTCHA si configurés, rate-limit 20/10 min,
> rôles admin/modérateur vérifiés côté serveur sur `/admin/**`,
> ban (avec fin automatique) et pause respectés. Mêmes chemins et
> mêmes réponses JSON que Node. 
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

- **Pas encore testé contre une copie Neon ni sur Render** :
  comparaison Node/Spring faite en local sans base seulement.
  Service Render Free de test et copie de base avant toute bascule,
  voir `BASCULE.md`.
- **Traduction** : recettes et messages codés, provider gratuit non
  branché, 501 honnête sans `TRANSLATION_URL`, comme Node.
- **Tests** : 45 tests sans base (lanceur réflexion, Surefire JUnit
  absent du dépôt Maven hors ligne local). `ApiApplicationTests`
  exige une base et les variables d'environnement. À relancer avec
  `mvn test` quand le réseau Maven est disponible.
- **Retour arrière mots de passe** : un compte connecté sous Spring
  passe en BCrypt, illisible par Node en cas de retour arrière
  (réinitialisation nécessaire). Sessions compatibles des deux côtés.

## Licence

Tous droits réservés — Arturo Pimentel Rojas. Voir `LICENSE`.
