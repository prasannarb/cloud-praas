# Prototype cost

JVM 21.0.12.1, 4 cores, max heap 6144 MB. Each step ran once to warm up and then five times. Times are medians in milliseconds. The release steps call the activity methods directly, without Temporal orchestration or approval. The heap column adds the heap pools' individual peaks.

| List | Prices | Load | Infer | Compile | Diff | Compile 10 regions | Validate 10 regions | Shadow bill | Launch | Heap pool peaks, summed (MB) |
|---|---|---|---|---|---|---|---|---|---|---|
| AWS m5 and r5, us-east-1 | 2,002 | 55 | 35 | 17 | 5 | 86 | 37 | 216 | 41 | 563 |
| Azure VMs, East US | 13,974 | 102 | 128 | 43 | 39 | 307 | 252 | 840 | 300 | 1186 |
| Google Compute Engine, us-east1 | 430 | 5 | 40 | 36 | 0 | 111 | 10 | 240 | 13 | 548 |

