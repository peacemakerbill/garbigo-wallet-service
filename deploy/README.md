# Deploying the Wallet service

This guide was written by tool/deploy_sync.py in the garbigo-ai-service repository. Run it again after a service gains settings.

Multi-provider wallet (M-Pesa Daraja, Stripe, PayPal, Flutterwave, NOWPayments) for deposits, withdrawals and transfers. It listens on port **8084**; health check: `GET /system/health`.

The same Docker image runs everywhere. What changes between environments is only the environment variables.

## The settings every platform needs

| Setting | What it is |
|---|---|
| `MONGODB_URI` | MongoDB connection string, for example from MongoDB Atlas. Use a database of its own. |
| `REDIS_HOST` | Redis host. If your Redis gives one address with the password in it (Heroku, Fly.io), set SPRING_DATA_REDIS_URL to that instead. |
| `MAIL_USERNAME` | The Gmail address that sends mail. |
| `MAIL_PASSWORD` | A 16 character Gmail App Password. |
| `AUTH_SERVICE_URL` | Public or private address of the auth service. |
| `INTERNAL_API_KEY` | The shared key for calls between services: the same value in every service that uses it. |
| `JWT_SECRET` | The same value in every Garbigo service, or tokens from the auth service are refused. openssl rand -base64 32 |
| `FRONTEND_URL` | Address of the web app, used in email links and for CORS. |

Every other setting has a starting value, listed in `deploy/env/production.env.example` (a file you can paste into any platform's bulk editor). Provider credentials and similar settings start as sandbox placeholders from `docker/defaults.env`, so the service starts with only the table above filled in; put real values in the platform when you use them.

**Files.** This service keeps nothing on disk.

**Redis with a password or TLS.** `REDIS_HOST` and `REDIS_PORT` are enough for Redis on a private network. For a managed Redis that needs a password, set `SPRING_DATA_REDIS_URL` (for example `rediss://default:password@host:6379`); Spring reads it ahead of the host and port.

## Coolify (self hosted)

Coolify builds from this repository and runs the service next to its own MongoDB and Redis.

1. **New resource.** Project, Environment, New Resource, Public Repository (or Private Repository with a GitHub App or deploy key), paste `https://github.com/peacemakerbill/garbigo-wallet-service`, choose the branch.
2. **Build pack.** Choose **Docker Compose**. Base Directory `/deploy`. Docker Compose Location `/docker-compose.coolify.yml`.
3. **Environment variables.** Coolify lists every `${...}` of the file. Fill the ones marked required: `MAIL_USERNAME`, `MAIL_PASSWORD`, `AUTH_SERVICE_URL`, `INTERNAL_API_KEY`, `JWT_SECRET`, `FRONTEND_URL`. Leave `MONGODB_URI` empty to use the MongoDB the file starts, or paste an Atlas address.
4. **Domain.** Under Domains give the service your address, with the port: `https://wallet.example.com:8084`. Coolify's proxy gets the certificate.
5. **Deploy.** Watch the deployment log. The container is healthy when the health check passes.

To run **all Garbigo services together** in one Coolify resource, use `deploy/platform` in the garbigo-ai-service repository instead.

The simpler alternative for this one service is the **Dockerfile** build pack: pick it, set the exposed port to 8084, paste `deploy/env/production.env.example` into the variables (Developer view), and add MongoDB and Redis from Coolify's one click databases, using their internal addresses.

## Docker Compose on any server

```bash
cp .env.example .env
docker compose up --build
```

`docker-compose.yml` starts the service, MongoDB, Redis on this machine. To run the published image instead of building, use `ghcr.io/peacemakerbill/garbigo-wallet-service:production`.

## Render

Dashboard, New, Blueprint, pick this repository, Blueprint path `deploy/render.yaml`. Render asks for each value marked `sync: false`. MongoDB is not on Render: use MongoDB Atlas.

## Heroku

```bash
heroku create garbigo-wallet --stack container
heroku config:set -a garbigo-wallet MONGODB_URI=... JWT_SECRET=...   # the table above
git push heroku main
```

`heroku.yml` and `app.json` are at the repository root. Heroku has no MongoDB and keeps no files between restarts.

## Fly.io

```bash
fly apps create garbigo-wallet
fly secrets import -a garbigo-wallet < deploy/env/production.env
fly deploy . --config deploy/fly.toml --dockerfile Dockerfile
```

## Railway

New Project, Deploy from GitHub repo. `deploy/railway.json` has the build and health check; copy it to the repository root if Railway does not find it. Add the variables from the table, and Railway's MongoDB and Redis plugins for the addresses.

## Images

`.github/workflows/docker-image.yml` publishes `ghcr.io/peacemakerbill/garbigo-wallet-service` on every push: `main` becomes `production`, `staging` becomes `staging`, `develop` becomes `development`, a tag `v1.2.3` becomes `1.2.3`. If the repository is private, the image is private too: sign the server in with `docker login ghcr.io`.

## If something fails

| Symptom | Likely cause |
|---|---|
| Deploy waits or refuses to start | A required variable is empty. Coolify names it. |
| Container restarts at once | `MONGODB_URI` is wrong, or Mongo is not reachable from the container. The log says which. |
| `401` from other services | `JWT_SECRET` is not the same value as the auth service's. |
| Health check fails for a long time | The first start takes up to 90 seconds on a small plan. Give it a bigger plan or more memory. |

The files were checked for syntax here (Compose, YAML, JSON, TOML), but the images were not built or deployed on the platforms. The first GitHub Actions run is the first real build.
