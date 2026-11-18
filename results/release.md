# Local release pipeline: ten regions, one pointer

Each region is a folder on this machine. Region r01 is the primary. Regions r02 to r10 scale each base price by a
regional factor and keep each option's add-on in dollars, which is how the public AWS lists for us-east-1, us-west-2
and eu-west-1 behave. r09 forbids increases on one family, r10 forbids any change to it, and
25 keys of that family in r01 are under a contract price. The workflow runs on Temporal's in-process test server.
A reader thread follows the pointer and reads all ten regions in a loop for the whole run.

## AWS (2002 keys per region)

| Release | Scenario | Outcome | Checks that fired | Live before → after |
|---|---|---|---|---|
| v0 | Bootstrap: the published list, compiled | released | none | none → v0 |
| v1 | r5 base rate +5% (a normal change) | released | none | v0 → v1 |
| v2-rejected | Same kind of change, approver says no | not approved | APPROVAL ×1 | v1 → v1 |
| v2 | r5 base rate +2%, worker crashes half-way through writing r04 | released | none | v1 → v2 |
| v3-a | Validator for r08 unreachable | failed | RUN ×1 | v2 → v2 |
| v3-b | Hand edit in r06: one add-on typed ten times too large | rejected by checks | P3 ×1, X1 ×1 | v2 → v2 |
| v3-c | One row dropped from r03 | rejected by checks | S2 ×1, SB1 ×1, X1 ×1 | v2 → v2 |
| v3-d | One row written twice in r02 | rejected by checks | S1 ×1, SB1 ×1 | v2 → v2 |
| v3-e | Wrong regional factor in r07 | rejected by checks | X1 ×1182 | v2 → v2 |
| v3-f | Most used shared add-on rule ×10 in the model | rejected by checks | P1 ×16, SB2 ×50 | v2 → v2 |
| v3-g | m5 base rate +1% (breaks contract and region policy) | rejected by checks | P1 ×1182, P2 ×7 | v2 → v2 |
| v3-h | New m5 size launched without registering its SKUs | rejected by checks | S4 ×1300 | v2 → v2 |
| v3-i | Two known SKUs swapped between keys in r05 | rejected by checks | S4 ×2 | v2 → v2 |
| v3-j | Approval signed for different content | not approved | APPROVAL ×1 | v2 → v2 |
| v4-a | Two candidates from the same live release, approved first | released | none | v2 → v4-a |
| v4-b | Two candidates from the same live release, approved second (stale baseline) | launch refused | LAUNCH ×1 | v2 → v4-a |

First violation of each stopped release:

- v2-rejected: APPROVAL not approved
- v3-a: RUN message='validator for r08 unreachable', type='java.lang.IllegalStateException', nonRetryable=false
- v3-b: P3 r06: m5.12xlarge|Dedicated|UnusedCapacityReservation|Linux|SQL Ent|No License required is 182.6884, rules give 20.6884
- v3-c: S2 r03: r5.12xlarge|Dedicated|AllocatedCapacityReservation|Linux|NA|No License required is live but missing from the candidate (no retirement recorded)
- v3-d: S1 r02: duplicate key m5.8xlarge|Dedicated|UnusedCapacityReservation|RHEL|NA|No License required
- v3-e: X1 r07: m5.12xlarge|Dedicated|UnusedCapacityReservation|Linux|NA|No License required is 2.95724, the regional rule (factor 1.12) gives 2.73728
- v3-f: P1 r09: increase on m5.12xlarge|Shared|UnusedCapacityReservation|Windows|SQL Std|No License required (10.7328 to 82.4448) under no-increase
- v3-g: P2 r01: contract price for m5.12xlarge|Dedicated|UnusedCapacityReservation|Linux|NA|No License required is 2.444, candidate 2.46844
- v3-h: S4 r01: m5.12xlarge-new|Dedicated|AllocatedCapacityReservation|Linux|NA|No License required has no SKU the rater can resolve
- v3-i: S4 r05: m5.8xlarge|Dedicated|UnusedCapacityReservation|RHEL|NA|No License required carries SKU 2ZNEFNKUUU3BTWT3, which the rater resolves to m5.8xlarge|Dedicated|UnusedCapacityReservation|RHEL|SQL Ent|No License required
- v3-j: APPROVAL was given for different content (0000000000000000000000000000000000000000000000000000000000000000), candidate is c49080143308152eee0c74c989a0032395843a27791acf4918c4a92655f6e32e
- v4-b: LAUNCH message='launch of v4-b refused: live release is v4-a, validated against v2', type='LaunchRefused', nonRetryable=true

Reader: 163 reads of all ten regions, each reading every row of every region's catalog and checking its row count and SHA-256 against the version's manifest. 0 failed that check, 0 saw more than one release, releases seen: v0, v1, v2, v4-a.
Temporary folders left by crashed writes: 1 (no pointer leads to them).

## Azure (13974 keys per region)

| Release | Scenario | Outcome | Checks that fired | Live before → after |
|---|---|---|---|---|
| v0 | Bootstrap: the published list, compiled | released | none | none → v0 |
| v1 | PB*s base rate +5% (a normal change) | released | none | v0 → v1 |
| v2-a | Hand edit in r06: one add-on typed ten times too large | rejected by checks | P3 ×1, X1 ×1 | v1 → v1 |
| v2-b | Most used shared rule ×10 in the model | rejected by checks | SB2 ×386 | v1 → v1 |

First violation of each stopped release:

- v2-a: P3 r06: A*.1|Virtual Machines|Windows|Regular|Consumption is 0.366, rules give 0.096
- v2-b: SB2 r01: account acct-001 bill rises 33.8% (limit 10%)

Reader: 13 reads of all ten regions, each reading every row of every region's catalog and checking its row count and SHA-256 against the version's manifest. 0 failed that check, 0 saw more than one release, releases seen: v0, v1.
Temporary folders left by crashed writes: 0 (no pointer leads to them).

## Google Cloud (430 keys per region)

| Release | Scenario | Outcome | Checks that fired | Live before → after |
|---|---|---|---|---|
| v0 | Bootstrap: the published list, compiled | released | none | none → v0 |
| v1 | Z3 base rate +5% (a normal change) | released | none | v0 → v1 |
| v2-a | Memory component dropped for one series in r05 | rejected by checks | S2 ×1, S3 ×1, SB1 ×1, X1 ×1 | v1 → v1 |
| v2-b | Most used shared rule ×10 in the model | rejected by checks | SB2 ×167 | v1 → v1 |

First violation of each stopped release:

- v2-a: S2 r05: A2.Memory|Americas|Standard|Predefined|Shared|None is live but missing from the candidate (no retirement recorded)
- v2-b: SB2 r01: account acct-004 bill rises 53.1% (limit 10%)

Reader: 119 reads of all ten regions, each reading every row of every region's catalog and checking its row count and SHA-256 against the version's manifest. 0 failed that check, 0 saw more than one release, releases seen: v0, v1.
Temporary folders left by crashed writes: 0 (no pointer leads to them).

## Comparison: overwrite each region in turn (AWS, no versions, no pointer)

The same v0 to v1 change, copied over each region's live file one region at a time, 20 ms apart.
Reader: 3897 reads of the first line of all ten regions (one schedule, 20 ms apart), 2429 (62.3%) saw more than one release or a file part-way through being written.
