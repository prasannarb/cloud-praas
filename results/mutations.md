# Randomized mutation study (AWS m5 and r5, ten regions)

Seeds: 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20. Every candidate starts from the live release v0. A candidate that a check stops never reaches approval, and one that passes every check is declined by the approver, so the live release never moves.
Factors are drawn from {0.5, 0.9, 0.99, 1.01, 1.1, 2, 10}; regional factor errors from {+0.01, +0.03, +0.09}.

A harmful mutation is equivalent when every region's written catalog is identical to v0 (it scaled a $0 price, for example). Equivalent mutations change nothing, so they are counted apart and not as escapes.

| Operator | Harmful | Candidates | Equivalent | Stopped by a check | Reached approval | Checks that fired |
|---|---|---|---|---|---|---|
| row price × factor | yes | 20 | 3 | 17 | 0 | P1 (2), P3 (17), X1 (17) |
| row dropped | yes | 20 | 0 | 20 | 0 | S2 (20), SB1 (20), X1 (20) |
| row doubled | yes | 20 | 0 | 20 | 0 | S1 (20), SB1 (20) |
| two SKUs swapped | yes | 20 | 0 | 20 | 0 | S4 (20), SB2 (6) |
| regional factor off | yes | 20 | 0 | 20 | 0 | P1 (5), X1 (20) |
| shared rule entry × factor | yes | 20 | 0 | 20 | 0 | P1 (20), SB2 (2) |
| base rate × factor | yes | 20 | 8 | 8 | 4 | P1 (8), SB2 (2) |
| no change (rerelease) | no | 20 | 0 | 0 | 20 | none |
| allowed change | no | 20 | 0 | 0 | 20 | none |

Harmful: 140 candidates, 11 equivalent, 129 effective, 125 stopped, 4 escaped. Harmless: 40 candidates, 0 stopped (false positives).

Escaped mutations:

- seed 7: base rate × factor, r5.8xlarge Shared Used ×0.5
- seed 11: base rate × factor, r5.xlarge Shared UnusedCapacityReservation ×0.5
- seed 16: base rate × factor, r5.12xlarge Dedicated UnusedCapacityReservation ×1.01
- seed 17: base rate × factor, r5.large Dedicated Used ×0.9

False positives:

- none
