# 中转部署（阿里云函数计算 FC · 已验证可行）

> 这是**实测通过**的方案：`206` + `ftyp` 二进制 + Range 分片全部正常。
> 腾讯云 SCF 那条路走不通（函数 URL 不解码 `isBase64Encoded`，API 网关已停售），不要再试。

**免费额度**：函数计算每月有免费调用额度，个人听歌远用不完。需要账号实名。

---

## 部署步骤（约 5 分钟）

### 1. 开通函数计算

<https://fc.console.aliyun.com> → 首次进入会提示开通 FC 3.0 → 开通（按量计费，有免费额度）。

### 2. 创建函数（事件函数即可）

**函数 → 创建函数**：

| 选项 | 填什么 |
| --- | --- |
| 创建方式 | 使用示例代码 / 空白函数（**事件函数**就够，不需要 Web 函数） |
| 函数名称 | `bili-relay` |
| 运行环境 | **Node.js 18** |
| 请求处理程序 | `index.handler` |
| 执行超时时间 | **60 秒**（默认值即可） |

### 3. 上传代码

本仓库提供两种方式，**推荐 ZIP**：

1. 打开函数 → **代码** → **上传代码 / 上传 ZIP**
2. 选 `dist/aliyun-fc-bili-relay.zip`（含 `index.js` + `package.json`）
3. 点 **部署代码**

也可以手动粘贴 `relay/aliyun-fc-event/index.js` 的内容，但**必须确认代码目录里只有 `index.js`**——
如果同时存在 `index.mjs`，运行时会加载错的模块并报
`HandlerNotFound: Handler 'handler' is missing on module 'index'`。

### 4. 创建 HTTP 触发器

函数详情 → **配置 → 触发器 → 创建触发器**：

| 选项 | 填什么 |
| --- | --- |
| 触发器类型 | **HTTP 触发器** |
| 认证方式 | **无需认证（匿名）** ← 必须，播放器带不了签名 |
| 请求方法 | `GET`（或 ALL） |
| 公网访问 | **开启** |

保存后会得到域名：

```
https://bili-relay-xxxx.cn-hangzhou.fcapp.run
```

### 5. 验证（两条都过才算成功）

```
https://bili-relay-xxxx.cn-hangzhou.fcapp.run/health
```

应返回 JSON：`{"status":"ok", ...}`

再看二进制是否正常（会下载 960 字节的小文件，开头是 `RIFFPROBE`）：

```
https://bili-relay-xxxx.cn-hangzhou.fcapp.run/?probe=1
```

> 如果这里下载到的是 1280 字节的 `UklGRlBST0JF...`（base64 文本），说明平台没解码，
> 请检查是不是用了 `?probe=2/3`，只有 `?probe=1`（布尔 `isBase64Encoded`）是被支持的。

### 6. 填进插件

Spotube → 设置 → 插件 → **Bilibili Audio** 卡片 → 登录/设置按钮 → 中转地址填：

```
https://bili-relay-xxxx.cn-hangzhou.fcapp.run
```

**裸地址**，不要带 `/p` 或 `/health`。保存后插件先 ping `/health`，通了才走中转。

---

## 实测数据（杭州节点，2026-12）

| 项 | 结果 |
| --- | --- |
| `/health` | 200，JSON |
| 首字节（冷启动） | ~2.1 s |
| 后续分片 | 300–500 ms |
| 单片上限 | 2 MB（`206` + `Content-Range`） |
| 拖动进度条 | 正常（Range 透传） |

---

## 排错

| 现象 | 处理 |
| --- | --- |
| `HandlerNotFound: Handler 'handler' is missing on module 'index'` | 代码目录里存在 `index.mjs`，删除它或改用 ZIP 覆盖 |
| `require is not defined in ES module scope` | 用了 `.mjs` 却写 CJS；改用本仓库的 `index.js` |
| `/health` 返回 `missing ?u=` | 旧版代码；换成本仓库当前版本（无参数即健康检查） |
| 访问返回 403 / 登录页 | HTTP 触发器选成了「签名认证」，改成**无需认证** |
| 返回 502 | 看函数「日志」页签；多半是 Node 版本 < 18（没有全局 `fetch`） |
| 播放没声音 | 插件地址多写了路径；先在浏览器测 `/?u=<音频直链>` 是否返回文件 |
