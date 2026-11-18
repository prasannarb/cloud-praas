# Azure constrained vCPU sizes: nominal against active vCPU count

## vCPU count: nominal

- Rows: 13974, of which constrained sizes: 2156
- Round trip exact: 13974 of 13974
- Option rows priced by a shared rule: 3937 of 12064 (32.6%)
- Constrained option rows priced by a shared rule: 596 of 1881
- Constrained Windows rows the shared Windows rule prices exactly: 696 of 1408

## Azure: Azure Retail Prices API, Virtual Machines, eastus, 349 families held out one at a time

Rows predicted: 12029. Families skipped (no base rows or no option rows): 3.

| Method | Exact | Within 1% | No prediction |
|---|---|---|---|
| Catalog model (shared rules) | 39.9% | 51.9% | 0.6% |
| Ratio scaling | 22.1% | 38.0% | 0.0% |
| Nearest family | 32.9% | 38.6% | 38.9% |

Catalog model by option, largest ten:

| Option | Rows | Exact | Within 1% |
|---|---|---|---|
| Virtual Machines, Linux, Spot, Consumption | 1887 | 18.3% | 21.0% |
| Virtual Machines, Windows, Regular, Consumption | 1821 | 83.4% | 87.7% |
| Virtual Machines, Windows, Spot, Consumption | 1798 | 3.0% | 5.7% |
| Virtual Machines, Windows, Regular, DevTestConsumption | 1788 | 97.0% | 98.8% |
| Virtual Machines, Windows, Spot, DevTestConsumption | 1778 | 16.6% | 21.3% |
| Virtual Machines, Linux, Low Priority, Consumption | 955 | 37.7% | 99.4% |
| Virtual Machines, Windows, Low Priority, DevTestConsumption | 914 | 37.6% | 99.2% |
| Virtual Machines, Windows, Low Priority, Consumption | 914 | 10.2% | 11.2% |
| Cloud Services, Linux, Regular, Consumption | 87 | 56.3% | 56.3% |
| Cloud Services, Linux, Low Priority, Consumption | 87 | 0.0% | 0.0% |

Per family, share of rows the model predicts exactly: median 40%, quartiles 31% and 60%, 7 of 349 families fully exact.


## vCPU count: active

- Rows: 13974, of which constrained sizes: 2156
- Round trip exact: 13974 of 13974
- Option rows priced by a shared rule: 3496 of 12064 (29.0%)
- Constrained option rows priced by a shared rule: 313 of 1881
- Constrained Windows rows the shared Windows rule prices exactly: 342 of 1408

## Azure: Azure Retail Prices API, Virtual Machines, eastus, 349 families held out one at a time

Rows predicted: 12029. Families skipped (no base rows or no option rows): 3.

| Method | Exact | Within 1% | No prediction |
|---|---|---|---|
| Catalog model (shared rules) | 37.3% | 49.1% | 0.3% |
| Ratio scaling | 22.1% | 38.0% | 0.0% |
| Nearest family | 25.4% | 28.5% | 43.4% |

Catalog model by option, largest ten:

| Option | Rows | Exact | Within 1% |
|---|---|---|---|
| Virtual Machines, Linux, Spot, Consumption | 1887 | 18.3% | 21.0% |
| Virtual Machines, Windows, Regular, Consumption | 1821 | 69.9% | 73.9% |
| Virtual Machines, Windows, Spot, Consumption | 1798 | 1.2% | 2.2% |
| Virtual Machines, Windows, Regular, DevTestConsumption | 1788 | 97.6% | 99.3% |
| Virtual Machines, Windows, Spot, DevTestConsumption | 1778 | 16.6% | 21.3% |
| Virtual Machines, Linux, Low Priority, Consumption | 955 | 37.7% | 99.4% |
| Virtual Machines, Windows, Low Priority, DevTestConsumption | 914 | 37.6% | 99.2% |
| Virtual Machines, Windows, Low Priority, Consumption | 914 | 7.3% | 8.2% |
| Cloud Services, Linux, Regular, Consumption | 87 | 41.4% | 44.8% |
| Cloud Services, Linux, Low Priority, Consumption | 87 | 0.0% | 1.1% |

Per family, share of rows the model predicts exactly: median 40%, quartiles 28% and 60%, 7 of 349 families fully exact.


