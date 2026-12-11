# 安装与本地运行

> 适用环境：Windows 11 + WSL2 Ubuntu 24.04，本地开发与演示。CI 不覆盖本文步骤，命令都是手工执行。

## 1. 组件版本

| 组件 | 版本 | 运行方式 |
|---|---|---|
| JDK | Eclipse Temurin 25.0.5 LTS | 本机安装（winget） |
| MySQL | 8.4.13 LTS | 容器 `mysql:8.4.13` |
| Redis | 8.10.3 | 容器 `redis:8.10.3` |
| RabbitMQ | 4.4.1（management 镜像） | 容器 `rabbitmq:4.4.1-management` |
| Node.js | 26.x | 本机安装 |
| Maven | Maven Wrapper（`.\mvnw.cmd` / `bash ./mvnw`） | 项目自带，无需另装 |

中间件跑在 WSL2 的 Docker Engine 里（不装 Docker Desktop），由 `deploy/docker-compose.dev.yml` 编排，版本以该文件的镜像 tag 为准；升级组件时改 tag 并同步本节表格。

拉镜像依赖可用的 registry 镜像源。部分网络下 Docker Hub 域名解析被污染，`docker pull` 会报 `dial tcp ... i/o timeout`；此时在 WSL 的 `/etc/docker/daemon.json` 里配置 `registry-mirrors` 后重启引擎（`systemctl restart docker`）。镜像源只影响拉取路径，不改变镜像名。

## 2. 启动与停止中间件

首次启动前准备仓库根目录的 `.env`（已加入 `.gitignore`）：从根目录 `.env.example` 复制，填入 `MYSQL_ROOT_PASSWORD` 与 `DB_PASSWORD`（取同一口令，否则后端连不上）。中间件脚本和后端读同一份文件；变量清单见第 5 节末尾。旧位置 `deploy/.env` 仍被 `middleware.ps1` 识别并提示迁移，但后端只读根目录这份。

Windows 侧推荐用仓库里的 `deploy/middleware.ps1`，它会自动把仓库路径换算成 WSL 路径再调用 docker compose，省去手写 `wsl --cd`：

```powershell
.\deploy\middleware.ps1 up          # 启动，随后打印容器状态
.\deploy\middleware.ps1 status      # 容器状态 + Windows 侧端口可达性 + WSL 是否在线
.\deploy\middleware.ps1 logs mysql  # 跟踪某个服务日志
.\deploy\middleware.ps1 down        # 停止，保留数据卷
.\deploy\middleware.ps1 reset       # 停止并清空数据卷（重建库时才用）
```

脚本默认 WSL 发行版为 `Ubuntu-24.04`，不同发行版用 `-Distro <名称>` 覆盖。脚本内容只写 ASCII：PowerShell 5.1 会把无 BOM 的 UTF-8 当作 ANSI 读取，中文会破坏解析。

也可以直接进 WSL，在仓库的 `deploy` 目录执行等效命令：

```bash
# 根目录 .env 不在 deploy/ 下，手动调用要显式指定
docker compose -f docker-compose.dev.yml --env-file ../.env up -d      # 启动
docker compose -f docker-compose.dev.yml --env-file ../.env ps         # 状态（healthy 才算就绪）
docker compose -f docker-compose.dev.yml --env-file ../.env logs -f mysql   # 初始化日志
docker compose -f docker-compose.dev.yml --env-file ../.env down       # 停止，保留数据卷
docker compose -f docker-compose.dev.yml --env-file ../.env down -v    # 停止并清空数据（重建库时才用）
```

- 端口冲突先查原生服务：若此前用 apt/systemd 装过 MySQL、Redis、RabbitMQ，先 `systemctl stop mysql redis-server rabbitmq-server` 并 `systemctl disable`，否则 3306/6379/5672/15672 被占用会让容器启动失败（报 `address already in use`）。
- 首次 `up` 时 MySQL 容器会等数据卷初始化完成后重启一次，属正常现象。
- WSL 空闲会自动停止，Windows 侧端口随之不可达；需要常驻时保持一个 WSL 进程（例如 `wsl -d Ubuntu-24.04 -- sleep infinity`）。

Windows 侧通过 WSL localhost forwarding 访问 `127.0.0.1` 的 3306 / 6379 / 5672 / 15672。

