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
