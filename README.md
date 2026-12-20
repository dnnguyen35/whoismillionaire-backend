# Gambleking Backend

A virtual-points knowledge game implemented as a single-module Spring Boot monolith.
The project uses Java 21, Spring Boot 4.2.0, Flyway and the repository Maven Wrapper.

## Choose a local workflow

| Workflow | Application profile | Database | API | Requirements |
| --- | --- | --- | --- | --- |
| Host development | `dev` | Persistent H2 in `var/db/` | HTTP on port 8080 | JDK 21; separate Redis/SMTP for flows that use them |
| Local Docker stack | `prod` | PostgreSQL 17 in a named volume | HTTP on port 8080 | Docker Engine, Compose plugin, Python 3 |

Docker builds use the checked-in Wrapper inside a JDK stage. The final image contains
only the application JAR and a Java 21 Alpine JRE with curl, running as UID/GID
`10001:10001`. Building the image itself does not require host Maven or a host JDK.

The Compose stack is for local use. It is not a ready-made VPS deployment. It also
runs Redis 7.4 and Mailpit; database, Redis and SMTP ports are not published to the
host. See [compose.yaml](compose.yaml), [Dockerfile](Dockerfile) and
[.env.example](.env.example) for the exact settings.

Run the commands below from the repository root. The two workflows share port 8080;
stop one before starting the other. Use `sudo docker` as shown, or omit `sudo` if
your Docker access is already configured.

## Local Docker setup

### Keep an existing setup

If `.env` already exists and your stack works, skip fresh setup. Keep
its database/Redis credentials, JWT key and mail encryption key across restarts.
Do not regenerate them or remove existing volumes to repeat these instructions.

Spring Boot does not automatically load `.env`. Compose uses it for interpolation
and passes only the variables listed in its service configuration. In this stack,
Compose selects `prod` and overrides the example's host service addresses with
internal service names. Exported shell variables can override `.env` values; keep
them consistent with this local setup.

### Prepare a fresh checkout

Check prerequisites:

```sh
docker --version
docker compose version
python3 --version
```

The following block creates a private `.env` with independent random keys/passwords.
It refuses to overwrite an existing `.env`; no secret values are printed.
Use it for new local data only. If Docker volumes already contain data but the
checkout has no `.env`, recover the original configuration and keys first.

```sh
python3 - <<'PY'
from pathlib import Path
import base64
import os
import re
import secrets

config = Path('.env')
if config.exists():
    raise SystemExit('Existing .env found; preserve it and skip fresh setup.')
values = {
    'SPRING_PROFILES_ACTIVE': 'prod',
    'DB_USERNAME': 'gambleking_local',
    'DB_PASSWORD': secrets.token_hex(32),
    'REDIS_PASSWORD': secrets.token_hex(32),
    'JWT_SECRET_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
    'PASSWORD_RESET_MAIL_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
    'PASSWORD_RESET_URL': 'https://localhost:5173/reset-password',
    'CORS_ALLOWED_ORIGINS': 'https://localhost:5173',
    'PASSWORD_RESET_DELIVERY_ENABLED': 'true',
}
text = Path('.env.example').read_text()
for name, value in values.items():
    text, count = re.subn(r'^' + name + r'=.*$', lambda match: name + '=' + value,
                         text, flags=re.MULTILINE)
    if count != 1:
        raise SystemExit('Environment template changed; review setup before continuing.')
fd = os.open(config, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
with os.fdopen(fd, 'w') as output:
    output.write(text)
print('Created local environment; no credentials displayed.')
PY
```

`.env` is `0600`. Both `.env` and `var/` are ignored by Git and excluded from the
Docker build context.

The generated frontend URL is a placeholder. Set `PASSWORD_RESET_URL` and
`CORS_ALLOWED_ORIGINS` to your actual frontend address before testing browser/reset
links. The `prod` profile retains Secure cookies, so browser auth requires an
HTTPS API address. Deployment networking is managed separately.

Compose captures email in Mailpit, not Gmail or a real external mailbox. Signup OTP
uses SMTP directly. `PASSWORD_RESET_DELIVERY_ENABLED=true` enables the separate
password-reset outbox worker. R2 is disabled by default. Admin bootstrap is also
disabled by default; enable it explicitly as described below.

### Build and start

```sh
sudo docker compose --env-file .env config --quiet
sudo docker compose --env-file .env up -d --build --wait --wait-timeout 180
sudo docker compose ps
```

`config --quiet` validates configuration without displaying rendered secrets. The
first build downloads official images, the Wrapper distribution and dependencies.
The build runs `./mvnw verify`, including the test suite. BuildKit keeps Maven's
builder cache separately from the runtime image; unchanged build layers may be reused.

Wait for all four services to be healthy. PostgreSQL uses Flyway migrations;
Hibernate validates the resulting schema. Starting the stack does not import the
question bank, approve content or activate a game rule. Admin creation happens
only when you explicitly enable bootstrap.

