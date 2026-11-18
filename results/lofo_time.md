# Leave one family out, run time

Machine: 4 cores of Intel(R) Xeon(R) Processor @ 2.10GHz, 15.7 GB memory, Linux 6.18.44-fc-v595, JVM 21.0.12.1, max heap 6144 MB.

Wall-clock seconds for one run over each list, after loading it. Loading is not included.

| List | Rows | Seconds |
|---|---|---|
| index.csv | 107,163 | 70.2 |
| eastus_vm_20261115.csv.gz | 13,974 | 10.9 |
| us-east1_compute_20261115.csv.gz | 430 | 0.0 |
