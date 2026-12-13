# AGENTS.md — 给未来的开发者 / AI 会话

> 本文件是这个项目的**交接说明书**。如果你（人或 AI）拿到这个仓库要继续改，
> **先读完这一页**，再动手。里面每一条"硬约束"都是实测踩出来的，不是猜测。

## 项目是什么

Spotube 6 的 **音源插件**（纯 `AUDIO` 能力）：歌单/搜索/曲库仍由 Spotify 等元数据插件提供，
播放时把曲目匹配到 B 站视频并解析成音频流。

- 技术栈：Kotlin Multiplatform → Kotlin/JS → 打包成 `.smplug`（Zipline 沙箱）
- 官方模板：`team-spotube/spotube-plugin-template`
- 插件接口版本：`plugin_interfaces:0.2.1`，manifest `apiVersion = "0.2.0"`（**不要随意改**）
- 当前版本：见 `spotube_plugin_bilibili/build.gradle.kts` 的 `version`

## 构建

```bash
chmod +x gradlew           # 仓库里 gradlew 的 mode 是 644，Linux/macOS 必做
./gradlew packageProductionPlugin
# 产物：spotube_plugin_bilibili/build/distributions/plugin-production.smplug
```

需要 **JDK 21**。依赖走 Maven Central / Google / Gradle 官方；`settings.gradle.kts` 里已配阿里云镜像，
`.npmrc` 已指向 npmmirror（Kotlin/JS 会下载 Node 与 npm 依赖）。

Windows 上没有工具链时，可直接跑 `scripts/setup-build.ps1`（从清华/Tencent 镜像拉 JDK 与 Gradle）。

## 发布

推送 `v*` 标签 → `.github/workflows/release.yml` 自动编译并把 `.smplug` 挂到 Release。
**版本号（build.gradle.kts）与 tag 要一致**，否则会出现 tag 与资产版本不匹配。

上架机制：仓库公开 + topic `spotube-zipline-plugin`（Spotube 的"可用插件"列表就是查这个 topic）。
没有审核流程，也没有提交入口。

## 硬约束（实测结论，改动前务必看）

1. **`AudioStream` 没有 headers 字段**（见 `plugin_interfaces` 源码）。插件**无法**给播放器设
   `Referer`/`User-Agent`，只能用播放器自己的 UA。这是本项目一切折衷的根源。

2. **B 站 CDN 的 UA/Referer 规则**（实测矩阵）：
   | 请求方 | html5 `durl` | DASH 192k |
   |---|---|---|
   | VLC（桌面 Spotube 的播放器） | ❌ 403 | ❌ 403 |
   | ExoPlayer / mpv / Safari / Chrome | ✅ | ❌（需 Referer） |
   | PCDN 节点（host 不是 `*.bilivideo.com`） | ✅ 任意 UA | ✅ 任意 UA |

   **PCDN 是按视频固定的，不是随机**（2026-12 实测）：同一视频连打 20 次 `playurl`，
   仅 5 次返回 PCDN 节点；跨视频测试时《稻香》几乎次次有，另外 4 个视频 **0/6 一次都没有**。
   因此**重试对多数视频无效**——桌面端直连的期望成功率约 25%，必须靠中转。
   v0.10.3 的 `DIRECT_ATTEMPTS = 3` 只对"有 PCDN 但偶发不给"的视频有意义。


3. **Spotube 有自带的本地 StreamProxy**，VLC 连的是 `127.0.0.1` 上的它，它再去拉上游 URL。
   所以"给 URL 加 header"必须发生在**中转**那一层，插件里做不到。

4. **搜索接口要 WBI 签名**。MD5 是插件自己实现的（`Md5.kt`，RFC 1321），
   **不要改成取宿主 `CryptoAPI`**——早期版本就是因为 `zipline.take<CryptoAPI>` 导致初始化异常/不生效。

