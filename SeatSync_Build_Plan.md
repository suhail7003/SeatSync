# SeatSync · Concurrent ticket booking

**Build target** — Two people select A7 at the same time. One gets a five-minute hold. The other sees which seat became unavailable and can choose again. After expiry, someone else can claim A7 immediately. A delayed confirmation from the first person must never take it back.

## Instructions for the implementation agent

Work inside the folder containing this plan. Treat it as an independent repository root. Build the milestones in order, run the checks at each gate, and keep a short record of decisions and commands in the project. Start with the database race test. Do not spend time styling a seat map until the race passes. Keep going through the release checklist. Report actual results, skipped checks and remaining issues. Leave publishing, paid services and GitHub pushes to the owner.

### Scope and stack

| Part | Decision | Why |
| --- | --- | --- |
| API | Java 21, Spring Boot, Maven Wrapper, Spring JDBC, Flyway | Explicit SQL makes lock order, transaction boundaries and constraints easy to review. |
| Storage | PostgreSQL, one shared database across API instances | Each physical seat has one row that all writers must lock. |
| Client | React, TypeScript, Vite, TanStack Query | Use server snapshots for availability and local state for tentative selections. |
| Verification | JUnit, Testcontainers with real PostgreSQL, Playwright, k6 | Separate controlled races, browser behavior and sustained traffic. |
| Delivery | Docker Compose and GitHub Actions | Reproduce a complete demo from a fresh checkout. |

Use compatible stable releases, pin images and dependencies, and commit lockfiles. Keep one backend application with modules for identity, events, reservations and expiry. Put code in `api/` and `web/`, traffic scenarios in `load/`, and diagrams, decisions and measured results in `docs/`. Keep Compose, environment examples, README, ignore rules and CI at the root. No shared parent files.

**Release boundary** — Assigned seats, one event per reservation, one to six distinct seats, full cancellation before the event starts, and simulated checkout with a confirm button. Each event has one organizer and one start time. Defer billing, waitlists, email, seat transfers, dynamic pricing, distributed caches and push updates. Make the hold duration configurable for tests and the demo.

## 1. Prove exclusive ownership

Create migrations, a reproducible development seed and a transaction-level integration test first. Seed two buyers, two organizers, a published event with a labeled seating grid and a draft. Generate future event dates relative to seed time. Give test traffic separate identities.

| Table | Required fields and rules |
| --- | --- |
| `users` | ID, unique normalized email, password hash, role. Public registration creates buyers only. |
| `events` | ID, organizer ID, title, venue, `starts_at`, `DRAFT / PUBLISHED`. Published layout and start time are fixed. |
| `event_seats` | Primary key `(event_id, seat_id)`, row label, number, unique display label within event, blocked flag, nullable `current_reservation_id`. Disallow a blocked seat with a pointer. |
| `reservations` | ID, event ID, buyer ID, state, created, expiry, confirmation and cancellation timestamps. Add a unique pair on event and ID. Use UTC instants and `timestamptz`. |
| `reservation_items` | Immutable membership with key `(event_id, reservation_id, seat_id)`. Composite foreign keys to the reservation and seat prevent cross-event membership. |
| `request_keys` | Unique `(actor_id, key)`, fingerprint of action, target and canonical body, response status and body, created time. Keep keys for the entire demo. |

Add the foreign key from `(event_id, current_reservation_id, seat_id)` to the matching item after both tables exist. Insert seats with a null pointer first. Insert reservation and items before assigning pointers. Index held reservations by expiry, events by publication and start time, reservations by buyer and event, and seat pointers by reservation. A confirmed reservation is the booking. Its ID is the receipt reference.

**Availability rule** — A blocked seat is unavailable. A pointer to a confirmed reservation means booked. A pointer to a held reservation with `expires_at > t` means held. All other unblocked seats are free. Derive counts and the map from this same rule in one consistent query per response. Evaluate one database time `t` for that snapshot. Preserve historical items through cancellation and expiry. Never use a mutable remaining-seat counter to authorize a sale.

### Write protocol

Use a short PostgreSQL `READ COMMITTED` transaction per reservation command. Every writer, including organizer actions and cleanup, follows the same order. No remote calls inside the transaction.

