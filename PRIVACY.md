# Privacy

doona has no account, no analytics and no advertising. It sends nothing to its developers.

## What leaves the phone

doona connects to these places:

- **Your subscriptions.** doona downloads the subscription links you add. The initial configuration sets `assets { route: direct }`
  for subscription and GeoIP/GeoSite downloads; you can override each subscription’s download route in its details, choosing routing rules or a group.
  Subscription auto-update is on by default, with a 24-hour interval. Scheduled downloads run only while connected,
  never in Standby. Adding or refreshing a subscription yourself can contact its provider in Standby.
- **Your proxies and DNS.** While connected, your rules send app traffic directly or through a proxy. By default,
  mainland China domains are resolved directly with AliDNS over HTTPS (`223.5.5.5`); other queries go through the
  proxy to Cloudflare over HTTPS (`1.1.1.1`). Change the resolvers in Settings › DNS. Bootstrap lookups for proxy
  hostnames can use the underlying network’s DNS servers directly.
- **Latency tests.** A latency test fetches `https://www.gstatic.com/generate_204` through each node it tests.
- **GeoIP and GeoSite data.** Updates fetch the configured data sources using the asset route. By default these are
  the `release` files of [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat), fetched from
  `raw.githubusercontent.com` with `fastly.jsdelivr.net` as a mirror.
  You can tap Update or schedule checks for 03:00 daily or once a week. Off disables scheduled checks. No automatic
  GeoIP or GeoSite request is made while disconnected.
- **Check for updates.** Only when you tap it, doona asks GitHub's API for this repository's latest release
  (`GET https://api.github.com/repos/Zakkaus/doona-android/releases/latest`). A newer release is shown in Settings;
  tapping it opens the releases page in your browser. doona downloads nothing itself.

Subscription downloads send `honk/<version>` or the User-Agent you configured for that subscription. Check for
updates sends `doona-android`.

## Reports

Report a problem builds a file on the phone. It leaves the phone only if you share it, and only to the app you share
it with. The report always contains doona's version, the Android version, and the phone's maker and model. By default
it also contains app names, and leaves out proxy addresses, the phone's own IP addresses and the domains you visited;
you choose these before you share it. It never contains subscription links or tokens.

Report a problem also offers a GitHub issue. Its page opens in your browser with doona's version, the Android version
and the phone's maker and model filled in; after a failure it also lists recent events, under the same choices as the
report.

## Settings and data on the phone

Subscriptions, settings, diagnostic events and crash reports stay in the app’s private storage. The embedded core does
not write a runtime log file to disk. Uninstalling doona deletes its private data.

---

# 隱私

doona 沒有帳號、沒有分析、沒有廣告，不會傳送任何資料給開發者。

## 會離開手機的資料

doona 會連到下列位置：

- **你的訂閱。** doona 會下載你新增的訂閱。初始設定檔的 `assets { route: direct }` 讓訂閱與 GeoIP、GeoSite 資料預設直連下載；也可在訂閱詳情的「下載路由」改為依路由規則或經由指定群組下載。訂閱自動更新預設開啟，間隔為 24 小時，只在連線期間執行。待命時不會自動連網；手動新增或更新訂閱仍會連到訂閱來源。
- **你的代理與 DNS。** 連線時，App 的流量依規則直連或經由代理。中國大陸網域預設直連 AliDNS（`223.5.5.5`），其他 DNS 查詢預設經由代理送到 Cloudflare（`1.1.1.1`），兩者皆使用 DNS over HTTPS。可在「設定 › DNS」更改。解析代理主機名稱時，也可能直接使用手機網路的 DNS 伺服器。
- **延遲測試。** 延遲測試會經由每個受測節點讀取 `https://www.gstatic.com/generate_204`。
- **GeoIP 與 GeoSite 資料。** 更新時依設定的下載路由取得資料。預設來源是 [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat) 的 `release` 檔案，先從 `raw.githubusercontent.com` 下載，備用來源為 `fastly.jsdelivr.net`。你可以點「更新」，或在「自動更新」選擇關閉、每天 03:00 或每週。排程只在連線期間執行，待命時不會自動連網。
- **檢查更新。** 只有你點「檢查更新」時，doona 才向 GitHub API 查詢本專案的最新版本
  （`GET https://api.github.com/repos/Zakkaus/doona-android/releases/latest`）。有新版時會顯示在設定頁，點擊後才用瀏覽器開啟版本頁。
  doona 本身不下載任何檔案。

