# JobTracker

[![CI](https://github.com/ankitagupta21/Job-Tracker/actions/workflows/ci.yml/badge.svg)](https://github.com/ankitagupta21/Job-Tracker/actions/workflows/ci.yml)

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

- **Automatic Gmail scanning** every 30 minutes (or **Sync now** from Settings), read-only (`gmail.readonly` scope). Emails are processed oldest-first with a resumable checkpoint, so a scan interrupted by an Ollama, Gmail or database failure picks up exactly where it stopped and no email is skipped
- **Local-LLM email classification** (Ollama) that returns company, role, status and a confidence score, replacing brittle keyword matching
- **Manual management**: add, edit, soft-delete and restore applications (Trash page)
- **Status pipeline**: Applied, Online Test, Interview, Offered, Rejected, with a full **status history** per application, marked `AUTO` (from email) or `MANUAL`
- **Duplicate detection** on company + role + applied date
- **One consistent status history**: manual edits and Gmail-detected changes go through the same transactional path, so a status change and its history row are saved together or not at all
- **Installable PWA** frontend
- **Privacy-first, enforced in code**: runs entirely on your machine; Gmail OAuth tokens are stored locally in `~/.job-tracker`. Every outgoing connection is checked against an allowlist (Google's Gmail and OAuth APIs over HTTPS, and your local Ollama), and the backend refuses to start if Ollama points to a remote server. An architecture test in CI fails the build if network code appears outside the approved classes. See [Privacy](#privacy)
- **Connection health checks**: Settings shows when Gmail isn't configured or when a token has expired or been revoked

![Application detail with status history](docs/screenshots/application-detail.png)

## Architecture

```mermaid
flowchart LR
    U[Browser] --> F[React PWA<br/>:3000]
    F -->|REST| B[Spring Boot API<br/>:8080]
    B --> P[(PostgreSQL)]
    B -->|OAuth2, read-only| G[Gmail API]
    B -->|classify emails| O[Ollama<br/>runs on your host]
```

Three containers run via Docker Compose: `frontend`, `backend` and `db` (about 0.6 GB of memory in total, leaving the rest for the LLM). Ollama runs on your host machine and the backend reaches it at `host.docker.internal:11434`.

### Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 17, Spring Boot 3.5, Spring Data JPA, Spring Scheduling |
| Database | PostgreSQL 15 |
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
5. Restart the stack, open **Settings → Connect Gmail**, and approve access. A first scan of the last 30 days starts immediately; Settings shows its progress and result.

> Google keeps apps in "Testing" mode with short-lived refresh tokens (about 7 days). If Settings later says *Connection expired*, click Disconnect and connect again.

### Set up Ollama (required for Gmail classification)

```bash
# install from https://ollama.com, then:
ollama pull llama3
```

**On a machine with 8 GB of RAM,** `llama3` plus Docker leaves too little memory and classification becomes very slow. Use a small model instead:

```bash
ollama pull phi3:mini
OLLAMA_MODEL=phi3:mini docker compose up --build
```

Keep Ollama running while the app is up. If it stops or times out, the scan pauses and resumes from the same email next time; nothing is guessed or dropped. On Linux, start Ollama with `OLLAMA_HOST=0.0.0.0` so the container can reach it.

## Privacy

Where your data goes:

| Data | Goes to |
|---|---|
| Gmail OAuth token | `~/.job-tracker` on your machine, and Google (`oauth2.googleapis.com`) to refresh it |
| Email search queries | Google's Gmail API (`gmail.googleapis.com`) |
| Email subject, sender and body | Your local Ollama only, for classification |
| Applications and history | The Postgres container on your machine |

How it is enforced:

- **Runtime allowlist** (`backend/.../privacy/EgressPolicy.java`): every HTTP client in the backend checks the destination before connecting. Only the two Google hosts above (HTTPS) and the configured Ollama are allowed; anything else is blocked and logged (host only, never content).
- **Ollama must be local**: `OLLAMA_BASE_URL` must point to this machine or your local network. Otherwise the backend refuses to start, unless you set `ALLOW_REMOTE_OLLAMA=true`.
- **Checked in CI**: `NetworkAccessArchTest` fails the build if any class other than the approved ones uses an HTTP client or socket, and `EgressEnforcementTest` proves blocked requests never reach a server.
- **Frontend Content-Security-Policy** (`frontend/public/index.html`): the browser only allows files from the app itself and calls to the backend at `http://localhost:8080`. No external fonts, scripts, images or analytics can load, and injected scripts (for example from malicious email content) cannot run. The service worker only ever touches the app's own files.
- **Browser test in CI** (`frontend/e2e`): Playwright opens every page of the built app in a real browser against a faked backend, records every network request, and fails on any host other than localhost or any policy violation. A second test proves the policy really blocks external requests. Run it with `npm run build && npm run test:e2e` in `frontend/` (first time: `npx playwright install chromium`).

If the backend runs on a different address, update `connect-src` and `form-action` in `frontend/public/index.html` and the API addresses in `frontend/src/api`.

Limits: the backend checks cover the app's own network code. They do not stop a third-party library that opens connections by itself; that would need network-level isolation (a possible future improvement).

## API

| Method | Endpoint | Description |
|---|---|---|
| GET / POST | `/api/applications` | List (optional `?status=`) or create |
| GET / PUT / DELETE | `/api/applications/{id}` | Read, update (fields or status), soft-delete |
| GET | `/api/applications/{id}/history` | Status change history |
| GET / POST | `/api/applications/deleted`, `/{id}/restore` | Trash and restore |
| GET | `/api/gmail/status` | Connection state (`NOT_CONFIGURED`, `NOT_CONNECTED`, `CONNECTED`, `TOKEN_INVALID`), whether a scan is running, and the last scan result |
| POST | `/api/gmail/sync` | Start a scan in the background (202; poll `/status`) |
| POST | `/api/gmail/disconnect` | Revoke token and disconnect |
| POST | `/api/demo/seed` | Load sample data (only when the database is empty) |
| GET / POST | `/api/ai/status`, `/api/ai/parse-email`, `/api/ai/match-resume`, `/api/ai/interview-coach` | Ollama-backed endpoints (backend only, no UI yet) |

## Configuration

Everything has a working default. To override, copy `.env.example` to `.env`. Useful settings: `DEMO_MODE=true` (seed sample data on startup), `OLLAMA_MODEL` (e.g. `phi3:mini`), `OLLAMA_TIMEOUT_SECONDS`, `OLLAMA_BASE_URL` (must be local; see [Privacy](#privacy)), and `GMAIL_INITIAL_LOOKBACK_DAYS` (how far back the first scan looks, default 30).

## Project structure

```
backend/    Spring Boot API (controller, service, gmail, ai, scheduler, privacy, demo)
frontend/   React app (pages: Dashboard, Add, Detail, Settings, Trash)
docs/       Landing page + screenshots
docker-compose.yml, start.sh
```

## Roadmap

- Needs-review queue for low-confidence emails
- Match emails to the right role when you've applied to several roles at one company
- Track later replies in an existing email thread
- Enforce valid status transitions
- Follow-up reminders and a daily digest (no message broker needed: this is a single-user local app, so in-process code is enough; Kafka was removed because nothing consumed its events)
