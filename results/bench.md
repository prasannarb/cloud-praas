# Prototype cost

Machine: 4 cores of Intel(R) Xeon(R) Processor @ 2.10GHz, 15.7 GB memory, Linux 6.18.44-fc-v595, JVM 21.0.12.1, max heap 6144 MB.

JVM 21.0.12.1, 4 cores, max heap 6144 MB. Each step ran once to warm up and then five times. Times are medians in milliseconds. The release steps call the activity methods directly, without Temporal orchestration or approval. The heap column adds the heap pools' individual peaks.

| List | Prices | Load | Infer | Compile | Diff | Compile 10 regions | Validate 10 regions | Shadow bill | Launch | Heap pool peaks, summed (MB) |
|---|---|---|---|---|---|---|---|---|---|---|
| AWS m5 and r5, us-east-1 | 2,002 | 55 | 35 | 17 | 5 | 86 | 37 | 216 | 41 | 563 |
| Azure VMs, East US | 13,974 | 102 | 128 | 43 | 39 | 307 | 252 | 840 | 300 | 1186 |
| Google Compute Engine, us-east1 | 430 | 5 | 40 | 36 | 0 | 111 | 10 | 240 | 13 | 548 |

