# 更新日志

## 未发布

- 开发环境从 Windows 11 + WSL2 迁到 Ubuntu 24.04 原生：中间件仍由 Docker Compose 编排，`deploy/middleware.ps1` 换成 `deploy/middleware.sh`（自带 docker/Compose/守护进程三项前置检查，`reset` 需确认）。
- `deploy/build.sh`、`start.sh`、`stop.sh` 去掉 `wsl.exe`、`MSYS_NO_PATHCONV`、`netstat -ano`、`taskkill` 与写死的 Windows JDK 路径，改为按 `JAVA_HOME` → `PATH` 推导 JDK，按 `ss`/`pgrep` 停后端。
- 给 `deploy/*.sh`、`deploy/nginx/*.sh`、`deploy/docker/*.sh`、`ctrip-backend/mvnw` 补可执行位，可直接 `./deploy/middleware.sh up`。
- 删除误入库的 `ctrip-backend/bash.exe.stackdump`（Windows Git Bash 崩溃转储）。
- 文档按 Ubuntu 重写：`AGENTS.md`、`README.md`、`INSTALL.md`、`deploy/DEPLOYMENT.md`；`INSTALL.md` 新增 Docker 安装、用户组、Maven/npm 镜像排障。
- 优化旅行盲盒列表和详情：移动端更易阅读，列表明确提示售罄，并支持在加载失败时重试。
- 优化首页和顶部导航的移动端布局及键盘操作，修复「立即开启」盲盒入口，并在内容加载失败或为空时保留主要导航。
- 秒杀请求入队后不再提前提示成功。建单失败会明确提示，等待超时可在下单页重新查询，不会重复提交抢购。
- 秒杀库存定时对账只报告差异，不再自动覆盖 Redis 库存，避免冲掉异步建单前的预扣；持续差异需人工排查。
- 修复使用推理型模型时盲盒方案偶发解析失败：AI 输出上限改为可配置（`AI_MAX_TOKENS`，默认 8192），被截断时给出明确报错而不是笼统的 JSON 格式错误。
- 开盒请求与订单状态一起保存。RabbitMQ 暂时不可用时会自动重投，重复投递不会重复生成行程。
- 修复开盒页在行程仍生成时提前显示成功的问题。生成完成后才加载结果，等待超时可继续查询。
- 修复开盒请求未送达时按钮永久锁死：提交失败后刷新订单状态，仍为 `PAID` 时允许安全重试。
- 修复已开盒订单重复提交开盒接口报错的问题：`OPENED` 状态按接口契约幂等返回已有订单，客户端重试不再被判为失败。
- 修复 E2E 清理脚本在删除/停用失败时仍打印 `CLEANUP PASS` 的问题：逐个核对响应，有失败时退出非零并列出明细。
- RabbitMQ 账号改由仓库根目录 `.env` 统一提供（容器启动时写入 `conf.d`），Broker 与后端不再各配一套；已有数据卷需重建才生效。
- 修复找回密码页：手机号使用专用接口获取重置验证码，新密码与验证码一并提交，密码长度要求与后端一致。
- 修复盲盒支付回调、手动取消与超时取消并发时互相覆盖的问题。待支付订单只会被其中一个操作更新，库存不会因重复取消而多次回补，重复支付回调也不会重复发布支付事件。
- 修复演示库种子数据中文乱码：MySQL 容器首次初始化导入 SQL 时显式使用 `utf8mb4`，重建数据卷后盲盒模板、攻略等页面中文正常显示。
