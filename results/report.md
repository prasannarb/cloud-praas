# cloud-praas: one catalog model, three public price lists

The same inference, compiler, diff and rater run on AWS, Azure and Google Cloud.
Only the adapters differ: each maps a provider's list onto family, size, base dimensions and option dimensions.

## A. Round trip: published list -> model -> compiled list

| | AWS | Azure | Google Cloud |
|---|---|---|---|
| Source | AWS Price List API, AmazonEC2, us-east-1 | Azure Retail Prices API, Virtual Machines, eastus | Google Cloud Billing Catalog API, Compute Engine, us-east1 |
| Version | 20261107002852 | retrieved 15 Nov 2026 | retrieved 15 Nov 2026 |
| Family / size | instance family / size | instance family / size | machine series / component |
| Base dimensions | tenancy, capacity | none | location |
| Option dimensions | os, software, license | service, os, capacity, purchase | program, shape, tenancy, term |
| Published rows in scope | 2002 | 13974 | 430 |
| Families | 2 | 352 | 37 |
| Cartesian product, scoped to each family's sizes | 28672 | 46248 | 39420 |
| Filter rules: forbidden value pairs | 92 | 122 | 66 |
| Filter rules: higher-order exclusions (distinct value combinations) | 39 | 246 | 72 |
| Rate card entries (base option) | 112 | 1910 | 64 |
| Option rules: add per vCPU / factor on base | 122 / 0 | 5 / 5 | 13 / 15 |
| Family-specific overrides (of family × option pairs) | 26 of 246 | 1375 of 2232 | 133 of 189 |
| Option rows priced by a shared rule (no override) | 1690 of 1890 (89.4%) | 3937 of 12064 (32.6%) | 107 of 366 (29.2%) |
| Numbers stored by the model: base prices + rule entries + override entries | 1251 (112 + 939 + 200) | 10267 (1910 + 230 + 8127) | 366 (64 + 43 + 259) |
| Filter entries stored by the model: forbidden pairs + per-family exclusions | 170 (92 + 78) | 6138 (122 + 6016) | 2266 (66 + 2200) |
| Flat list for comparison: published prices / offered keys | 2002 / 2002 | 13974 / 13974 | 430 / 430 |
| Compiled rows identical to published | 2002 of 2002 | 13974 of 13974 | 430 of 430 |
| Wrong price / missing / extra | 0 / 0 / 0 | 0 / 0 / 0 | 0 / 0 / 0 |

AWS adapter notes:


Azure adapter notes:

- 2883 reservation rows left out (priced per term, not per hour)
- 128 hourly rows whose armSkuName does not follow Standard_<series><vCPU>... (Basic tier and a few others) left out
- 0 rows with the same key and an older effectiveStartDate left out

Google Cloud adapter notes:

- 152 SKUs that are not vCPU or memory components (GPU, local SSD, TPU, legacy shared-core) left out
- 0 component descriptions that do not parse left out
- 0 components with the same key as an earlier SKU left out

Largest shared option rules, by rows they price:

AWS:

- Dedicated, Used, Windows, NA, Bring your own license: add none ($0) (16 rows, 0 families overridden)
- Shared, UnusedCapacityReservation, Windows, NA, Bring your own license: add none ($0) (16 rows, 0 families overridden)
- Shared, UnusedCapacityReservation, Windows, SQL Std, No License required: add per-size table (8 values) (16 rows, 0 families overridden)
- Dedicated, Used, Ubuntu Pro, NA, No License required: add per-size table (8 values) (16 rows, 1 family overridden)
- Shared, Used, Windows, SQL Web, No License required: add per-size table (8 values) (16 rows, 0 families overridden)

Azure:

- Virtual Machines, Linux, Spot, Consumption: base × 0.2 (1887 rows, 246 families overridden)
- Virtual Machines, Windows, Regular, Consumption: add per-size table (57 values) (1837 rows, 135 families overridden)
- Virtual Machines, Windows, Regular, DevTestConsumption: add none ($0) (1804 rows, 9 families overridden)
- Virtual Machines, Windows, Spot, Consumption: add per-size table (57 values) (1798 rows, 308 families overridden)
- Virtual Machines, Windows, Spot, DevTestConsumption: base × 0.2 (1778 rows, 239 families overridden)

