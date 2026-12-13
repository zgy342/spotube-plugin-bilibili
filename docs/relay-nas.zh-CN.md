# Bilibili 中转 · NAS 常驻部署

> 为什么推荐 NAS：**原生流式转发**，没有 base64、没有 6 MB 响应上限、没有冷启动、没有按次计费。
> 桌面端（VLC）唯一稳定的方案，也是唯一能长期免费跑的方案。

前提：NAS 能跑 Docker，或能跑 Node.js 18+。

---

## 方式一：Docker（群晖 / 威联通 / TrueNAS 通用）

### 1. 准备文件

把 `relay/bili-relay-nas.mjs` 传到 NAS，例如 `/volume1/docker/bili-relay/`。

创建 `Dockerfile`（同目录）：

```dockerfile
FROM node:20-alpine
WORKDIR /app
COPY bili-relay-nas.mjs .
EXPOSE 8791
CMD ["node", "bili-relay-nas.mjs"]
```

### 2. 构建并运行

群晖 SSH 进去执行：

```bash
cd /volume1/docker/bili-relay
docker build -t bili-relay .
docker run -d --name bili-relay \
  --restart unless-stopped \
  -p 8791:8791 \
  bili-relay
```

### 3. 验证

```bash
curl http://127.0.0.1:8791/health
# 应输出 ok
```

从手机/电脑访问：`http://<NAS的局域网IP>:8791/health`

---

## 方式二：群晖「Container Manager」图形界面

1. **File Station**：建目录 `/docker/bili-relay`，把 `bili-relay-nas.mjs` 和上面的 `Dockerfile` 传进去；
2. **Container Manager → 项目 → 新增**：
   - 项目名称：`bili-relay`
   - 路径：`/docker/bili-relay`
   - 来源：选择「创建 docker-compose.yml」

   粘贴：

   ```yaml
   services:
     bili-relay:
       build: .
       container_name: bili-relay
       restart: unless-stopped
       ports:
         - "8791:8791"
   ```

3. 点「构建」→ 等它跑起来；
4. **容器**页签里能看到 `bili-relay` 状态为「运行中」即成功。

---

## 方式三：NAS 自带 Node.js（不用 Docker）

有些 NAS（威联通、部分群晖套件）可直接装 Node.js。

```bash
cd /share/Public
node bili-relay-nas.mjs
```

要开机自启，用 `pm2`：

```bash
npm i -g pm2
pm2 start bili-relay-nas.mjs --name bili-relay
pm2 save
pm2 startup    # 按提示执行它输出的那行命令
```

---

## 4. 填进插件

拿到 NAS 的局域网 IP（如 `192.168.1.10`），在插件设置里填：

```
http://192.168.1.10:8791
```

**裸地址**，不要带 `/p` 或 `/health`。

插件会先 ping `/health`，通了才走中转；不通会自动回落直连。

---

## 5. 想在外网也能用？

| 方案 | 说明 |
| --- | --- |
| **Tailscale / ZeroTier** | 组虚拟局域网，手机在外也能访问 NAS，**最省事最安全**，免费 |
| **frp / 花生壳内网穿透** | 把 8791 映射到公网域名，需自备服务器或买服务 |
| **路由器端口映射** | 直接暴露 8791 到公网，**不推荐**——没有鉴权，谁都能用 |

> 若必须公网暴露，请先在代码里加一个路径密钥（如 `/k/<随机串>/p?u=`），
> 否则你的 NAS 会变成别人的免费代理，带宽和电费都由你承担。

---

## 排错

| 现象 | 处理 |
| --- | --- |
| `/health` 打不开 | 检查容器是否在跑；检查 NAS 防火墙是否放行 8791 |
| 手机能访问、电脑不能 | 通常是 Windows 防火墙拦了出站，或不在同一网段 |
| 播放没声音 | 插件地址多写了路径；先在浏览器打开 `http://<IP>:8791/health` 确认 |
| 端口被占用 | 换端口：`docker run -p 8792:8791`，插件里填 8792 |
| 想让 NAS 重启后自动跑 | 确认 `--restart unless-stopped` 或 `restart: unless-stopped` 已设置 |
