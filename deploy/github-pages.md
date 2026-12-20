# GitHub Pages 部署（前端静态站 + 本地后端 Quick Tunnel）

GitHub Pages 只托管 `frontend/dist` 静态文件；后端 Spring Boot 与 MySQL 仍在本机运行，通过 Cloudflare Quick Tunnel 暴露 HTTPS API。

- 站点地址：<https://bvhskz.github.io/journey/>
- 工作流：`.github/workflows/deploy-pages.yml`（push `main` 自动构建部署，也支持 `workflow_dispatch`）
- Pages 已在仓库设置中启用，Source = GitHub Actions

## 1. 启动本地后端

后端必须允许 GitHub Pages 来源（CORS 只填 origin，不带 `/journey/` 路径），并建议配置邀请码：

```powershell
$env:CORS_ALLOWED_ORIGINS = "https://bvhskz.github.io"
$env:INVITE_CODE = "<演示邀请码>"
$env:AMAP_KEY = "<高德 Web 服务 Key>"
$env:LLM_API_KEY = "<大模型 Key>"
# DB_URL / DB_USERNAME / DB_PASSWORD / FLYWAY_ENABLED=true 按本地环境设置
mvn -s .mvn/settings.xml -f backend/pom.xml spring-boot:run
```

验证：`curl http://localhost:8080/api/health` 返回 `status=0`、`data.status=UP`。

> 邀请码、高德 Key、大模型 Key、数据库口令均只放在本机环境变量里，不写入仓库或前端 `config.js`。

## 2. 启动 Cloudflare Quick Tunnel

```powershell
cloudflared tunnel --url http://localhost:8080
```

日志中会输出形如 `https://xxxx-xxxx.trycloudflare.com` 的地址（每次重启都会变化）。验证：
`curl https://xxxx.trycloudflare.com/api/health`。

## 3. 配置 Pages 的运行时 API 基址

前端运行时读取 `config.js` 里的 `window.__JOURNEY_CONFIG__.apiBaseUrl`；CI 构建时从仓库 Variable 或手动触发输入写入，无需改源码：

```powershell
# 方式 A：写入仓库 Variable（之后 push main 自动部署都会使用它）
gh variable set JOURNEY_API_BASE_URL -b "https://xxxx.trycloudflare.com" -R bvhskz/journey

# 方式 B：手动触发部署时直接传 API 基址（不改变仓库 Variable）
gh workflow run deploy-pages.yml -R bvhskz/journey -f api_base_url=https://xxxx.trycloudflare.com
```

也可以在 GitHub Actions 页面选择 `Deploy GitHub Pages` → Run workflow 填写 `api_base_url`。

## 3.1 每次启动 Tunnel 地址都会变怎么办

### 方案 A：固定地址（推荐长期演示）—— Cloudflare Named Tunnel

需要有一个托管在 Cloudflare 的域名（如 `example.com`）。命名隧道绑定固定主机名后，地址不会变化，Pages 的 `JOURNEY_API_BASE_URL` 只需设置一次：

```powershell
cloudflared tunnel login
cloudflared tunnel create journey-backend
cloudflared tunnel route dns journey-backend api.example.com
```

在 `%USERPROFILE%\.cloudflared\config.yml` 写入：

```yaml
tunnel: journey-backend
credentials-file: C:\Users\<用户名>\.cloudflared\<TUNNEL_ID>.json
ingress:
  - hostname: api.example.com
    service: http://localhost:8080
  - service: http_status:404
```

启动并设置一次 Pages 变量：

```powershell
cloudflared tunnel run journey-backend
gh variable set JOURNEY_API_BASE_URL -b "https://api.example.com" -R bvhskz/journey
gh workflow run deploy-pages.yml -R bvhskz/journey
```

以后只需保持后端与 `cloudflared tunnel run journey-backend` 运行，Pages 不用重新部署。

### 方案 B：无自有域名时的固定地址 —— ngrok 免费静态域名

注册 ngrok 账号并领取一个免费 static domain（形如 `xxxx.ngrok-free.app`），安装后：