## 3. 数据库

建库与导入由 MySQL 容器在**数据卷首次初始化**时自动完成：`deploy/docker/mysql-init.sh` 按固定顺序导入 `ctrip-backend/docs/SQL` 下 15 个脚本。数据卷已存在时不会重复执行；要重建库用 `docker compose -f docker-compose.dev.yml down -v` 后再 `up`。

需要往已有的 MySQL 实例手工导入时（在 WSL 中、仓库根目录执行）：

```bash
export MYSQL_USER=<本地账号>          # 口令由 -p 交互输入
cd ctrip-backend/docs/SQL
for f in ctrip_user.sql ctrip_content.sql ctrip_itinerary.sql ctrip_blindbox.sql \
         ctrip_admin.sql ctrip_p3_compliance.sql ctrip_blindbox_import.sql \
         ctrip_optimistic_lock.sql ctrip_flash_sale_unique.sql \
         ctrip_blindbox_open_outbox.sql \
         ctrip_user_demo_data.sql ctrip_content_demo_data.sql \
         ctrip_itinerary_demo_data.sql ctrip_blindbox_demo_data.sql \
         ctrip_admin_seed.sql; do
  mysql -u "$MYSQL_USER" -p ctrip < "$f" || exit 1
done
```

- 库名 `ctrip`，字符集 `utf8mb4`，导入后共 19 张表。
- `ctrip_admin.sql`、`ctrip_blindbox_import.sql`、`ctrip_optimistic_lock.sql`、`ctrip_flash_sale_unique.sql` 是一次性脚本，重复执行会报列/索引已存在。
- `ctrip_p3_compliance.sql` 使用 `CREATE TABLE IF NOT EXISTS`，可重复执行。
- 示例数据含 5 个用户、5 个目的地、6 篇攻略、8 条行程、5 个盲盒模板；`ctrip_admin_seed.sql` 提供 `ADMIN` 与 `CONTENT_OPERATOR` 种子账号，账号口令自行在本地设定，不要写进任何文档或命令。
- 连接串需要 `useSSL=false&allowPublicKeyRetrieval=true`：MySQL 8 默认 `caching_sha2_password`，非 SSL 连接需允许公钥检索（仅开发环境）。

## 4. Redis 与 RabbitMQ

- Redis：`localhost:6379`，开发环境无密码，`protected-mode no`、`appendonly yes`，数据在命名卷 `redis-data`。
- RabbitMQ：AMQP `localhost:5672`，控制台 `http://localhost:15672`，开发环境账号 `guest` / `guest`（本地默认值，非生产凭据）。
  - 配置来自 `deploy/docker/rabbitmq.conf`：`listeners.tcp.default = 5672`、`management.tcp.port = 15672`、`loopback_users.guest = false`。最后一条必须保留——容器端口映射到宿主机后，客户端看到的源地址不是回环地址，默认的 guest 限制会让 Windows 侧连不上。
  - 管理命令用 `docker exec ctrip-rabbitmq rabbitmqctl status`，不要用宿主机的 `rabbitmqctl`。
  - 数据在命名卷 `rabbitmq-data`。

## 5. 启动应用

```powershell
# 后端（仓库根目录，默认 8080）
Set-Location .\ctrip-backend
.\mvnw.cmd -v
.\mvnw.cmd spring-boot:run
```

```powershell
# 前端（另开终端，仓库根目录）
Set-Location .\ctrip-frontend
npm install
npm run dev
```

WSL 内把 `.\mvnw.cmd` 换成 `bash ./mvnw`。开发入口 `http://localhost:3000`（端口以 Vite 输出为准），`/api` 与 `/uploads` 转发到 `8080`。

AI 方案生成走 OpenAI 兼容接口（默认 DeepSeek `deepseek-chat`），配置写在根目录 `.env`：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AI_BASE_URL` | `https://api.deepseek.com` | OpenAI 兼容端点；OpenAI 官方要带 `/v1`（`https://api.openai.com/v1`） |
| `AI_MODEL` | `deepseek-chat` | 对话模型名，按厂商文档填 |
| `AI_API_KEY` | 空 | 未配置时开盒回退 mock 方案，接口不报错，日志有回退记录 |
| `AI_TIMEOUT_MS` | `60000` | 读超时（毫秒） |
| `AI_MAX_TOKENS` | `8192` | 单次回复最大 token；会输出 reasoning_content 的模型与正式回答共享这份预算，给小了会把 JSON 截断 |
| `AI_FALLBACK_ENABLED` | `true` | AI 失败时是否回退 mock |

