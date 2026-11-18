# Leave one family out

## AWS: AWS Price List API, AmazonEC2, us-east-1, 186 families held out one at a time

Rows predicted: 98855, of which 98855 are not Spot, low-priority or preemptible. Families skipped (no base rows or no option rows): 0.

Accuracy columns count a row with no prediction as wrong. Macro exact is the mean of the families' exact shares. Dollar errors are absolute, per hour, over the rows a method predicts.

All rows:

| Method | Coverage | Exact | Within 1% | Macro exact | Median error ($/h) | Mean error ($/h) |
|---|---|---|---|---|---|---|
| Catalog model (shared rules) | 99.6% | 90.2% | 98.1% | 86.6% | 0.0000 | 0.0477 |
| Ratio scaling | 60.7% | 5.8% | 11.5% | 5.2% | 0.2138 | 5.0833 |
| Nearest family (per option and size) | 99.6% | 84.1% | 97.1% | 81.6% | 0.0000 | 0.0762 |
| Modal add-on | 99.6% | 90.3% | 98.1% | 86.7% | 0.0000 | 0.0477 |

Catalog model by option, largest ten:

| Option | Rows | Exact | Within 1% |
|---|---|---|---|
| Shared, Used, RHEL, NA, No License required | 1250 | 81.3% | 99.3% |
| Shared, UnusedCapacityReservation, RHEL, NA, No License required | 1239 | 81.7% | 98.7% |
| Shared, AllocatedCapacityReservation, RHEL, NA, No License required | 1239 | 99.8% | 99.8% |
| Shared, Used, SUSE, NA, No License required | 1231 | 85.1% | 91.5% |
| Shared, UnusedCapacityReservation, Red Hat Enterprise Linux with HA, NA, No License required | 1222 | 81.6% | 98.4% |
| Shared, Used, Red Hat Enterprise Linux with HA, NA, No License required | 1222 | 81.9% | 99.3% |
| Shared, AllocatedCapacityReservation, Red Hat Enterprise Linux with HA, NA, No License required | 1221 | 99.5% | 99.5% |
| Shared, UnusedCapacityReservation, SUSE, NA, No License required | 1220 | 85.5% | 91.8% |
| Shared, AllocatedCapacityReservation, SUSE, NA, No License required | 1220 | 99.8% | 99.8% |
| Shared, UnusedCapacityReservation, Ubuntu Pro, NA, No License required | 1205 | 95.3% | 99.0% |

Per family, share of rows the model predicts exactly: median 98%, quartiles 75% and 100%, 87 of 186 families fully exact.

## Azure: Azure Retail Prices API, Virtual Machines, eastus, 349 families held out one at a time

Rows predicted: 12029, of which 3696 are not Spot, low-priority or preemptible. Families skipped (no base rows or no option rows): 3.

Accuracy columns count a row with no prediction as wrong. Macro exact is the mean of the families' exact shares. Dollar errors are absolute, per hour, over the rows a method predicts.

All rows:

| Method | Coverage | Exact | Within 1% | Macro exact | Median error ($/h) | Mean error ($/h) |
|---|---|---|---|---|---|---|
| Catalog model (shared rules) | 99.4% | 39.9% | 51.9% | 44.0% | 0.0004 | 0.5283 |
| Ratio scaling | 100.0% | 22.1% | 38.0% | 23.8% | 0.0097 | 0.5667 |
| Nearest family (per option and size) | 98.8% | 44.6% | 51.5% | 44.6% | 0.0011 | 0.3293 |
| Modal add-on | 98.8% | 29.3% | 31.1% | 29.3% | 0.0833 | 1.7728 |

Without Spot, low-priority and preemptible rows:

| Method | Coverage | Exact | Within 1% | Macro exact | Median error ($/h) | Mean error ($/h) |
|---|---|---|---|---|---|---|
| Catalog model (shared rules) | 98.9% | 89.4% | 92.3% | 82.5% | 0.0000 | 0.1656 |
| Ratio scaling | 100.0% | 49.9% | 53.1% | 49.6% | 0.0001 | 1.1955 |
| Nearest family (per option and size) | 98.9% | 89.2% | 93.0% | 81.4% | 0.0000 | 0.1304 |
| Modal add-on | 98.9% | 88.8% | 91.6% | 82.2% | 0.0000 | 0.1912 |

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

## Google Cloud: Google Cloud Billing Catalog API, Compute Engine, us-east1, 31 families held out one at a time

Rows predicted: 333, of which 254 are not Spot, low-priority or preemptible. Families skipped (no base rows or no option rows): 6.

Accuracy columns count a row with no prediction as wrong. Macro exact is the mean of the families' exact shares. Dollar errors are absolute, per hour, over the rows a method predicts.

All rows:

| Method | Coverage | Exact | Within 1% | Macro exact | Median error ($/h) | Mean error ($/h) |
|---|---|---|---|---|---|---|
| Catalog model (shared rules) | 95.2% | 26.4% | 40.5% | 24.7% | 0.0002 | 0.0037 |
| Ratio scaling | 95.2% | 21.0% | 48.6% | 18.9% | 0.0000 | 0.0009 |
| Nearest family (per option and size) | 95.2% | 6.0% | 8.4% | 6.3% | 0.0163 | 0.0157 |
| Modal add-on | 95.2% | 10.2% | 11.7% | 9.6% | 0.0236 | 0.0211 |

Without Spot, low-priority and preemptible rows:

| Method | Coverage | Exact | Within 1% | Macro exact | Median error ($/h) | Mean error ($/h) |
|---|---|---|---|---|---|---|
| Catalog model (shared rules) | 94.5% | 34.6% | 52.4% | 34.0% | 0.0000 | 0.0028 |
| Ratio scaling | 94.5% | 27.6% | 62.2% | 25.9% | 0.0000 | 0.0007 |
| Nearest family (per option and size) | 94.5% | 7.9% | 9.4% | 8.6% | 0.0175 | 0.0167 |
| Modal add-on | 94.5% | 13.4% | 15.4% | 12.9% | 0.0214 | 0.0196 |

Catalog model by option, largest ten:

| Option | Rows | Exact | Within 1% |
|---|---|---|---|
| Americas, Spot Preemptible, Predefined, Shared, None | 50 | 0.0% | 4.0% |
| Americas, Commitment v1, Predefined, Shared, 3 Year | 46 | 0.0% | 8.7% |
| Americas, Commitment v1, Predefined, Shared, 1 Year | 46 | 0.0% | 52.2% |
| Americas, Sole Tenancy Premium, Predefined, Sole Tenancy, None | 30 | 70.0% | 100.0% |
| Americas, Standard, Predefined, Sole Tenancy, None | 30 | 100.0% | 100.0% |
| South Carolina, Spot Preemptible, Predefined, Shared, None | 12 | 0.0% | 0.0% |
| South Carolina, Commitment v1, Predefined, Shared, 1 Year | 12 | 41.7% | 66.7% |
| South Carolina, Commitment v1, Predefined, Shared, 3 Year | 11 | 45.5% | 45.5% |
| Americas, Reserved, Predefined, Shared, None | 10 | 60.0% | 60.0% |
| Americas, Committed Use Discount Premium, Custom, Shared, None | 10 | 0.0% | 0.0% |

Per family, share of rows the model predicts exactly: median 20%, quartiles 0% and 40%, 0 of 31 families fully exact.

