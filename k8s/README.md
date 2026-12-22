# Kubernetes (manifests assainis)

Manifests verifies ligne par ligne, sans aucun secret ni host reel :

- `backend-deployment.yaml` : image generique `chefcompass-backend:latest`
  a remplacer par votre registre ; port conteneur 3000 ; toutes les valeurs
  sensibles viennent de `secretKeyRef` (`db-secrets`, `jwt-secrets`,
  `email-secrets`), a creer hors depot, par exemple :

  ```bash
  kubectl create secret generic db-secrets \
    --from-literal=db-username='<user>' --from-literal=db-password='<password>'
  kubectl create secret generic jwt-secrets \
    --from-literal=jwt-secret='<long-random-secret>'
  kubectl create secret generic email-secrets \
    --from-literal=email-username='<user>' --from-literal=email-password='<password>'
  ```

- `app-service.yaml` : port 80 vers 3000.
- `app-ingress.yaml` : host d'exemple `chefcompass.example.com` a remplacer.
- `postgres-*.yaml` : PostgreSQL 15.2, identifiants via `db-secrets`.

Aucun fichier `*-secrets.yaml` n'est fourni : les secrets ne doivent jamais
etre committes.