1. Authenticate and validate input. For user commands, acquire the request key using `INSERT ... ON CONFLICT DO NOTHING`. On conflict, read the committed response in a **new statement**, check actor and fingerprint, then replay it. A changed payload returns `409 KEY_REUSED`. A rollback leaves the key available.
2. For a new hold, use the requested IDs. For an existing reservation, load its immutable membership and check access. Lock **all** matching `event_seats` rows for this event in ascending seat ID order with `ORDER BY seat_id FOR UPDATE`. Verify the count. Lock seats even if they appeared free. Never skip busy seats in a booking command.
3. For a transition, next lock its reservation row and recheck ownership and state. For a new claim, read the current pointers and related states in a separate query **after** the seat locks. Take `clock_timestamp()` after lock waits. Use this instant for the entire decision. Reject new holds and confirmations at or after event start.
4. Apply exactly one transition below. Write the response with the key in the same transaction. Commit expected business errors such as seat conflicts as replayable responses. Roll back all writes on unexpected failures. Retry a deadlock or transient lock timeout at most twice with jitter in fresh transactions, then return retryable `503`. Never retry a business conflict automatically.

| Command | Decision under lock | Atomic effect |
| --- | --- | --- |
| Hold | Published event, valid group, every seat free | Create `HELD` and items. Set all pointers. Expiry is the earlier of five minutes from decision time or event start. A single conflict rejects the entire group. |
| Confirm | Owner, `HELD`, strictly before expiry, every pointer still matches | Set `CONFIRMED` and timestamp. Reconfirmation of the same confirmed reservation returns the same receipt. |
| Cancel | Owner or owning organizer, live hold or confirmed booking before start | Set `CANCELLED` and timestamp. Clear only pointers still owned by this reservation. A repeated cancellation is harmless. |
| Expire | `HELD` and decision time at or past expiry | Set `EXPIRED`. Clear only pointers still matching this ID. Late confirmations return `410 HOLD_EXPIRED`. |
| Block or unblock | Owning organizer, future event, no live claim on requested seats | Clear stale pointers, change flags as one batch. Reject the whole action on a live claim. |

Every read reports a timed-out hold as expired even if cleanup has yet to run. A new hold can overwrite a stale pointer without updating the previous reservation. Never lock the old group's extra seats mid-transaction. Every 15 seconds, scan a bounded batch of expired candidate IDs without locking reservation rows first. Process each through the same seat-first protocol, recheck expiry and skip completed work. Multiple workers may discover the same candidate safely.

**Gate 1** — Start 20 independent database sessions behind a barrier with a connection pool large enough to release all contenders. Race 20 buyers for A7 within one TTL. Require exactly one held reservation, one matching pointer and 19 conflicts. Force failure after writing items and verify no claim or key survived. Repeat with the cleanup worker disabled.

**First working milestone** — Before building the full UI, supply a repeatable integration test that holds A7+A8, lets the hold expire, reassigns A7, and tries to confirm the original group. Print the two reservation IDs, final owners and audit result. This is the shortest demonstration of the project's central guarantee.

## 2. Expose the booking flow

Use Spring Security sessions, password hashing through a supported encoder, HTTP-only cookies, CSRF tokens on writes and secure cookies under HTTPS. Use a same-origin proxy. Refresh CSRF tokens after sign-in and sign-out. Generate demo credentials only in the local seed profile. Check resource ownership server-side. Public maps must never disclose another buyer's identity or reservation ID.

| Route under `/api` | Contract |
| --- | --- |
| `POST /auth/register`, `/auth/login`, `/auth/logout` and `GET /me` | Return authenticated identity and role where applicable. Provide a CSRF bootstrap endpoint. |
| `GET /events` and `GET /events/{id}/seats` | List upcoming published events. Return labels, seat states, availability totals and `serverTime`. |
| `POST /events/{id}/holds` | Accept `{"seatIds":["A7","A8"]}`. Return `201` with ID, seats, state, server time and expiry. A `409 SEAT_UNAVAILABLE` lists conflicting labels only. |
| `GET /me/reservations` and `GET /reservations/{id}` | Return current state, event, seats and applicable timestamps. Restore checkout after refresh. |
| `POST /reservations/{id}/confirm` and `/cancel` | Return authoritative state and receipt or a specific error. |
| `POST /organizer/events`, `PATCH /organizer/events/{id}`, `POST /organizer/events/{id}/publish` | Create and edit drafts, generate a rectangular grid, validate capacity and publish under an event-row lock. Serialize draft edits against publishing. |
| `PATCH /organizer/events/{id}/seats` and `GET /organizer/events/{id}/reservations` | Block or unblock by ID and inspect paginated reservations for owned events. Use the common cancellation route. |

Require `Idempotency-Key` on holds, confirms, cancellations and organizer seat changes. Persist the same UUID across uncertain retries, including refresh during checkout. Use a new key when the intent changes. After a replay fetch current state, since an earlier success may have expired. Return structured errors with a stable code, safe message and request ID. Test invalid counts, duplicate IDs, wrong event, wrong owner, past event, missing key and expired state.

