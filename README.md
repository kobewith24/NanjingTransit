# 南京通勤 · NanjingTransit

**桌面网页 v1.5.2 · 行程规划（测试版） · 安卓安装包 v1.3.1** · [车票、通知与接驳](docs/itinerary.md) · [Java 后端设计与性能实测](docs/backend.md) · [铁路时刻接口](#铁路时刻接口)

**安卓安装包**　[下载南京通勤 v1.3.1 · 48.4 MiB](https://github.com/kobewith24/NanjingTransit/raw/main/downloads/NanjingTransit-1.3.1.apk) · [手机安装说明和截图](android/README.md) · [SHA-256](downloads/NanjingTransit-1.3.1.apk.sha256)

安卓端直接在手机上规划路线，无需启动电脑或配置服务器。初次打开会准备本地路网。右上角的「体验示例」可在断网时回放公交、铁路和地铁的组合行程。

从扬州市图书馆去南京总统府，坐高铁、动车还是城际客车更快？南京通勤把两端的公交、地铁和步行也算进去，按出发时间比较整段行程。

**覆盖城市**　南京、扬州、镇江、常州、滁州、马鞍山、宣城

**桌面版技术栈**　Java 21、Spring Boot、Caffeine、JDBC、SQLite 或 MySQL。可选本机 Qwen3-4B、LangChain4j 和 Windows 中文 OCR。

### 查询路线，或者按已购车票规划

- **路线查询**　日常首页默认实时查询。也可指定未来出发时间、最晚到达、步行和换乘上限。普通查询不调用模型。
- **打车接驳（可选）**　默认不打车。可在去车站、出站后或两端允许打车接驳国铁或城际客车。步行接驳能满足全程步行上限时，不推荐该段打车。已购票时先核对原车次和签到要求，公共交通能按时衔接就保留公共交通。无需地图密钥，不提供叫车服务。[查看接驳示例](docs/itinerary.md#试算打车接驳)
- **车票与通知（测试版）**　粘贴购票短信、活动通知或改期消息，上传截图或 TXT，核对提取字段。已购车次在算路前锁定，结果给出接驳、签到冲突和进站余量。试算改签备选不会改动原票。
- **我的行程**　确认后存入本机工作区。可继续修改、导入变更、查看旧版本、重新核对或删除整条记录。
- 右侧的[对话助手](docs/assistant.md)仍可用来修改普通查询。它和已购票行程分别管理。

[打开车票与通知](http://127.0.0.1:8765/#itinerary) · [体验归档示例](http://127.0.0.1:8765/#itinerary-example) · [查看接驳原理、接口与实测](docs/itinerary.md)

![行程规划（测试版），车票与通知导入和接驳说明](docs/itinerary-form.png)

2026 年 12 月 14 日的归档例子中，乘客从扬州市图书馆出发，已购 C3868。按时赶上列车后预计 18:01:58 到达总统府，但 18:15 的面试要求提前 15 分钟签到，仍然晚 1 分 58 秒。可以导入“面试推迟半小时，地点不变”再次检查。历史时刻仅用于演示。

### 普通路线对比

![南京通勤 v1.3.1 联合规划，扬州市图书馆到南京总统府，紫色为铁路区间](docs/route-query-v1.3.1.jpg)

**同一时间出发，铁路方案预计早到约 33 分钟。** 以 2026 年 12 月 14 日 15:44 出发、步行上限 5 公里、优先最早到达为例，首选方案先坐扬州 1 路，步行至扬州站，再乘 C3868 到南京站，换地铁 3 号线到大行宫，最后步行至总统府。

| 是否接受乘坐高铁或动车 | 城际区间 | 预计到达总统府 | 全程耗时 |
| --- | --- | ---: | ---: |
| 是 | 扬州站 16:45 → 南京站 17:35，C3868 | 18:02 | 约 138 分钟 |
| 否 | 扬州西站 16:20 → 南京汽车客运南站 18:00，城际客车 | 18:35 | 约 171 分钟 |

<details>
<summary>查看 C3868 的接驳余量和当日同站车次</summary>

![南京通勤 v1.3.1 路线详情，站间时刻表高亮选中车次，预留进站 30 分钟后余 8 分钟](docs/route-preview.jpg)

</details>

<details>
<summary>查看南京南站至常州北站的高铁直达示例</summary>

![南京通勤 v1.3.1 高铁查询，南京南站发车的 G7431 于 10:02 到达常州北站，预留出站后为 10:07](docs/rail-highspeed-v1.3.1.jpg)

</details>

## 安卓版

<p>
  <img width="30%" src="docs/android-home.png" alt="南京通勤安卓版首页">
  <img width="30%" src="docs/android-route.png" alt="安卓端七市离线路线地图">
  <img width="30%" src="docs/android-detail.png" alt="手机上的换乘详情">
</p>

[下载 APK](https://github.com/kobewith24/NanjingTransit/raw/main/downloads/NanjingTransit-1.3.1.apk) · [二维码、安装说明和源码构建](android/README.md)。安装包声明的最低系统版本为 Android 8.0，请保持 Android System WebView 更新。已在 Android 14 模拟器测试。手机仅申请联网权限，离线保留路线计算、简图和匹配日期的班表，在线可查询铁路时刻、公交预报和街区地图。

## 桌面版快速启动

已有源码可直接进入项目根目录。桌面版 v1.5.2 提供行程规划测试功能，独立安卓安装包保持 v1.3.1。

```powershell
# 日常版，打开 http://127.0.0.1:8765/，默认实时查询
.\run.ps1
# 同一入口，复杂通知可按需调用本机 Qwen
.\run.ps1 -AI
```

两条命令选一条运行。日常使用请省略 `-Demo`。Windows 下重复启动会显示现有入口。前台运行可按 Ctrl+C 停止，另开窗口运行 `.\run.ps1 -Stop` 可停止本目录脚本启动的日常版。更新源码后可加 `-Build` 重新打包。使用 `-AI` 时脚本先检查本机 Ollama，必要时尝试启动已安装的服务。若没有 `qwen3:4b-instruct-2507-q4_K_M`，保留常规功能并在控制台提示。不会自动下载模型。

安装 JDK 21 和 Maven 3.9。仓库使用 SHA-256，克隆需要支持该格式的 Git 客户端。公交线网、步行路网和班次资料随仓库提供。首次构建需联网下载 Maven 依赖，日常规划无需另装数据库服务、Python 或地图密钥。

```sh
git clone https://github.com/kobewith24/NanjingTransit.git
cd NanjingTransit
mvn package
java -Xmx1536m -jar target/nanjing-transit-1.5.2.jar
```

Windows 用户也可以在项目目录运行 `.\run.ps1`。脚本在缺少 JAR 时自动构建。修改源码后先停止旧进程，再运行 `mvn package`。

浏览器打开 [南京通勤](http://127.0.0.1:8765/)。默认监听本机，在线底图与公交到站预报需要网络连接。

## 试一条路线

**普通查询**　输入「扬州市图书馆」和「总统府」，或从地图选点。实时模式使用当前时间。指定时间预测可以选择未来日期。

**是否接受乘坐高铁或动车** 默认选「是」。跨市查询会将高铁、动车和其他方案一起排序。选「否」后只比较公交、地铁、步行和城际客车，路线规划不会请求 12306 或使用归档列车时刻。

选择包含列车的方案后，点击「当日班次」可查看上、下车站之间的时刻表。紫色高亮当前车次。进站预留、剩余时间和出站耗时分别展示。需要乘车时，请到[铁路 12306](https://www.12306.cn/index/) 核实开行、余票和检票要求。

**历史演示**　只在需要复现历史结果时另开终端运行 `.\run.ps1 -Demo`，或执行下方命令，打开[归档班表](http://127.0.0.1:8766/)。这里固定使用归档班次，不读写实时观测，不请求外部时刻，地图底图仍需联网。点击“返回实时查询”可切回正在运行的日常版。日常版未启动时，页面会显示启动提示。Windows 下可用 `.\run.ps1 -Demo -Stop` 停止脚本启动的演示版。

```sh
java -Xmx1536m -jar target/nanjing-transit-1.5.2.jar --spring.profiles.active=demo
```

## Java 后端实现

- **已购票行程**　票面与班表核验后，将指定车次、站对和日期限定在搜索输入。提前签到要求换算为截止时间，按活动顺序核算接驳。确认保存采用工作区隔离、唯一约束、版本检查和事务写入。详见[实现与验证](docs/itinerary.md)。

- **铁路换乘**　按电报码区分具体车站。用发车顺序列出当日班次，按到达顺序筛选能赶上的列车。用实时接驳数据重新核算进站余量，错过原班次后重选车次。
- **本地算路**　多源 A* 计算步行接驳。线路倒排索引和 BitSet 限制每轮扫描范围，跨市接驳同时比较到达时间和累计步行，避免中途耗尽后程步行额度。
- **实时数据**　虚拟线程并发查询，按供应商独立限流。Caffeine 按接口时效淘汰缓存，同一请求共享一次未完成的加载。单个调用方超时不会取消其他用户等待的同一份数据。
- **历史预测**　将交通观测按批次追加到本地 JSONL 文件，按线路、方向、站点、小时与日期类型建立分日索引。预测时只读取匹配时段的样本。
- **验证与运行**　详见 [后端设计、运行指标与性能实测](docs/backend.md)。默认本机单个 Java 服务，无需单独安装数据库或配置地图密钥。

## 路线如何计算

| 查询方式 | 采用的数据 |
| --- | --- |
| 实时查询 | 以当前时间出发，匹配公交站点、方向和到站预报。接受乘坐高铁或动车时，跨市查询会纳入当天铁路时刻。有授权时可使用高德路线与路速。缺少预报时显示估算依据，可选每分钟刷新。 |
| 指定时间预测 | 结合本地线网、分时道路指数、班表和历史观测，按乘客选择纳入对应乘车日的铁路时刻。区分工作日、周末、节假日和调休补班，逐段更新预计上车时间。 |

- **步行接驳** 使用 OpenStreetMap 有向路网和多源 A* 搜索，结合地铁出入口计算绕行距离。首尾短于 50 米的接驳略去，中途换乘保留。缺少内部道路或通道资料时标注估算。
- **换乘搜索** 按乘车段数逐轮扩展。同城通常最多 4 段，直线距离超过 20 公里时最多 6 段，跨市最多 9 段。城际客车预留 10 分钟进站，国铁默认预留 30 分钟进站、5 分钟出站。预留时间是规划估计。允许列车跨午夜到达，不把其他日期的班次当成当日末班。
- **排序** 可选最早到达、步行最少或换乘最少。同一班公交的各站共用始发时刻，剔除返回已经到过的换乘点或终点的绕行后，按所选条件取前 5 条。优先步行最少时，能节省步行的绕行方案也参与比较。
- **地铁时刻** [南京地铁首末班表](https://www.njmetro.com.cn/njdtweb/home/go-operate-center.do?tag=yxskb)按上车站、方向和运营日核对。实时查询和指定时间预测都按分时班距估算日间候车。[数据范围与路线回放](docs/backend.md#首末班和接驳)
- **夜间查询** 北京时间 21:00 至次日 06:00，首末班不完整的线路需要本站同方向的实时到站依据，默认班距不能证明仍在运营。跨午夜班次按运营日判断。夜间可在当前行程与清晨出发方案之间切换，清晨行程按实际离开起点计时。
- **历史估算** 实时查询产生的可用预报和路况快照默认异步写入本地 `data/observations.jsonl`。按线路、方向、站点、小时和日期类型匹配，至少覆盖 3 天后，先取每日中位数，再跨日期取中位数。观测文件不随仓库分发。

## 数据覆盖与误差

| 资料 | 当前版本 |
| --- | --- |
| [七市公交站序](src/main/resources/static/region-bus.tsv) | 5,263 条定向站序，含往返与区间车，主要来自 2025 年线网 |
| [枢纽班次](src/main/resources/static/hub-times.tsv) | 1,701 个方向有常规参考，其中 535 个有逐班表。另有 215 个方向可按[季节或运营日](src/main/resources/static/service-calendar.tsv)匹配，18 个方向因适用条件待核实暂缓推荐 |
| [铁路区间快照](src/main/resources/static/rail-calendar.tsv) | 2026-12-14 有 1,460 条 G、D、C 区间，涉及七市 20 座车站、36 个城市方向。按车次和上下车站对计数 |
| [城际发车记录](src/main/resources/static/coaches.tsv) | 基础档案含 26 组上下车点、149 条记录。新增[按乘车日的售票班表](src/main/resources/static/coach-calendar.tsv)，2026-12-08 有 107 条记录，2026-12-14 有 102 条记录，各覆盖 21 个方向 |
| [分时路况](src/main/resources/static/region-roads.tsv) | 南京、扬州、镇江、常州的主城区道路指数，取 2026 年 11 月 26 日至 12 月 6 日与 2025 年同期参考值 |
| [运营变更](src/main/resources/static/service-notices.tsv) | 16 条规则，含撤号、施工停运、改约车和撤站。已知失效的旧站序先剔除，再比较路线 |
| [客运量和进站量](src/main/resources/static/passenger-volumes.tsv) | 28 条汇总记录，含南京、常州、句容 2026 年 8–10 月的轨道客运量与进站量，注明范围、期间与单位 |
| [跨市车流](src/main/resources/static/corridor-flow.tsv) | 统计口径各异，仅供查阅，不直接换算成公交车速 |

按线路归属统计，有公开班表、首末班或班距参考的 1,916 个方向分布在南京（606）、扬州（259）、镇江（285）、常州（383）、滁州（163）、马鞍山（98）和宣城（122）。同一方向只计一次。实际出行还要检查运营日与变更公告。

**两种模式按北京时间的实际上车日期匹配城际售票记录。** 销售页覆盖其他日期时不会沿用其发车时间。机场常规班表单独显示来源日期与乘车条件。宁马 S2 在普通车之外加入五站快车，双向 09:00–16:00 整点发车，工作日另含太白往西善桥的 07:09。两端发车采用[南京市政府公布的运营安排](https://www.nanjing.gov.cn/hdjl/hygq/202604/t20260422_5828019.html)，中途时刻与车程按站距估算。 票价、余票、临时停运及机场班车乘车资格需要向运营方确认。滁州、马鞍山、宣城缺少同口径分时路速。预测精度尚未经独立乘车记录验证。线网缺口、步行上限及搜索范围都会影响结果。国铁目前支持[已映射车站](src/main/resources/network/rail-stations.tsv)之间的一段跨市直达列车及两端接驳，不含铁路中转、同城国铁和普速列车。紫色铁路轨迹由 OSM 数据推算，用于展示大致走向。

润扬城际旅游专线采用 2026 年 9 月调整后的双向 21 站，途经镇江和平路。两端发车时刻采用公开班表参考。新北门桥始发方向的逐班表仅列周一至周四及周六、周日，周五的该方向暂缓推荐。站间车程与中途到站时间为估算。[站序调整](https://www.sina.cn/news/detail/5347686350849792.html) · [扬州端时刻来源](https://www.modiauto.com.cn/cx/bus_67348.html)

[数据来源、计算口径和许可](src/main/resources/static/data-sources.html) · [未参与规划的待核实记录](src/main/resources/static/pending.tsv)

## 桌面版运行配置

在启动前设置环境变量。高德地图和高德路线服务可独立配置。

| 环境变量 | 用途 |
| --- | --- |
| `PORT` | 日常版默认 `8765`，历史演示默认 `8766`。显式指定时以 `PORT` 为准。自定义端口请按控制台地址访问 |
| `TRANSIT_AI_ENABLED` | 默认 `false`。直接运行 JAR 时可设为 `true` 接入已启动的本机 Ollama |
| `TRANSIT_ITINERARY_FILE` | 默认 `data/itineraries.sqlite`。设置既有的 `TRANSIT_MYSQL_URL` 后行程使用 MySQL，两个后端之间不自动搬迁行程 |
| `TRANSIT_OCR_ENABLED` | 默认 `true`。有简体中文识别组件的 Windows 支持本机截图文字提取，可设为 `false` 关闭 |
| `TRANSIT_AI_PORT`、`TRANSIT_AI_TIMEOUT_SECONDS` | Ollama 回环端口默认 11434，单次模型调用默认超时 45 秒 |
| `TRANSIT_RAIL_ONLINE` | 默认 `true`，按需向 12306 查询。设为 `false` 仅使用乘车日匹配的内置时刻 |
| `TRANSIT_RAIL_ENTRY_MINUTES` | 进站预留，默认 30 分钟，可设 1–120 |
| `TRANSIT_RAIL_EXIT_MINUTES` | 出站预留，默认 5 分钟，可设 1–60 |
| `AMAP_JS_KEY`、`AMAP_JS_CODE` | 高德 JS API 地图与逆地理编码，需配置域名白名单。安全码由服务端代理附加。 |
| `AMAP_WEB_KEY` | 实时模式使用高德 Web 服务生成候选路线 |
| `AMAP_TRAFFIC_ENABLED` | 设为 `true` 以查询路速，需要对应的高德交通态势权限 |
| `APIZERO_KEY` | 极数本源公交预报令牌。应用对单次查询设置站点预算，匿名最多 5 个，配置后最多 16 个。 |

默认地图使用 OpenFreeMap，加载失败时尝试 Leaflet 街道图和本地地铁图层。请将服务密钥留在本机环境中。[高德配置说明](https://lbs.amap.com/api/javascript-api-v2/guide/abc/jscode)

## 桌面版接口

### 铁路时刻接口

查询当天扬州至南京之间的动车组列车，默认按北京时间取今天。

```sh
curl -G http://127.0.0.1:8765/api/rail/trains \
  --data-urlencode "origin=扬州" --data-urlencode "destination=南京"
```

- 传入 `date=YYYY-MM-DD` 查询指定乘车日。传城市名时汇总已映射的同城车站。传完整站名（如 `扬州东站`、`南京南站`）或电报码（如 `YDU`、`NKH`）时仅返回该站对。
- `trains` 中的 `departure`、`arrival` 为北京时间，含日期。跨午夜按到达日显示。`durationMinutes` 根据区间发到时刻计算。`checkedAt` 为在线查询时刻（UTC），`snapshotDate` 为归档采集日期。
- `source` 区分 `online`（在线或近期缓存）、`archive`（同日同方向归档）、`outside_window`（超出常规预售期）、`unavailable`（服务异常且没有匹配归档）及 `offline`（关闭在线且无匹配归档）。空列表的原因见 `notes`。
- 正常模式根据乘车日按需请求[铁路 12306 公布票价查询](https://kyfw.12306.cn/otn/view/queryPublicIndex.html)中的时刻。查询范围随北京时间滚动，含今天和接下来 14 天，实际开售时间及调图以[铁路公告](https://mobile.12306.cn/otsmobile/h5/otsbussiness/trainPrefix/trainPrefix.html?tab=t2)为准。只传城市对应的电报码、日期和普通旅客查询标识，不传个人信息或地图坐标。
- 该页面的查询服务可能变动。在线有数据时最多复用 5 分钟，空结果或失败后等待 30 秒再试。无有效数据时不跨日复制班表。此接口不提供余票、订票、实际正晚点，也不保证每趟列车均可购票。

### 路线规划接口

桌面版支持可选参数 `arriveBy=2026-12-14T18:15` 和 `maxTransfers=2`。时间使用北京时间，最晚到达包含该时刻，换乘上限为 0 至 20 次。两项都在去重和截取前五条路线之前检查。指定 `rail=only` 时要求行程包含跨市国铁段。

```sh
curl -G http://127.0.0.1:8765/api/routes \
  --data-urlencode "origin=扬州市图书馆" \
  --data-urlencode "destination=总统府" \
  -d "mode=live" -d "rail=auto" -d "preference=fast" -d "maxWalk=5000"
```

上例从当前时刻出发。要复现首页示例，启动演示模式，将 `mode=live` 改为 `mode=forecast` 并加上 `-d "departure=2026-12-14T15:44"`。

| 是否接受乘坐高铁或动车 | `rail` 参数 | 规划范围 |
| --- | --- | --- |
| 是（默认） | `auto` | 跨市时同时比较含铁路和不含铁路的方案 |
| 否 | `off` | 排除国铁，保留公交、地铁、步行和城际客车 |

铁路乘车段的 `mode` 为 `RAIL`，`railConnection` 包含车次、乘车日期、进出站预留时间、富余秒数及在线或归档标记。列车的 `end` 为到站时刻，出站另计。路线中的时间戳为 UTC，前端按北京时间展示。

`maxWalk` 的单位为米。`preference` 接受 `fast`、`walk`、`transfers`。使用 `mode=forecast` 时传入未来的北京时间 `departure`，格式为 `YYYY-MM-DDTHH:mm`。本地选点支持 `wgs:经度,纬度`。结果包含路线分段、地图轨迹、时间来源和数据限制。

`GET /api/status` 查看版本、演示开关、乘车日和班表更新状态。`GET /api/map/names?q=站名` 仍返回字符串数组。带 `details=true` 时返回带有 `label` 和 `id` 的建议。把选中项的 `id` 传给 `origin` 或 `destination`，可以明确指定同名站点，例如宝应、高邮、仪征的「扬州·人民医院」。

### 可选的打车接驳

`GET /api/routes` 接收 `taxi` 参数，行程预览使用相同取值的 `plan.taxi`。省略时使用 `off`。实时、指定时间和清晨模式都能选择。单独的市内路线保持公共交通。

| 取值 | 允许比较的方案 |
| --- | --- |
| `off` | 仅公共交通和步行 |
| `start` | 可以打车到出发站 |
| `end` | 可以在到达站出站后打车 |
| `both` | 两端分别比较，可用零次、一次或两次打车 |

按步行路网判断。若步行到站或出站后步行到目的地，加上其他路段的步行量仍不超过 `maxWalk`，就不推荐该段打车。超限或在上限内找不到可达步行路径时，才比较已允许的打车方案。走到上车点和从下车点步行的距离也计入上限。打车用时影响能否赶上班次与预计到达时间，不设最低车程。

`rail=off` 时仅可接驳城际客车。保留全程步行、换乘和最晚到达限制。打车和公共交通各计一次乘车，连接同一班列车或客车时，票面进出站预留不变。

实际使用打车的路线包含 `mode=TAXI` 的分段和 `taxi` 汇总。汇总列出两端使用情况、乘车次数、总里程、等车秒数、行车秒数及打车预算范围。车费只供比较，车站上下车点和实际车价需另行核实。详见[路网和估算说明](docs/backend.md#车站两端的打车接驳)。

## 更新售票班表

安装 Python 的 `requests` 和 `beautifulsoup4` 后，在项目根目录运行 `python -B tools/refresh_coach_calendar.py --local`。应用默认每 60 秒检查一次 `data/coach-calendar.tsv`，数据通过校验后替换内存快照，无需重启。启动时也可以运行 `.\run.ps1 -RefreshData`。

默认不发起定时采集。需要定时更新时，可在启动前设置 PowerShell 环境变量 `$env:TRANSIT_REFRESH_CRON = '0 0 7 * * *'`，每天北京时间 07:00 执行一次。自定义班表路径时需自行提供更新文件。采集失败或文件无效时保留上一次完整快照。`coachRefreshFailed` 可用于检查刷新状态。

要更新随仓库发布的班表，在项目中运行 `python tools/refresh_coach_calendar.py`，然后重新打包并启动服务。脚本读取公开售票页每条记录的乘车日期，核对上下车站和方向。同一来源、同一日期的数据整批替换，其他日期保留。十个来源全部读取成功后才写入。余票请以购票时页面为准。

## 测试与数据重建

运行 `mvn test` 验证换乘衔接、错过末班、分季班表、路径排序、历史观测和接口行为。启动服务后，可选用 Python 和 `requests` 运行 `python tools/check_region.py`，检查七个代表地点间 42 个方向的连通性、排序、步行上限和车次衔接。使用历史演示模式时执行 `python -B tools/check_region.py 2026-12-14T07:30 --url http://127.0.0.1:8766` 可离线复现。

`src/main/java/cn/njtransit` 包含查询服务和规划器，`src/main/resources/network` 存放预处理路网，`src/main/resources/static` 存放前端和可下载的数据表。

<details>
<summary>离线重建所需资料</summary>

将 CPTOND-2025 的 nanking、yangzhou、zhenjiang、changzhou、ma_on_shan、chuzhou、xuancheng 七市公交与常州地铁 shapefile 及对应 DBF 解压到 .cache/sources。此目录还需包含原有的 Nanjing-L.json、route_frequency_sources.csv、Geofabrik 的 jiangsu.osm.pbf 和 anhui.osm.pbf，以及 DataV.GeoAtlas 的江苏、安徽省市级边界 320000.json、340000.json。

使用 Node.js 运行 tools/build_region.cjs。安装 pyosmium 4 和 Pillow 后依次运行 tools/extract_rail.py、tools/build_network.py、tools/build_foot.py、tools/build_access.py、tools/export_records.py。

运行 `python -B tools/collect_city_times.py` 更新七市目录、区县目录及所选站点快照，随后运行 `python -B tools/build_hub_times.py` 生成常规与条件班表。来源日期为网站资料日期，恢复运行或施工结束仍需核对公告并更新运营变更表。

[打车接驳路网](src/main/resources/network/taxi-roads.bin.gz)随源码分发，正常使用无需重建。若需更新，先准备同一批江苏、安徽 OSM PBF、铁路站点表及客车站点数据，再用 Python 3.10+ 和 pyosmium 4 运行 `python -B tools/build_taxi.py`。更换快照后请复核案例和接驳时间。

城际和枢纽数据分别由 `tools/build_coaches.py` 和 `tools/build_hub_times.py` 编译，还需要对应的售票、机场班表和公交站点快照。原始缓存未随仓库分发。更改站序后应重新生成步行图和出入口索引，再运行测试。

</details>

## 第三方资料与署名

- 公交与轨道资料采用 CC BY 4.0。见 [Wang 等的 CPTOND-2025](https://doi.org/10.6084/m9.figshare.29377427) 和 [Cheng、Verma、Cats 的 East Asian Metro Dataset](https://github.com/hanyuchengatdelft/east-asian-metro-dataset)。
- 铁路时刻来自[铁路 12306 公布票价查询](https://kyfw.12306.cn/otn/view/queryPublicIndex.html)，铁路班次及购票信息请以铁路部门发布为准。
- 地图、铁路走向、驾车和步行路网 © OpenStreetMap contributors，衍生数据库遵循 [ODbL](https://www.openstreetmap.org/copyright)。底图由 [OpenFreeMap](https://openfreemap.org/) 提供，© [OpenMapTiles](https://openmaptiles.org/)。
- [玄武湖全景](https://commons.wikimedia.org/wiki/File:Nanjing_-_Skyline_from_Xuanwu_Lake.jpg) © Ecelan，采用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)。
- [东南大学四牌楼校区梧桐大道](https://commons.wikimedia.org/wiki/File:Nanjing_Dongnan_Daxue_2017.11.12_11-01-07.jpg) © Zhangzhugang，采用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)。两张照片在页面上按窗口裁切并叠加渐变，梧桐大道照片略微提高对比度。改编版本分别沿用原许可。
- 前端依赖的许可文件随 [vendor 目录](src/main/resources/static/vendor) 提供。
