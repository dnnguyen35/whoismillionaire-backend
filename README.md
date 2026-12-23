# Whoismillionaire Backend

A knowledge game with virtual points, built with Java 21, Spring Boot 4.2.0,
Flyway and Maven Wrapper. It supports guest/account authentication, email OTP,
CHALLENGE games, four lifelines, history, leaderboards and administration APIs.

## Choose how to run

| Workflow | Profile | Database | Requirements |
| --- | --- | --- | --- |
| Run from your IDE or Maven | `dev` | File-backed H2 in `var/db/` | JDK 21; separate Redis/SMTP for endpoints that use them |
| Run the local stack | `prod` | PostgreSQL 17 in a named volume | Docker Engine and Compose plugin |

Both workflows use HTTP on port 8080; run one at a time. The Docker stack also
includes Redis 7.4 and Mailpit. It is a local setup, not a VPS deployment.
The `prod` profile keeps Secure cookies, so browser authentication needs an HTTPS
API address configured separately. Host `dev` supports HTTP cookies.

Run commands from the repository root. The Docker commands below use `sudo`;
omit it if your user already has Docker access.

## Configure the local Docker environment

### 1. Copy the template once

If you already have a working `.env`, keep it and skip this step. Preserve its
passwords and keys across restarts, especially when database volumes contain data.

```sh
cp -n .env.example .env
chmod 600 .env
```

Open `.env` in your editor. It is ignored by Git and excluded from Docker builds.
The template lists all settings with comments; most defaults can stay unchanged.

### 2. Fill the required values

| Variable | What to enter |
| --- | --- |
| `DB_USERNAME` | A local database username, for example `whoismillionaire_local` |
| `DB_PASSWORD` | A strong password used only for this local database |
| `REDIS_PASSWORD` | A separate strong password for local Redis |
| `JWT_SECRET_KEY` | Base64 encoding of at least 32 random bytes |
| `PASSWORD_RESET_MAIL_KEY` | A separate Base64 key of exactly 32 random bytes |
| `PASSWORD_RESET_URL` | Your frontend reset page; the `prod` profile requires an HTTPS URL |
| `CORS_ALLOWED_ORIGINS` | The exact frontend origin, including scheme and port |

You can generate passwords and keys locally with OpenSSL. Run each command
separately for each value, then paste the result into your private `.env`:

```sh
# For DB_PASSWORD or REDIS_PASSWORD:
openssl rand -hex 32

# For JWT_SECRET_KEY or PASSWORD_RESET_MAIL_KEY:
openssl rand -base64 32
```

Use independent values. Do not commit or share them. Single-quote manually chosen
values containing `$`, `#` or spaces so Compose preserves their literal content.
Changing `.env` does not rotate a password in an existing PostgreSQL volume.

Compose reads `.env` and forwards only the variables listed in
[compose.yaml](compose.yaml). It selects `prod` and supplies the internal
PostgreSQL, Redis and Mailpit addresses automatically. You do not need to change
`DB_URL`, `REDIS_HOST` or `SMTP_HOST` for this workflow. Exported shell variables
can override `.env` values.

Spring Boot started directly from your IDE/Maven does not automatically read
`.env`. Configure its environment in your IDE or shell instead; do not load the
Compose environment into a host development session.

### 3. Enable optional features only when needed

| Feature | Settings |
| --- | --- |
| Password-reset emails | Set `PASSWORD_RESET_DELIVERY_ENABLED=true`; Compose captures mail in Mailpit |
| Administrator account | Configure `BOOTSTRAP_ADMIN_*` as described below |
| Private R2 audio storage | Set `R2_ENABLED=true` and supply `R2_ENDPOINT`, `R2_BUCKET`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` |
| Different host ports | Set `BACKEND_PORT` or `MAILPIT_PORT` |

Signup OTP uses SMTP directly. The password-reset delivery flag controls the
separate reset-mail worker. Keep R2 disabled until you have a private bucket and
the required credentials. Full settings are documented in [.env.example](.env.example).

## Start and stop the Docker stack

```sh
sudo docker compose --env-file .env config --quiet
sudo docker compose --env-file .env up -d --build --wait --wait-timeout 180
sudo docker compose ps
```

The first build downloads images, Maven Wrapper and dependencies. The multi-stage
[Dockerfile](Dockerfile) runs `./mvnw verify`; the runtime contains only the
application JAR and Java 21 JRE with curl, running as user `10001:10001`.
BuildKit keeps the Maven cache outside the runtime image.

| Service | Local address | Data |
| --- | --- | --- |
| Backend | `http://127.0.0.1:8080` | PostgreSQL and Redis |
| Mailpit UI | `http://localhost:8025` | Disposable captured emails |
| PostgreSQL | Compose network only | `postgres-data` volume |
| Redis | Compose network only | `redis-data` volume, AOF enabled |

