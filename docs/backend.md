# 南京通勤 v1.2.1 后端设计与验证

应用运行在 Java 21 和 Spring Boot 3.5.16 上，默认只监听本机。普通模式按系统时间查询，`demo` 配置只用于历史回放。两种模式都能在不启动外部数据库的情况下计算路线。

## 从地点到行程

`PlaceIndex` 按站名保留多个坐标。距离较远的同名站点在输入建议中显示线路名，例如「扬州·人民医院（宝应221路）」。同名同线路时附加坐标。选中项用站名和 WGS84 坐标生成的稳定 ID 回传给后端，调整线网数组顺序不会改变该 ID。更名或坐标修正后需要重新选择。相近站台仍允许输入短名，优先使用地铁站。原版的「林场」地铁站和「扬州·宝能睿城」住宅区保留快捷名称。

`LocalNetwork` 预建站点到定向线路的倒排表。每轮用 BitSet 标记可上车的站点并合并相关线路，按原线路序号扫描，便于复现相同评分下的结果。到达终点附近时，对同轮、同一下车站的候选比较耗时和累计步行量。若快 3 分钟的方案已经走了 900 米，慢一些的只走了 300 米，最后还要走 400 米，那么步行上限设为 1 公里时，后者仍能进入排序。

中间换乘继续采用多组步行权重和有限轮次搜索。末段保留非支配候选不能保证全网全局最优。步行图继续用多源 A*，静态路网与换乘邻接数据驻留内存。

## 查询时限、缓存和故障处理

| 配置 | 默认值 | 含义 |
| --- | ---: | --- |
| `TRANSIT_LIVE_BUDGET_MS` | 4500 | 实时查询等待外部结果的总预算，单位毫秒，包括定位、策略、预报和路况。CPU 算路与返回序列化另计 |
| `TRANSIT_SEARCH_CONCURRENCY` | 0 | 自动按可用处理器数的一半设置，下限 1，上限 4。正数可显式指定 |
| `transit.bus-concurrency` | 8 | APIZero 同时在途的加载上限 |
| `transit.amap-concurrency` | 6 | 高德地点及路径请求上限 |
| `transit.road-concurrency` | 4 | 高德路速请求上限 |
| `transit.cache-size` | 1024 | Caffeine 最大条目数 |

小写配置项可用 JVM 参数覆盖，例如 `java -Dtransit.bus-concurrency=4 -Xmx1536m -jar target/nanjing-transit-1.2.1.jar`。调整前先观察接口耗时、外部额度和堆占用。

- `LiveQuery` 用单调时钟计算剩余等待时间。任务返回数据，主查询线程负责组装结果。超时后保留已返回的部分，取消仍在等待的任务。不可用的预报回退至已有时刻表和估算规则，不放宽夜间上车条件。
- `Remote` 用规范化 URI 和时效组成缓存键。相同请求共享一个 CompletableFuture，每次真实加载独立获取对应供应商的信号量。等待许可最多 150 毫秒，单次 HTTP 请求最多 4 秒。某个调用方取消等待时，共享加载可以继续服务其他调用方。
- 公交到站缓存 25 秒，道路速度 50 秒，高德公交规划 20 秒、步行 300 秒、地点搜索 3600 秒。HTTP 错误和供应商明确返回的错误不入缓存。缓存只在本进程内共享。
- 路线服务暂时不可用且两端均能由本地识别时回退本地线网。裸高德坐标不会当成 WGS84 使用。CPU 算路已满时返回 HTTP 503 和 `Retry-After: 1`。

## 班表管理

每分钟读取一次本地覆盖文件。格式、车站对、来源、采集时间、重复发车时间和票价通过校验后，`CalendarStore` 原子发布新版本。已有查询使用开始时取得的版本，连同换乘余量和下一班车一起计算。空文件、重复班次和损坏行不会替换正在使用的版本。

采集脚本将同一来源及乘车日的数据整批替换，所有来源通过检查后再更新文件。未配置定时采集时只检查磁盘，不访问售票网站。缺少某日数据不代表线路停运。售票页内容、出行资格及余票以运营方为准。

## 历史观测和 MySQL

默认把观测记录追加到 `data/observations.jsonl`。同一进程内单写线程处理批次，队列最多积压 128 批，正常停止时等待写完。写入失败或队列满时可从指标查看错误或丢弃数。突然终止进程可能丢失尚未落盘的观测。

### 启用数据库

1. 准备专用的 MySQL 8 数据库，例如 `nanjing_transit`。在 MySQL 8.0.46 上做过验证。应用需要对目标库建表和对观测表读写的权限。建表语句见 [observation.sql](../src/main/resources/db/observation.sql)。
2. 在启动应用的进程环境中配置以下三项。避免把凭据写入项目文件或命令历史。

| 变量 | 用途 |
| --- | --- |
| `TRANSIT_MYSQL_URL` | JDBC 连接地址，例如 `jdbc:mysql://127.0.0.1:3306/nanjing_transit`。不设置时使用 JSONL |
| `TRANSIT_MYSQL_USER` | 专用数据库账号 |
| `TRANSIT_MYSQL_PASSWORD` | 账号凭据，由本机环境提供 |
| `TRANSIT_IMPORT_JSONL` | 首次迁移时设为 `true`，成功后取消。默认 `false` |

