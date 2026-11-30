# Déploiement en production — Survey Analytics × Survey Solutions HQ de l'ANSD

Survey Analytics s'installe **à côté** du Survey Solutions HQ de l'ANSD. Il n'y touche pas : il le lit
par son API (REST, GraphQL, exports) avec les identifiants des utilisateurs qui se connectent.

```
Navigateur ──HTTPS──▶ Reverse proxy de l'hôte ──▶ frontend (nginx) ──▶ backend (Spring Boot) ──HTTPS──▶ HQ ANSD
                                                                             │
                                                                             └──▶ PostgreSQL Analytics (volume Docker)
```

## 1. Prérequis

| Élément | Détail |
|---|---|
| Serveur | Linux 64 bits, 2 vCPU, 4 Go de RAM minimum (8 Go recommandés), 20 Go de disque |
| Logiciels | Docker Engine ≥ 24 avec le plugin `docker compose`, Git |
| Réseau sortant | Le serveur doit joindre l'URL du HQ (443) |
| Réseau entrant | 443 (et 80 pour la redirection) vers le reverse proxy |
| Nom de domaine | Ex. `analytics.ansd.sn`, avec son certificat TLS |
| Compte HQ | Chaque utilisateur se connecte avec un compte HQ ayant le rôle **API user**, rattaché au workspace des enquêtes |

> Les comptes **API user** se créent dans HQ : *Teams and Roles → API Users*. La plateforme ne stocke
> aucun mot de passe : chaque connexion est vérifiée par le HQ.

## 2. Installation

```bash
sudo mkdir -p /opt/survey-analytics && sudo chown "$USER" /opt/survey-analytics
git clone https://github.com/gueyendiaga/survey-solutions.git /opt/survey-analytics
cd /opt/survey-analytics
git checkout main

cp .env.production.example .env.production
chmod 600 .env.production
```

Compléter `.env.production` :

| Variable | Exemple | Rôle |
|---|---|---|
| `SURVEY_SOLUTIONS_BASE_URL` | `https://hq.ansd.sn` | URL du HQ de l'ANSD, sans `/` final |
| `SURVEY_SOLUTIONS_WORKSPACE` | `endes` | Workspace de repli (voir ci-dessous) |
| `ANALYTICS_ALLOWED_ORIGIN` | `https://analytics.ansd.sn` | URL publique de la plateforme |
| `ANALYTICS_DB_PASSWORD` | `openssl rand -base64 32` | Mot de passe de la base interne |
| `ANALYTICS_SESSION_COOKIE_SECURE` | `true` | Cookies uniquement en HTTPS |
| `ANALYTICS_HTTP_BIND` | `127.0.0.1:8088` | Écoute du conteneur (voir §3) |

**Workspaces** : à la connexion, chaque utilisateur voit les workspaces HQ actifs auxquels son
compte a accès, et en change depuis le menu latéral (le premier est sélectionné, puis le dernier
choisi). `SURVEY_SOLUTIONS_WORKSPACE` ne sert qu'à lire cette liste si HQ refuse la route racine,
et sur un HQ sans workspaces. Un compte rattaché à aucun workspace voit un écran explicatif.

**Certificat interne du HQ** : si le HQ utilise un certificat émis par une autorité interne de l'ANSD,
déposer le certificat de l'autorité (PEM, `.crt`) dans `deploy/certs/`. Il est importé au démarrage
du backend.

Vérifier que le serveur joint le HQ :

```bash
curl -I https://hq.ansd.sn/primary/api/v1/questionnaires
```

Le HQ doit répondre `401 Unauthorized` : il est joignable, l'authentification viendra des utilisateurs.

Démarrer :

```bash
docker compose -f docker-compose.prod.yml --env-file .env.production up -d --build
docker compose -f docker-compose.prod.yml --env-file .env.production ps
```

Les trois services doivent être `healthy`. La première construction prend quelques minutes, car
les tests du backend sont exécutés pendant la construction de l'image.

## 3. Publication en HTTPS

Le conteneur frontend écoute sur `127.0.0.1:8088` ; le reverse proxy de l'hôte termine le TLS.
Un exemple nginx est fourni dans [`deploy/nginx/survey-analytics.conf`](deploy/nginx/survey-analytics.conf) :

```bash
sudo cp deploy/nginx/survey-analytics.conf /etc/nginx/sites-available/
sudo ln -s /etc/nginx/sites-available/survey-analytics.conf /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
```