Wait for all four services to be healthy. Startup applies Flyway migrations,
validates the schema and provisions/selects the fixed 15-question CHALLENGE rule.
Restarts reuse the same immutable rule; existing games retain their saved rules.
Startup does not import questions or create advisor content.
Administrator creation happens only when explicitly enabled.

Useful commands:

```sh
sudo docker compose logs --tail=100 backend
sudo docker compose stop
sudo docker compose start --wait --wait-timeout 180
sudo docker compose down
```

`stop` and `down` preserve database/Redis named volumes. Do not add `--volumes`
or `-v` when data must be kept. Keep credentials and raw API responses out of logs.

After editing `.env`, apply the changed environment to the backend:

```sh
sudo docker compose --env-file .env config --quiet
sudo docker compose --env-file .env up -d --no-deps --wait --wait-timeout 180 backend
```

`restart` alone does not apply environment changes. Resource limits and optional
overrides are listed in Compose and `.env.example`.

## Host development

Use JDK 21 and the checked-in Wrapper; no separate Maven installation is needed.

```sh
mkdir -p target
./mvnw -Dspring-boot.run.profiles=dev spring-boot:run > target/dev.log 2>&1
```

The process stays in the foreground; press Ctrl-C to stop it. Host `dev` uses
persistent H2 and HTTP. Auth endpoints that use Redis need a reachable Redis
instance; signup email needs SMTP. The Compose Redis/SMTP ports are not published
for host applications. Dev JWT/mail keys are temporary unless configured, so keep
stable private keys if tokens or queued mail must survive restarts.

## Automated tests

The repository already contains service unit tests and Spring/H2 integration
tests. Run them through Maven; no manual API scripts are required:

```sh
mkdir -p target
./mvnw -o test > target/test.log 2>&1
./mvnw -o verify > target/verify.log 2>&1
```

Tests use isolated H2 databases and mocked Redis/mail/storage. They need no Docker,
external database or real email service. `verify` also packages the executable
JAR. `-o` uses cached dependencies offline; a fresh checkout needs the initial
Wrapper/dependency download with network access before offline builds work.

## Administrator setup

Bootstrap is disabled by default. To create an administrator, edit these values
in your private `.env`, then apply the backend environment change shown above:

```dotenv
BOOTSTRAP_ADMIN_ENABLED=true
BOOTSTRAP_ADMIN_EMAIL=
BOOTSTRAP_ADMIN_PASSWORD=
BOOTSTRAP_ADMIN_NICKNAME=Administrator
```

Fill in a valid email and password of 5–128 Unicode code points that meets the
server policy. On startup, bootstrap creates a missing ADMIN and linked player,
or reuses the existing linked ADMIN without changing its password/profile/lock.
It does not promote a normal account with the same email. Valid settings are
required while bootstrap remains enabled.

Changing `BOOTSTRAP_ADMIN_PASSWORD` does not change an existing account password.
Use the account APIs for password changes, recovery and locking.

## Add questions and game rules

Use your frontend, Postman or the API documentation below. Log in as ADMIN first.
Cookie-credential endpoints require a CSRF token and matching cookie; protected
admin endpoints require the issued Bearer token.

### Question bank

Keep the real JSON question bank outside the repository. Upload it as multipart
field `file`; the file limit is 10 MB. Tests use only the synthetic fixture at
[question-import-sample.json](src/test/resources/fixtures/question-import-sample.json).