Google Cloud:

- Americas, Spot Preemptible, Predefined, Shared, None: add $-0.001714 (50 rows, 25 families overridden)
- Americas, Commitment v1, Predefined, Shared, 3 Year: add $-0.002178 (48 rows, 24 families overridden)
- Americas, Commitment v1, Predefined, Shared, 1 Year: base × 0.63 (48 rows, 23 families overridden)
- Americas, Standard, Predefined, Sole Tenancy, None: add $0 (34 rows, 2 families overridden)
- Americas, Sole Tenancy Premium, Predefined, Sole Tenancy, None: base × 0.1 (34 rows, 8 families overridden)

## B. Held-out family (AWS): rules learned on m5, r5 predicted

Inputs for r5: its base rate card only (56 Linux rows). Everything else is predicted.

| | |
|---|---|
| r5 rows to predict | 945 |
| Predicted exactly (offered and price) | 791 (83.7%) |
| Offered but predicted absent / predicted but not offered | 0 / 0 |
| Wrong price | 154 |

| Tenancy | r5 rows predicted | Exact |
|---|---|---|
| Dedicated | 396 | 260 (65.7%) |
| Host | 116 | 116 (100.0%) |
| NA | 6 | 0 (0.0%) |
| Shared | 427 | 415 (97.2%) |

## Google Cloud machine prices compiled from component rules

Machine price = vCPU × vCPU rate + GiB × memory rate, location Americas.

| Machine | On demand | Spot | 1-year commitment | 3-year commitment |
|---|---|---|---|---|
| n2-standard-4 | $0.194236 | $0.116512 | $0.122364 | $0.087412 |
| n2d-standard-8 | $0.337968 | $0.179760 | $0.212912 | $0.152096 |
| e2-standard-4 | $0.134023 | $0.080424 | $0.084434 | $0.060310 |
| c3-standard-8 | $0.403216 | $0.143184 | $0.254032 | $0.181448 |
| n4-standard-8 | $0.362800 | $0.214096 | $0.228560 | $0.163264 |
| c4-standard-8 | $0.395340 | $0.236630 | $0.249070 | $0.177904 |

## C. Shadow billing in FOCUS format

For each provider: 100 synthetic accounts plus one account that runs every published SKU once,
daily usage for November 2026 (Pacific), written as a FOCUS 1.1 CSV costed at the published price,
then read back and rated from the compiled catalog. The SKU registry (SkuPriceId to catalog key) comes
from the published list and the price from the compiled one, so a SKU the compiler drops or misprices shows up as a billing difference.

| | AWS | Azure | Google Cloud |
|---|---|---|---|
| FOCUS usage lines | 34882 | 45714 | 32980 |
| SKUs billed, of SKUs published | 2002 of 2002 | 13974 of 13974 | 430 of 430 |
| Lines where the compiled price gives the published cost | 34882 of 34882 | 45714 of 45714 | 32980 of 32980 |
| Candidate 1 | r5 base rate +5% from 16 Nov | E*as_v5 base rate +5% from 16 Nov | N4D base rate +5% from 16 Nov |
| Accounts affected, largest increase, policy (no account over 10%) | 93, 2.2%, pass | 20, 1.9%, pass | 42, 2.5%, pass |
| Candidate 2 | Shared Used RHEL NA No License required rule ×10 from 16 Nov | Virtual Machines Windows Regular Consumption rule ×10 from 16 Nov | Americas Sole Tenancy Premium Predefined Sole Tenancy None rule ×10 from 16 Nov |
| Accounts affected, largest increase, policy (no account over 10%) | 12, 60.4%, fail | 56, 194.8%, fail | 40, 70.9%, fail |
| Late-dated lines (charged before the flip, rated after it) | 9611 | 550 | 1054 |
| Rated at the version in force on the charge date | 9611 of 9611 | 550 of 550 | 1054 of 1054 |
| Cost difference if rated at the newest version instead | $7713.85 | $444.29 | $10.10 |

Candidate 2 is a decimal slip: the shared option rule that prices the most usage, multiplied by ten. The rule is shared, so one edit
moves every family that uses it, and the per-account check catches it before release.

FOCUS files: results/focus/aws.csv, results/focus/azure.csv, results/focus/google_cloud.csv (not committed; rerun to regenerate).
