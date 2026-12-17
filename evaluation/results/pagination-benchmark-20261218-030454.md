# 订单分页查询基准（1000000 单）

- 时间：2026-12-18 03:04:54
- 环境：http://127.0.0.1:8089 / 库 ci_qihang / pageSize=10 / 游标复合索引存在=2
- 数据：总订单 1000000 条（其中本次合成 BENCH- 订单 1000000 条，写入耗时 17.3s）
- 随机页（OFFSET 基准）：200 次；深分页对照（页号 >= 90000）：20 次（OFFSET 与游标同一页）

| 指标 | OFFSET /order/list | 游标 /order/cursor |
| --- | ---: | ---: |
| 深分页平均 | 2000.9 ms | 7.7 ms |
| 深分页 P50 | 2066.1 ms | 7.8 ms |
| 深分页 P95 | 2238.7 ms | 8.4 ms |
| 深分页 P99 | 2255.2 ms | 8.5 ms |
| 深分页最大 | 2255.2 ms | 8.5 ms |
| 深分页成功 / 失败 | - | 20 / 0 |
| 同页 ID 顺序一致 | - | 5 / 5 |

OFFSET 随机页基准：成功 200 / 失败 0，平均 960.7 ms、P50 935 ms、P95 1697.8 ms、P99 1878 ms、最大 2098 ms、吞吐 1 req/s。

说明：
- /order/list 保留 pageNum/pageSize 为 OFFSET 基准，包含全表 COUNT 与 OFFSET 扫描。
- /order/cursor 使用 (create_time, id) 复合索引做键集条件查询；首页按需返回 total（本次首页含总数 162.3 ms），后续页 includeTotal=false 不再重复 COUNT。
- 同一页比较使用等价排序结果：合成数据每行 order_time = create_time 且秒级唯一（无并列值），因此 /order/list 的 ORDER BY order_time DESC 与 /order/cursor 的 ORDER BY create_time DESC, id DESC 返回同一顺序；平均耗时约 259.9 倍差距（或说明：游标未优于 OFFSET 时如实记录）。
- 原始数据：pagination-benchmark-20261218-030454.json
