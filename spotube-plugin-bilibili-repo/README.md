# Bilibili Audio — Spotube 音源插件

把 **Spotube 的播放环节换成 B 站音源**：歌单、搜索、曲库仍然来自 Spotify（或任何元数据插件），点播放时由本插件把曲目匹配到 B 站的视频并解析出音频流。

> 纯 `AUDIO` 能力插件，不含任何元数据逻辑，因此可以和任意 metadata provider 搭配使用。

## 安装

1. 从 [Releases](../../releases) 下载最新 `.smplug` 文件；
2. Spotube → **设置 → 插件 → 右上角上传** → 选择该文件；
3. 在**音频源 / Audio source** 里选中 **Bilibili Audio**。

也可以在应用内 **可用插件** 列表里直接找到（本仓库带有 `spotube-zipline-plugin` 标签）。

## 工作原理

```
Spotify 曲目 (标题 / 艺人 / 时长)
        │
        ▼
① B 站搜索 + 打分       时长 ±2s 满分、标题命中、UP 主、播放量；
        │               翻唱/直播/鬼畜/合集/伴奏 一律扣分
        ▼
② 取流                   playurl(fnval=16) → DASH 音轨（64k/132k/192k）
        │                upos 节点被 VLC UA 拒 → 优先 PCDN 节点
        │                → html5 单文件 mp4 兜底
        ▼
③ 交给 Spotube 播放
```

### 一个绕不开的坑

B 站 CDN 对 `User-Agent` 做了区分：

| 请求方 | `durl`（html5 mp4） | `DASH`（192k） |
| --- | --- | --- |
| VLC（桌面端 Spotube） | ❌ 403 | ❌ 403 |
| ExoPlayer（安卓） | ✅ | ❌ |
| mpv / iPhone Safari / Chrome | ✅ | ❌ |
| PCDN 节点（`*.mcdn.*` 等） | ✅ 任意 UA | ✅ |

- **安卓 / iOS**：直连即可播放，无需任何额外配置；
- **桌面（VLC）**：插件会优先挑 PCDN 节点；若本机运行着中转（[`relay/bili-relay.ps1`](../../tree/main/relay)），插件会自动检测并走中转，从而拿到完整 192k DASH。

## 从源码构建

需要 JDK 21。

```bash
./gradlew packageProductionPlugin
# 产物：spotube_plugin_bilibili/build/distributions/plugin-production.smplug
```

推送 `v*` 标签会触发 GitHub Actions 自动构建并把 `.smplug` 挂到 Release 上。

## 已知限制

- 匹配是启发式的：热门歌命中率高，冷门曲目可能匹配到翻唱或搬运；
- 未登录 B 站，音质上限 132k/192k（取决于视频本身提供的音轨）；
- 桌面端若不开中转，只有 PCDN 承载的视频能直接播。

## 许可

[AGPL-3.0-or-later](LICENSE)。本项目基于 Spotube 官方插件模板（AGPL-3.0）构建，因此衍生作品同样必须开源。