```powershell
ngrok config add-authtoken <token>
ngrok http --url=https://xxxx.ngrok-free.app 8080
```

然后把 `JOURNEY_API_BASE_URL` 设为该固定地址一次即可。

### 方案 C：继续用 Quick Tunnel，但每次自动更新 Pages

`deploy/start-demo.ps1` 会：检查本地后端 → 启动 `cloudflared tunnel --url http://localhost:8080` → 解析随机地址 → 校验 `/api/health` → 更新仓库 Variable 并触发 Pages 部署 → 等待部署完成：

```powershell
.\deploy\start-demo.ps1
```

保持窗口打开直到演示结束（按 Enter 停止 tunnel）。适合临时演示，地址仍会每次变化，但无需手工改 GitHub 设置。

## 3.2 队员各自连接自己的后端（共享同一个 Pages 地址）

前端支持**按浏览器**覆盖后端地址：每个队员打开同一个 Pages 链接，在右上角点「后端」填写自己的后端地址，保存后仅写入本浏览器 `localStorage` 并重载，不会影响其他人，也无需重新部署 Pages。

每个队员的步骤：

1. 在本机启动自己的后端，`CORS_ALLOWED_ORIGINS` 必须包含 Pages 来源：
   ```powershell
   $env:CORS_ALLOWED_ORIGINS = "https://bvhskz.github.io"
   # 其余 DB_URL / DB_USERNAME / DB_PASSWORD / FLYWAY_ENABLED / AMAP_KEY / LLM_API_KEY 按各自环境设置
   mvn -s .mvn/settings.xml -f backend/pom.xml spring-boot:run
   ```
2. 启动自己的 Quick Tunnel（**不要更新全局 Pages 变量**）：
   ```powershell
   .\deploy\start-demo.ps1 -NoPagesUpdate
   ```
   或直接运行 `cloudflared tunnel --url http://localhost:8080`，复制输出的 `https://xxxx.trycloudflare.com`。
3. 打开 <https://bvhskz.github.io/journey/> → 右上角点「后端」→ 填入自己的隧道地址 → **保存并重新载入**。
4. 之后该浏览器内的页面标题会显示「后端 · 自定义」；所有 `/api/...`（包括邀请码验证、静态地图）都会请求你自己的后端。
5. 要恢复页面默认后端：点右上角「后端」→「恢复页面默认」。

注意：
- 因 Pages 是 HTTPS，后端地址必须是 `https://` 隧道地址；直接填 `http://localhost:8080` 会被浏览器混合内容策略拦截。
- 切换后端会清空本浏览器当前行程、报告、最近行程与邀请码会话，避免串到别的后端；后端地址覆盖本身会保留。
- 共用同一个 Pages 默认地址时，不要在队员机器上运行不带 `-NoPagesUpdate` 的 `start-demo.ps1`（那会改写全局默认后端）。

## 4. 验证部署

1. 打开 <https://bvhskz.github.io/journey/>；
2. 浏览器开发者工具 Network 查看 `/journey/config.js` 的 `apiBaseUrl` 是否正确；
3. 若后端配置了 `INVITE_CODE`，点击右上角「输入邀请码」输入演示邀请码；
4. 载入演示行程，验证校验、时间轴、地图与修正全链路。

## 常见问题

- **CORS 报错**：确认 `CORS_ALLOWED_ORIGINS` 包含 `https://bvhskz.github.io`（不是带 `/journey/` 的完整地址）。
- **接口 404 / 返回 HTML**：说明 `config.js` 的 `apiBaseUrl` 为空或指向错误；重新设置 Variable/手动触发部署。
- **Tunnel 地址变化**：Quick Tunnel 重启后地址变化，需重新执行第 3 步并重新部署。
- **config.js 缓存**：工作流会给 `index.html` 中的 `config.js` 加运行版本查询参数以绕开静态缓存。
- **前端本地开发**：`apiBaseUrl` 为空时所有 `/api/...` 走 Vite 代理到 `http://localhost:8080`，行为与原本地运行一致。