| Service | Default local address | Persistence |
| --- | --- | --- |
| Backend upstream | `http://127.0.0.1:8080` | Application state in PostgreSQL/Redis |
| Mailpit UI | `http://localhost:8025` | Disposable captured mail |
| PostgreSQL | Compose network only | `postgres-data` named volume |
| Redis | Compose network only | `redis-data` named volume, AOF enabled |

These addresses use the default ports; `BACKEND_PORT` and `MAILPIT_PORT` can override
host ports. Redis uses a password, a 64 MB data limit and `noeviction`. Changing
PostgreSQL initialization credentials in `.env` does not rotate an existing
volume's database password.

Check the public API without printing the CSRF response:

```sh
curl --fail --silent --show-error --max-time 5 \
  --output /dev/null \
  --write-out 'HTTP=%{http_code}\n' http://127.0.0.1:8080/api/auth/csrf
```

Expect `HTTP=200`. This is a readiness check, not a full functional test.
The completed local integration checks are recorded in [PROGRESS.md](PROGRESS.md).

### Export CI artifacts

Export the tested JAR, JUnit reports and build log to a normal host directory:

```sh
sudo docker build --target ci-artifacts --output type=local,dest=target/ci-artifacts .
sudo chown -R "$(id -u):$(id -g)" target/ci-artifacts
sudo docker build --target runtime -t gambleking-backend:ci .
```

The ownership step makes files exported through `sudo` readable by your user.
The output is `target/ci-artifacts/app.jar`, `surefire-reports/` and `verify.log`.
Both targets use the same verified build stage; its cached result can be reused
when assembling the runtime image. CircleCI will collect the test reports and
selected artifacts directly. No separate local validation script is required.

### Logs, resource limits and stopping

```sh
sudo docker compose ps -a
sudo docker compose logs --tail=100 backend
sudo docker compose stop
sudo docker compose start --wait --wait-timeout 180
```

`stop` keeps containers and the PostgreSQL/Redis named volumes. Captured Mailpit
mail is disposable. To remove the stack's containers/network while retaining named
volumes:

```sh
sudo docker compose down
```

Do not add `--volumes`/`-v` when data must be preserved. A running container can still
be unhealthy: inspect its healthcheck output as well as application logs. Never
paste `.env`, tokens, cookies or rendered service environments into logs/issues.

| Service | Default memory ceiling | Optional `.env` override |
| --- | --- | --- |
| Backend | 768 MiB | `BACKEND_MEMORY_LIMIT` |
| PostgreSQL | 512 MiB | `POSTGRES_MEMORY_LIMIT` |
| Redis | 192 MiB | `REDIS_MEMORY_LIMIT` |
| Mailpit | 128 MiB | `MAILPIT_MEMORY_LIMIT` |

These are ceilings, not reserved RAM or measured minimum requirements. A container
can be killed on memory exhaustion; no automatic restart policy is configured.
The JVM heap is capped at 60% of the backend ceiling, leaving native memory
headroom. Hikari uses at most five connections and logs rotate at 5 MB × two files
per service. Tune after measuring representative load, not from a single smoke run.

## Host development and tests

Use JDK 21 and `./mvnw`; no separate Maven installation is needed. Spring does not
load `.env` automatically. Do not source the Compose `.env` into a host development
session: its settings are intended for the Compose stack.

```sh
mkdir -p target
./mvnw test > target/test.log 2>&1
./mvnw verify > target/verify.log 2>&1
./mvnw -Dspring-boot.run.profiles=dev spring-boot:run > target/dev.log 2>&1
```

The last command runs in the foreground; use Ctrl-C to stop it. Tests use isolated
H2 databases, mocked Redis/mail/storage and no Docker/external services. A fresh
Wrapper/dependency download needs network access; after dependencies are cached,
`./mvnw -o test` can run offline. Keep Maven output under `target/`.

Host `dev` uses persistent H2 at `var/db/` and HTTP on port 8080. Its ephemeral JWT/
mail keys change on restart unless configured explicitly. Auth endpoints that use
Redis require a separately reachable Redis instance; signup email requires SMTP.
The Compose Redis/SMTP ports are not published for host applications. Prefer the
complete Compose workflow when testing those integrations.

## CircleCI

The pipeline is defined in [.circleci/config.yml](.circleci/config.yml). One ARM64
Linux machine job (`arm.medium`) checks out the source, builds/tests with the
Docker `ci-artifacts` target, then assembles the runtime image using the same
build cache. Java 21 and
the Maven Wrapper run inside the builder; tests use H2 and mocked integrations.
The job does not need your local `.env`, certificates or application secrets.

