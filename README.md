# Bilibili Audio · Spotube 音源插件

把 **Spotube 的播放环节换成 B 站音源**：歌单、搜索、曲库仍然来自 Spotify（或任何元数据插件），
点播放时由本插件把曲目匹配到 B 站视频并解析出音频流。

纯 `AUDIO` 能力插件，不含元数据逻辑，因此可以和任意 metadata provider 搭配。

---

## 安装（3 步）

1. 从 [Releases](../../releases) 下载最新的 `bilibili-audio-*.smplug`；
2. Spotube → **设置 → 插件 → 右上角上传** → 选择该文件；
3. 在 **音频源 / Audio source** 里选中 **Bilibili Audio**。

也可以在应用内的 **可用插件** 列表里直接找到（本仓库带 `spotube-zipline-plugin` 标签）。

---

## 想要 192k 高音质？部署一个属于你自己的中转

B 站的 CDN 只接受浏览器 `User-Agent`，播放 DASH 高音质轨时还要 `Referer`——播放器给不了，
所以要一个小中转补上这两个头。**手机直连也能播，但只有约 64k 混流音轨。**

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/zgy342/spotube-plugin-bilibili)

一键部署后会得到一个 `https://xxx.workers.dev` 地址，把它填进插件设置即可。

- Cloudflare 免费额度 **10 万请求/天**，无需信用卡，部署完不用维护；
- **每个用户填自己的地址**，插件不内置任何公共中转（避免所有人共用一份额度）。

### 选哪条路

| 你的情况 | 用哪个 | 教程 |
| --- | --- | --- |
| 海外，或能给 Worker 绑定自己的域名 | **Cloudflare Worker**（上面那个按钮） | [docs/relay-setup.zh-CN.md](docs/relay-setup.zh-CN.md) |
| **在中国大陆**（`*.workers.dev` 被阻断） | **阿里云函数计算 FC**：按量计费，实测约 **0.1 元/晚**，**无长期免费额度** | [docs/relay-aliyun-fc.zh-CN.md](docs/relay-aliyun-fc.zh-CN.md) |
| 腾讯云用户 | ⚠️ 暂不可行：函数 URL 不支持二进制响应，API 网关已停售 | [docs/relay-cloudbase.zh-CN.md](docs/relay-cloudbase.zh-CN.md) |
| 只在电脑上听 / 手机与电脑同 Wi-Fi | 本机中转脚本 | `relay/bili-relay.ps1` |

### 插件设置在哪

点插件卡片上的 **登录 / Sign in** 按钮，会打开一个设置面板：

| 项 | 作用 |
| --- | --- |
| 中转地址 | 你自己的 Worker 地址；留空 = 直连 |
| 登录 B 站 | 打开官方登录页，插件随后只读取该站点 cookie（不接触密码），用于解锁 Dolby / Hi-Res 档位 |

---

## 各平台行为

| 平台 | 播放器 UA | 直连 | 有中转 |
| --- | --- | --- | --- |
| 安卓 / iOS | ExoPlayer、Safari | ✅ 可播（混流，约 64k） | ✅ 192k 纯音频，更省电 |
| 桌面（Windows/macOS/Linux） | **VLC（被 B 站封）** | 仅 PCDN 承载的视频可播 | ✅ 192k 纯音频 |

B 站 CDN 的实测规则：

| 请求方 | html5 `durl` | DASH 192k |
| --- | --- | --- |
| VLC | ❌ 403 | ❌ 403 |
| ExoPlayer / mpv / Safari / Chrome | ✅ | ❌（需 Referer） |
| PCDN 节点（`*.mcdn.*`、`*.edge.*`） | ✅ 任意 UA | ✅ 任意 UA |

---

## 工作原理

```
Spotify 曲目（标题 / 艺人 / 时长）
        │
        ▼
① 搜索 + 打分      时长 ±2s 满分；标题命中、UP 主、播放量加权；
        │          翻唱 / 直播 / 鬼畜 / 合集 / 伴奏 一律降权
        ▼
② 取流              playurl(fnval=4048) → DASH 音轨（64k / 132k / 192k，登录后含 Dolby/Hi-Res）
        │           无中转：优先 PCDN 节点，否则退 html5 混流 mp4
        │           有中转：整条 URL 交给中转，补 Referer + 浏览器 UA
        ▼
③ 交给 Spotube 播放
```

每首歌最多 3–4 次 HTTP 请求，不做任何 CDN 探测（早期版本会逐条 URL 试探，手机上 CPU 尖峰明显，已移除）。

---

## 从源码构建

需要 JDK 21。

```bash
chmod +x gradlew          # Windows 用 .\gradlew.bat，可跳过
./gradlew packageProductionPlugin
# 产物：spotube_plugin_bilibili/build/distributions/plugin-production.smplug
```

推送 `v*` 标签会触发 GitHub Actions 自动构建并把 `.smplug` 挂到 Release 上。

目录结构：

```
spotube_plugin_bilibili/src/
  commonMain/…/bili/      WBI 签名、JSON 模型
  jsMain/…/bili/          B 站 API 客户端、MD5、会话与配置
  jsMain/…/audio/         匹配打分、取流阶梯
  jsMain/…/core/          设置面板 / 登录 / 更新检查
relay/                    Cloudflare Worker（一键部署）与本机中转脚本
docs/                     用户文档
```

---

## 已知限制

- 匹配是启发式的：热门歌命中率高，冷门曲目可能匹配到翻唱或搬运；
- 未登录音质上限 192k；Dolby / Hi-Res 需要大会员，且需经中转才能播；
- 桌面端不开中转时，只有 PCDN 承载的视频能直接播；
- 安装时请求 `webview` + `persistent_storage` 权限，仅用于登录与保存中转地址。

---

## 许可

[AGPL-3.0-or-later](LICENSE)。本项目基于 Spotube 官方插件模板（AGPL-3.0）构建，衍生作品必须同样开源。

图标与实现：蓝色大肥鱼。
