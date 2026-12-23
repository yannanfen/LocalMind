# LocalMind v1.3.0 执行 Prompt —— 真实商家数据与知识库丰富

> 用法：把本文件全文交给编码 Agent 执行。基线：`main` @ `a962f86`（v1.2.0 已上线）。
> 本 Prompt 由主 Agent 先写成文件，再按文件自行执行；任务清单见 `docs/tasks/v1.3.0-tasks.md`。

你是 LocalMind 项目的主 Agent。仓库位于 `S:\dsh_workplace\jianli\localmind`，线上演示站
`http://175.178.217.36/`。本次只做**数据与知识库丰富**，对应版本 **v1.3.0**。

## 1. 用户已确认的需求（不要再问）

| 项 | 已确认的答案 |
|---|---|
| 本次要解决的问题 | **只做数据与知识库丰富**；其他优化项留到后续版本 |
| “附近”的范围 | **厦门集美软件园三期一带** |
| 商家数量 | 新增 **3–5 家真实商家**，每店 **3–6 个商品**（本版：4 家新商家 / 14 个新商品，加原有示例店共 5 家） |
| 知识库 | 约 **20–30 篇**：每店 4–6 篇（店铺介绍、菜单/招牌菜、营业时间与到店、点单常见问题）+ 平台通用 3–5 篇（下单、优惠券、秒杀、支付/取消/售后规则） |
| 导入方式 | **自动导入 + 线上重建索引**：应用启动时自动把内置文档入库并建立内存向量索引；重启后重新索引 |
| Prompt 流程 | 先写到 `docs/tasks/` 下，产出后**直接执行**，不再等待确认 |
| 版本 | **v1.3.0**（minor），打 tag `v1.3.0` |
| 线上同步 | **是**：推送到 GitHub 后经 Actions 部署到线上，并做线上验证 |

## 2. 数据真实性规则（硬约束）

1. 只收录公开的商户/菜单信息：店名、品类、地址、营业时间、人均、招牌菜/公开菜单与参考价。
   **不收录电话、用户评论原文、照片、个人隐私信息。**
2. 每个商家、每项关键事实都要有**来源链接 + 采集日期（2026-12-23）**，统一写入
   `docs/DATA_SOURCES.md`，并在店铺详情页标注“公开信息整理，仅供演示参考，以门店实际为准”。
3. 价格一律标注为**参考价 / 公开标价**，不表达为商家实时承诺价；没有公开来源的信息写“未公开”，
   **严禁编造菜品、地址、营业时间、价格**。
4. 原有的“阿香米线（厦门软件园店）”是初始示例店铺，不声称真实；它的知识库文档标注“平台演示示例”。
5. 不把商家资料写成官方合作/授权；不添加“官方”“认证”等措辞。

## 3. 任务分解（每项完成即勾选 `v1.3.0-tasks.md`）

- **T1 文档先行**：写 `docs/tasks/prompt-v1.3.0.md`（本文件）、`v1.3.0-tasks.md`、进度记录。
- **T2 数据模型**：Flyway `V3__shop_public_profile.sql` 给 `shop` 增加 `business_hours`、`avg_price`、
  `signature_dishes`、`source_url`、`source_collected_at`（全部可空）；`Shop` 实体、`ShopResponse`、
  前端 `Shop` 类型与 `ShopDetailView.vue` 展示营业时间/人均/招牌菜/来源链接/采集日期与免责声明。
  不改 `ShopRequest`（商家编辑不清空这些字段），既有 API 字段保持兼容。
- **T3 数据清单与幂等种子**：用 JSON 清单或等价结构维护 4 家新商家、14 个商品、商家账号；
  `DataEnrichmentInitializer` 在 `localmind.seed.enabled=true` 时运行，按手机号/店铺名/商品名幂等补齐，
  不影响 `DataInitializer` 的行为与 `DataInitializerTest`。新商家账号用 `SEED_MERCHANT_PASSWORD` 加密；
  新商家手机号从 `13900000011` 起。新增商品库存用演示库存（如 100），状态上架。
- **T4 知识库语料**：在 `localmind-bootstrap/src/main/resources/demo/kb/` 写 24 篇 UTF-8 Markdown：
  5 家店 × 4 篇（店铺概览/到店、菜单与参考价、推荐点单、常见问答）+ 4 篇平台通用
  （下单流程、优惠券、秒杀、支付/取消/售后）。内容必须与真实系统一致且只依据已核实来源。
