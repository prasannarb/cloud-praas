# cloud-praas: round trip on the public AWS price list

Source: AWS Price List API, AmazonEC2, us-east-1, version 20261107002852 (published 6 Nov 2026, 4:28 PM PT).
Scope: On-Demand hourly rows of the m5 and r5 families, all sizes (2002 rows).

## A. Round trip: published list -> model -> compiled list

| | |
|---|---|
| Cartesian product of dimension values | 28672 |
| Offered (published rows) | 2002 |
| Filter rules: forbidden value pairs | 92 |
| Filter rules: higher-order exclusions | 39 |
| Rate card entries (base option per family, tenancy, capacity, size) | 112 |
| Shared add-on rules (tenancy, capacity, option) | 123 |
| Family-specific add-on overrides | 24 |
| Compiled rows identical to published | 2002 of 2002 |
| Wrong price / missing / extra | 0 / 0 / 0 |

Base rate cards (Linux, Used):

- m5, Shared: $0.048 × vCPU
- m5, Dedicated: per-size table (8 values)
- r5, Shared: $0.063 × vCPU
- r5, Dedicated: per-size table (8 values)

Shared add-on rules (Shared tenancy, Used), over Linux:

- Linux + SQL Ent + No License required: $0.375 × vCPU
- Linux + SQL Std + No License required: $0.12 × max(vCPU, 4)
- Linux + SQL Web + No License required: per-size table (8 values)
- RHEL + No License required: per-size table (8 values)
- RHEL + SQL Ent + No License required: per-size table (7 values)
- RHEL + SQL Std + No License required: per-size table (8 values)
- RHEL + SQL Web + No License required: per-size table (8 values)
- Red Hat Enterprise Linux with HA + No License required: per-size table (8 values)
- Red Hat Enterprise Linux with HA + SQL Ent + No License required: per-size table (7 values)
- Red Hat Enterprise Linux with HA + SQL Std + No License required: per-size table (8 values)
- SUSE + No License required: flat $0.056 from 2 vCPU, then $0.1 from 8 vCPU  (override for r5)
- Ubuntu Pro + No License required: per-size table (8 values)
- Windows + Bring your own license: none ($0)
- Windows + License Included - Infrastructure: none ($0)
- Windows + No License required: $0.046 × vCPU
- Windows + SQL Ent + License Included - Infrastructure: none ($0)
- Windows + SQL Ent + No License required: $0.421 × vCPU
- Windows + SQL Std + License Included - Infrastructure: none ($0)
- Windows + SQL Std + No License required: per-size table (8 values)
- Windows + SQL Web + License Included - Infrastructure: none ($0)
- Windows + SQL Web + No License required: per-size table (8 values)

## B. Held-out family: rules learned on m5, r5 predicted

Inputs for r5: its base rate card only (56 Linux rows). Everything else is predicted.

| | |
|---|---|
| r5 rows to predict | 945 |
| Predicted exactly (offered and price) | 797 (84.3%) |
| Offered but predicted absent / predicted but not offered | 0 / 0 |
| Wrong price | 148 |

By tenancy:

- Dedicated: 260 of 396 exact (65.7%)
- Host: 116 of 116 exact (100.0%)
- NA: 6 of 6 exact (100.0%)
- Shared: 415 of 427 exact (97.2%)

Wrong prices by tenancy and option:

- Dedicated, Ubuntu Pro + No License required: 14
- Dedicated, RHEL + SQL Std + No License required: 14
- Dedicated, RHEL + SQL Web + No License required: 14
- Dedicated, RHEL + No License required: 14
- Dedicated, Red Hat Enterprise Linux with HA + SQL Std + No License required: 14
- Dedicated, Red Hat Enterprise Linux with HA + No License required: 14
- Dedicated, RHEL + SQL Ent + No License required: 12
- Shared, SUSE + No License required: 12
- Dedicated, SUSE + No License required: 12
- Dedicated, Red Hat Enterprise Linux with HA + SQL Ent + No License required: 12
- Dedicated, Linux + SQL Web + No License required: 8
- Dedicated, Windows + SQL Web + No License required: 8

Example misses:

- r5.8xlarge|Dedicated|Used|Ubuntu Pro|NA|No License required: published $2.193, predicted $2.254
- r5.12xlarge|Dedicated|Used|RHEL|SQL Ent|No License required: published $21.724, predicted $21.814
- r5.2xlarge|Dedicated|Used|RHEL|SQL Std|No License required: published $1.609, predicted $1.625
- r5.xlarge|Dedicated|Used|Linux|SQL Web|No License required: published $0.335, predicted $0.334
- r5.12xlarge|Dedicated|UnusedCapacityReservation|RHEL|SQL Web|No License required: published $4.535, predicted $4.625
