# 项目交接（人看的版本）

> 给"日后的你"：工作区可能已经删了，工具链也重装过。这份文档记录**为什么这么做**，
> 以及**哪些坑已经踩过、结论是什么**。技术细节另见根目录 `AGENTS.md`。

## 现状（截至 v0.10.2）

| 项 | 状态 |
|---|---|
| 插件本体 | ✅ 可用。手机直连可播（~64k 混流）；配中转可 192k |
| 匹配 | ✅ 时长 + 标题 + UP 主 + 播放量打分，热门歌命中率高 |
| 登录 B 站 | ✅ WebView 事件驱动，读 SESSDATA，解锁 Dolby/Hi-Res 档位 |
| 中转 | ✅ 阿里云 FC（按量，约 0.1 元/晚）；✅ 本机；⚠️ Cloudflare（国内被墙）；❌ 腾讯云 |
| 文档 | ✅ `docs/relay-*.md` 三篇 + README |
| CI | ✅ 推 `v*` tag 自动出包（注意仓库里 `gradlew` 是 644，workflow 已加 chmod） |
| 上架 | ✅ 公开仓库 + topic `spotube-zipline-plugin`，App 内"可用插件"可见 |

## 演化历程（为什么是现在这个样子）

1. **v0.1–0.3**：能搜到 B 站视频，但播不出声音。误以为是 URL 格式问题，试过重命名 m4s→mp4 的思路——
   实际容器本来就是完整 MP4（`ftyp`+`moov` 在头），**格式从来不是瓶颈**。
2. **发现真凶**：Spotube 桌面端播放器是 VLC，B 站 CDN **只封 VLC 的 UA**。
   `upos` 节点要 `浏览器UA + Referer`；`html5 durl` 只要 UA；**PCDN 节点什么都不用**。
3. **v0.7–0.9**：放弃探测（每首歌最多 12 次 HTTPS 请求，手机 CPU 尖峰明显），改成按域名判断 PCDN；
   同时消掉重复 view 请求。功耗问题由此缓解。
4. **v0.10**：加 WebView 登录（照抄 Spotify 插件的事件驱动写法）+ 用户自填中转地址（不内置作者的中转，
   避免额度被共用）。
5. **中转的三次失败与一次成功**：
   - 腾讯云 SCF 函数 URL：**二进制发不出去**（忽略 `isBase64Encoded`）；
   - 腾讯云 API 网关触发器：**已停售**，且灰色不可选；
   - 阿里云 FC 事件函数：**成功**（布尔 `isBase64Encoded` 被正确解码，实测 206 + `ftyp`）。
6. **成本真相**：一晚 373 次调用 / 355 MB / 0.10 元；**98% 计算量来自"弹性配置"的待机**，
   不是播放本身。所以文档里明确写：不要开弹性配置。

## 如果只想做"小修改"，怎么接续

1. 新建工作区，`git clone https://github.com/zgy342/spotube-plugin-bilibili`；
2. **先读 `AGENTS.md`**（硬约束都在那里，能省掉几小时的重复踩坑）；
3. 改代码 → 改 `version` → 推 `v*` tag → 等 CI 出包；
4. 需要本地编译时：装 JDK 21，或跑 `scripts/setup-build.ps1`。

## 还没做、但值得做的

1. **上游 PR：给 `AudioStream` 加 `headers` 字段** —— 这是唯一能"根治"手机 192k 的方案。
   涉及三处：模型加 `headers: Map<String,String> = emptyMap()`（默认空，向后兼容）；
   桌面 VLC 用 `:http-referrer=` / `:http-user-agent=` media option；
   安卓 ExoPlayer 用 `DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)`。
   改完后本插件只需把 `pcdnUrls()` 那套换成"直接返回 192k + headers"。
2. 匹配权重调优（冷门歌常匹配到翻唱）；
3. 若长期使用，把中转换到轻量服务器（¥50/年含 1 TB 流量，无冷启动）。

## 不要做的事

- 不要把任何**中转地址、token、cookie** 写进仓库（插件设计上中转地址由用户自填，默认空）；
- 不要改 manifest 的 `apiVersion`（除非 Spotube 升级了插件 API）；
- 不要用腾讯云 SCF 再试二进制响应（已验证不可行）；
- 不要在自己的 `navigateToHTML` 页面上调用 `getCookies`（会崩 App）。
