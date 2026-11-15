# cloud-praas

Companion code for the paper *Releasing Prices Like Software: A Control Plane for Safe Cloud Price Changes*.

The paper describes a cloud price catalog as a declarative model: dimensions, filter rules that prune
their Cartesian product, and rate rules that price what remains. A change is compiled from that model,
validated, shadow-billed and published. This repository checks that model against a real, public
price list, without relying on any provider's internal data.

## What it does

```
public price list ──infer──▶ model ──compile──▶ catalog ──diff──▶ published price list
                     (filter rules,                (Cartesian product
                      rate rules)                   → filter → price)
```

1. **Infer** (`Infer.kt`): from the published rows, find the value domains of each dimension, the
   value pairs that never occur together (filter rules), the base price of each family (its rate
   card), and the add-on each OS or software option charges over the base (rate rules).
2. **Compile** (`Compile.kt`): the paper's Stage 1. Take the Cartesian product of the dimension
   values, drop what the filter rules forbid, and price the rest.
3. **Diff** (`Diff.kt`): compare the compiled catalog with the published one, row by row.

Two experiments run on the same data:

- **A. Round trip**: infer from all rows, compile, diff. It shows that the model can express the
  catalog exactly, and how many rules that takes.
- **B. Held-out family**: infer rules from the m5 family only, give the compiler the r5 family's
  base rate card (its Linux rows), and predict every other r5 row. Rules are never fitted to the
  rows they are tested on.

## Data

`fixtures/aws/us-east-1_m5_r5_20261107.csv` holds every m5 and r5 "Compute Instance" row
(8,882 rows, all sizes and terms) from the AWS Price List API, AmazonEC2, us-east-1,
version `20261107002852`. The first five lines are the file's own metadata, unchanged.
The full list is at
`https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/20261107002852/us-east-1/index.csv`.
The experiments currently use the 2,002 On-Demand hourly rows.

## Run

Needs a JDK 17 or newer. The Gradle wrapper downloads everything else on first use.

```
./gradlew test      # round trip must be exact; worked example m5.xlarge Windows + SQL Std = $0.856
./gradlew run       # prints the report and writes results/report.md
```

## Results

See [`results/report.md`](results/report.md).

## Limits

- The inferred rules are consistent with the published list. They are not the provider's own
  rules, and a combination missing from the list may be unlaunched rather than forbidden.
- Reserved terms, bare-metal sizes, Dedicated Hosts and other families and regions are not yet covered.
- Validate, shadow-bill and publish (the paper's Stages 2 to 4) are not yet implemented here.