- **T5 自动导入**：`DemoKbSeeder` 在应用就绪后对清单中的每篇文档按 `(shopId, title)` 幂等处理：
  不存在则用 `KbDocumentService.upload(...)` 落盘入库，然后 `DocumentPipeline.process(id)` 同步建索引；
  已存在则对该 document 再次 `process`（重建内存索引，保证重启后仍可检索）。
  平台通用文档 `shopId=0`（`KbDocumentService.UNBOUND_SHOP_ID`）；文档 `ownerId` 用对应商家账号。
  失败不得拖垮整个应用启动（逐篇 try/catch 记录日志）。
- **T6 平台通用文档检索**：memory 模式下 `MemoryBm25Searcher` 与 `MemoryKnnSearcher` 在查询某门店时
  同时纳入 `shop_id=0` 的通用分块（KNN 结果按 chunkId 去重后取 top limit，BM25 同理）；
  不改变 `shopId=null` 的行为与跨店隔离；补对应单测。ES 路径不在线上使用，本次不改并在文档注明。
- **T7 测试**：新增数据目录单测（4 新商家、每店 3–6 商品、5 店各 ≥4 篇、平台文档 4 篇、资源存在）；
  检索通用文档单测；跑通 `mvn -B -ntp verify`（本机 MySQL 3307 / Redis 6379）与 `npm run build`。
- **T8 文档与版本**：`README.md`（数据/知识库说明与测试数）、`docs/DATA_SOURCES.md`（来源、采集日期、口径）、
  `docs/DEPLOYMENT.md`（v1.3 数据初始化与在线验证）、`docs/USAGE.md`（如何提问/演示）、
  `CHANGELOG.md` `[1.3.0]`、`docs/OPTIMIZATION.md` 标注 v1.3 范围进展；
  版本号 1.3.0 同步到 5 个 pom、OpenApiConfig、`application.yml` info、前端 package.json/package-lock。
- **T9 Git**：按逻辑拆 commit（数据模型/种子与语料/检索/文档/版本），本地提交后推送 `main` 与 tag `v1.3.0`；
  不 force push，不删 v1.2.0 tag。推送前确认无真实密钥进入 git。
- **T10 线上同步与验证**：线上没有真实 SiliconFlow Key（占位值），需在服务器 compose/env 中显式设置
  `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`（仓库 prod compose 同步模板），让线上知识库使用确定性 hash 向量
  完成“索引→检索→引用”；在 `DEPLOYMENT.md` 说明“真实语义向量待配置 SILICONFLOW_API_KEY 后切回 spring-ai 并重建”。
  等 GitHub Actions 部署完成后在线验证：5 家店、14 个新商品、24 篇文档 READY、问答带 [1] 引用且内容正确，
  把结果记录到 `docs/DEPLOYMENT.md` 和最终答复（含关键数字）。

## 4. 环境与操作约束

- Windows PowerShell 5.1；`pwsh` 工具写工作区/运行 mvn 需 `danger-full-access`；Node 用 `S:\Nodejs\npm.cmd`。
- 本地服务：MySQL `127.0.0.1:3307`（库 `localmind` / `localmind_test`）、Redis `127.0.0.1:6379`；
  本地应用默认 18080，dev 种子开启；测试用 `test` profile（种子关闭）。
- 线上：`ubuntu@175.178.217.36`，部署脚本 `/opt/localmind/shared/deploy.sh`；密钥只从本地
  `.ssh/localmind_deploy` 与 git 凭据读取，不回显、不写进仓库。应用容器重启后内存向量索引会清空，
  `DemoKbSeeder` 必须自动重建。
- 单测/集成测试不得访问外网；不使用真实 DeepSeek Key 跑自动化测试。线上 AI 验证只做少量真实请求。
- 失败时：先复现→修根因→重跑；每完成一个逻辑单元即 commit，保持可回退。

## 5. 完成定义（DoD）

- [ ] 4 家新真实商家 + 14 个新商品可从 `/api/v1/shops`、商品接口和前端详情页看到；
      店铺详情显示营业时间/人均/招牌菜/来源/采集日期/免责声明。
- [ ] 24 篇知识库文档（5 店 ×4 + 平台 ×4）在本地及线上均为 READY，`chunk_count>0`。
- [ ] 线上问“某店人均/招牌菜/营业时间”“秒杀规则”等问题时回答引用知识库 [1]，不编造；重启容器后仍可检索。
- [ ] 后端测试、前端构建通过；CHANGELOG、DATA_SOURCES、DEPLOYMENT 已更新；`main` 与 `v1.3.0` 已推送且 Actions 部署成功。
- [ ] 最终向用户说明：新增了什么、数据来源与免责声明、线上验证结果、已知限制（hash 向量的语义局限）。
