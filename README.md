# JobTracker

**A self-hosted job application tracker that reads your Gmail and updates your pipeline for you, using a local LLM so your emails never leave your machine.**

![Dashboard](docs/screenshots/dashboard.png)

Most trackers are spreadsheets you forget to update. JobTracker scans your inbox, works out which emails are about job applications ("Thank you for applying", "Schedule an interview", "We'll move forward with other candidates"), and moves each application through the pipeline automatically. Classification runs on [Ollama](https://ollama.com) on your own computer, so no email content is sent to a third-party AI service.

## Try it in 2 minutes (no Gmail needed)

You only need [Docker Desktop](https://www.docker.com/products/docker-desktop/).

```bash
git clone https://github.com/ankitagupta21/Job-Tracker.git
cd Job-Tracker
DEMO_MODE=true docker compose up --build
```

Open **http://localhost:3000**. 18 sample applications with status history are loaded for you. (No `.env` file is required; defaults are built in.)

Prefer an empty tracker? Run `./start.sh` (or plain `docker compose up --build`) and click **Load sample data** on the dashboard whenever you like.

To stop everything: `docker compose down` (add `-v` to also delete the database).

## Features

- **Automatic Gmail scanning** every 30 minutes, read-only (`gmail.readonly` scope), with incremental scan tracking so each email is processed once
- **Local-LLM email classification** (Ollama) that returns company, role, status and a confidence score, replacing brittle keyword matching
- **Manual management**: add, edit, soft-delete and restore applications (Trash page)
- **Status pipeline**: Applied, Online Test, Interview, Offered, Rejected, with a full **status history** per application, marked `AUTO` (from email) or `MANUAL`
- **Duplicate detection** on company + role + applied date
- **Event-driven**: every status change publishes an event to a Kafka topic (`application.created`, `.interview`, `.oa`, `.offered`, `.rejected`)
- **Installable PWA** frontend
- **Privacy-first**: runs entirely on your machine; Gmail OAuth tokens are stored locally in `~/.job-tracker`
- **Connection health checks**: Settings shows when Gmail isn't configured or when a token has expired or been revoked

![Application detail with status history](docs/screenshots/application-detail.png)

## Architecture

```mermaid
flowchart LR
    U[Browser] --> F[React PWA<br/>:3000]
    F -->|REST| B[Spring Boot API<br/>:8080]
    B --> P[(PostgreSQL)]
    B -->|status events| K[[Kafka]]
    K --- Z[Zookeeper]
    B -->|OAuth2, read-only| G[Gmail API]
    B -->|classify emails| O[Ollama<br/>runs on your host]
```

Five containers run via Docker Compose: `frontend`, `backend`, `db`, `kafka`, `zookeeper`. Ollama runs on your host machine and the backend reaches it at `host.docker.internal:11434`.

### Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 17, Spring Boot 3.5, Spring Data JPA, Spring Scheduling |
| Database | PostgreSQL 15 |
| Messaging | Apache Kafka (Confluent 7.4) + Zookeeper |
| AI | Ollama (`llama3`) for email classification |
| Email | Gmail API v1, OAuth2 (web flow) |
| Frontend | React 19, React Router, Tailwind CSS, Axios, service worker (PWA) |
| Infra | Docker, Docker Compose |

## Connect Gmail (optional, about 5 minutes)

Gmail scanning needs your own Google OAuth client, because Google requires every app to be registered. Nothing leaves your machine except calls to Google's Gmail API.

1. Open the [Google Cloud Console](https://console.cloud.google.com/), create a project, and **enable the Gmail API**.
2. Go to **APIs & Services → OAuth consent screen**. Choose **External**, fill in the basics, and under **Test users** add your own Gmail address.
3. Go to **Credentials → Create credentials → OAuth client ID**. Choose **Web application** and add this **Authorized redirect URI**:
   `http://localhost:8080/auth/gmail/callback`
4. Download the JSON file and save it as **`~/.job-tracker/credentials.json`** (create the folder if needed; `./start.sh` creates it for you).
5. Restart the stack, open **Settings → Connect Gmail**, and approve access.

> Google keeps apps in "Testing" mode with short-lived refresh tokens (about 7 days). If Settings later says *Connection expired*, click Disconnect and connect again.

### Set up Ollama (required for Gmail classification)

```bash
# install from https://ollama.com, then:
ollama pull llama3
```

Keep Ollama running while the app is up. If it isn't running, emails can't be classified and will be skipped rather than guessed. On Linux, start Ollama with `OLLAMA_HOST=0.0.0.0` so the container can reach it.

## API

| Method | Endpoint | Description |
|---|---|---|
| GET / POST | `/api/applications` | List (optional `?status=`) or create |
| GET / PUT / DELETE | `/api/applications/{id}` | Read, update (fields or status), soft-delete |
| GET | `/api/applications/{id}/history` | Status change history |
| GET / POST | `/api/applications/deleted`, `/{id}/restore` | Trash and restore |
| GET | `/api/gmail/status` | Connection state: `NOT_CONFIGURED`, `NOT_CONNECTED`, `CONNECTED`, `TOKEN_INVALID` |
| POST | `/api/gmail/sync` | Trigger a scan now |
| POST | `/api/gmail/disconnect` | Revoke token and disconnect |
| POST | `/api/demo/seed` | Load sample data (only when the database is empty) |
| GET / POST | `/api/ai/status`, `/api/ai/parse-email`, `/api/ai/match-resume`, `/api/ai/interview-coach` | Ollama-backed endpoints (backend only, no UI yet) |

## Configuration

Everything has a working default. To override, copy `.env.example` to `.env`. Set `DEMO_MODE=true` to seed sample data on startup.

## Project structure

```
backend/    Spring Boot API (controller, service, gmail, ai, scheduler, kafka config, demo)
frontend/   React app (pages: Dashboard, Add, Detail, Settings, Trash)
docs/       Landing page + screenshots
docker-compose.yml, start.sh
```

## Roadmap

- Needs-review queue for low-confidence emails
- Enforce valid status transitions
- Kafka consumer for notifications and a daily digest
- Tests and CI