5. **登录只能用事件驱动**：`navigateTo(passport)` + `urlChangeFlow`，**只在 URL 属于 bilibili.com 时**
   才 `getCookies`。在自己的 `navigateToHTML` 页面上读 cookie 会抛
   `InsufficientPermissionException`，跨 Zipline 边界直接崩 App（踩过）。

6. **中转方案现状**：
   - ✅ **阿里云函数计算 FC（事件函数）**：可用。响应必须是 `isBase64Encoded: true`（布尔），
     `"true"` 字符串与裸 Buffer 都不行；FC 可能把 event 序列化成**字符串**传入，需先 JSON.parse；
     代码目录里**只能有 `index.js`**，多一个 `index.mjs` 会 `HandlerNotFound`。
   - ❌ **腾讯云 SCF**：函数 URL 忽略 `isBase64Encoded`，API 网关已停售。**不要再试**。
   - ⚠️ **Cloudflare Workers**：代码可用，但 `*.workers.dev` 在中国大陆被阻断（实测 TCP 超时）。
   - ✅ **本机中转**：`relay/bili-relay.ps1`（PowerShell HttpListener），仅本机/同 Wi-Fi。
   - ✅ **NAS 常驻中转**：`relay/bili-relay-nas.mjs`（Node，原生流式，无 base64/无 6MB 上限/无冷启动），
     全屋设备共用，永久免费。桌面端最稳的方案。

7. **成本**：阿里云 FC 按量计费，实测 373 次调用 / 355 MB 出流量 / 0.10 元一晚。
   **不要开「弹性配置」**（强制最小实例数 ≥1，待机按秒计费，实测占 98% 计算量）。
   内存规格 128 MB 足够（实测峰值 60 MB）。

## 目录导航

```
spotube_plugin_bilibili/src/jsMain/…
  bili/BiliClient.kt     B 站 API（search/view/playurl/durlUrl/probe），带 Cookie 与 fnval=4048
  bili/Wbi.kt            WBI 签名（mixin key + md5）
  bili/Md5.kt            纯 Kotlin MD5
  bili/BiliSession.kt    SESSDATA 会话
  bili/BiliConfig.kt     用户自填的中转 origin
  audio/Matching.kt      时长/标题/UP 主/关键词打分
  audio/RealAudioAPI.kt  取流阶梯：中转 → PCDN → durl → 兜底
  core/RealCoreAPI.kt    设置面板（WebView HTML 表单）+ 登录 + 更新检查
relay/                   中转实现：CF / 阿里云事件函数 / 阿里云 Web 函数 / 本机 PS1 / NAS 常驻(mjs)
docs/                    用户文档（阿里云、Cloudflare、NAS、腾讯云留档）
```

## 验证方法（改完必测）

1. `https://<中转域名>/health` → `{"status":"ok", ...}`
2. `https://<中转域名>/?probe=1` → 下载 **960 字节**、开头 `RIFFPROBE`（验证二进制通路）
3. `https://<中转域名>/p?u=<音频直链>` → 206 + `ftyp` 开头
4. 桌面端可用 `D:\...\.logs\spotube.out.txt`（用 `Start-Process -RedirectStandardOutput` 启动 Spotube 捕获），
   搜 `StreamProxy` 看上游状态码。

## 已知待办 / 可改进

- 手机端无中转时仅 ~64k（html5 混流，且要解码一路视频 → 更耗电）；
- 想彻底解决需要 **Spotube 上游给 `AudioStream` 加 headers 字段**（PR 思路已记在 `docs/handoff.zh-CN.md`）；
- 匹配准确率：冷门曲目易匹配到翻唱，可继续调 `Matching.kt` 权重；
- 标题里的 **Hi-Res** 现为最高档质量信号（+25，且不与 killer 叠加：`Hi-Res 翻唱` 不加分），
  实测能让原先排第 9 位的 Hi-Res 版本升到第 1；其他质量词（无损/flac/官方…）仍是 +6；
- 中转的分片上限 2 MB 可按需调大（FC 同步响应上限 6 MB）。
