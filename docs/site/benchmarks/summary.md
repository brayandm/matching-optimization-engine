### Delivery dispatch benchmark snapshot

Intel(R) Core(TM) Ultra 7 258V. 54 measured trials, 64 requests per trial in this run.

| Scenario at largest tested worker count | Most accepted claims/s | Claims/s | p95 request (ms) |
| --- | --- | ---: | ---: |
| 30,000/side · capacity 1 · 8 workers | Hungarian | 11,609 | 15.85 |
| 30,000/side · capacity 3 · 8 workers | Min-cost max-flow | 13,458 | 9.80 |
| 100,000/side · capacity 1 · 8 workers | Hungarian | 10,659 | 38.89 |
| 100,000/side · capacity 3 · 8 workers | Min-cost max-flow | 4,731 | 139.00 |

One run characterizes this workload and machine. See the full report for conflicts, empty requests, and solver status.