Si le reverse proxy est sur une autre machine, mettre `ANALYTICS_HTTP_BIND=0.0.0.0:8088` et
restreindre le port 8088 à cette machine dans le pare-feu.

Le proxy doit transmettre `X-Forwarded-Proto: https`, faute de quoi les cookies de session ne sont
pas marqués *Secure*.

## 4. Vérifications après déploiement

```bash
curl -fsS https://analytics.ansd.sn/api/health
docker compose -f docker-compose.prod.yml --env-file .env.production logs --tail=100 backend
```

`/api/health` doit renvoyer `{"status":"UP"}`. Ensuite, dans le navigateur :

1. se connecter avec un compte API user du HQ ;
2. vérifier que la liste des questionnaires du HQ s'affiche ;
3. ouvrir un questionnaire et lancer une synchronisation : elle doit se terminer en « Données à jour » ;
4. dans le journal du backend, aucune erreur `PKIX` (certificat) ni `401` (workspace ou rôle).

## 5. Mise à jour

```bash
cd /opt/survey-analytics
deploy/scripts/backup-db.sh /var/backups/survey-analytics
git pull --ff-only
sed -i "s/^ANALYTICS_VERSION=.*/ANALYTICS_VERSION=$(git rev-parse --short HEAD)/" .env.production
docker compose -f docker-compose.prod.yml --env-file .env.production up -d --build
```

Les migrations de base (Flyway) s'appliquent automatiquement au démarrage du backend. Après une mise
à jour, les utilisateurs doivent se reconnecter : les sessions sont gardées en mémoire.

**Retour arrière** : remettre l'ancienne valeur de `ANALYTICS_VERSION` et l'ancien commit
(`git checkout <commit>`), puis relancer la même commande. Si une migration de base a été appliquée
entre-temps, restaurer la sauvegarde prise avant la mise à jour (§6).

## 6. Sauvegarde et restauration

Toutes les données propres à la plateforme sont dans la base, rapports PDF compris. Les données
d'enquête restent dans le HQ et peuvent être resynchronisées.

```bash
# Sauvegarde quotidienne à 2 h, conservée 14 jours
sudo crontab -e
0 2 * * * /opt/survey-analytics/deploy/scripts/backup-db.sh /var/backups/survey-analytics 14

# Restauration
docker compose -f docker-compose.prod.yml --env-file .env.production stop backend
docker compose -f docker-compose.prod.yml --env-file .env.production exec -T analytics-db \
  pg_restore -U analytics -d analytics --clean --if-exists < /var/backups/survey-analytics/<fichier>.dump
docker compose -f docker-compose.prod.yml --env-file .env.production start backend
```

## 7. Sécurité

- `.env.production` contient le mot de passe de la base : droits `600`, jamais commité.
- La base PostgreSQL n'est pas exposée hors du réseau Docker.
- Le backend tourne sous un utilisateur sans privilèges ; nginx ajoute les en-têtes de sécurité
  (`X-Frame-Options`, `X-Content-Type-Options`, `Referrer-Policy`) et le proxy de l'hôte ajoute HSTS.
- **Rejet automatique** : en mode « Automatique », la plateforme rejette des interviews dans le HQ
  de production avec le compte de l'utilisateur qui déclenche la synchronisation. Commencer chaque
  enquête en mode « Simulation » et valider les règles avec l'équipe qualité avant de l'activer.
- Les journaux Docker sont limités à 5 × 20 Mo par service.

## 8. Dépannage

| Symptôme | Cause probable | Action |
|---|---|---|
| Connexion refusée pour tous | URL HQ erronée | Vérifier `SURVEY_SOLUTIONS_BASE_URL` |
| « Aucun workspace disponible » | Compte rattaché à aucun workspace actif | Ajouter le compte à un workspace dans HQ, puis se reconnecter |
| `PKIX path building failed` | Certificat HQ émis par une autorité interne | Déposer le certificat de l'autorité dans `deploy/certs/` puis redémarrer le backend |
| « Identifiant ou mot de passe incorrect » | Compte sans rôle API user ou hors workspace | Corriger le compte dans HQ |
| Déconnexions répétées en HTTPS | `X-Forwarded-Proto` non transmis | Corriger le reverse proxy (§3) |
| Synchronisation en échec sur une grosse enquête | Export HQ trop long | Augmenter `ANALYTICS_EXPORT_TIMEOUT` (ex. `PT2H`) |
