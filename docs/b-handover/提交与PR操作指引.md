# 提交与 PR 操作指引（B 专用）

> 依据：编码实施计划 V1.0 §3.3 分支与提交规则、§5 日常协作机制；群公告第 4、5 条。

## 0. 仓库（已确认）

项目仓库：**https://github.com/bvhskz/journey.git**（README 确认是「智能行程助手 journey」）。

- 本机 `D:/仓库/code` 是空仓库（remote 指向 Gitee），**不是项目仓库，别往那里提交**。
- B 的交付分支：`feature/poi-data-chenjunming`，PR #7 已提交。
- 网络注意：本机访问 GitHub 需走系统代理 `http://127.0.0.1:7890`（已写入 git 全局配置）；环境变量里的 61344 端口是坏的，勿用。
- 认证：Git Credential Manager 图形登录即可（浏览器登录不同步给命令行）。

## 1. 每次开始写代码前：更新本地仓库

群公告原话：「每次开始写代码之前记得更新一下本地仓库」。

```bash
cd 旅游出行-智能行程助手
git checkout main
git pull origin main
```

## 2. 建自己的短分支

规则：`feature/<功能>-<姓名缩写>`，main 受保护，**不要直接提交到 main**。

```bash
git checkout -b feature/poi-data-cjm        # POI 数据
# 或
git checkout -b feature/amap-llm-check-cjm  # 连通性验证
```

一个人同一时间最多 2 个进行中任务，所以最多 2 条分支。

## 3. 提交规范：Conventional Commits

格式：`<type>(<scope>): <subject>`

| type | 用途 | 例子 |
|---|---|---|
| `feat` | 新功能/新增数据 | `feat(data): 核实7个演示POI开放时间与价格` |
| `docs` | 文档 | `docs: 补充高德Key连通性记录` |
| `test` | 测试 | `test: 增加POI时段校验样例` |
| `fix` | 修复 | `fix(data): 修正陈家祠闭馆日为周二` |

subject 用中文或英文都行，**祈使句、不加句号**。不要在提交里留 TODO。

```bash
git add data/poi_knowledge_核实稿.csv data/poi_open_period_核实稿.csv
git commit -m "feat(data): 核实7个演示POI开放时间与价格并补充来源"
git push -u origin feature/poi-data-cjm
```

## 4. 提 PR 前自检：CI 全绿

群公告要求「完成（自动检查 CI 全绿）之后记得 PR」。阶段一 CI 两条：

| 检查项 | 命令 | 通过标准 |
|---|---|---|
| 后端测试 | `mvn test`（在 backend/ 目录） | BUILD SUCCESS，所有测试通过 |
| 前端构建 | `pnpm build`（在 frontend/ 目录） | 无报错，产出 dist/ |

**你的任务只交数据/文档/脚本，不碰 Java/前端代码，理论上不会弄挂 CI**——但 PR 页面上的 CI 状态仍必须全绿才能合并。
如果看到红叉：先看是不是别人并行提交导致的，在群里说一声，别自己改别人的代码。

## 5. 提 PR

1. 打开仓库网页 → **Pull requests** → **New pull request**
2. base 选 `main`，compare 选你的分支 `feature/poi-data-cjm`
3. 标题写清楚，例如：`feat(data): 7个演示POI数据核实 + 高德/大模型连通性记录`
4. 描述里写：任务编号（T1.10/T1.11/T1.12）、做了什么、CI 是否绿、阻塞点
5. 至少 1 人评审（找 A 或 D）
6. 评审通过 + CI 绿 → 合并

## 6. 提完 PR 之后：告诉组长

群公告原话：「然后告诉我，我再来看。即使没能在规定时间内完成，也要告诉我现在的进度是什么。」

在群里发：
```
B（陈俊铭）进度：T1.12 POI数据已提交 PR #__；T1.10/T1.11 因 Key 未到位待补。CI 状态：__。
```

## 7. 常见坑

- **提交了 Key 原文**：绝对不要把完整 API Key 提交进仓库。只记前 6 位。脚本只读环境变量，不硬编码。
- **CSV 编码**：模板要求 UTF-8 带 BOM，Excel/WPS 直接打开。我给的文件是 UTF-8 无 BOM；如果你用 Excel 打开乱码，用「数据 → 从文本/CSV 导入」选 UTF-8，或让我重新生成带 BOM 版本。
- **闭馆日写法**：每周固定闭馆 = **不写该 weekday 的行**，不要写 "closed"。陈家祠缺 2，广东省博物馆/南越王博物院缺 1。
- **改了数据口径**：先改《详设工作底稿》§3 基线表，再改代码/文档。禁止私改数字。