3. 从项目目录启动。启用迁移时，每批导入最多 250 条，原 JSONL 保留，重复执行按唯一索引去重。数据库启用后新观测只写入 MySQL，切回文件模式不会自动反向同步。显式配置的数据库若在启动时不可用，应用会报告错误，避免误写其他存储。

唯一索引由观测类型、线路、上车站、下车站、方向和 10 分钟时间桶组成。候车与班距的下车站统一为空串。MyBatis 在一个事务内批量写入并读回实际生效的记录，提交成功后才更新内存。时间戳按 Unix 秒和纳秒存储，恢复时使用采集时间索引。启动时只加载最近 730 天，历史文件和数据库原始行保留。

预测使用按线路、站点、方向、小时和日期组建立的分日索引。一日内每个十分钟窗口最多一个样本。只重算发生变动的日中位数。查询范围为一般日期 180 天、同名节假日 730 天，边界日重新过滤精确截止时间，避免未来快照影响预测。日期不足三天时仍用班表或基础估算。多个应用进程之间没有实时同步日级内存索引，建议单实例部署。

## 指标与排错

- [服务状态](http://127.0.0.1:8765/api/status) 返回版本、演示开关、已收录乘车日及刷新失败标记。
- [健康检查](http://127.0.0.1:8765/actuator/health) 和 [指标目录](http://127.0.0.1:8765/actuator/metrics) 使用本机默认端口。不要将指标端点直接暴露到公网。
- 在查询后访问 [查询耗时](http://127.0.0.1:8765/actuator/metrics/transit.search.duration)。自定义指标按实际调用创建。

| 指标 | 观察内容 |
| --- | --- |
| `transit.search.duration`、`transit.search.candidates`、`transit.search.rejected` | 本地搜索耗时、候选数量、并发已满次数 |
| `transit.cache.requests` | 按 hit、miss、merged 区分命中、加载与合并等待 |
| `transit.remote.inflight`、`transit.remote.duration`、`transit.remote.failure` | 在途加载、供应商调用耗时与错误 |
| `transit.live.fallback`、`transit.live.timeout` | 高德回退、本次查询达到等待上限 |
| `transit.history.queued`、`transit.history.dropped`、`transit.history.failed` | 排队批次、丢弃样本与写入失败批次 |

## 性能对照

2026-12-13 本机 JDK 21.0.8，最大堆 1536 MiB。将 Git 版本 `26493bf` 和新版分别编译，在两个独立 JVM 中依次运行相同的 [RoutingBenchmarkTest](../src/test/java/cn/njtransit/RoutingBenchmarkTest.java)。使用同一套资源、空历史、北京时间 2026-12-08、步行上限 5000 米和最早到达排序。每个场景预热 15 次，测量 50 次。单位为毫秒，分配量单位为 MiB。

| 路线 | P50 原版 → 新版 | P95 原版 → 新版 | 每次分配原版 → 新版 | 两版首选行程用时 |
| --- | ---: | ---: | ---: | ---: |
| 明故宫 → 总统府，08:00 | 103.79 → 61.77 | 141.36 → 94.41 | 285.81 → 68.29 | 718 秒 |
| 南京南站 → 仙林中心，08:30 | 88.91 → 50.56 | 103.35 → 76.00 | 259.99 → 56.36 | 2467 秒 |
| 扬州市图书馆 → 总统府，15:44 | 456.86 → 239.48 | 530.63 → 288.71 | 1411.13 → 249.87 | 10234 秒 |

统计范围是单线程本地候选搜索和路线评估，不含启动、HTTP、第三方服务、序列化。分配量通过 ThreadMXBean 读取当前线程累计分配字节的差值，不能用来推断进程常驻内存。短样本波动较大，明故宫路线预热 5 次后测 20 次的不同轮次中，新版 P95 曾达到 266.69 毫秒。以上数据不构成线上延迟或吞吐量承诺。

原版 JFR 分配采样中，时刻正则匹配、空公告流、分时车程换算、时刻字符串生成是常见热点。新版按位检查时刻、跳过空公告集合、复用 1440 个时刻字符串，按秒计算跨小时路况，并复用同次搜索的轮次数组。模拟上游中，10 个并发相同冷请求的实际加载数由 10 降到 1。

### 复测

```powershell
mvn test
mvn "-Dtest=RoutingBenchmarkTest" "-Dtransit.benchmark=true" "-Dtransit.warmups=15" "-Dtransit.repetitions=50" test
mvn "-Dtest=RoutingBenchmarkTest" "-Dtransit.benchmark=true" "-Dprofile.args=-XX:StartFlightRecording=filename=target/routes.jfr,settings=profile,dumponexit=true" test
```

JFR 运行会引入额外开销，采样与计时分开运行。可通过 JDK Mission Control 打开 `target/routes.jfr`。普通 `mvn test` 跳过性能测试和真实数据库测试。集成测试只接受库名为 `transit_test` 的独立测试库，配置 `TRANSIT_TEST_URL`、`TRANSIT_TEST_USER` 和 `TRANSIT_TEST_PASSWORD` 后运行 `mvn "-Dtest=MySqlStoreTest" test`。测试会向该库写入测试数据。

启动演示实例后可运行 `python -B tools/check_region.py 2026-12-08T07:30`。脚本遍历七市代表地点间的 42 个方向，检查结果数量、耗时排序、步行上限、候车时长、城际进站余量和到达时刻。普通模式可省略日期，使用北京时间次日 07:30。
