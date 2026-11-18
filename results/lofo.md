# Leave one family out

## AWS: AWS Price List API, AmazonEC2, us-east-1, 186 families held out one at a time

Rows predicted: 98855. Families skipped (no base rows or no option rows): 0.

| Method | Exact | Within 1% | No prediction |
|---|---|---|---|
| Catalog model (shared rules) | 90.2% | 98.1% | 0.4% |
| Ratio scaling | 5.8% | 11.5% | 39.3% |
| Nearest family | 55.0% | 62.8% | 35.7% |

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

## Google Cloud: Google Cloud Billing Catalog API, Compute Engine, us-east1, 31 families held out one at a time

Rows predicted: 333. Families skipped (no base rows or no option rows): 6.

| Method | Exact | Within 1% | No prediction |
|---|---|---|---|
| Catalog model (shared rules) | 26.4% | 40.5% | 4.8% |
| Ratio scaling | 21.0% | 48.6% | 4.8% |
| Nearest family | 6.0% | 6.0% | 55.6% |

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

