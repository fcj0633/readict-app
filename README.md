# Readict 应用工程

阅读器视觉改版 UX-R01：保留真实 EPUB.js／CFI／进度协议，改造纸面标题、正文比例、工具栏与分页。说明及实际验证见设计仓库的 [UX-R01 执行说明](../readict-design/docs/technical/implementation/UX-R01-正式阅读器视觉改版执行说明.md) 和 [独立验证报告](../readict-design/validation/implementation/ux-r01/2026-11-25/README.md)。正常启动与测试命令不变；本轮因其他项目占用端口，临时预览使用5174／8081，配置和单次脚本未加入工程。

正式应用源码仓库。M00 已完成本机阶段验收，包含 Java 后端、React 状态页、MySQL 隔离、Flyway、MyBatis-Plus／XML、统一错误和健康检查。M01 核心账号及本地模拟验证已实现并通过本机阶段验收；真实短信／邮件通道待接入。M02～M06 的本机核心功能已陆续实现，具体范围和验证边界见下列模块说明。

设计与详细记录统一放在平级设计仓库：[系统设计](../readict-design/docs/technical/architecture/Readict-V1.1-系统技术设计.md)、[M00 执行指导](../readict-design/docs/technical/implementation/M00-工程基础与本机环境执行文档.md)、[M00 验收记录](../readict-design/validation/implementation/m00/README.md)。M01 见 [执行指导](../readict-design/docs/technical/implementation/M01-用户认证与个人设置执行文档.md) 和 [验收记录](../readict-design/validation/implementation/m01/README.md)。这些文档不参与应用运行。

## UX-U03 正式前端融合

书架与收藏为一级导航；头像菜单提供个人账户、阅读设置和真实退出。根路径跳转 `/books`，服务诊断保留在 `/status`，旧 `/settings` 跳转 `/settings/reading`，阅读器仍为独立布局。昵称、头像上传及联系方式绑定/换绑未开放，不提供词典与发音设置页面；真实查词与现有录音播放保留。

阅读设置五项自动保存，设置页与阅读器共用用户作用域协调器；夜读仅影响阅读纸面和预览。完整设置请求保留既有 pronunciation。书架支持真实游标分页、跨页续读选择、25 MiB 上传及未知结果原幂等键重试。

运行命令与端口不变。实现、测试环境、截图及已知限制见 [UX-U03 实施记录](../readict-design/validation/implementation/ux-u03/2026-11-28/README.md)。本机自动检查完成情况以记录为准，最终视觉待人工确认。既有 EPUB.js/xmldom 依赖审计问题单列，未自动升级阅读引擎。

## 工程与环境

- `backend/`：Java 21、Spring Boot 4.1.2、MP Boot 4 Starter 3.5.18；包含迁移和正式测试。
- `frontend/`：React 19.3.1、Vite 8.3.8、TypeScript 7.0.2，版本由锁文件固定。
- `.local/`：忽略的本机配置、凭据和可选工具；`.artifacts/`：忽略的日志与临时产物。

本机使用 Windows／PowerShell 7、JDK 21、Maven 3.9、Node 24／npm 11、MySQL 8.0。标准构建和启动不需要 Python 或 Docker。应用仓库不建立 docs/；详细文档和验收证据在设计仓库，单次准备／排障脚本不纳入应用版本控制。

## 配置数据库

首次在新机器准备环境时，按 M00 执行指导第 3 章，用管理员交互登录本机 MySQL，先检查已有对象，再创建 `readict_dev`／`readict_test` 及各自 app／migrate 专用账号。不要删除重建已有库或静默重置密码；账号使用不同的秘密，不将 root 用于应用。

当前机器已完成准备，四个随机密码保存在受限、被忽略的 `.local/database.json`；其他机器需自行安全设置凭据。运行账号只有对应库的 DML 权限，迁移账号有对应库的必要 DDL 权限，数据库固定为 127.0.0.1:3306。

在仓库根目录打开 PowerShell，手动加载当前终端环境（开发用 dev，集成测试用 test）：