CI builds a native `linux/arm64` image for Oracle Ampere A1. The pinned Ubuntu
machine image supports ARM, and both Java 21 Alpine base images provide ARM64
variants. See [CircleCI's ARM machine documentation](https://circleci.com/docs/guides/execute/using-arm/).
Local Docker builds still follow your host architecture; an x86 local build does
not produce the same architecture as this ARM CI job. This pipeline builds one
architecture; it does not publish a combined AMD64/ARM64 image.

### Connect a repository

1. Push the project, including `.circleci/config.yml`, to your chosen Git repository.
   Keep `.env`, `var/` and `target/` excluded as configured in `.gitignore`.
2. Sign in to CircleCI and connect your Git provider/repository. Follow the
   [official CircleCI setup guide](https://circleci.com/docs/guides/getting-started/first-steps/).
3. Create a project/pipeline using the repository's existing configuration at
   `.circleci/config.yml`; keep this file rather than replacing it with a template.
4. Configure the desired push/PR triggers for your integration and run the first
   pipeline. Open its `build-and-test` job to view logs, test results and artifacts.

Repository/account connection and a first successful cloud run are still pending.
The earlier x86 configuration passed official CircleCI CLI validation. The ARM
revision has passed local YAML/Bash checks; its first ARM cloud run is unverified.
No application credentials or deployment context are required for this build-only
pipeline.

### Results and failures

| Output on the CircleCI runner | Purpose |
| --- | --- |
| `target/ci-artifacts/app.jar` | Tested executable JAR, available as a downloadable build artifact |
| `target/ci-artifacts/surefire-reports/` | JUnit XML shown as test results and included in build artifacts |
| `target/ci-artifacts/verify.log` | Maven verification log |
| `target/ci-logs/` | Docker build/runtime logs, stored as log artifacts |

Test/build failure fails the job and prevents later normal build steps. Build logs
are collected on failure; JAR/JUnit export requires the artifact build to succeed.
See [CircleCI's artifact/result steps](https://circleci.com/docs/reference/configuration-reference/)
for their behavior. Files live on the runner and CircleCI artifact storage; this
does not use your machine's local artifact directory.

The runtime image is named `gambleking-backend:ci` on the runner. This pipeline
does not publish it to a registry or deploy it to a VPS. Planned CD will use
Compose container healthchecks for post-deploy acceptance. Registry publication
and CD can be added later using the image built by CI.

## Administrator bootstrap through `.env`

Use the normal backend service; no separate container or bootstrap CLI is needed.
The selected workflow allows bootstrap to remain enabled across restarts. Edit
these entries in your private `.env`, filling the blank email/password locally:

```dotenv
BOOTSTRAP_ADMIN_ENABLED=true
BOOTSTRAP_ADMIN_EMAIL=
BOOTSTRAP_ADMIN_PASSWORD=
BOOTSTRAP_ADMIN_NICKNAME=Administrator
```

Use your chosen administrator email and a password of 15–128 Unicode code points
that satisfies the server policy. Keep `.env` private (`0600`) and do not put the
password in commands or paste it into chat/logs. Bootstrap defaults to `false`
until deliberately configured; the fresh setup block above does not create an admin.
Single-quote password values containing `$`, `#` or spaces in `.env` so Compose
preserves their literal content.

Apply environment changes to the existing backend service:

```sh
sudo docker compose --env-file .env config --quiet
sudo docker compose --env-file .env up -d --no-deps --wait --wait-timeout 180 backend
sudo docker compose ps
```

`up` recreates the backend when its configured environment changes. An image
rebuild is not required for bootstrap variable changes; `restart` alone does not
apply a changed Compose environment. Existing database/Redis services and volumes
stay in place. On each application startup with bootstrap enabled:

- If no account exists for the configured email, bootstrap creates an ADMIN account,
  linked player and audit entry atomically.
- An existing ADMIN with its linked player is reused without changing its password,
  nickname or lock state. No duplicate account/player is created by sequential restarts.
- An ordinary account with that email conflicts; bootstrap does not promote it.
- Email, password and nickname are validated before checking the existing account.
  Keep valid values configured while bootstrap stays enabled.

Changing `BOOTSTRAP_ADMIN_PASSWORD` does not change an existing account's login
password. If you change the account password through the application, use that
current password to log in. A deleted account can be created again by a later
bootstrap startup. Bootstrap is not an account-unlock or password-recovery operation.
This is the existing creation/reuse behavior, not a concurrent provisioning guarantee.

### Verify administrator login

Export `API_BASE_URL` with your HTTPS API address and run this in an interactive
terminal. It reads credentials from the terminal, checks an
ADMIN-only route and logs out its verification session. No password, token or
cookie is written to a file or printed:

```sh
python3 - <<'PY'
import getpass
import http.cookiejar
import json
import os
import urllib.request

try:
    with open('/dev/tty', 'r+') as terminal:
        terminal.write('Administrator email: ')
        terminal.flush()
        email = terminal.readline().strip()
        password = getpass.getpass('Current login password: ', stream=terminal)
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    api = os.environ['API_BASE_URL'].rstrip('/')
    if not api.startswith('https://'):
        raise RuntimeError('API_BASE_URL must use HTTPS for prod cookies.')
    def request(path, method='GET', body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(api + path, data=data, method=method,
            headers={'Content-Type': 'application/json', **(headers or {})})
        with client.open(req, timeout=10) as response:
            payload = json.load(response)
            if response.status != 200 or payload['error'] is not None:
                raise RuntimeError('API verification failed.')
            return payload['data']
    def csrf():
        data = request('/api/auth/csrf')
        return {data['headerName']: data['token']}
    login = request('/api/auth/login', 'POST', {'email': email, 'password': password}, csrf())
    bearer = {'Authorization': 'Bearer ' + login['accessToken']}
    request('/api/admin/game-rules?page=0&size=1', headers=bearer)
    request('/api/auth/logout', 'POST', headers={**bearer, **csrf()})
    print('PASS: administrator login and ADMIN access verified; session logged out.')
except Exception as error:
    print('FAILED (' + type(error).__name__ + '); credentials and raw response suppressed.')
    raise SystemExit(1)
PY
```

The account intentionally remains in your selected local database. This guide does
not automatically populate questions or game rules.

## Import reviewed questions and activate a rule set

Startup does not import questions or activate game rules. These are explicit ADMIN
operations. Choose your intended local/demo target before running them; the steps
below use `API_BASE_URL`, your configured HTTPS API address.
They write to that target only when you execute the commit/status/create/activate
steps. Do not use a shared or production database for a rehearsal.

Keep your real question bank outside the repository and select its private local
path when uploading. Tests use only the three synthetic questions in
`src/test/resources/fixtures/question-import-sample.json`, in the same JSON-array
format. That fixture is not production content. The legacy private
`src/main/resources/data/` directory is excluded from Maven resources, the Docker
build context and new Git additions; moving your real file out is a separate
manual step. A successful import also activates every question in the
file for play; no separate approval is needed.
Review question text, options, answers, explanations and classification locally;
keep bank content and API responses out of logs. Upload limits are 10 MB per file
and 11 MB per multipart request.

### Open an authenticated admin session

Run `python3` from the repository root, then paste this block into the interactive
interpreter. It uses only the standard library and keeps credentials/cookies/token
in memory. Export `API_BASE_URL` with your HTTPS API address first. Do not enable HTTP debug
logging or print `login`, `token`, `client`, question responses or the bank.

```python
import getpass, http.cookiejar, json, os, urllib.error, urllib.request, uuid
from pathlib import Path
from urllib.parse import quote

base = os.environ['API_BASE_URL'].rstrip('/')
if not base.startswith('https://'):
    raise RuntimeError('API_BASE_URL must use HTTPS for prod cookies.')
client = urllib.request.build_opener(
    urllib.request.ProxyHandler({}),
    urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
token = None

def api(path, method='GET', body=None, raw=None, content_type='application/json', headers=None):
    payload = raw if raw is not None else (None if body is None else json.dumps(body).encode())
    fields = {'Content-Type': content_type, **(headers or {})}
    if token:
        fields['Authorization'] = 'Bearer ' + token
    request = urllib.request.Request(base + path, data=payload, method=method, headers=fields)
    try:
        with client.open(request, timeout=30) as response:
            result = json.load(response)
    except urllib.error.HTTPError as error:
        raise RuntimeError('HTTP ' + str(error.code) + '; response body suppressed') from None
    if result['error'] is not None:
        raise RuntimeError('API operation failed; response body suppressed')
    return result['data']

def csrf():
    result = api('/api/auth/csrf')
    return {result['headerName']: result['token']}

login = api('/api/auth/login', 'POST',
    {'email': input('Admin email: ').strip(), 'password': getpass.getpass('Current login password: ')},
    headers=csrf())
token = login['accessToken']
del login
check = api('/api/admin/game-rules?page=0&size=1')
del check
```

A failed login or ADMIN check must be resolved before continuing. This session is
separate from the earlier login-verification snippet, which logs itself out.

### Upload and activate, with optional preview

`POST /api/admin/questions/import` defaults to `preview=false`: uploading the
JSON file validates, imports and activates its questions in one transaction.
Use `preview=true` explicitly to check the batch without saving or activating it.

Paste the following in the same interpreter. Enter the bank path you selected.
The bytes are read once and reused for preview and commit; this does not reserve
or lock database state between the two requests.

```python
bank = Path(input('Reviewed bank JSON path: ').strip()).read_bytes()
boundary = 'bank-' + uuid.uuid4().hex
upload = (('--' + boundary + '\r\nContent-Disposition: form-data; name="file"; '
    'filename="question-bank.json"\r\nContent-Type: application/json\r\n\r\n').encode()
    + bank + ('\r\n--' + boundary + '--\r\n').encode())
media_type = 'multipart/form-data; boundary=' + boundary
preview = api('/api/admin/questions/import?preview=true', 'POST', raw=upload, content_type=media_type)
print({key: preview[key] for key in ('preview', 'applied', 'total', 'created', 'updated', 'skipped')})
print('Validation errors:', len(preview['errors']))
```

The explicit preview above makes no import writes. Counts are
projections against the current database. Continue only after reviewing the chosen
file and counts, with zero validation errors. If invalid, correct the file and
repeat the preview; an invalid commit returns HTTP 422 with
`IMPORT_VALIDATION_FAILED` and its validation report, without applying the batch.
The helper deliberately suppresses raw error bodies.

```python
if not preview['errors'] and input('Type COMMIT to import this reviewed file: ') == 'COMMIT':
    committed = api('/api/admin/questions/import', 'POST', raw=upload, content_type=media_type)
    print({key: committed[key] for key in ('applied', 'total', 'created', 'updated', 'skipped')})
```

You can skip the preview request and send the upload directly using the same
commit endpoint. New questions start at version 1 in `ACTIVE`. Changed content
creates a new immutable version and sets the question to `ACTIVE`. Identical
`DRAFT`/`DISABLED` content is activated without creating another version and counts
as `updated`; identical `ACTIVE` content counts as `skipped`. Preview is advisory:
concurrent changes can affect commit counts. Old versions referenced by games
remain available. Editing a single question through PUT still resets changed
content to `DRAFT` and requires explicit activation.

### Inspect questions and manually change status when needed

Imported questions are already `ACTIVE`. The status endpoint remains available
for drafts from individual edits and for withdrawing questions.

The ADMIN read endpoints are `GET /api/admin/questions?status=DRAFT&page=0&size=20`,
`GET /api/admin/questions/{sourceId}` and
`GET /api/admin/questions/{sourceId}/versions?page=0&size=20`.
They return answers/explanations for administrative review; use a private review
client and do not print or log their raw responses. `{sourceId}` is the JSON ID
such as `Q00001`, not the generated internal numeric database ID.

After reviewing the current versions, enter only the source IDs you approve.
This loop performs independent status updates, not one atomic batch. Do not run it
while another operator is importing/editing these questions: the status endpoint
applies to the current version and has no expected-version parameter.

```python
reviewed_ids = input('Individually reviewed source IDs, separated by spaces: ').split()
if reviewed_ids and input('Type ACTIVATE QUESTIONS to approve those IDs: ') == 'ACTIVATE QUESTIONS':
    for source_id in reviewed_ids:
        approved = api('/api/admin/questions/' + quote(source_id, safe='') + '/status',
            'PATCH', {'status': 'ACTIVE'})
        print(approved['id'], approved['version'], approved['status'])
```

The same PATCH accepts `DRAFT` or `DISABLED` when deliberately withdrawing a
question.

### Create and explicitly activate an immutable rule version

This is an illustrative three-question demo rule, one question per tier. It is
not the full default score ladder. Review or replace its values before creation.
Tier entries correspond to catalog tiers 1, 2 and 3 in order; their quotas must
sum to the number of score levels. Scores are increasing totals, not increments.
The example supports timed and untimed play, defaulting to untimed play.
Omitting `timerEnabled` or sending null when creating a game uses the active
rule's `defaultTimerEnabled`; sending `timerEnabled: true` explicitly selects
timed play when allowed.

```python
definition = {
    'tiers': [{'questionCount': 1, 'answerSeconds': 30},
              {'questionCount': 1, 'answerSeconds': 45},
              {'questionCount': 1, 'answerSeconds': 60}],
    'levels': [{'score': 100, 'guaranteed': False},
               {'score': 200, 'guaranteed': True},
               {'score': 500, 'guaranteed': False}],
    'presentationSeconds': 10, 'inactivitySeconds': 86400,
    'timedAllowed': True, 'untimedAllowed': True, 'defaultTimerEnabled': False,
    'maxPerSubcategory': 2}
if input('Type CREATE RULE to save this reviewed definition: ') == 'CREATE RULE':
    created = api('/api/admin/game-rules', 'POST', definition)
    rule_id = created['ruleSetId']
    print('Created ruleSetId:', rule_id)
```

Creation returns HTTP 201 and `data.ruleSetId`; it does not activate the version.
Repeated POSTs create separate versions. Reuse the saved ID rather than recreating
it after an ambiguous response. Inspect existing definitions with
`GET /api/admin/game-rules?page=0&size=20` and
`GET /api/admin/game-rules/{ruleSetId}`. Versions have no update/delete endpoint.

For an existing installation that defaults to timed play, copy the current rule
definition, preserve its reviewed settings, set `defaultTimerEnabled` to false
and ensure `untimedAllowed` is true. Create and explicitly activate that new
version using the steps below. This README example alone does not change the
active rule in an existing database; keep the current score ladder and quotas
when changing only the timing default.

Once a rule has been created or chosen, inspect the activation pointer:

```python
rule_id = input('Reviewed ruleSetId to activate: ').strip()
current = api('/api/admin/game-rules/activations/CHALLENGE')
print(current)
```

Review the current pointer before running the next block. On a fresh database it
has `ruleSetId=null` and `revision=0`; always use the revision just read, rather
than assuming zero. Activation affects the rule selected for new games; existing
games retain their saved rule version and timing choice.

```python
if input('Type ACTIVATE RULE to change the CHALLENGE pointer: ') == 'ACTIVATE RULE':
    active = api('/api/admin/game-rules/activations/CHALLENGE', 'PUT',
        {'ruleSetId': rule_id, 'expectedRevision': current['revision']})
    print(active)
```

HTTP 409 `CONCURRENT_MODIFICATION` means another activation changed the revision.
Read the pointer again, review the change and deliberately retry if appropriate;
do not blindly overwrite it. Activating the same rule with the current revision
is idempotent. A successful activation does not check question-pool sufficiency:
a new game also needs enough current `ACTIVE` questions for every tier quota,
distinct concept keys across the run and the configured subcategory cap. For this
example, three selected questions must cover all three tiers and cannot all use
one subcategory. Content eligibility and selection limits still apply.
The selector rejects a pool above 10,000 eligible candidates or a search above
100,000 inspections with `QUESTION_SELECTION_UNAVAILABLE`; a numerically insufficient
or incompatible pool returns `INSUFFICIENT_QUESTIONS` when a new game is requested.
Lifeline advisor/audio content has its own approval/publication requirements;
question import alone does not supply it.

When finished, close this verification session (also do this after a failed step
if login succeeded). Logging out does not undo imports/statuses/rules:

```python
logout = api('/api/auth/logout', 'POST', headers=csrf())
token = None
exit()
```

If the access token expired, authenticate again before further operations. These
instructions describe the existing APIs; they do not claim an executed PostgreSQL
gameplay/import rehearsal. Database recovery is covered below; audio/R2 recovery is deferred.

## PostgreSQL backup and isolated restore

Keep backups outside containers. For this local Compose stack, the example uses
ignored `var/backups/` with owner-only access. On a VPS, use a separately managed
private directory such as `/var/backups/gambleking/` and adapt `backup_root` below.
Keep another copy off the VPS, for example on your personal machine. A copy on the
same disk does not protect against losing that disk. Cloud uploads and automatic
scheduling are not configured by this guide.

The archive contains private application data. Protect it and all verification
files with directory mode `0700` and file mode `0600`; encrypt copies before placing
them in shared/cloud storage. Transfer over SSH/SFTP and verify the SHA-256 checksum
on the destination. A checksum detects accidental changes; it does not encrypt or
authenticate a backup. Keep multiple dated copies and verify a newer backup before
retiring an older one; there is no automatic deletion here.

These commands apply to the existing local `gambleking-local` Compose stack and
require Bash, Python 3, Docker Compose 2.24.4+ and a healthy backend/PostgreSQL.
Use a local Docker context, run from the repository root and enter sudo passwords
only at the terminal. PostgreSQL tools run inside the version-17 container, so a
host installation of an older `pg_dump`/`pg_restore` is not used.

### Create a checked backup

`pg_dump` can take a consistent database snapshot while the application runs. This
recipe briefly stops the backend so its separately captured migration/count
manifest matches that snapshot. Pause other database writers first. The backend
is restarted by an exit trap even if backup creation fails; a failed restart must
be resolved before considering the maintenance window closed.

The custom-format archive is compressed. It covers this database's schema/data,
sequences and Flyway history, but not cluster roles, Redis, R2 objects, application
images or configuration. See the PostgreSQL 17 [pg_dump documentation](https://www.postgresql.org/docs/17/app-pgdump.html).

```sh
bash <<'BASH'
set -eu
unset DOCKER_HOST DOCKER_CONTEXT
umask 077
backup_root=var/backups
mkdir -p "$backup_root"
chmod 700 "$backup_root"
test "$(sudo docker context inspect --format '{{.Endpoints.docker.Host}}')" = unix:///var/run/docker.sock
backend_id=$(sudo docker compose ps -q backend)
postgres_id=$(sudo docker compose ps -q postgres)
test -n "$backend_id"
test -n "$postgres_id"
test "$(sudo docker inspect --format '{{.State.Health.Status}}' "$backend_id")" = healthy
test "$(sudo docker inspect --format '{{.State.Health.Status}}' "$postgres_id")" = healthy
backup_dir=$(mktemp -d "$backup_root/pg-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")
sudo docker inspect --format '{{.Image}}' "$postgres_id" > "$backup_dir/postgres-image-id"
sudo docker inspect --format '{{.Image}}' "$backend_id" > "$backup_dir/backend-image-id"
sudo docker compose exec -T --interactive=false postgres sh -c 'exec pg_dump --version' > "$backup_dir/pg-dump-version.txt"
cat > "$backup_dir/check.sql" <<'SQL'
SELECT 'flyway', version, checksum, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT 'accounts', count(*) FROM accounts;
SELECT 'players', count(*) FROM players;
SELECT 'questions', count(*) FROM questions;
SELECT 'question_versions', count(*) FROM question_versions;
SELECT 'game_rule_sets', count(*) FROM game_rule_sets;
SELECT 'game_sessions', count(*) FROM game_sessions;
SELECT 'auth_sessions', count(*) FROM auth_sessions;
SELECT 'refresh_tokens', count(*) FROM refresh_tokens;
SELECT 'password_mail_outbox', count(*) FROM password_mail_outbox;
SELECT 'unvalidated_constraints', count(*) FROM pg_constraint
WHERE connamespace = 'public'::regnamespace AND NOT convalidated;
SQL
source_stopped=false
recover_source() {
    result=$?
    trap - EXIT
    if "$source_stopped"; then
        if ! sudo docker compose start --wait --wait-timeout 180 backend; then
            echo 'Source backend restart failed; inspect its health locally.' >&2
            exit 1
        fi
    fi
    exit "$result"
}
trap recover_source EXIT
source_stopped=true
sudo docker compose stop backend
sudo docker compose exec -T --interactive=false postgres sh -c \
  'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' \
  > "$backup_dir/database.dump.partial" 2> "$backup_dir/pg-dump.log"
test -s "$backup_dir/database.dump.partial"
sudo docker compose exec -T postgres pg_restore --list \
  < "$backup_dir/database.dump.partial" > /dev/null
sudo docker compose exec -T postgres sh -c \
  'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f -' \
  < "$backup_dir/check.sql" > "$backup_dir/source-checks.txt"
mv "$backup_dir/database.dump.partial" "$backup_dir/database.dump"
(cd "$backup_dir" && sha256sum database.dump > database.dump.sha256)
printf 'Backup directory: %s\n' "$backup_dir"
BASH
```

Check the backend is healthy again with `sudo docker compose ps`. Review any
`pg-dump.log` warnings privately. A `.partial` file is incomplete and must not be
used for restore. A complete archive and checksum are necessary; the restore drill
below is what checks whether the saved data can be read by this application.

Preserve the matching application image/release and a separately protected recovery
copy of `.env`. In particular, keep the original
`PASSWORD_RESET_MAIL_KEY`: queued reset-mail payloads cannot be decrypted with a
new random key. Record the JWT issuer/audience/key and database credentials too;
`pg_dump` does not save them or recreate login roles. Never paste these values or dump/log
contents into chat. A private local backup is not encrypted merely because its
permissions are restricted.

### Restore into a new isolated stack

This drill creates a unique Compose project, new SQL/Redis volumes and an internal
network. It publishes no ports, uses the captured local image IDs and does not pull
or build images. It does not modify the source database or restore over it.
Keep the captured images locally for the drill. Restoring on another host requires
obtaining the matching trusted images/release separately.

The override disables bootstrap, mail delivery, R2 and lifecycle scheduling, so
starting the clone does not send queued mail, contact object storage or advance
restored games. `!reset` removes inherited port mappings and needs Compose 2.24.4+.
The regular backend continues to use its own Compose project and volumes.

```sh
bash <<'BASH'
set -eu
unset DOCKER_HOST DOCKER_CONTEXT
umask 077
read -r -p 'Complete backup directory: ' backup_dir < /dev/tty
backup_dir=$(realpath -e "$backup_dir")
(cd "$backup_dir" && sha256sum -c database.dump.sha256)
test "$(sudo docker context inspect --format '{{.Endpoints.docker.Host}}')" = unix:///var/run/docker.sock
restore_run=$(mktemp -d "$backup_dir/restore-XXXXXX")
restore_project="gk-restore-$(date -u +%Y%m%d%H%M%S)-$$"
printf '%s\n' "$restore_project" > "$restore_run/project"
for kind in container volume network; do
    case "$kind" in
        container) existing=$(sudo docker ps -aq --filter "label=com.docker.compose.project=$restore_project") ;;
        volume) existing=$(sudo docker volume ls -q --filter "label=com.docker.compose.project=$restore_project") ;;
        network) existing=$(sudo docker network ls -q --filter "label=com.docker.compose.project=$restore_project") ;;
    esac
    test -z "$existing"
done
postgres_image=$(cat "$backup_dir/postgres-image-id")
backend_image=$(cat "$backup_dir/backend-image-id")
[[ "$postgres_image" =~ ^sha256:[a-f0-9]{64}$ ]]
[[ "$backend_image" =~ ^sha256:[a-f0-9]{64}$ ]]
cat > "$restore_run/compose.restore.yaml" <<YAML
services:
  postgres:
    image: "$postgres_image"
  backend:
    image: "$backend_image"
    ports: !reset []
    environment:
      BOOTSTRAP_ADMIN_ENABLED: "false"
      PASSWORD_RESET_DELIVERY_ENABLED: "false"
      GAME_LIFECYCLE_ENABLED: "false"
      R2_ENABLED: "false"
  mailpit:
    ports: !reset []
networks:
  default:
    internal: true
YAML
restore_compose() {
    sudo docker compose --env-file .env -p "$restore_project" \
      -f compose.yaml -f "$restore_run/compose.restore.yaml" "$@"
}
restore_compose config --quiet
printf 'Isolated restore project: %s\nRestore run directory: %s\n' "$restore_project" "$restore_run"
restore_compose up -d --wait --wait-timeout 180 --no-build --pull never postgres redis mailpit
restore_compose exec -T postgres sh -c \
  'exec pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --no-acl --single-transaction --exit-on-error' \
  < "$backup_dir/database.dump" > "$restore_run/restore.log" 2>&1
restore_compose exec -T postgres sh -c \
  'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f -' \
  < "$backup_dir/check.sql" > "$restore_run/restored-checks.txt"
cmp "$backup_dir/source-checks.txt" "$restore_run/restored-checks.txt"
restore_compose up -d --wait --wait-timeout 180 --no-build --pull never backend
restore_compose exec -T --interactive=false backend curl --fail --silent --show-error --max-time 10 \
  --output /dev/null http://localhost:8080/api/auth/csrf
restore_compose exec -T postgres sh -c \
  'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f -' \
  < "$backup_dir/check.sql" > "$restore_run/after-start-checks.txt"
cmp "$backup_dir/source-checks.txt" "$restore_run/after-start-checks.txt"
restore_compose ps
printf 'PASS dump restored; migration/count manifest preserved; isolated backend healthy.\n'
BASH
```

The matching image starts with Flyway validation and Hibernate `ddl-auto=validate`.
The drill compares migration versions/checksums/success flags, representative table
counts and unvalidated-constraint counts before and after startup. Counts are a
useful check, not proof that every cell is identical or every gameplay path works.
`pg_restore` runs in one transaction and stops on error. Ownership and ACLs are
intentionally assigned to the destination's configured role; this local recipe
uses the same single-role model as Compose, not a multi-role production grant
migration. See PostgreSQL 17 [pg_restore options](https://www.postgresql.org/docs/17/app-pgrestore.html).

On failure, stop and inspect protected logs locally. The failed clone is retained
for inspection; do not retry into its populated database or use `--clean`/`--create`
against the source. Run a fresh isolated drill after resolving the problem.
Do not expose this restored snapshot as a public application.

### Remove only the restore clone

Keep the backup. Enter the exact **restore run directory** printed by the drill,
not the backup root or the application directory. This explicitly removes that
clone's containers and volumes; the source stack and saved backup remain.

```sh
bash <<'BASH'
set -eu
unset DOCKER_HOST DOCKER_CONTEXT
read -r -p 'Restore run directory to remove: ' restore_run < /dev/tty
restore_run=$(realpath -e "$restore_run")
restore_project=$(cat "$restore_run/project")
[[ "$restore_project" =~ ^gk-restore-[0-9]{14}-[0-9]+$ ]]
test "$(sudo docker context inspect --format '{{.Endpoints.docker.Host}}')" = unix:///var/run/docker.sock
sudo docker compose --env-file .env -p "$restore_project" \
  -f compose.yaml -f "$restore_run/compose.restore.yaml" down --volumes
BASH
```

### Recovery policy before a real cutover

This is a database recovery drill. Its fresh isolated Redis has no pending signup
OTP/state or rate-limit history; these are not in the SQL dump. Do not replay old
OTP state or combine a historical SQL snapshot with an arbitrary Redis snapshot.
Users may need to restart registration, and quotas may restart after losing Redis.
Mailpit messages are also outside the dump. Audio/R2 recovery is explicitly
deferred; the PostgreSQL backup contains audio metadata, not the R2 object bytes.
Storing files on R2 does not itself constitute a tested recovery procedure.

Restoring older SQL can roll back account locks, logout/revocation, refresh-token
rotation and password/reset state. A new JWT signing key invalidates old access
JWTs but does **not** invalidate the independently stored refresh/reset credentials.
This guide therefore does not reconnect the clone to public traffic or resume
mail delivery. Before a real cutover, explicitly plan credential/session revocation,
account-state reconciliation and queued-reset handling, with mail/lifecycle workers
paused; that production cutover procedure remains unverified. Keep the original
mail encryption key separate from any deliberate JWT rotation. The drill does not
alter or delete session/token records to pretend these risks have been resolved.

## API documentation and remaining work

Host `dev` exposes Swagger at `http://localhost:8080/swagger-ui.html` and raw OpenAPI
at `/v3/api-docs`. The `prod` profile, including local Compose, disables API docs.
Generate the canonical frontend export with the isolated test profile:

```sh
mkdir -p target
./mvnw -Dtest=OpenApiAcceptanceIntegrationTest test > target/openapi-export.log 2>&1
```

The generated file is `target/openapi.json`; regenerate it after a clean or API
changes. API responses use `ApiResponse<T>`. Cookie-credential operations need the
CSRF token and matching cookie; protected player/admin routes use Bearer tokens.
Read each operation's actual security requirements in the exported spec.

The initial database has schema, not game content. Optional persistent admin
bootstrap and login verification are described above.
Explicit question import/status and rule creation/activation are described above.
The earlier local PostgreSQL backup/isolated restore drill was exercised with PG17:
archive restore, migration/count comparisons and clone-only cleanup passed.
The updated HTTP health command above has not been exercised in a live stack.
Audio/R2 backup and recovery (F43.6) are deferred by
user decision and excluded from the current verified scope; no object restore has
been tested. No production cutover, off-host copy or scheduled/cloud backup is
verified.

Local startup, PostgreSQL/Redis/Mailpit integration and basic auth/email smoke have
been exercised. This does not prove all gameplay, PostgreSQL concurrency, Redis
failure cases, browser integration, R2/audio, production TLS, load capacity or VPS
operation. Practice is outside the current scope. See [PROGRESS.md](PROGRESS.md)
for exact evidence, deferred checks and the next checkpoint, and
[AGENTS.md](AGENTS.md) for repository workflow rules.
