# Load testing

These scenarios are intentionally opt-in. They create a new event, test accounts, reservations, and potentially 100 confirmed bookings on each run. Never target a database with real data. They do not delete fixtures or reset any database.

## Isolated database and API

From the SeatSync root, create the separate benchmark database:

```powershell
docker compose -p seatsync-benchmark -f load/compose.yaml up -d --wait
```

In a PowerShell window dedicated to the benchmark API:

```powershell
cd "D:\PROJECTS HDD\Resume\SeatSync"
$env:SEATSYNC_DATABASE_URL="jdbc:postgresql://localhost:55432/seatsync_bench"
$env:POSTGRES_USER="seatsync_bench"
$env:POSTGRES_PASSWORD="seatsync-bench-local-only"
$env:SERVER_PORT="18080"
$env:SERVER_ADDRESS="127.0.0.1"
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

This uses a different Compose project, port, and database volume from the normal demo. Environment variables above apply only to that PowerShell window. Stop the benchmark API with Ctrl+C. The benchmark database can be stopped without deleting data using `docker compose -p seatsync-benchmark -f load/compose.yaml stop` from the project root.

## Run the scenarios

Install Grafana k6 separately if needed. The scripts are written for k6 with the global Web Crypto `randomUUID` API. From another PowerShell window in the project root:

```powershell
$env:BASE_URL="http://127.0.0.1:18080"
$env:SEATSYNC_DISPOSABLE="YES"
$env:SCENARIO="hot"
k6 run --summary-export=load/hot-summary.json load/controlled.js
$env:SCENARIO="spread"
k6 run --summary-export=load/spread-summary.json load/controlled.js
$env:VUS="10"
k6 run --summary-export=load/mixed-10-summary.json load/mixed.js
$env:VUS="50"
k6 run --summary-export=load/mixed-50-summary.json load/mixed.js
$env:VUS="100"
k6 run --summary-export=load/mixed-100-summary.json load/mixed.js
```

`hot` uses 100 pre-authenticated buyers for one seat. It requires one success and 99 conflicts. `spread` maps 500 pre-authenticated buyers to 100 seats and requires 100 successes, 400 conflicts, and 100 confirmed reservations. A shared future start time coordinates contenders; attempts starting more than two seconds late, timeouts, unexpected outcomes, or missing iterations invalidate a run. Each run creates a new event, so fixtures do not leak between trials. Repeat the controlled scenarios at least three times. Keep output from each trial under a different filename; the examples above would overwrite an existing summary.

`mixed` runs browsing, holds, confirmation, and cancellation for 60 seconds with the specified number of buyers. It creates a fresh fixture per invocation. Perform a separate warm-up run first, then measure a new fixture. Results include per-route outcome timings through `operation_latency` and counts for expected conflicts, expirations, retries, and unexpected outcomes. The scripts do not retry requests; a retry count of zero is expected. k6's request duration is API latency, while the whole run also includes setup and scheduling. Inspect the standard k6 summary for throughput and p50/p95/p99; do not infer one from the other.

After every trial, run the independent audit against the benchmark database from the project root:

```powershell
Get-Content -Raw api/src/main/resources/audit/reservation_audit.sql | docker compose -p seatsync-benchmark -f load/compose.yaml exec -T db psql -U seatsync_bench -d seatsync_bench -v ON_ERROR_STOP=1
```

It should return zero rows. Also inspect the event's persisted items and requested seat sets; the SQL audit alone cannot detect a partially fulfilled request whose missing seats were never inserted. For the spread run, verify 100 distinct confirmed seats and no duplicate live claims. Replace the example UUID with the fixture event ID printed by k6:

```powershell
$eventId="00000000-0000-0000-0000-000000000000"
Get-Content -Raw load/verify_event.sql | docker compose -p seatsync-benchmark -f load/compose.yaml exec -T db psql -U seatsync_bench -d seatsync_bench -v ON_ERROR_STOP=1 -v "event_id=$eventId"
```

Record the fixture event ID, machine specs, pool size, versions, commit, commands, summaries, and audit result. Do not record session cookies or CSRF tokens. See `docs/results.md` for actual results and pending measurements.

These scripts have been syntax-checked but not yet executed with k6 in the current workspace. Treat the first execution as validation of the harness, not as a performance claim.