下載訂閱時預設使用 `honk/<version>`，或使用你為該訂閱設定的 User-Agent。「檢查更新」送出 `doona-android`。

## 回報問題

「回報問題」只在手機上產生檔案。只有你分享時它才會離開手機，而且只送到你選擇的 App。回報一律包含 doona 版本、Android 版本、手機廠牌與型號。
預設也包含 App 名稱，不包含代理位址、手機本身的 IP 位址與你造訪的網域；分享前可以更改這些選項。回報一律不含訂閱網址與 Token。

「回報問題」也可以建立 GitHub issue。它會用瀏覽器開啟頁面，並預先填入 doona 版本、Android 版本、手機廠牌與型號；發生錯誤後還會列出最近的事件，
遮蔽選項與回報相同。

## 手機上的設定與資料

訂閱、設定、診斷事件與當機報告都存在 App 的私有儲存空間。內嵌核心不會將執行日誌寫入磁碟檔案。解除安裝 doona 就會刪除其私有資料。

---

# 隐私

doona 没有账号、没有分析、没有广告，不会向开发者发送任何数据。

## 会离开手机的数据

doona 会连接下列位置：

- **你的订阅。** doona 会下载你添加的订阅。初始配置文件的 `assets { route: direct }` 让订阅与 GeoIP、GeoSite 数据默认直连下载；也可在订阅详情的「下载路由」改为按路由规则或经由指定组下载。订阅自动更新默认开启，间隔为 24 小时，只在连接期间执行。待机时不会自动联网；手动添加或更新订阅仍会连接订阅来源。
- **你的代理与 DNS。** 连接时，应用的流量按规则直连或经由代理。中国大陆域名默认直连 AliDNS（`223.5.5.5`），其他 DNS 查询默认经由代理发往 Cloudflare（`1.1.1.1`），两者均使用 DNS over HTTPS。可在「设置 › DNS」更改。解析代理主机名时，也可能直接使用手机网络的 DNS 服务器。
- **延迟测试。** 延迟测试会经由每个受测节点读取 `https://www.gstatic.com/generate_204`。
- **GeoIP 与 GeoSite 数据。** 更新时按配置的下载路由获取数据。默认来源是 [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat) 的 `release` 文件，先从 `raw.githubusercontent.com` 下载，备用来源为 `fastly.jsdelivr.net`。你可以点「更新」，或在「自动更新」选择关闭、每天 03:00 或每周。计划更新只在连接期间执行，待机时不会自动联网。
- **检查更新。** 只有你点「检查更新」时，doona 才向 GitHub API 查询本项目的最新版本
  （`GET https://api.github.com/repos/Zakkaus/doona-android/releases/latest`）。有新版时会显示在设置页，点击后才用浏览器打开版本页。
  doona 本身不下载任何文件。

下载订阅时默认使用 `honk/<version>`，或使用你为该订阅设置的 User-Agent。「检查更新」发送 `doona-android`。

## 报告问题

「报告问题」只在手机上生成文件。只有你分享时它才会离开手机，而且只发送到你选择的 App。报告始终包含 doona 版本、Android 版本、手机厂商与型号。
默认也包含 App 名称，不包含代理地址、手机本身的 IP 地址和你访问的域名；分享前可以更改这些选项。报告始终不含订阅地址和 Token。

「报告问题」也可以创建 GitHub issue。它会用浏览器打开页面，并预先填入 doona 版本、Android 版本、手机厂商与型号；发生错误后还会列出最近的事件，
遮蔽选项与报告相同。

## 手机上的设置与数据

订阅、设置、诊断事件和崩溃报告都保存在应用的私有存储空间。嵌入式内核不会将运行日志写入磁盘文件。卸载 doona 即会删除其私有数据。
