# Verification results

Results below describe only checks actually performed. The current working tree was uncommitted when these checks were run.

| Check | Result | Evidence / scope |
| --- | --- | --- |
| Backend foundation, API, and reservation suite | Passed: 16 tests | User ran `./mvnw.cmd test` against disposable Testcontainers PostgreSQL. Includes 11 race/service tests, 3 HTTP tests, and 2 foundation tests. |
| Audit self-check | Passed: 1 targeted test | Deliberately introduced duplicate live claims and a pointer mismatch; the audit detected both. |
| Two-buyer browser scenario | Passed | Two independent browser contexts selected A7, the loser saw a conflict, and the second buyer claimed it after cancellation. |
| Mobile keyboard and overflow scenario | Passed | Playwright rerun after the mobile layout fix. |
| Frontend production build | Passed | `npm run build` after Vite and Playwright dependency updates. |
| npm audit | Passed: 0 vulnerabilities reported | User ran npm install after dependency updates. Audit results are point-in-time. |
| Two-process restart and cleanup test | Passed: 1 test | User ran `./mvnw.cmd "-Dtest=ProcessRestartTest" test`; two API processes shared disposable PostgreSQL, raced for a seat, restarted the winner, and preserved the new claim through expiry cleanup. |
| Complete Docker demo | Passed | User built and started the Compose demo and confirmed it is working locally. |
| GitHub Actions | Not run | Workflow is configured locally; it must run after the owner pushes the repository. |
| Controlled 100-client race | Not run | Requires k6 and disposable benchmark database. |
| Controlled 500-client / 100-seat trial | Not run | Requires k6 and disposable benchmark database. |
| Mixed workloads, 10 / 50 / 100 VUs | Not run | Requires k6 and disposable benchmark database. |

No throughput or latency figures have been measured yet. Do not use numerical performance claims on a résumé until the controlled trials, database audit, and mixed workloads have actually run and their results are recorded. A correctness failure blocks release regardless of throughput.