| Operation | Endpoint |
| --- | --- |
| Preview without saving | `POST /api/admin/questions/import?preview=true` |
| Import and activate questions | `POST /api/admin/questions/import` |
| Browse questions | `GET /api/admin/questions` |
| Review a question | `GET /api/admin/questions/{sourceId}` |
| Change its status | `PATCH /api/admin/questions/{sourceId}/status` |

`sourceId` is the JSON ID such as `Q00001`. Import activates valid questions;
changed content creates a new immutable version. Invalid imports return 422 and
write nothing. Single-question edits reset changed content to `DRAFT`; status can
then be set to `ACTIVE` after review, or `DISABLED` to withdraw it.

### Game rules

Startup automatically selects the fixed rule, with safety milestones at questions
5 and 10 and this virtual-point ladder: 200, 400, 600, 1000, 2000, 3000, 6000,
10000, 14000, 22000, 30000, 40000, 60000, 85000, 150000. Each difficulty tier has
five questions; timed answers allow 30/45/60 seconds. Untimed is the default.
No manual creation or activation is needed. Admin rule creation/activation are
disabled: eligible requests return HTTP 409 with `GAME_RULE_MUTATION_DISABLED`
and do not change the database. Authentication and strict request validation still
apply. Admin can read current and historical rule versions:

| Operation | Endpoint |
| --- | --- |
| List versions | `GET /api/admin/game-rules` |
| Read a version | `GET /api/admin/game-rules/{ruleSetId}` |
| Read the active pointer/revision | `GET /api/admin/game-rules/activations/CHALLENGE` |
| Disabled creation (409) | `POST /api/admin/game-rules` |
| Disabled activation (409) | `PUT /api/admin/game-rules/activations/CHALLENGE` |

Scores are the total reached at each question, not amounts to add. Safety levels
are 2000 at question 5 and 22000 at question 10. New games use the fixed rule;
existing games and command replay retain their saved rule and timing. In fixed-rule games, ASK_EXPERTS
unlocks from question 6 after correctly answering question 5. Earlier first use
returns HTTP 409 with `GAME_LIFELINE_LOCKED`, without consuming the lifeline or
extending time. Legacy rules and accepted command replays keep their behavior.

Players (guest or account Bearer) can read rules without admin access:

| Purpose | Endpoint | `data` |
| --- | --- | --- |
| Before creating a game | `GET /api/game-rules/current` | `PlayerGameRulesResponse` |
| Read the original rules of an owned game | `GET /api/game-sessions/{sessionId}/rules` | `PlayerGameRulesResponse` |
| Reload owned lifeline state | `GET /api/game-sessions/{sessionId}/lifelines` | `GameLifelineAvailabilityResponse` |

All three return `ApiResponse<T>`, HTTP 200 and `Cache-Control: no-store`.
They require a current persisted identity, active authentication family and an
active account when linked. Foreign and missing game IDs both return 404
`GAME_SESSION_NOT_FOUND`. No refresh cookie or CSRF is needed for these GETs.

`PlayerGameRulesResponse.rules` contains `ruleSetId`, `questionCount`, `tiers`,
`levels` (`questionNumber`, `score`, `guaranteed`), presentation/inactivity seconds,
allowed timing options and `defaultTimerEnabled`. `payouts` gives the score basis
for each action: `correctAnswer: LEVEL_TOTAL`, `stop: CURRENT_SCORE`, and
`wrongAnswer`, `timeout`, `abandon`, `inactivity: GUARANTEED_SCORE`. Level totals
replace the reached score; they are never added together. A guarantee is earned
only by correctly answering its milestone. Only a correct final answer wins.
Stop keeps the earned score between questions or while an active question is unanswered.
It records no answer and pays zero before the first answer. Presentation must have ended
and any applicable deadline must still be open. Abandon releases any active run at its guarantee.