**Gate 2** — Exercise the entire lifecycle over HTTP with separate sessions. Simulate a lost response after commit and replay the key. Verify a single reservation and receipt. Confirm that an unrelated organizer cannot change the event or read its bookings.

## 3. Build the demo UI

- **Browse and select.** Show date, venue and free count. Render a stage, labeled rows, keyboard-operable seat buttons, a legend and a sticky selection summary. Distinguish selected, held, booked and blocked seats by text or icon as well as color. Selection is local until the server accepts the hold.
- **Checkout.** Poll visible maps every three seconds and refresh on focus and after mutations. On conflict keep unaffected choices selected and announce the lost seats. Derive the countdown from server time and expiry, resync on focus and fetch state at zero. Disable duplicate submissions while pending. Show the receipt, cancellation and a link back to the map.
- **Organizer.** Create a draft, preview capacity, publish, block seats and inspect bookings. Explain why occupied seats cannot be blocked. Show a clear empty state for a sold-out event.

**Gate 3** — Playwright opens two browser contexts on the same event. Both choose A7 before either submits. The losing buyer sees a conflict, then can book after the winner cancels. Refresh a held checkout and verify the timer never resets. Check a narrow mobile viewport and keyboard navigation.

## 4. Test the failures that matter

Use real connections and explicit synchronization barriers or held locks. Avoid guessing race order with sleeps. Record the seed for randomized runs. Assert both response counts and committed rows.

| Scenario | Required outcome |
| --- | --- |
| A7+A8 versus A8+A9, also reversed input order | One complete group wins. The losing group's unshared seat remains free. |
| Hold A7+A8 expires, a new buyer claims A7, old cleanup runs | A7 stays with its new owner. A8 is free. Late confirmation fails. |
| Confirm starts before expiry and waits on a seat lock until after expiry | Confirmation fails. A transaction-start clock would give the wrong result. |
| Confirm versus expiry, cancel versus rebook, block versus hold | Final rows match a legal serial order. No cancelled or expired action can erase a newer owner. |
| Ten parallel retries with one key, then changed input | One business effect, identical replay responses, changed input rejected. |
| Two API instances and two cleaners share PostgreSQL | Same guarantees after restart. Use shared JDBC sessions or keep each authenticated client pinned to one instance and race across instances. |

Write an independent SQL audit from reservation items joined to **effective** live states. Group by event and seat and flag counts above one, pointer mismatches, blocked live seats and reservations with no items. Also check the original requested seat set against persisted items in the test harness to detect partial successes. Reconcile free + blocked + live held + booked with total capacity. Run after each scenario. Preserve failed runs for debugging.

### Measure and publish evidence

1. On a disposable local database, pre-authenticate buyers, warm up separately and reset fixtures between trials. Run a synchronized one-shot race with 100 clients, one seat and no cancellations. Ensure all attempts finish inside the TTL. Require one success and 99 expected conflicts. Treat timeouts as failures.
2. Start 500 distinct buyers against 100 seats. Have each try a deterministic seat and every winner confirm. Cover every seat, disallow cancellation for this run and verify exactly 100 unique confirmed seats. Repeat each controlled scenario at least three times.
3. Use k6 for a separate mixed workload with 10, 50 and 100 virtual users for 60 seconds each. Exercise browsing, holds, confirmations and cancellations. Record throughput, p50/p95/p99 per route and outcome, expected 409s, expirations, retries, unexpected errors and audit violations. Separate load-generator time from API latency. Document hardware, pool size, versions, commit, test data and commands.
4. In `docs/results.md` include an actual results table and a short explanation of the bottleneck. Keep raw sanitized summaries. Compare one hot seat to independent seats. A failed correctness check blocks release even when latency looks good.

## 5. Release checklist

- [ ] A fresh checkout has a documented Compose start, seed, reset, test and benchmark workflow. Guard destructive resets against non-demo databases. Keep secrets, logs and build outputs out of Git.
- [ ] CI runs migrations, backend tests with PostgreSQL, frontend checks and the two-browser smoke test. Leave heavy benchmarks opt-in.
- [ ] README opens with a short recording of the A7 race, expiration and successful rebooking. Include an architecture diagram, API examples, measured results, trade-offs and a link to the audit query.
- [ ] Explain in the interview why the lock precedes the clock read, why stale cleanup cannot erase another booking, and where throughput degrades. Use measured numbers only when describing the project on a résumé.

**Implementation references** — PostgreSQL [row locks](https://www.postgresql.org/docs/current/explicit-locking.html), [transaction isolation](https://www.postgresql.org/docs/current/transaction-iso.html) and [time functions](https://www.postgresql.org/docs/current/functions-datetime.html), plus [Spring Security for single-page applications](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html).
