# Explorer 觀測摘錄

2026-12-30 07:24:02–07:24:59 UTC，WSL Ubuntu-24.04，私有 KRaft 4.4.0，Kafka Client 3.8.0，TLSv1.3、TLS_AES_256_GCM_SHA384，憑證驗證 OK。下列內容為首次完整通過基礎斷言的 stdout，三項比較在斷言外單列。P-1 表示所有分區，p@o 表示分區 p 的 offset o。

```text
Explorer verified cluster 7_ymSGKhyQoalO8xmfCnNQ client=3.8.0 topic=qa49-orders-60f98c2a origin=1798615413942
P-1 EARLIEST null limit=10 filter= => [] scan=0 truncated=false
[PartitionInfo[partition=0, leader=1, replicas=[1], isr=[1], earliestOffset=0, latestOffset=6, messageCount=6], PartitionInfo[partition=1, leader=1, replicas=[1], isr=[1], earliestOffset=0, latestOffset=4, messageCount=4], PartitionInfo[partition=2, leader=1, replicas=[1], isr=[1], earliestOffset=0, latestOffset=0, messageCount=0]]
group qa49-reader-60f98c2a [ConsumerGroupOffsetDto[topic=qa49-orders-60f98c2a, partition=0, currentOffset=2, endOffset=6, lag=4], ConsumerGroupOffsetDto[topic=qa49-orders-60f98c2a, partition=1, currentOffset=1, endOffset=4, lag=3]] lag=7
P-1 EARLIEST null limit=20 filter= => [0@0, 1@0, 0@1, 1@1, 0@2, 1@2, 0@3, 0@4, 0@5, 1@3] scan=10 truncated=false
formats [JSON, TEXT, TEXT, TEXT, TEXT, BINARY, NULL, TEXT, TEXT, TEXT]
P2 LATEST null limit=10 filter= => [] scan=0 truncated=false
P0 EARLIEST null limit=3 filter= => [0@0, 0@1, 0@2] scan=3 truncated=true
P0 OFFSET 3 limit=3 filter= => [0@3, 0@4, 0@5] scan=3 truncated=true
P0 OFFSET 6 limit=3 filter= => [] scan=0 truncated=false
exact final page truncated=true next page size=0
P-1 LATEST null limit=2 filter= => [1@3, 0@5] scan=4 truncated=true
P0 TIMESTAMP 1798615417942 limit=20 filter= => [0@2, 0@3, 0@4, 0@5] scan=4 truncated=false
P-1 TIMESTAMP 1798615499423 limit=10 filter= => [] scan=0 truncated=false
P-1 EARLIEST null limit=20 filter=臺北 => [0@0] scan=10 truncated=false
P-1 EARLIEST null limit=20 filter=鍵-1-1 => [1@1] scan=10 truncated=false
P-1 EARLIEST null limit=20 filter= taipei  => [1@3] scan=10 truncated=false
P-1 EARLIEST null limit=20 filter=TRACE => [1@3] scan=10 truncated=false
P-1 EARLIEST null limit=20 filter=不存在 => [] scan=10 truncated=false
repeat headers input=[華東,華北] displayed={region=華北}
P0 EARLIEST null limit=20 filter=華東 => [] scan=6 truncated=false
P0 EARLIEST null limit=20 filter=華北 => [0@2] scan=6 truncated=false
P-1 EARLIEST null limit=2 filter= => [1@0, 1@1] scan=2 truncated=true
global earliest expected=[0@0, 1@0] actual=[1@0, 1@1] match=false
P-1 EARLIEST null limit=2 filter= => [1@0, 1@1] scan=2 truncated=true
global earliest expected=[0@0, 1@0] actual=[1@0, 1@1] match=false
P-1 EARLIEST null limit=2 filter= => [1@0, 1@1] scan=2 truncated=true
global earliest expected=[0@0, 1@0] actual=[1@0, 1@1] match=false
P-1 EARLIEST null limit=2 filter=鍵 => [0@1, 1@1] scan=10 truncated=true
group qa49-reader-60f98c2a [ConsumerGroupOffsetDto[topic=qa49-orders-60f98c2a, partition=0, currentOffset=2, endOffset=6, lag=4], ConsumerGroupOffsetDto[topic=qa49-orders-60f98c2a, partition=1, currentOffset=1, endOffset=4, lag=3]] lag=7
Explorer assertions=37 (observational comparisons reported separately)
Kafka stopped, no listeners, sources unchanged, sampled peak KiB=504028
Wed Dec 30 07:24:59 UTC 2026
temporary root removed
```
