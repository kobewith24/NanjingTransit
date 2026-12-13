# 南京通勤 · Android

[**下载 Android 安装包 v1.3.1**](https://github.com/kobewith24/NanjingTransit/raw/main/downloads/NanjingTransit-1.3.1.apk)　[文件校验值](../downloads/NanjingTransit-1.3.1.apk.sha256)　[返回项目首页](../README.md)

<img src="../docs/android-download.png" width="178" alt="扫描二维码，下载南京通勤 Android v1.3.1 APK">

## 安装和使用

1. 用安卓手机打开下载链接，或扫描上面的二维码。在文件管理器中打开 `NanjingTransit-1.3.1.apk`，检查应用名为「南京通勤」后按系统提示安装。也可以在电脑上下载，再通过 USB 把 APK 复制到手机。
2. 首次启动会在应用私有目录准备步行图和路线轨迹。安装包约 48.4 MiB，解压这两份数据约需 80 MiB，建议预留至少 250 MB 可用空间。
3. 输入站名、从输入建议中选择地点，或在地图上选点。可切换实时查询和指定时间预测。「是否接受乘坐高铁或动车」选「否」时，路线规划不会查询铁路时刻。
4. 想直接看跨城示例，点击首页右上角「体验示例」。应用会按 2026 年 12 月 14 日 15:44 的归档数据查询扬州市图书馆到总统府，点预计到达时间可展开换乘明细。点「退出示例」回到正常查询。

最低系统版本为 Android 8.0（API 26），需要支持现代 JavaScript 的 Android System WebView，建议更新至系统可提供的最新版本。安装包包含通用 DEX 字节码，没有绑定特定 CPU 的本地动态库。实际安装和交互测试使用 Android 14 x86_64 模拟器，尚未在各品牌实体手机上逐一验证。

## 手机上的实际界面

<p>
  <img src="../docs/android-home.png" width="31%" alt="南京通勤手机端首页和高铁动车偏好">
  <img src="../docs/android-route.png" width="31%" alt="扬州至南京的离线地图和到达时间">
  <img src="../docs/android-detail.png" width="31%" alt="城际列车的换乘和进站时间">
</p>

## 联网与隐私

| 条件 | 手机可用的功能 |
| --- | --- |
| 无网络 | 七市本地站点和步行网络、公交地铁规划、主要道路与水系简图、指定时间预测。列车与客车仅匹配已收录的乘车日 |
| 有网络 | 在本地计算的基础上，按需查询 12306 公开时刻、公交到站预报和街区级地图。无余票、购票和实际列车正晚点功能 |
| 历史演示 | 固定的本地数据与时间，供复现示例。请勿据此安排实际出行 |

清单只请求联网权限。地图由用户手动选点，应用不读取手机定位。铁路请求发送日期、城市对应的车站电报码和普通旅客查询标识，公交请求发送站点、城市和站台方向。街区地图会向 OpenStreetMap 请求当前可见区域的瓦片。交通观测保存在应用私有目录，卸载应用会删除这些本地数据。

端侧规划无需服务器、账号或密钥。手机包不含桌面服务的高德密钥、数据库配置、售票页采集脚本或桌面历史观测。在线来源可能变更或暂时不可用，出发前请在[铁路 12306](https://www.12306.cn/index/)核对开行和余票。

## 构建与签名

在仓库根目录准备 JDK 21、Maven 3.9、Python 3.10 或更高版本，以及 Android SDK Platform 36 和 Build Tools 36.0.0。设置 `JAVA_HOME` 和 `ANDROID_SDK_ROOT`。脚本也支持项目内的 `.cache/android-sdk`。首次构建需要 Maven 下载依赖。

```sh
python -B android/build.py --test
```

构建输出在 `android/build/`。脚本先在电脑端运行现有 Java 线网加载器和多源 A*，预计算 65,313 条站间步行换乘，再生成按需映射的只读图和轨迹。手机仍对用户选点进行步行寻路，按乘车轮次和时刻选择可行班次。JVM 一致性测试使用 160 MiB 堆，覆盖同城、跨城、跨午夜和高铁开关。

- [pack_data.py](pack_data.py) 和 [Pack.java](pack/Pack.java) 编译线网。来源改变时按内容摘要重建。
- [prepare.py](prepare.py) 从 [Java 主项目](../src/main/java/cn/njtransit) 生成适合安卓的共享代码。替换桌面专用组件、图加载和部分较新 JDK 方法，保留时刻、预测、搜索与排序规则。主项目结构调整后应同时复测。
- [MainActivity.java](java/cn/njtransit/MainActivity.java) 在应用自有的 HTTPS 来源加载内置页面，拦截本地查询并交给 [PhoneEngine](java/cn/njtransit/PhoneEngine.java)。不开放本机端口，不使用 JavaScript 原生对象桥。通过系统 WebView 显示和操作地图。
- 使用 [D8](https://developer.android.com/tools/d8)、AAPT2、zipalign 和 [apksigner](https://developer.android.com/tools/apksigner) 构建、对齐与签名。需要自行签名时可加 `--unsigned`，用 `aligned.apk` 作为签名输入。

第一次构建会生成一套本地签名材料，位于已忽略的 `android/.signing/`。请将该目录作为私密文件独立备份，不要上传或分享。后续版本要使用原签名才能覆盖安装。换用自己的签名时请设置 `TRANSIT_KEYSTORE`、`TRANSIT_KEY_ALIAS` 和 `TRANSIT_SIGNING_PASS`。自行生成的新密钥不能覆盖本仓库发布的版本。

本版签名证书 SHA-256 为 `75dfadf97b91e6a3df508a464d45d730339d70c414ec98f3f302d3989db68d8b`。安装包文件的 SHA-256 另见下载链接旁的校验文件。

### 设备测试

以下命令用于开发测试机，正常安装仅需上方的正式 APK。测试 APK 独立构建，用与本地正式包相同的密钥签名。ADB 命令中的 `SERIAL` 应替换为专用模拟器的设备 ID。

```sh
python -B android/device_check.py
adb -s SERIAL install -r android/build/NanjingTransit-1.3.1.apk
adb -s SERIAL install -r -t android/build/DeviceChecks.apk
adb -s SERIAL shell am instrument -w -e online yes cn.njtransit.check/cn.njtransit.check.DeviceChecks
```

关闭测试机网络后，将最后一条命令中的 `yes` 改为 `no` 可验证离线流程。测试会检查冷启动、本地简图、站名消歧、铁路归档、清晨方案、地铁与公交、地图点选和铁路偏好。联网测试还报告查询来源与实际返回数量。

### 地图和许可

[roads.bin.gz](roads.bin.gz) 是由江苏、安徽的 OpenStreetMap 路网提取的道路、水系与地名简图，© OpenStreetMap contributors，按 [ODbL](https://www.openstreetmap.org/copyright) 提供。如需重建，准备项目原有的两份 Geofabrik PBF 文件和 pyosmium 后执行 `python -B android/make_map.py`。普通打包无需重新采集地图。其他数据与图片的来源见[项目署名](../README.md#第三方资料与署名)，Jackson、Leaflet 和 coordtransform 许可可在应用的「数据来源 / 署名」里查看。
