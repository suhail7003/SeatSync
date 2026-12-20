# SeatSync

A local demo of assigned-seat booking under contention. Two buyers can try to hold A7 at once; one succeeds, the other receives a conflict. A hold expires, and a late confirmation cannot take a seat back from its new owner.

The app includes a React seat map and organizer interface, a Spring Boot API, and PostgreSQL. The [verification results](docs/results.md) distinguish completed checks from load measurements that have not been run. A demo recording has not yet been added.

## Features

- Browse six seeded fictional events, filter by category or venue, and see a live seat map with free, held, booked, and blocked states.
- Select one to six seats and receive a five-minute hold, capped by the event start time. Confirm the simulated checkout or cancel a reservation.
- Sign in as an organizer to view live event totals, create and publish events, block available seats, and inspect reservations.
- Safely retry booking actions with idempotency keys. A competing buyer receives a conflict instead of a duplicate booking.
- Restore a held checkout after refresh; the countdown uses the server's time and does not restart.

## Stack

| Component | Technology |
| --- | --- |
| Frontend | React, TypeScript, Vite, TanStack Query |
| API | Java 21, Spring Boot, Spring JDBC, Spring Security |
| Database | PostgreSQL and Flyway |
| Verification | JUnit, Testcontainers, Playwright; optional k6 scenarios |
| Local delivery | Docker Compose and Nginx |

## Run the complete local demo

Install Docker Desktop and start its engine. From this folder:

```powershell
docker compose -p seatsync -f compose.yaml -f compose.demo.yaml up -d --build
```

Open **http://127.0.0.1:8088**. The first build downloads images and dependencies; the API can take a little longer than the web server to start. If the page initially shows an API error, wait and refresh. The browser app and its `/api` requests share the same origin through the local Nginx proxy.

Demo accounts (all use password `seatsync-local-demo`):

- Buyers: `buyer1@seatsync.local`, `buyer2@seatsync.local`
- Organizers: `organizer1@seatsync.local`, `organizer2@seatsync.local`

