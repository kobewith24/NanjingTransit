# 南京通勤 · NanjingTransit

**当前版本 v1.2.1** · [升级前的 v1.0 备份](https://github.com/kobewith24/NanjingTransit/tree/v1.0)

给定起点、终点和出发时间，比较南京及周边六市的公共交通路线。规划器把步行、公交、地铁和需单独购票的城际班车连起来，逐段计算到站时间，检查能否赶上下一班车。

**覆盖城市**　南京、扬州、镇江、常州、滁州、马鞍山、宣城  
**技术栈**　Java 21 · Spring Boot 3.5 · Caffeine · Micrometer · MyBatis / MySQL（可选） · Maven · JavaScript · MapLibre GL JS · Leaflet

![南京通勤 v1.2.1 指定时间预测，2026 年 12 月 14 日 15:44 从扬州市图书馆出发前往南京总统府](docs/route-query-v1.2.1.jpg)

从扬州市图书馆到南京总统府，出发时间只差 10 分钟，预计到达时间相差 50 分钟。按 2026 年 12 月 14 日的班表，**15:44** 出发可赶上 **16:20** 的客车，预计 **18:35** 到达。若 **15:54** 出发，首选方案改乘 **17:10** 的客车，预计 **19:25** 到达。

<details>
<summary>查看方案 1 的路线详情（扬州 1 路 → 扬州西至南京南客车 → 南京地铁 3 号线）</summary>

![南京通勤 v1.2.1 路线详情，预计全程 171 分钟，换乘 2 次，步行约 1.1 公里](docs/route-preview.jpg)

</details>

## 快速启动

安装 JDK 21 和 Maven 3.9。仓库使用 SHA-256，克隆需要支持该格式的 Git 客户端。公交线网、步行路网和班次资料随仓库提供。首次构建需联网下载 Maven 依赖，运行本地规划无需数据库、Python 或地图密钥。

```sh
git clone https://github.com/kobewith24/NanjingTransit.git
cd NanjingTransit
mvn package
java -Xmx1536m -jar target/nanjing-transit-1.2.1.jar
```

Windows 用户也可以在项目目录运行 `.\run.ps1`。脚本在缺少 JAR 时自动构建。修改源码后先停止旧进程，再运行 `mvn package`。

浏览器打开 [南京通勤](http://127.0.0.1:8765/)。默认监听本机，在线底图与公交到站预报需要网络连接。

## 试一条路线

**历史演示**　在项目根目录运行 `.\run.ps1 -Demo`，或者执行下面的命令。打开页面后会自动计算 2026-12-08 15:44 的「扬州市图书馆 → 总统府」。要复现上图，将出发日期改为 `2026-12-14`，保留 `15:44`、最早到达和 5 公里步行上限，点击地图下方的「方案 1 详情」。

演示模式固定时钟，使用内置班表，禁用实时查询、观测读写和外部售票采集。地图底图仍需网络。演示数据不能用来安排当日出行。

```sh
java -Xmx1536m -jar target/nanjing-transit-1.2.1.jar --spring.profiles.active=demo
```

**普通查询**　正常启动后，按以下步骤操作。

1. 选择「指定时间预测」，选一个未来日期的 15:44。可以通过 [服务状态](http://127.0.0.1:8765/api/status) 中的 `coachDates` 查看已收录的乘车日。缺少售票记录时，仍会搜索公交、轨道及常规机场班车。
2. 输入「扬州市图书馆」和「总统府」，也可以在地图选点并拖动图钉。
3. 选择「最早到达」，步行上限设为 5 公里，点击「查询路线」。
4. 悬停方案或地图线路查看详情，点击方案固定侧栏，按 `Esc` 返回。标有「票」的方案需要另购车票。

方案标签显示预计到达时刻和换乘次数。购票段显示预留 10 分钟进站后的余量、同方向下一班或末班提示，以及售票来源。地图按线路区分地铁颜色，公交用双线，步行用虚线，并标出乘降、换乘站和已知出入口。

## Java 后端实现

- **本地算路**　多源 A* 计算步行接驳。线路倒排索引和 BitSet 限制每轮扫描范围，末段接驳同时保留到达时间和累计步行量互有优势的候选。
- **实时数据**　虚拟线程并发查询，按供应商独立限流。Caffeine 按接口时效淘汰缓存，同一请求共享一次未完成的加载。单个调用方超时不会取消其他用户等待的同一份数据。
- **历史预测**　默认使用 JSONL。可切换 MyBatis、HikariCP 和 MySQL 8 的事务批量写入。按线路、方向、站点、小时与日期类型建立日级索引，查询时只遍历匹配区间。
- **验证与运行**　详见 [后端设计、数据库配置、指标及实测](docs/backend.md)。正常启动保持单进程，无需数据库或地图密钥。

## 路线如何计算

| 查询方式 | 采用的数据 |
| --- | --- |
| 实时查询 | 以当前时间出发，匹配公交站点、方向和到站预报。有授权时可使用高德路线与路速。缺少预报时显示估算依据，可选每分钟刷新。 |
| 指定时间预测 | 使用本地线网、分时道路指数、班表及已积累的历史观测。区分工作日、周末、节假日和调休补班，逐段更新预计上车时间。 |

- **步行接驳** 使用 OpenStreetMap 有向路网和多源 A* 搜索，结合地铁出入口计算绕行距离。首尾短于 50 米的接驳略去，中途换乘保留。缺少内部道路或通道资料时标注估算。
- **换乘搜索** 按乘车段数逐轮扩展。同城通常最多 4 段，直线距离超过 20 公里时最多 6 段，跨市最多 9 段。城际班车至少预留 10 分钟进站，错过末班不跨夜续乘。
- **排序** 可选最早到达、步行最少或换乘最少。同一班公交的各站共用始发时刻，剔除返回已经到过的换乘点或终点的绕行后，按所选条件取前 5 条。优先步行最少时，能节省步行的绕行方案也参与比较。
- **夜间查询** 北京时间 21:00 至次日 06:00，首末班不完整的线路需要本站同方向的实时到站依据，默认班距不能证明仍在运营。跨午夜班次按运营日判断。夜间可在当前行程与清晨出发方案之间切换，清晨行程按实际离开起点计时。
- **历史估算** 实时查询产生的可用预报和路况快照默认异步写入本地 `data/observations.jsonl`。按线路、方向、站点、小时和日期类型匹配，至少覆盖 3 天后，先取每日中位数，再跨日期取中位数。观测文件不随仓库分发。

## 数据覆盖与误差

| 资料 | 当前版本 |
| --- | --- |
| [七市公交站序](src/main/resources/static/region-bus.tsv) | 5,263 条定向站序，含往返与区间车，主要来自 2025 年线网 |
| [枢纽班次](src/main/resources/static/hub-times.tsv) | 1,701 个方向有常规参考，其中 535 个有逐班表。另有 215 个方向可按[季节或运营日](src/main/resources/static/service-calendar.tsv)匹配，18 个方向因适用条件待核实暂缓推荐 |
| [城际发车记录](src/main/resources/static/coaches.tsv) | 基础档案含 26 组上下车点、149 条记录。新增[按乘车日的售票班表](src/main/resources/static/coach-calendar.tsv)，2026-12-08 有 107 条记录，2026-12-14 有 102 条记录，各覆盖 21 个方向 |
| [分时路况](src/main/resources/static/region-roads.tsv) | 南京、扬州、镇江、常州的主城区道路指数，取 2026 年 11 月 26 日至 12 月 6 日与 2025 年同期参考值 |
| [运营变更](src/main/resources/static/service-notices.tsv) | 16 条规则，含撤号、施工停运、改约车和撤站。已知失效的旧站序先剔除，再比较路线 |
| [客运量和进站量](src/main/resources/static/passenger-volumes.tsv) | 28 条汇总记录，含南京、常州、句容 2026 年 8–10 月的轨道客运量与进站量，注明范围、期间与单位 |
| [跨市车流](src/main/resources/static/corridor-flow.tsv) | 统计口径各异，仅供查阅，不直接换算成公交车速 |

按线路归属统计，有公开班表、首末班或班距参考的 1,916 个方向分布在南京（606）、扬州（259）、镇江（285）、常州（383）、滁州（163）、马鞍山（98）和宣城（122）。同一方向只计一次。实际出行还要检查运营日与变更公告。

**两种模式按北京时间的实际上车日期匹配城际售票记录。** 销售页覆盖其他日期时不会沿用其发车时间。机场常规班表单独显示来源日期与乘车条件。宁马 S2 在普通车之外加入五站快车，双向 09:00–16:00 整点发车，工作日另含太白往西善桥的 07:09。两端发车采用[南京市政府公布的运营安排](https://www.nanjing.gov.cn/hdjl/hygq/202604/t20260422_5828019.html)，中途时刻与车程按站距估算。 票价、余票、临时停运及机场班车乘车资格需要向运营方确认。滁州、马鞍山、宣城缺少同口径分时路速。预测精度尚未经独立乘车记录验证。线网缺口、步行上限及搜索范围都会影响结果，暂不含国铁。

润扬城际旅游专线采用 2026 年 9 月调整后的双向 21 站，途经镇江和平路。两端发车时刻采用公开班表参考。新北门桥始发方向的逐班表仅列周一至周四及周六、周日，周五的该方向暂缓推荐。站间车程与中途到站时间为估算。[站序调整](https://www.sina.cn/news/detail/5347686350849792.html) · [扬州端时刻来源](https://www.modiauto.com.cn/cx/bus_67348.html)

[数据来源、计算口径和许可](src/main/resources/static/data-sources.html) · [未参与规划的待核实记录](src/main/resources/static/pending.tsv)

## 可选配置

在启动前设置环境变量。高德地图和高德路线服务可独立配置。

| 环境变量 | 用途 |
| --- | --- |
| `PORT` | 本机端口，默认 `8765` |
| `AMAP_JS_KEY`、`AMAP_JS_CODE` | 高德 JS API 地图与逆地理编码，需配置域名白名单。安全码由服务端代理附加。 |
| `AMAP_WEB_KEY` | 实时模式使用高德 Web 服务生成候选路线 |
| `AMAP_TRAFFIC_ENABLED` | 设为 `true` 以查询路速，需要对应的高德交通态势权限 |
| `APIZERO_KEY` | 极数本源公交预报令牌。应用对单次查询设置站点预算，匿名最多 5 个，配置后最多 16 个。 |

默认地图使用 OpenFreeMap，加载失败时尝试 Leaflet 街道图和本地地铁图层。请将服务密钥留在本机环境中。[高德配置说明](https://lbs.amap.com/api/javascript-api-v2/guide/abc/jscode)

## 接口

```sh
curl -G http://127.0.0.1:8765/api/routes \
  --data-urlencode "origin=明故宫" \
  --data-urlencode "destination=总统府" \
  -d "mode=live" -d "preference=fast" -d "maxWalk=3000"
```

`maxWalk` 的单位为米。`preference` 接受 `fast`、`walk`、`transfers`。使用 `mode=forecast` 时传入未来的北京时间 `departure`，格式为 `YYYY-MM-DDTHH:mm`。本地选点支持 `wgs:经度,纬度`。结果包含路线分段、地图轨迹、时间来源和数据限制。

`GET /api/status` 查看版本、演示开关、乘车日和班表更新状态。`GET /api/map/names?q=站名` 仍返回字符串数组。带 `details=true` 时返回带有 `label` 和 `id` 的建议。把选中项的 `id` 传给 `origin` 或 `destination`，可以明确指定同名站点，例如宝应、高邮、仪征的「扬州·人民医院」。

## 更新售票班表

安装 Python 的 `requests` 和 `beautifulsoup4` 后，在项目根目录运行 `python -B tools/refresh_coach_calendar.py --local`。应用默认每 60 秒检查一次 `data/coach-calendar.tsv`，数据通过校验后替换内存快照，无需重启。启动时也可以运行 `.\run.ps1 -RefreshData`。

默认不发起定时采集。需要定时更新时，可在启动前设置 PowerShell 环境变量 `$env:TRANSIT_REFRESH_CRON = '0 0 7 * * *'`，每天北京时间 07:00 执行一次。自定义班表路径时需自行提供更新文件。采集失败或文件无效时保留上一次完整快照。`coachRefreshFailed` 可用于检查刷新状态。

要更新随仓库发布的班表，在项目中运行 `python tools/refresh_coach_calendar.py`，然后重新打包并启动服务。脚本读取公开售票页每条记录的乘车日期，核对上下车站和方向。同一来源、同一日期的数据整批替换，其他日期保留。十个来源全部读取成功后才写入。余票请以购票时页面为准。

## 测试与数据重建

运行 `mvn test` 验证换乘衔接、错过末班、分季班表、路径排序、历史观测和接口行为。启动服务后，可选用 Python 和 `requests` 运行 `python tools/check_region.py`，检查七个代表地点间 42 个方向的连通性、排序和步行上限。

`src/main/java/cn/njtransit` 包含查询服务和规划器，`src/main/resources/network` 存放预处理路网，`src/main/resources/static` 存放前端和可下载的数据表。

<details>
<summary>离线重建所需资料</summary>

将 CPTOND-2025 的 nanking、yangzhou、zhenjiang、changzhou、ma_on_shan、chuzhou、xuancheng 七市公交与常州地铁 shapefile 及对应 DBF 解压到 .cache/sources。此目录还需包含原有的 Nanjing-L.json、route_frequency_sources.csv、Geofabrik 的 jiangsu.osm.pbf 和 anhui.osm.pbf，以及 DataV.GeoAtlas 的江苏、安徽省市级边界 320000.json、340000.json。

使用 Node.js 运行 tools/build_region.cjs。安装 pyosmium 4 和 Pillow 后依次运行 tools/extract_rail.py、tools/build_network.py、tools/build_foot.py、tools/build_access.py、tools/export_records.py。

运行 `python -B tools/collect_city_times.py` 更新七市目录、区县目录及所选站点快照，随后运行 `python -B tools/build_hub_times.py` 生成常规与条件班表。来源日期为网站资料日期，恢复运行或施工结束仍需核对公告并更新运营变更表。

城际和枢纽数据分别由 `tools/build_coaches.py` 和 `tools/build_hub_times.py` 编译，还需要对应的售票、机场班表和公交站点快照。原始缓存未随仓库分发。更改站序后应重新生成步行图和出入口索引，再运行测试。

</details>

## 第三方资料与署名

- 公交与轨道资料采用 CC BY 4.0。见 [Wang 等的 CPTOND-2025](https://doi.org/10.6084/m9.figshare.29377427) 和 [Cheng、Verma、Cats 的 East Asian Metro Dataset](https://github.com/hanyuchengatdelft/east-asian-metro-dataset)。
- 地图与步行路网 © OpenStreetMap contributors，衍生数据库遵循 [ODbL](https://www.openstreetmap.org/copyright)。底图由 [OpenFreeMap](https://openfreemap.org/) 提供，© [OpenMapTiles](https://openmaptiles.org/)。
- [玄武湖全景](https://commons.wikimedia.org/wiki/File:Nanjing_-_Skyline_from_Xuanwu_Lake.jpg) © Ecelan，采用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)。
- [东南大学四牌楼校区梧桐大道](https://commons.wikimedia.org/wiki/File:Nanjing_Dongnan_Daxue_2017.11.12_11-01-07.jpg) © Zhangzhugang，采用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)。两张照片在页面上按窗口裁切并叠加渐变，梧桐大道照片略微提高对比度。改编版本分别沿用原许可。
- 前端依赖的许可文件随 [vendor 目录](src/main/resources/static/vendor) 提供。