```powershell
$readictEnvironment = 'dev'
$env:DB_APP_USER = "readict_${readictEnvironment}_app"
$env:DB_MIGRATION_USER = "readict_${readictEnvironment}_migrate"
$readictAppSecret = Read-Host '输入运行账号密码' -AsSecureString
$readictMigrationSecret = Read-Host '输入迁移账号密码' -AsSecureString
$env:DB_APP_PASSWORD = [System.Net.NetworkCredential]::new('', $readictAppSecret).Password
$env:DB_MIGRATION_PASSWORD = [System.Net.NetworkCredential]::new('', $readictMigrationSecret).Password
$readictRateSecret = Read-Host '输入持久保存的独立限流 HMAC 密钥（至少32字符）' -AsSecureString
$env:AUTH_RATE_HMAC_KEY = [System.Net.NetworkCredential]::new('', $readictRateSecret).Password
$readictSocketDirectory = Join-Path (Get-Location).Path '.local/tmp'
New-Item -ItemType Directory -Force -Path $readictSocketDirectory | Out-Null
$env:JAVA_TOOL_OPTIONS = "-Duser.timezone=UTC -Dfile.encoding=UTF-8 `"-Djdk.net.unixdomain.tmpdir=$readictSocketDirectory`""
```

本机曾遇到 JDK 默认临时目录下的内部套接字连接失败，上述显式临时目录设置已通过验证。开发和测试使用不同终端，用完关闭终端。`backend/.env.example` 只说明变量，Spring Boot 不自动读取 `.env`。

当前机器还保留一个不提交的便利脚本，可在仓库根目录执行 `. ./.local/Load-LocalEnvironment.ps1 dev` 或 `. ./.local/Load-LocalEnvironment.ps1 test` 替代上述手动步骤。新克隆不包含该脚本和密码文件，不能将它们视为仓库自带工具。

## 账号与本地验证配置

限流必需 `AUTH_RATE_HMAC_KEY`，缺失或少于 32 字符拒绝启动。密钥须由安全随机数生成并持久保存，不能每次启动更换。本机已生成独立的限流和验证密钥，保存在受限、忽略的 `.local/auth.json`，便利加载器会读取；新机器需自行准备。普通单测使用测试密钥。

默认 `VERIFICATION_SENDER=unavailable`，验证／恢复统一返回 503，不假装发送成功。仅本机 dev 可显式设置 `VERIFICATION_SENDER=local`、`VERIFICATION_LOCAL_ENABLED=true` 和独立的 `VERIFICATION_HMAC_KEY`（至少 32 字符）启用模拟。验证码只写入当前用户专有的 `.local/verification-outbox/`，不提供取码 HTTP 接口；随机文件名、最多 100 文件、保留 10 分钟，结束后关闭开关并清理本次文件。模拟始终显示说明，真实 verified 保持 false。真实供应商适配尚未实现。

数据库迁移由 Flyway 执行：V1 保留原样，V2 用户／设置、V3 Session JDBC、V4 挑战／恢复凭证／限流。框架不自动建 Session 表。开发启动将迁移 readict_dev，集成测试仅迁移 readict_test。

## 启动与停止

终端 A，在根目录加载开发配置后启动后端：

```powershell
. ./.local/Load-LocalEnvironment.ps1 dev
Set-Location backend
mvn spring-boot:run '-Dspring-boot.run.profiles=dev'
```

本机开发库经单独授权从 [V14](https://github.com/fcj0633/readict-design/blob/main/validation/implementation/vocabulary-review/rv-dev-08/2026-12-13-dev/README.md) 升级至 [V15](https://github.com/fcj0633/readict-design/blob/main/validation/implementation/vocabulary-review/rv-scope-01/2026-12-17-dev/README.md)。本机环境脚本加载 `READICT_DEV_FLYWAY_TARGET=15`。日常可双击本机已有的「启动 Readict」快捷方式，直接运行已打包的 JAR 和前端，登录后打开 [单词复习](http://127.0.0.1:5173/review)。快捷方式和局域网配置仅在该机器上维护，更新代码后需重新打包后端和局域网静态前端。

V15 支持[按来源书籍学习新词](../readict-design/docs/requirements/changes/CR-0010-按来源书籍学习新词.md)。升级前已有的新词组继续使用全部书籍，结束后可重新选择。旧词复习始终覆盖全部到期单词。仓库的开发目标默认值仍为 V12，其他开发库升级前须单独授权、备份并按[实施说明](../readict-design/docs/technical/implementation/vocabulary-review/RV-SCOPE-01.md)核对目标和恢复条件。

终端 B，从仓库根目录启动前端：

```powershell
Set-Location frontend
npm ci
npm run dev
```

打开 [书架](http://127.0.0.1:5173/books)、[本机状态页](http://127.0.0.1:5173/status)、[注册页](http://127.0.0.1:5173/register) 或 [登录页](http://127.0.0.1:5173/login)。手机号固定 +86，接受 11 位或 +86 完整号码；不支持其他地区。前后端只监听 127.0.0.1，端口为 5173／8080，占用即失败；Vite 保留 `/api` 路径代理到后端。各终端按 Ctrl+C 停止；若提示终止批处理，输入 Y。不停止共享 MySQL 或其他进程。

状态接口：`GET /api/v1/system/status`；健康检查：`GET /actuator/health/liveness`、`GET /actuator/health/readiness`。状态接口真实查询基线行；运行期依赖故障返回 503 Problem Details，启动前故障导致启动失败。认证接口位于 `/api/v1/auth`，个人设置位于 `/api/v1/me/settings`；变更接口保留 CSRF，账号／设置需要 Session 身份。注册不自动登录，退出和改密返回 204；Session 空闲 30 分钟、绝对 7 天，改密／重置使全部旧会话失效。

## 构建与测试

普通后端单测不需要数据库或凭据，在 backend/ 执行 `mvn test`。真实集成测试需在独立终端加载 test 配置，再在 backend/ 执行 `mvn -Pmysql-it verify`；只允许 readict_test，连接和迁移前校验配置，清理前复核实际目标，按精确 key 清理测试数据。

前端在 frontend/ 依次执行 `npm ci`、`npm run lint`、`npm test`、`npm run build`。详细结果和异常启动场景的历史验证见设计仓库的 M00 验收记录，本仓库不保留单次验收脚本。

迁移只由 Flyway 执行，禁 clean、自动 DDL 和 Mock 数据库回退；已执行 V1～V5 不修改，音频增量使用 V6。JAR 包含 dev／test 的隔离连接模板，凭据由环境提供，必须显式选择单一配置；测试仍仅允许 readict_test。生产部署不在当前范围。

## M02 OALD10 后端词典底座

正式 Java 校验、导入和查询只支持 `readict-oald10-bundle-1` / `local-oald10`。离线构建见 [OALD10 工具](tools/oald10-import/README.md)，实际实施及复现见[设计仓库 R03-02 记录](../readict-design/validation/implementation/m02/oald10-r03/r03-02/README.md)。COL 词典实现已废弃并移除；`tools/dictionary-import` 仅保留独立音频工具及必要共享模块。旧 COL 包和活动数据集被正式链路拒绝。

在 backend/ 执行 `mvn package`，生成 Web JAR 和 `readict-backend-0.0.1-SNAPSHOT-dictionary-tool.jar`。文件 validate 独立运行，不启动 Spring、数据库或 Python；import/inspect/activate 按显式目标环境启动受保护的数据库/Flyway。以下为 dev 操作示例；执行前加载 dev 专用凭据并确认目标数据库，test 验证须显式改用 test 配置。正常启动不导入数据、不清理收藏。

```powershell
$readictTool = './target/readict-backend-0.0.1-SNAPSHOT-dictionary-tool.jar'
$readictBundle = '<OALD10 完整数据包路径>'
java -jar $readictTool validate --bundle $readictBundle
# 加载 dev 专用 DB_APP_* / DB_MIGRATION_* 凭据后执行。
java -jar $readictTool import --bundle $readictBundle --spring.profiles.active=dev
# 中断后仅对原包增加 --resume。
$readictDataset = (Get-Content (Join-Path $readictBundle 'manifest.json') -Raw | ConvertFrom-Json).datasetId
java -jar $readictTool inspect --dataset $readictDataset --spring.profiles.active=dev
# 显式激活前读取实际 activeVersion；导入 READY 不自动激活。
java -jar $readictTool activate --dataset $readictDataset --expected-active-version <实际版本> --spring.profiles.active=dev
java -jar $readictTool query --words-file <每行一个查询词的文件> --spring.profiles.active=dev
```

退出码：0 成功，2 输入/schema 错误，3 质量门槛失败，4 数据库/租约/身份/活动版本冲突，5 内部异常。激活使用 CAS，相同目标及实际版本的重复操作不升版；不提供 COL 回退。query 使用独立只读事务，不迁移数据库。

Provider 同时保留精确词头及可信形态，全部独立记录按后端数组顺序展示，不按释义数量择一。`FOUND`/`AMBIGUOUS` 表示可信身份；仅参考导航时为 `NOT_FOUND` + `resultKind=REFERENCE_ONLY`，相关 regions 的 identityConfirmed/favoritable 均为 false，不生成收藏 draft 或 lookupId。无候选为 `NOT_FOUND` + `NONE`；非法选词沿用 `UNSUPPORTED_QUERY`。posHint 只作同层稳定排序，不消除其他候选。缓存按 datasetId/queryKey 隔离。

普通 `mvn test` 不连接数据库。`mvn -Pmysql-it verify` 只允许 readict_test，覆盖分批事务、租约、所有导入阶段恢复、CAS 和缓存。真实全量验证显式提供 `-Doald10.bundle=<包目录>`、`-Doald10.corpus=<R03-01 corpus-results.json>`、`-Doald10.database.report=<本机输出文件>`；正式包、报告原文和环境放在忽略目录。

R03-03 已完成界面、收藏和独立音频适配。当前默认词典为 OALD10，不提供 COL 回退；正式切换结果见[执行总结](../readict-design/validation/implementation/m02/oald10-r03/r03-04/README.md)。

## A02 本机音频底座

离线音频处理命令见工具说明。Web 使用私有存储环境变量 `READICT_AUDIO_STORAGE_ROOT`，test/dev 根目录名分别必须为 `readict_test`／`readict_dev`，不得放在静态资源目录。未配置时返回明确不可用，正常启动不执行导入或转码。

```powershell
# backend/ 中执行；数据库命令先加载对应单一环境凭据及私有存储根。
java -jar $readictTool audio-validate --bundle <音频包> --allow-local-subset
java -jar $readictTool audio-import --bundle <音频包> --allow-local-subset --spring.profiles.active=dev
# 中断导入显式增加 --resume；READY 不自动激活。
java -jar $readictTool audio-inspect --dataset <音频数据集UUID> --spring.profiles.active=dev
java -jar $readictTool audio-activate --dataset <音频数据集UUID> --expected-active-version <刚读取的实际版本> --allow-local-subset --spring.profiles.active=dev
```

`audio-validate` 不启动 Spring 或数据库。其余音频子命令不加载 MVC、Session 或账号后台任务，不需要认证 HMAC。默认完整范围校验；`--allow-local-subset` 仅允许有明细的本机缺陷隔离策略。退出码沿用词典工具：0成功、2输入、3质量／策略、4数据库／租约／版本冲突、5内部错误。失败保留旧活动版本，回退使用同样的版本条件切换，不自动删除旧 READY 媒体。

`AudioCatalog.find` 是独立内部接口，按实际展示词头返回录音、口音及音频版本，不依赖词典的规范化版本。鉴权播放为 `GET/HEAD /api/v1/dictionary/audio/{audioId}`，支持单段 Range、ETag 和 If-Range；认证检查先于条件请求。未登录401、非法标识400、不可访问资源404、未配置或读取故障503。音频目录和导入不提供 HTTP 入口。正式卡片播放已由 M05 接入；机器解码和浏览器媒体事件不替代人工试听。数据权利仍 UNVERIFIED，不允许快照或分发。

本轮按 MVP 使用：导入冻结清单，媒体逐文件核验后直接发布至私有目录，READY 复用发布结果并核对数据库计数；启用复用 READY 校验结果并检查计数及活动版本，播放时校验实际摘要。完整复验、存储巡检和断电恢复后置，未声称全面验收；独立 `audio-validate` 仍可按需执行完整媒体校验。

## M03 本机书籍导入与书架

范围：私有存储、有界上传、EPUB 解析与清洗、确定性阅读产物与文本索引、导入任务、书架 API 与前端书架页。阅读器与进度、点词查词和收藏已由 M04～M05／CR-0006 接入；M07 主动翻译已完成本机 MVP（见下文），M08 清理巡检、M09 阶段验收仍未开发。

环境：书籍私有根目录用 `READICT_BOOK_STORAGE_ROOT`，末级目录名必须为 `readict_test`／`readict_dev`，未配置时书籍接口返回 503，其他模块不受影响。上传上限 25 MiB；`spring.servlet.multipart` 已在 `application.yml` 设为 26 MB／28 MB 并由业务再校验。V7 已在 `readict_test` 与 `readict_dev` 执行（开发库于 2026-11-23 经用户批准执行：首次迁移 1 个、二次启动 0 个，既有词典／音频计数不变）。

```powershell
# backend/：普通单测与真实 MySQL 集成。集成前加载 test 单一环境凭据并设置私有存储根。
$env:READICT_BOOK_STORAGE_ROOT = '<仓库>\.local\tmp\it-books\readict_test'
mvn test
mvn -Pmysql-it verify
# frontend/：npm ci、lint、test、build
```

接口（均需 Session；变更需 CSRF；上传与删除需 `Idempotency-Key`）：`GET /api/v1/books`、`POST /api/v1/books/imports`、`GET /api/v1/books/imports/{id}`、`GET /api/v1/books/{id}`、`DELETE /api/v1/books/{id}`、`GET /api/v1/books/{id}/cover`、`GET /api/v1/books/{id}/reader-manifest`、`GET /api/v1/books/{id}/artifacts/{artifactId}/epub`、`GET .../text-index?spineHref=`。

不变量：READY 必须对应已发布且摘要一致的产物；同源文件重复导入复用书籍；跨用户资源一律 404；产物无脚本、无外部引用；同一源文件两次处理 `artifactHash` 一致；删除只置 DELETING 并登记待清理，物理回收留给 M08。

限制与未验收项：前端书架页已用 Edge（headless）完成一次自动截图检查（空态、导入进度、完成态、删除确认、390px 单列，截图见实施记录），人工确认仍建议；A03（无封面/无目录）、A05（条目与总量预算）、A07（DTD/XXE）、A11（崩溃接管）、A12（发布后 DB 失败）已有单测或集成覆盖；真实 EPUB、V03 全量恶意矩阵与 M08 清理执行仍待办，详见设计仓库 [M03 实施记录](../readict-design/validation/implementation/m03/2026-11-23-local/README.md)。`artifactId` 下载不支持 Range；阅读器已由 M04 接入，书架“打开”进入真实阅读页。
## M04 本机阅读内核与进度

范围：`/reader/:bookId` 阅读页、epub.js 单页分页、CFI＋quote 恢复、进度保存与冲突、V8 `reading_progress`、`GET/PUT /api/v1/books/{id}/progress` 与书架进度联动。M05 点词查词与 CR-0006 收藏已接入；M07 主动原句与选区翻译已完成本机 MVP（见下文）。

环境：V8 已在 `readict_test` 与 `readict_dev` 执行；dev 于 2026-11-23 经用户批准，首次 1 个、二次启动 0 个迁移，既有词典／音频计数不变。前端依赖 `epubjs@0.3.93`（BSD-2-Clause，包自带 TypeScript 类型），执行 `npm ci` 后生效。

接口：`GET /api/v1/books/{id}/progress` 返回 `{progress:null|...}`；`PUT` body 为 `{expectedVersion,requestId,anchor}`，需 CSRF，成功返回最新进度；409 `PROGRESS_CONFLICT` 附带 `currentVersion` 与 `serverProgress`；422 `ANCHOR_INVALID`；410 `ARTIFACT_REVOKED`。

行为：打开前校验 `artifactHash`（WebCrypto）；恢复顺序为 CFI＋quote 校验 → 同章唯一 quote 回退 → 章节起点并提示，降级不写回旧进度；进度保存 1s 防抖、最小间隔 5s、单标签串行；冲突停止自动覆盖；断网保留本地待同步并在下次打开时补交；删除书时同事务删除进度。

验证：`mvn test` 102 通过；`mvn -Pmysql-it verify` 56 通过（新增 `ReadingProgressIT` 4 项，V8 首次迁移成功、二次启动 0 迁移）；`npm run lint` 0 警告、`npm test` 39 通过、`npm run build` 通过；Edge headless 实跑阅读页（打开、翻页、字号 24、刷新恢复、390px 无横向溢出）见设计仓库 [M04 实施记录](../readict-design/validation/implementation/m04/2026-11-23-local/README.md)。

限制：仅对 Edge/Chromium 给出证据，Firefox/Safari 明确暂不支持；真实大书、跨版式精确恢复、内存／Blob 长期观察未验证；阅读页右栏“收藏”已由 CR-0006 接入；产物下载不支持 Range；阅读页不套用账号页布局。


## CR-0006 查词卡片与单词收藏

查词卡片按 OALD10 后端顺序显示规范词性与完整中文义项，默认三组、更多释义在固定位置的卡片内向下展开并内部滚动；标题使用 lemma，仅真实词形变化显示原文词形。点击父页面或 EPUB iframe 空白关闭，卡内操作、Esc、X 保留。

收藏为两态：未收藏／已收藏；首次收藏只保存当前经来源校验的一句附属例句，跨书／跨句再次遇到同 lemma 不追加、不覆盖首义快照；再次点击直接取消整个单词及附属例句，无二次确认。`/favorites` 为紧凑单词列表，最多三组（窄屏两组）释义、真实音标、独立发音、详情和直接取消；详情显示完整真实释义、全部历史附属例句和静态书名，不提供原文跳转、句子视图或语境计数。

接口：`GET /api/v1/favorites`（仅 `view=words`）、`/state`、`/stats`、`/sources`、`/{id}`、`/{id}/pronunciations`，`POST /favorites`，`DELETE /favorites/{id}`；`POST /favorites/state-source` 仅用于词典不可用时可靠识别已有主体。保存需 `Idempotency-Key`，旧回执重放不复活已取消收藏。所有接口需要 Session，变更需 CSRF，响应 no-store。

V10 将 `favorite_word_context` 定位列删除，仅保留句子、词面、句内偏移、书名快照和翻译占位；历史主体、例句、书名、偏移与回执保留。V1～V9 不修改；本次只迁移 `readict_test`（首次 V10 成功），`readict_dev` 仍为 V9，未经批准不迁移。真实数据库测试用 `mvn -Pmysql-it verify`；普通 `mvn test` 不连接数据库。

登录、注册、找回密码默认手机号且手机号在第一位；邮箱切换、+86 规范化、密码和恢复契约不变。详细记录见 [CR-0006 验证记录](../readict-design/validation/implementation/cr-0006/2026-11-28/README.md)。


## M07 主动原句与选区翻译

点词保持本地词典、录音和两态收藏；词典卡片可主动“翻译原句”。直接选择连续英文短语、从句或句子可打开独立翻译浮层，点击后才外发，翻译不产生收藏。上限1000 Unicode字符、2000 UTF-16单元、16个同章连续正文块；跨块使用LF，不支持跨iframe、隐藏页面或任意文本输入。

后端新增 `POST /api/v1/translations`（Session、CSRF、UUID Idempotency-Key），通过Java调用百炼 `qwen-mt-flash`；前端不持密钥。默认 `READICT_TRANSLATION_ENABLED=false`、`READICT_TRANSLATION_PERSIST_RESULTS=false`，缺配置只使翻译不可用。已有 `DASHSCOPE_API_KEY`、`BAILIAN_BASE_URL` 只在后端读取，不打印、不放VITE变量。基础地址要求官方HTTPS百炼兼容路径 `/compatible-mode/v1`。

**数据库：M07首次验收时V11仅在readict_test验证；2026-11-30用户另行授权后，本机readict_dev已迁移到V11并启用即时翻译，见[开发环境应用记录](../readict-design/validation/implementation/m07/2026-11-30-dev/README.md)。** 仓库dev配置的默认Flyway目标仍为10，其他环境迁移仍需各自授权。本机忽略目录的环境加载脚本在dev时设置 `READICT_DEV_FLYWAY_TARGET=11`、`READICT_TRANSLATION_ENABLED=true`、`READICT_TRANSLATION_PERSIST_RESULTS=false`，加载test时关闭翻译和持久化。保持翻译关闭时不访问V11表，原有业务仍可运行。

独立测试服务沿用 `. .\.local\Load-LocalEnvironment.ps1 test`，采用独立端口、私有存储末级目录 `readict_test`，先核验连接库；真实外呼必须显式设置 `READICT_TRANSLATION_ENABLED=true`。持久缓存及首次收藏译文快照仅在有权处理/保存时启用；本轮批准仅限测试库自编语料，验证后清理。默认即时模式只保留用户隔离的5分钟有界内存结果及不含正文的24小时回执。同key查询结果不会自动重发；UNKNOWN/EXPIRED需用户明确确认新请求，取消不能保证云端未计费。

验证：前端 `npm run lint`、`npm test`、`npm run build`；后端 `mvn test` 及 test环境 `mvn -Pmysql-it '-Dit.test=TranslationIT,FavoriteIT' verify`。普通测试不调用云API；`QwenLiveTest`仅在显式 `READICT_M07_LIVE_SMOKE=true` 时执行2次自编语料外呼，默认跳过，不要无预算重复执行。

本轮真实调用5次，未重做模型选型；实现、数据库状态、截图与未验证项见 [M07实施报告](../readict-design/validation/implementation/m07/2026-11-30/README.md)。原句译文仅在首次收藏、完整句子及授权持久化条件下可随例句保存；不自动补写旧收藏，不新增句子收藏或已删除的定位字段。

## UX-U04 查词与翻译卡片视觉优化

正式前端卡片采用更大的字号、520px桌面宽度、紧凑英美发音与右上角收藏；保持原生释义顺序、默认三组及准确的更多数量。原文与主动翻译结果放在同一模块，独立选区卡片共享视觉规范；窄屏保留16px边距，展开与译文返回使用内部滚动并保持首次定位。

仅调整前端呈现与卡片布局，不修改后端、数据库、正文索引或请求控制。前端lint、84项测试、build通过；本机真实书籍查词、音频、收藏及两次主动翻译预览见 [UX-U04实施与视觉评审记录](../readict-design/validation/implementation/ux-u04/2026-11-30/README.md)。当前状态为**待用户视觉评审**。

根据后续反馈，已统一简洁词性缩写、去除语法附加信息和未知横杠，将查词词性列收紧至44px/8px；收藏列表与详情同步简化。86项前端测试、lint及build通过，本次无翻译调用；见[词性与间距修正记录](../readict-design/validation/implementation/ux-u04/2026-11-30-pos-fix/README.md)。

当前最终排版按后续预览确认改为每条释义显示词性、取消额外编号、32px/8px Grid及连续词性组间距，展开按钮位于全部可见释义底部，收藏详情同步。按用户要求移除翻译外发说明，仍仅点击按钮发送翻译请求；86项测试、lint、build通过，见[释义排版最终记录](../readict-design/validation/implementation/ux-u04/2026-11-30-final/README.md)。

## UX-U05 收藏词汇库与例句主动翻译

收藏列表取消关键词搜索，只显示单词、前两条真实义项摘要、快捷发音和详情入口；保留来源、最近/最早排序、游标分页和全库总数。详情按容器宽度1080px切换非模态右侧面板与窄屏弹窗，保留完整逐条词性释义、音标、录音、例句及取消收藏。

`GET /api/v1/favorites` 兼容缺省/空 `q`，非空返回400；旧非搜索游标保持兼容。`POST /api/v1/translations` 新增 `kind=FAVORITE_EXAMPLE`，请求只包含固定语言及 `favoriteSource:{favoriteId,exampleId}`，不传书籍或正文；需要Session、CSRF和UUID幂等键。服务端从当前用户拥有的例句快照取原文，不要求原书仍存在，返回前复核归属。已有合法译文直接展示，新译文只即时显示，不自动保存到例句；不新增迁移或开启持久化。

验证、真实页面截图、单次供应商外呼及材料缺口见[UX-U05实施记录](../readict-design/validation/implementation/ux-u05/2026-12-01/README.md)。最终视觉待用户评审；测试库音频未配置，不将错误分支检查描述为真实录音试听通过。


### M02-Q01 E03 离线身份与映射实验

此项为已结束的 COL 离线实验，相关工具及特殊身份规则已于 R03-04 删除；历史研究保留在[Q01-04 报告](../readict-design/validation/implementation/m02/coverage-q01-04-e03-2026-12-03/README.md)。

诊断额外输出 edges.jsonl 和 resolution-index.jsonl；audit-mappings 使用同一组件索引，额外输出 decisions.jsonl、aliases.jsonl，分别报告解析、身份和映射采用。关系-only组件保留原始证据，不代表已批准独立lemma；待解决的词性/义项范围不能作为全组件映射发布。无正式包、数据库导入或收藏迁移。

### M02-R03-01 OALD10 离线构建

正式离线工具位于 [tools/oald10-import](tools/oald10-import/README.md)，输入已解包 OALD10，固定依赖并生成新版数据包；提供 Python 自校验、独立 Java 测试校验和冻结样本验证。不连接数据库，不导入或激活数据集，不清理收藏；Java 生产查询及正式 dev 切换已在 R03-02—04 完成，旧 COL 入口已删除。实际构建、质量数据和限制见[设计仓库执行记录](../readict-design/validation/implementation/m02/oald10-r03/README.md)。


### M02-R03-03 OALD10 界面、收藏与独立音频

查词响应按后端数组顺序保留同一 lemma 的全部独立义项。参考导航可浏览和播放相关词条录音，不提供收藏身份；可信候选缺少回执时只读。收藏详情保留同一主体的全部可信释义，列表仍显示两个，不能通过导航或歧义原文匹配自动取消其他候选的收藏。

音频按自身 manifest 的 `normalizeVersion` 捕获一次快照，包含未配置状态；不再依赖词典的规范化版本。现有 `col-normalize-v1` 只作为已知音频包算法标识保留。录音格式、音频包与媒体接口不变。

真实 test 应用验收入口为 `backend` 的显式 `Oald10ApplicationIT` 与 `frontend/e2e/oald10.mjs`；需要本机已验证的完整音频包、OALD10 READY 数据集、Playwright 和 Chrome。测试使用新建的私有媒体目录、it_ 账号、合成 EPUB 与独立 Vite 端口，核对数据库身份及 CAS 后恢复活动指针。普通测试不运行它、不调用外部模型。实际结果、参数、环境边界及 R03-04 条件见[执行记录](../readict-design/validation/implementation/m02/oald10-r03/r03-03/README.md)。本阶段不执行 dev 切换和历史数据清理。
