# Foundation decisions

- PostgreSQL is the source of truth; seat pointers reference an item belonging to the same event and seat. Null pointers are allowed so seats can be seeded before reservations exist.
- The local profile creates predictable demo identities and event IDs. Inserts are idempotent and never overwrite existing data. Fixture event dates are generated relative to the initial seed time; reset the local Compose database to generate new dates.
- Request keys allow an unfinished response while the transaction owns a key. The future command implementation must finish the response before committing; rollback releases the key.
- Database tests use a separate Testcontainers PostgreSQL instance, not the developer's Compose volume.
- Phase 1 does not implement reservation transitions, HTTP authentication, the race test, or client code.

## Booking API decisions

- API authentication uses server-side HTTP sessions and BCrypt. Registration creates buyers only; organizer accounts are seeded for local development. The session ID and CSRF token are rotated at login, and sessions are invalidated at logout.
- CSRF uses a session-backed token obtained from `/api/auth/csrf`. Secure session cookies are enabled through `SEATSYNC_SECURE_COOKIE` when HTTPS is configured.
- The event's published layout is immutable. Draft edits and publication take the event row lock; published-seat changes use the reservation service's seat-first protocol. Blocking is limited to published events so draft layout replacement cannot race a seat change.
- Maps and counts use a single SQL statement and one database clock value; public responses omit buyer and reservation identifiers. Reservation reads compute effective expiration without waiting for cleanup.
- HTTP tests use disposable PostgreSQL through Testcontainers. The workspace cannot access Docker or download newly added dependencies, so the complete suite must be run in the developer's PowerShell session.
- Sessions currently live in one application instance. Deployments with multiple instances need a shared session store or session affinity.

## Failure testing and benchmarks

- The race suite uses isolated PostgreSQL connections and a 25-connection test pool. Competing operations start behind a barrier. The deadline test waits for PostgreSQL to report a blocked seat lock, then changes the expiry before releasing that lock; it does not infer ordering from sleep duration.
- The SQL audit uses one database time and separately counts effective free, blocked, held and booked seats. It checks live membership against pointers; an expired hold's stale pointer is allowed until cleanup or reassignment.
- The two-service/two-cleaner test uses separate service instances sharing the database, not separate operating-system processes. A multi-process restart test remains to be done.
- Load scenarios require an explicit disposable flag, a local target, and a separately configured Compose database. Each trial generates a new event and accounts without deleting data. No k6 performance numbers have been recorded yet.

## Local demo and CI

- The original Compose file remains database-only for development. The optional `compose.demo.yaml` adds a seeded API and a static Nginx frontend; only the frontend and database bind to loopback. The default demo uses known local credentials and must not be exposed as a production deployment.
- The demo reset script inspects the explicit Compose project, expected default database, and exact named volume before asking the user to type the volume name. It is not a reset tool for arbitrary databases.
- The CI workflow builds the complete images but runs browser checks against an independently seeded local API and Vite, so a separate Compose startup check remains useful.
- The real two-process restart and concurrent-cleanup test passed against disposable PostgreSQL. Logs are retained in `api/target` on failure. Session affinity is required because sessions are process-local.
