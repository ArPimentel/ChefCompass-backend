# ChefCompass — Backend

API REST de ChefCompass : recettes, ingrédients, allergènes, régimes,
favoris, avis et comptes utilisateurs (inscription, connexion JWT,
réinitialisation de mot de passe par e-mail).

Site déployé sur Firebase : https://chef-compass-lille.web.app/ · API Render en ligne · code back-end Spring Boot en dépôt séparé.

> Export propre réalisé localement à partir de l'ancien dépôt privé.
> Aucun secret, aucun dump de base et aucun compte réel ne sont inclus.
> Les anciennes credentials de l'ancien dépôt doivent être considérées
> comme compromises et rotatées (clé de compte de service cloud, mots de
> passe base/e-mail, secret JWT) avant toute mise en production.

## Stack

- Java 17, Spring Boot 3.1.1 (Web, Data JPA, Security, Validation, Mail)
- PostgreSQL (pilote JDBC, versions gérées par le parent Spring Boot)
- JWT HS256 via Spring Security OAuth2 Resource Server (Nimbus)
- springdoc-openapi 2.1.0 (Swagger UI sur `/swagger-ui/**`, spec `/v3/**`)
- Flyway **activé par défaut** : schéma versionné dans `src/main/resources/db/migration` (`V1__init.sql`, sans données), Hibernate en `ddl-auto=validate`
- Package historique `com.templateproject.api` conservé tel quel

Nettoyage du `pom.xml` : retrait de springfox 3.0.0 (incompatible Spring
Boot 3), de jjwt 0.11.2 (redondant avec Nimbus, inutilisé dans le code),
de `javax.mail`, `jaxb-api`, du connecteur Cloud SQL, des versions
épinglées incohérentes (JUnit 5.8, Mockito 4, spring-boot-test 2.5.4,
spring-security 6.1.1 en dur) et des exclusions contradictoires sur
`spring-boot-starter-data-jpa`. javafaker est conservé uniquement pour le
générateur de seed désactivé (voir Limites connues).

## Lancement

Prérequis : JDK 17, Maven, une base PostgreSQL accessible (vide ou déjà
migrée par Flyway ; le schéma est créé par `db/migration` au démarrage).

```bash
cp .env.example .env   # remplir les valeurs, ne jamais committer .env
export $(grep -v '^#' .env | xargs)
mvn spring-boot:run
```

L'API écoute sur le port **3000** par défaut (`PORT` pour changer).
Contrôle rapide : `GET http://localhost:3000/health`.

Docker :

```bash
docker build -t chefcompass-backend .
docker run --env-file .env -p 3000:3000 chefcompass-backend
```

L'image ne contient aucun secret : toute la configuration passe par les
variables d'environnement. Manifests Kubernetes assainis dans `k8s/`
(secrets à créer hors dépôt, voir `k8s/README.md`).

## Variables d'environnement requises

| Variable | Rôle |
|---|---|
| `DB_URL` | URL JDBC, ex. `jdbc:postgresql://localhost:5432/chefcompass` |
| `DB_USERNAME` / `DB_PASSWORD` | Identifiants PostgreSQL |
| `JWT_SECRET` | Secret de signature JWT HS256 (long et aléatoire, obligatoire) |
| `MAIL_HOST` / `MAIL_PORT` | Serveur SMTP (défauts non secrets : `smtp.example.com`, `587`) |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | Identifiants SMTP |
| `PORT` | Port HTTP (défaut 3000) |
| `CORS_ALLOWED_ORIGINS` | Origines CORS, séparées par des virgules (défaut `http://localhost:4200`) |
| `FRONTEND_BASE_URL` | Base des liens e-mail, ex. reset password (défaut `http://localhost:4200`) |
| `FLYWAY_ENABLED` | `true` par défaut ; `false` uniquement pour un diagnostic ponctuel |
| `JPA_SHOW_SQL`, `LOG_LEVEL` | Réglages de log optionnels |

`src/main/resources/application.properties` ne contient que des
`${VAR}` avec des défauts non secrets ; `.env.example` liste les
variables sans aucune valeur.

## Endpoints (15 controllers)