These credentials, the local profile, and the default database password are for a local demo only. Compose binds the web and database ports to `127.0.0.1`; it is not a production deployment. The sample catalog includes After Hours, Between the Lines, The Sunday Stand-up, Resonance, The Art of Slowing Down, and Golden Hour Sessions. Dates are relative to the first seed and are not updated on later starts. Show artwork combines locally stored AI-generated backgrounds with MIT-licensed [IconOven Stroke icons](https://iconoven.com/licence/icons); images and SVGs are independent layers and can be reused by category. The icon license is included in web/public/artwork/ICONOVEN-LICENSE.txt.

### Try the booking flow

1. Sign in as the first buyer, open After Hours, select a seat, and continue to checkout.
2. In a second browser or private window, sign in as the second buyer and try to reserve the same seat. It will show as held, or return a conflict if both buyers selected it before either submitted.
3. Cancel the first hold and select the seat in the second window. You can also confirm a hold and view or cancel it under **My tickets** before the event starts.
4. Sign in as an organizer to create a draft, publish it, manage available seats, and view that event's reservations.

Checkout is simulated: no payment details are collected.

Stop the containers while keeping the database:

```powershell
docker compose -p seatsync -f compose.yaml -f compose.demo.yaml down
```

To permanently erase **only the default local demo database**, use the guarded Windows script below. It inspects the Compose project, database, and volume, then requires you to type the volume name before deletion. This removes all data in that demo volume, including anything you added to it. It refuses non-default database names or volume configurations.

```powershell
.\scripts\reset-demo.ps1
```

## Architecture

```mermaid
flowchart LR
    Browser["Browser"] --> Web["React + Nginx"]
    Web -->|"/api"| API["Spring Boot API"]
    API --> DB[("PostgreSQL")]
    Worker["Expiry worker"] --> DB
```

The API and expiry worker use the same seat-first locking order. Each command locks the requested seats in ascending order, then reads database time after any lock wait. Holds, confirmations, cancellations, and seat blocking use atomic database transactions. A stale cleanup clears a seat pointer only if that pointer still belongs to the expired reservation. Request keys make retries replayable.

Sessions are stored in the application process. Multiple instances require a shared session store or session affinity; the separate-process test pins each client to one instance. Public maps do not expose buyer or reservation IDs. The demo has simulated confirmation, not payment processing.

## Development setup

You need Java 21, Node.js 20.19+ or 22.12+, npm, and Docker. Internet access is needed on the first run. Windows commands below are run from this folder; on macOS/Linux use `sh ./mvnw` in place of `./mvnw.cmd`.

Start PostgreSQL and the seeded API:

```powershell
docker compose up -d --wait
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

In a second PowerShell window:

```powershell
cd web
npm ci
npm run dev
```

Open the URL Vite prints, normally http://127.0.0.1:5173. Vite proxies `/api` to port 8080. Stop each process with Ctrl+C. The default database binds to `127.0.0.1:5432`. Compose reads `.env` if present, but Maven's Java process does not automatically read that file. For changed database credentials or ports, set matching `SEATSYNC_DATABASE_URL`, `POSTGRES_USER`, and `POSTGRES_PASSWORD` environment variables for the API as well.

## Tests

```powershell
# Backend tests use separate disposable Testcontainers PostgreSQL databases.
.\mvnw.cmd test

# From web/, with a seeded local API running:
npm ci
npm run build
npx playwright install chromium
npm run test:e2e
```

The browser test creates real holds and cancellations. Run it only on disposable demo data, with A7 and A8 free. The backend suite covers the 20-buyer race, group conflicts, idempotency, expiry, cancellation, seat blocking, an independent SQL audit, and separate API processes sharing a database. The new separate-process test writes child-process logs under `api/target` for diagnosing failures.

GitHub Actions configuration is in `.github/workflows/ci.yml`: it runs backend tests, builds frontend and demo images, and runs the browser checks. It will run after the repository is pushed; it has not been run on GitHub yet. Heavy load tests are opt-in and currently unmeasured; instructions are in [load/README.md](load/README.md).

## API examples

Published events and seat maps are public:

```powershell
Invoke-RestMethod http://127.0.0.1:8088/api/events
Invoke-RestMethod http://127.0.0.1:8088/api/events/10000000-0000-0000-0000-000000000001/seats
```

For writes, keep the HTTP-only session cookie, fetch `GET /api/auth/csrf`, and send its `token` in its `headerName` on each POST or PATCH. Refresh the token after login or logout. Register via `POST /api/auth/register`, sign in via `POST /api/auth/login`, and read the identity with `GET /api/me`.

Authenticated buyers can hold seats with `POST /api/events/{eventId}/holds` and body `{"seatIds":["A7","A8"]}`, then confirm or cancel through `POST /api/reservations/{id}/confirm` or `/cancel`. Read bookings through `GET /api/me/reservations` or `GET /api/reservations/{id}`. Send a UUID `Idempotency-Key` on holds, confirmations, cancellations, and organizer seat changes; reuse the key only for retries of the same action.

The following PowerShell example signs in to the Docker demo and holds A7. It creates a real five-minute hold in the local demo database, so choose a free seat if A7 is already in use:

```powershell
$base = "http://127.0.0.1:8088"
$csrf = Invoke-RestMethod "$base/api/auth/csrf" -SessionVariable session
$headers = @{ $csrf.headerName = $csrf.token }
$login = @{ email = "buyer1@seatsync.local"; password = "seatsync-local-demo" } | ConvertTo-Json
Invoke-RestMethod "$base/api/auth/login" -Method Post -WebSession $session -Headers $headers -ContentType "application/json" -Body $login

# Login rotates the CSRF token; fetch a fresh one before the next write.
$csrf = Invoke-RestMethod "$base/api/auth/csrf" -WebSession $session
$headers = @{ $csrf.headerName = $csrf.token; "Idempotency-Key" = [guid]::NewGuid().ToString() }
$body = @{ seatIds = @("A7") } | ConvertTo-Json
Invoke-RestMethod "$base/api/events/10000000-0000-0000-0000-000000000001/holds" -Method Post -WebSession $session -Headers $headers -ContentType "application/json" -Body $body
```

Organizers can create and edit drafts at `/api/organizer/events`, publish them, block or unblock seats, and view reservations for their own events. Published layouts and start times cannot be edited. For a deployment over HTTPS, configure secure cookies using `SEATSYNC_SECURE_COOKIE=true` and use a trusted same-origin reverse proxy.

## Correctness and trade-offs

The read-only [SQL audit](api/src/main/resources/audit/reservation_audit.sql) flags duplicate effective live claims, mismatched pointers, blocked live seats, reservations without items, and capacity accounting problems, using one database timestamp. Zero rows means none of those violations were detected; the original requested group must also be compared with stored items to detect a missing item.

Seat rows serialize competing requests for the same seats; independent seats can proceed concurrently. No throughput or latency results are claimed until the optional load trials are run. The current design deliberately uses polling and simulated checkout instead of push updates or real payments. See [the build plan](SeatSync_Build_Plan.md) and [decision notes](docs/decisions.md) for scope and remaining work.