The `lifelines` definitions contain `type`, `maxUses` (1 per run),
`unlockQuestionNumber`, `timedExtensionSeconds` and `advisorCount`. The four types
are `FIFTY_FIFTY`, `ASK_AUDIENCE`, `PHONE_A_FRIEND`, `ASK_EXPERTS`. Phone chooses one
advisor; experts choose three distinct advisors, all selected by the backend.
Phone adds 30 seconds and experts add 60 seconds on successful first use in timed
play only; neither creates a deadline in untimed play. Legacy rules unlock experts
from question 1; fixed rules use question 6. Preview is not a reservation: after
creation, use the returned session's rule endpoint and correlate `rules.ruleSetId`
with the saved game. Completed games retain their original rules too.

The lifeline-state endpoint returns `sessionId`, `ruleSetId`, `timerEnabled`,
`phase`, nullable `questionNumber`/`expiresAt`, `serverTime` and four `lifelines`.
Match items by `type`. Each item has `used` (per run), `unlocked`, `eligible` and
`unlockQuestionNumber`. Fixed-rule experts become `unlocked:true` immediately
after the fifth correct answer; `eligible:true` additionally requires an unused
lifeline and the `QUESTION_ACTIVE` phase. Eligibility covers game state, not
approved-content availability: phone/experts can still return
`GAME_LIFELINE_CONTENT_UNAVAILABLE` on first use without consuming the lifeline.
GET never selects or rerolls advice. Existing POST receipts remain unchanged;
use `current-question` for previously persisted outcomes, and this GET for current
eligibility. Neither rules nor eligibility reveals questions, answers or advice.

Lifeline reload reconciles due presentation, timed timeout and between-question
inactivity just like `current-question`. At exactly a timed `expiresAt`, the run
is finished and all lifelines are ineligible. Untimed `QUESTION_ACTIVE` keeps
`expiresAt:null` and does not expire through inactivity; explicit abandon releases
it. Reload preserves used flags and never extends or restarts deadlines.

Games also need enough ACTIVE questions to satisfy tier quotas, distinct concepts
and the subcategory cap. Advisor/audio content has separate approval requirements;
importing questions does not supply it.

## API documentation

Host `dev` exposes Swagger at `http://localhost:8080/swagger-ui.html` and OpenAPI
at `/v3/api-docs`. The `prod` profile, including Compose, disables both.
Export the canonical OpenAPI file using the existing integration test:

```sh
mkdir -p target
./mvnw -o -Dtest=OpenApiAcceptanceIntegrationTest test > target/openapi-export.log 2>&1
```

The output is `target/openapi.json`; regenerate it after API changes or a clean.
API responses use `ApiResponse<T>`. Consult the spec for request schemas and
authentication requirements.

## CircleCI

[.circleci/config.yml](.circleci/config.yml) builds and tests on a native ARM64
Linux runner, then builds the runtime image using the same Docker build cache.
Connect the GitHub repository to CircleCI and use the checked-in config.
The job needs no local `.env` or application credentials.

JUnit reports appear in CircleCI test results. Build artifacts contain the JAR,
Surefire XML and verification log under `target/ci-artifacts/`; Docker logs are
collected from `target/ci-logs/`, including on failure. Failed builds stop the job.
The pipeline does not publish images or deploy to a VPS.

Local Docker builds follow the host architecture; they do not automatically
produce ARM64 images. Actual cloud-run acceptance remains separate from local
configuration checks.

## Backups and deployment

PostgreSQL and Redis data live in named volumes. Keep database backups outside
containers, for example in private `var/backups/`, and retain another copy off
the server. Use PostgreSQL 17 `pg_dump`/`pg_restore` for the local PostgreSQL 17
stack; validate a restore in a separate database before relying on a backup.

Keep the matching application release and a protected copy of environment keys.
SQL dumps do not include Redis pending OTP state, rate limits, Mailpit emails or
R2 object bytes. Keep `PASSWORD_RESET_MAIL_KEY` stable for queued mail. A public
cutover needs a separate session/token and account-state recovery plan.

Deployment networking is managed separately. This repository does not configure
VPS secrets, image publication or deployment automation. Practice is outside the
current scope. See [PROGRESS.md](PROGRESS.md) for verified results and remaining
external checks, and [AGENTS.md](AGENTS.md) for repository workflow rules.
