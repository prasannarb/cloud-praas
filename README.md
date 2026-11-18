# cloud-praas

Companion code for the paper *Releasing Prices Like Software: A Control Plane for Safe Cloud Price Changes*.

The paper treats a cloud price catalog as a declarative model. Dimensions define the possible
products, filter rules prune their Cartesian product, and rate rules price what remains. A price
change is compiled from that model, validated, shadow-billed and launched. This repository tests
the model and the release pipeline on public price lists from AWS, Azure and Google Cloud, with
no provider-internal data.

## What is here

- `src/main/kotlin/praas/`: adapters for the three providers (`Aws.kt`, `Azure.kt`, `Gcp.kt`),
  model inference (`Infer.kt`), the compiler (`Compile.kt`), the row-by-row diff (`Diff.kt`),
  FOCUS shadow billing (`Focus.kt`), leave-one-family-out (`Lofo.kt`) and the Azure
  constrained-vCPU check (`Constrained.kt`).
- `src/main/kotlin/praas/release/`: Stages 2 to 4. Validation and shadow billing
  (`Pipeline.kt`), the region store with compare-and-swap launch (`Store.kt`), the ten-region
  Temporal simulation with fault injection (`Simulate.kt`) and the randomized mutation study
  (`Mutate.kt`).
- `src/test/kotlin/praas/RoundTripTest.kt`: 14 tests, including the exact round trip and the
  worked example (m5.xlarge with Windows and SQL Server Standard costs $0.856 an hour).
- `fixtures/`: the public price lists the experiments read.
  - AWS EC2 us-east-1, m5 and r5 rows, list version `20261107002852`.
  - Azure Virtual Machines, East US, retrieved 15 November 2026.
  - Google Cloud Compute Engine, us-east1, retrieved 15 November 2026.
- `results/`: the output files behind the paper's tables.
- `scripts/reverse_engineering/`: the Python scripts for the paper's reverse-engineering section.
- `scripts/cross_region.py`: the cross-region and reserved-term checks on three AWS regions.
- `supplementary/table_S1_incidents.md`: Table S1. It lists every billing incident considered,
  included or excluded, with its source and the reason.

## Build

You need JDK 17 or newer. The Gradle wrapper downloads everything else on first use.

```
./gradlew test
```

## Tasks

Each task writes its file in `results/`.

| Command | What it produces |
| --- | --- |
| `./gradlew test` | Runs the 14 tests. |
| `./gradlew run` | Tables 5 and 6, and Experiments D and E. Writes `results/report.md`. |
| `./gradlew release` | Table 8. Writes `results/release.md`. |
| `./gradlew mutate` | The mutation study, with 20 seeds by default. Writes `results/mutations.md`. |
| `./gradlew constrained` | Azure constrained-vCPU sizes, nominal against active counts. Writes `results/constrained.md`. |
| `./gradlew lofo --args=index.csv` | Table 7. Writes `results/lofo.md`. |

`lofo` needs the full public AWS EC2 list for us-east-1, version `20261107002852`, which is too
large to include. Download it from
`https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/20261107002852/us-east-1/index.csv`
and pass its path.

`run` also writes FOCUS files to `results/focus/`, and `mutate` writes region folders to
`results/mutations-regions/`. These are generated outputs and are not committed.

## Reverse-engineering scripts

The scripts need Python 3 and no extra packages. Each one recovers the key, the dimensions and
the rate rules from a provider's public price list.

```
python3 scripts/reverse_engineering/azure_reverse_engineer.py --region eastus --out azure_report.json
python3 scripts/reverse_engineering/gcp_reverse_engineer.py --region us-east1 --out gcp_report.json
```

The Azure script reads the public Retail Prices API and needs no login. The Google Cloud
script reads the Cloud Billing Catalog API. It takes an API key in `GCP_API_KEY`, or an access
token in `GCP_ACCESS_TOKEN` with a quota project in `GCP_QUOTA_PROJECT`. Both scripts accept
`--save` to keep the raw download and `--json` to rerun from a saved one.

The Azure script counts vCPUs by nominal size, as `Azure.kt` does. It also reports the Windows
surcharge fit with active counts for constrained-vCPU sizes.

`scripts/reverse_engineering/reports/` holds the JSON report of each script. The Azure and
Google Cloud reports were produced from API responses saved on 15 November 2026, the same lists
as the fixtures. The field `source.input` names the saved response, and `source.run_date_utc` is
the date of the rerun. These are the reports behind the paper's numbers, such as the Windows
surcharge that reproduces 84.5 percent of 1,820 Azure sizes and the 15,040 Google Cloud key
combinations.

`scripts/cross_region.py` reads the AWS EC2 lists for us-east-1, us-west-2 and eu-west-1, all
version `20261107002852`, and writes `results/cross_region.json`. Each list is at
`https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/20261107002852/<region>/index.csv`.
By default the script reads them from `data/aws/us-east-1.csv`, `data/aws/us-west-2.csv` and
`data/aws/eu-west-1.csv`. Pass `--us-east-1`, `--us-west-2`, `--eu-west-1` or `--out` to use
other paths.

```
python3 scripts/cross_region.py --us-east-1 index.csv --us-west-2 us-west-2.csv --eu-west-1 eu-west-1.csv
```

## Limits

- The inferred rules match the published lists. A pricing team may have written different rules
  that give the same prices, and a combination missing from a list may simply never have been
  launched.
- The release pipeline runs on one machine, with ten folders standing in for regions.
- Spot and preemptible prices are out of scope.
