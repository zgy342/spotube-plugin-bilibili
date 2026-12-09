> ## ⛔ 本方案已不可用
>
> 腾讯云函数 URL 不解码 `isBase64Encoded`，二进制音频发不出来；API 网关触发器已停止售卖。
> 请改用 **阿里云函数计算**：[docs/relay-aliyun-fc.zh-CN.md](relay-aliyun-fc.zh-CN.md)。
> 本文仅保留作为排查记录。

---
# 中转部署（腾讯云开发 CloudBase · 国内可用）

> 为什么不用 Cloudflare：`*.workers.dev` 在国内被针对性阻断（实测 20 秒连 TCP 都建立不了），
> 部署成功也用不了。



---

## 方式一：控制台网页配置（推荐，3 分钟，不需要 Git）

1. 打开 <https://console.cloud.tencent.com/tcb>，开通「云开发」环境（按量计费环境即可）；
2. 左侧 **云函数 → 新建云函数**：
   - 函数名称：`bili-relay`
   - 运行环境：**Node.js 18**
   - 创建方式：**空白函数**
3. 进入函数详情 → **函数代码** → 把本仓库 `cloudfunctions/bili-relay/index.js` 的内容**整段粘贴**覆盖 → **保存并部署**；
4. 同一页面找到 **HTTP 访问服务 / 函数 URL**，新增一条路径：
   - 路径：`/bili-relay`
   - 指向函数：`bili-relay`
   - 保存后会得到一个域名，形如 `https://xxxx.service.tcloudbase.com`
5. 浏览器打开验证：

   ```
   https://xxxx.service.tcloudbase.com/bili-relay/health
   ```

   看到 `ok` 就成了。

6. 把这个地址（**只到 `/bili-relay`，不带 `/health`**）填进插件设置面板的「中转地址」。

---

## 方式二：Git 仓库自动部署（每次 push 自动更新）

1. 先按方式一开通环境，记下 **环境 ID**（形如 `prod-8gxxxxxx`）；
2. 本仓库根目录已包含 `cloudbaserc.json`，把里面的 `{{env.ENV_ID}}` 换成你的环境 ID；
3. 在云开发控制台 → **云函数 → 新建 → 从代码仓库导入**：
   - 授权 GitHub → 选择 `spotube-plugin-bilibili` 仓库
   - 函数目录填 `cloudfunctions/bili-relay`
   - 运行环境 Node.js 18，入口 `index.main`
4. 部署完成后同样去配「HTTP 访问服务」，路径 `/bili-relay`；
5. 之后你 push 到仓库，重新部署即可（也可在控制台开启自动构建）。

> 若控制台提示 `cloudbaserc.json` 格式不符，以控制台导入向导里的选项为准——
> 那份文件只对 `cloudbase framework deploy`（CLI）生效，网页导入不依赖它。

---

## 这个实现的限制（重要）

云函数是**缓冲返回**，不是流式，且同步返回上限约 6 MB，所以代码做了两件事：

| 机制 | 说明 |
| --- | --- |
| 每次最多返回 2 MB | 不管播放器请求多少，只给 2 MB，并用 `206 + Content-Range` 告诉它"还有" |
| 强制 `Accept-Ranges: bytes` | 播放器（VLC / ExoPlayer）会按块继续请求 |

对听歌（3–8 MB 的音频）没有问题；但要清楚它比 Cloudflare 那条路多几次往返。

---

## 排错

| 现象 | 原因 / 处理 |
| --- | --- |
| `/health` 返回 404 | HTTP 访问服务的路径没配对，或函数名为 `bili-relay` 但路径写成了 `/` |
| `/health` 返回 500 | 函数代码没粘贴完整，或 Node 版本低于 18（代码用了全局 `fetch`） |
| 播放没声音 | 插件里地址多写了 `/health`；或函数没部署成功。可先用浏览器直接访问 `/bili-relay?u=<一个 B 站音频直链>` 看是否返回二进制 |
| 提示超时 | 函数超时时间默认 3 秒太短，改成 **20 秒** |
| 想省钱 | 不用时可随时删掉函数 |