| Controller | Endpoints |
|---|---|
| Allergen | `GET /allergens` |
| Category | `GET /categories` |
| Country | `GET /countries` |
| Diet | `GET /diets` |
| Ingredient | `GET /ingredients` |
| Recipe | `GET /recipes`, `GET /recipes/{recipeSlug}`, `GET /recipes/Slug`, `GET /recipes/country`, `GET /recipes/category`, `GET /recipes/ingredients`, `GET /recipes/Diet`, `GET /recipes/Allergen`, `GET /recipes/search`, `POST /recipes`, `DELETE /recipes/{recipeId}`, `DELETE /recipes/additional/{recipeId}` |
| CreateRecipe | `GET /createRecipe/isCreated`, `POST /createRecipe/create` |
| Favorite | `POST /favorite/create`, `GET /favorite/check`, `DELETE /favorite/delete` |
| IngredientsRecipe | `POST /ingredients-recipe` |
| RecipesAllergens | `POST /recipesallergens` |
| RecipesDiets | `POST /recipesdiets` |
| Review | `POST /reviews` |
| Step | `POST /steps` |
| Users | `GET /users`, `GET /users/{id}`, `POST /users/create`, `POST /auth/login`, `POST /auth/forgot-password`, `POST /auth/check-email`, `PUT /auth/reset-password` |
| Health | `GET /health` |

## Limites connues / à corriger avant exposition publique

- **Base existante** : les migrations historiques (données utilisateurs
  réelles) n'ont pas été reprises. `V1__init.sql` (sans données, générée
  depuis les entités JPA) est appliquée par Flyway, activé par défaut,
  et Hibernate valide (`ddl-auto=validate`). Une base préexistante non vide
  sans historique Flyway doit être revue puis baselinée explicitement.
- **Security `permitAll` à durcir** : `SecurityConfiguration` autorise
  publiquement de larges pans de l'API (`/users/**`, `POST /recipes/**`,
  `/ingredients-recipe`, `/recipesallergens`, `/recipesdiets`, Swagger),
  avec des règles dupliquées et contradictoires. À restreindre avant
  toute exposition.
- **Générateur Faker à désactiver** : `UserGeneratorRepository` génère
  des utilisateurs de seed. Il n'est volontairement pas enregistré comme
  bean Spring (aucune annotation de stéréotype) et exige
  `SEED_USER_PASSWORD` dans l'environnement ; ne pas l'activer en
  production, et envisager de le supprimer avec javafaker.
- **Tests non vérifiés** : `ApiApplicationTests` (`@SpringBootTest`)
  exige une base et les variables d'environnement ; `UsersServiceTest`
  est un test unitaire Mockito migré en JUnit 5 mais non exécuté ici ;
  `StarttlsTest` est ignoré sans `MAIL_USERNAME`/`MAIL_PASSWORD`.
- Compilation non vérifiée dans l'environnement d'export (ni JDK ni
  Maven disponibles) : lancer `mvn -DskipTests package` avant tout usage.

## Licence

Tous droits réservés — Arturo Pimentel Rojas. Voir `LICENSE`.


## Finition sécurité / CI

- Écritures (POST/PUT/PATCH/DELETE) authentifiées par JWT ; seuls `POST /auth/**` et les GET publics recettes/ingrédients/catégories/allergènes sont ouverts. Swagger n'est plus public.
- CORS : origines via `CORS_ALLOWED_ORIGINS` (défaut localhost:5173,3000), sans credentials.
- Faker retiré (code + dépendance) ; le générateur de seed n'est pas un bean Spring et ne tourne jamais au démarrage.
- CI GitHub Actions (`.github/workflows/build.yml`) : Postgres éphémère + `mvn -B verify`, secrets de test uniquement.
- Flyway : dépendance présente mais **aucune migration V1** dans le dépôt et `spring.flyway.enabled=false` par défaut, `ddl-auto=none` : il faut générer `db/migration/V1__init.sql` depuis les entités (ou un schéma de référence) avant d'activer Flyway sur l'environnement en ligne, puis activer `FLYWAY_ENABLED=true`. En CI, schéma créé par Hibernate (`create-drop`) pour tester.
- API Render en ligne ; site déployé sur Firebase ; code back-end Spring Boot en dépôt séparé ; branchement du front sur l'API écran par écran.