换厂商只改这几行：通义兼容模式 `https://dashscope.aliyuncs.com/compatible-mode/v1`、Kimi `https://api.moonshot.cn/v1`、OpenAI `https://api.openai.com/v1`。推理模型（o1/o3/gpt-5 系列）不接受 `temperature`、要求 `max_completion_tokens`，当前实现不兼容，请用 `gpt-4.1`、`gpt-4o` 这类对话模型。使用 `deepseek-flash` 这类会输出 `reasoning_content` 的模型时，推理过程与正式回答共享 `AI_MAX_TOKENS` 预算，出现「AI 输出被截断」就调大它。

同一份 `.env` 里还有 `MYSQL_ROOT_PASSWORD`、`DB_USERNAME`、`DB_PASSWORD`、`REDIS_HOST`、`REDIS_PORT`、`RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD`、`JWT_SECRET`，未设置的项回落到 `application.properties` 的本地默认值。`RABBITMQ_USERNAME`/`PASSWORD` 同时用于 Broker 与后端：中间件脚本把它们传给容器，容器启动时写入 `conf.d` 建默认账号；这对值只在首次创建数据卷时生效，已有 `rabbitmq-data` 卷改配置不会改账号，需 `down -v` 重建卷或进容器用 `rabbitmqctl`。进程环境变量优先级高于 `.env`，两者都不必提交；改动后需重启后端才生效。

- 页面能开但列表加载失败：先确认开发后端在 `8080`，只有部署演练后端 `8081` 不够。
- 不要同时运行共用同一套 RabbitMQ 队列的两个后端实例，也不要把 Vite 暴露到公网。

## 6. Maven Wrapper 报 403

`.\mvnw.cmd -v` 在 `DownloadFile` 报 `403` 说明 Maven 发行包下载失败，Spring Boot 还没启动。版本与地址见 `.mvn/wrapper/maven-wrapper.properties`。

1. 地址恢复后重跑 `.\mvnw.cmd -v`，看到 Maven 与 Java 版本再启动应用。
2. 本机已有同版本 Maven 时，可临时用 `mvn -v` 或全路径 `mvn.cmd` 代替——这只是绕过，不代表 Wrapper 已恢复。
3. 不要把这台机器的缓存路径写进仓库配置。

## 7. 验证

| 范围 | 命令 |
|---|---|
| 后端单元/集成测试 | `cd ctrip-backend; .\mvnw.cmd test`（WSL：`bash ./mvnw test`） |
| 前端业务规则 | `cd ctrip-frontend; npm run test` |
| 前端构建 | `cd ctrip-frontend; npm run build` |
| API 级 E2E | `python ctrip-backend/scripts/run_all_e2e.py`（需开发后端在 8080） |
| 单阶段 E2E | `python ctrip-backend/scripts/e2e_p0.py`、`e2e_admin_p11.py` … `e2e_admin_p3.py` |
| 秒杀并发 | `python ctrip-backend/scripts/stress_blindbox.py`（仅隔离 QA 后端与独立库/vhost/Redis DB） |

E2E 会累积测试用户与订单，跑完用 `cleanup_e2e.py` 清理；脚本逐个核对清理响应，有失败时打印 `CLEANUP FAIL` 明细并以非零退出码结束，看到 `CLEANUP PASS` 才表示清理干净。压测与秒杀失败回归必须在隔离环境跑，不要指向演示库。

## 8. 安全

- `application.properties` 只保留字段名与本地默认值，数据库口令、RabbitMQ 账号、JWT 签名密钥、AI key 通过仓库根目录 `.env`（不入库）或环境变量注入。
- 文档（含示例、截图、历史记录）不写任何具体口令、密钥、Token、验证码、个人联系方式或含用户名的本机路径；保留字段名，用占位符或环境变量名。
- Redis 无密码、`protected-mode no` 仅限本机开发；任何对外暴露前必须改掉。
