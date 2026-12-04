# COL 离线转换工具

## E01 引用作用域实验（Q01-02）

默认仍是 r4。仅 `diagnose`／`trace` 支持 `--experiment e01`，标记 `col-extract-r4-e01`；convert／validate 拒绝实验参数，不能发布或导入实验输出。示例：

```powershell
node --max-old-space-size=512 src/cli.mjs diagnose --experiment e01 --mdx <MDX> --out <全新实验目录>
npm run trace -- --experiment e01 --mdx <MDX> --words-file <词表> --diagnostic <实验目录> --bundle <旧r4包> --out <全新追踪目录>
npm run audit:mappings -- --diagnostic <r4或E01诊断目录> --out <全新映射审计目录>
```

E01只把有可靠DOM证据、且所属组件已有独立义项的短语导航从必要依赖中移出；保留链接分支、原文位置及警告。不确定的SEE仍为UNKNOWN且必需校验，不因kind=SEE便宣称其语义作用已确定。纯跳转／明确关系继续严格；整源隔离、分段、子词身份不变。实际scope、required、scopeRuleId及证据位于实验references；明确词形仍采用原EXPLICIT_INFLECTION说明，在实验trace中补充INFLECTION作用域及解析结果。

trace将旧r4包标为comparisonOnly，成功记录的导航警告不显示为必要引用失败。映射审计复用正式转换的同一计算函数，但只输出诊断文件；targetComponentKey是源组件坐标，不是可导入entryId，不生成manifest。所有结果均为diagnosticOnly、releaseEligible=false，不能把离线覆盖投影当作活动数据库查询。全量HTML／释义和审计文件仍只留本机忽略目录。

## E02 中文边界与子词条实验（Q01-03）

`diagnose`／`trace` 增加 `--experiment e02`（独立E02）及 `--experiment e01-e02`（组合）。分别标记 `col-extract-r4-e02`、`col-extract-r4-e01-e02`；仅组合模式启用E01导航作用域。默认r4和独立E01保留原输出；正式convert／validate拒绝所有实验参数。

E02只补充原规则未解析的边界：完整英文句后、与中文相接的平衡英文括注；以及有显式引用目标佐证的整段拉丁词形中文说明。保留括注及词形，不按首个汉字截取。英文有“of .”等缺口时继续隔离，不用中文补原型；纯数字不作为中文义项。新增关系断言仅为证据，不能自动扩展词形映射。

未知子词头会阻断其后的归属，直到可靠主／子头或新区域重新锚定；major边界不清除未知状态。子词不继承主词IPA或lemma。整记录采用策略不变，实验文件不能导入。trace保留安全文本节点范围和DECODED_COMPACT_BODY偏移，实体解码后的字符位置不是原HTML偏移。详细结果与源风险见设计仓库Q01-03报告。

## 缺词追踪（Q01-01，只读诊断）

`npm run trace -- --mdx <MDX> --words-file <UTF-8词表> --diagnostic <r4诊断目录> --bundle <r4正式包> --out <全新目录>`。
词表每行一词（最多1000词／128KiB），保留重复输入；diagnostic、bundle 可省略，缺少的层标 NOT_CHECKED。trace 完整扫描物理源、结构候选与词形表，保存各分支依赖、源位置、局部和最终处置、正式包命中及失败阶段。sources 中的 HTML／JSON 含商业词典原文，只能留忽略目录；trace-summary、structure-signatures、dependency-paths 也应审查脱敏后才归档。源码正式提取／采用规则不变。

Java 工具新增只读命令：`java -jar <dictionary-tool.jar> query --words-file <词表> --spring.profiles.active=dev`（或 test）。复用受限本机配置，明确配置数据库账号；不加载 Flyway、导入器、Web、Session 或后台任务。Connector/J 将连接设为只读，查询事务验证 MySQL `@@transaction_read_only=1`，REPEATABLE READ 固定活动快照；只输出身份、计数和摘要，不输出释义。标准日志后 `QUERY_RESULT=` 行为 JSON 证据，退出0表示完成；未配置／连接失败退出4。查询前后活动指针变化也退出4，需重新诊断。不能用 import／activate 代替 query。

固定50词与实际数据集变化应逐项比较。当前 Provider 比历史 r4 多输出 sourceOrdinal，query 同时输出 resultHash 和去除此新增字段的 legacyR4Hash，避免将 DTO 扩展误判为内容变化。trace 结构统计是候选而非质量批准：issue × signature 表示同源共现，不代表每个段落均引发该错误。详细执行与限制见设计仓库 Q01-01 报告。

Node 24，ESM，js-mdict 6.0.6、parse5 8.0.0。当前规则 col-extract-r4，转换器 readict-col-converter-4。正式convert入口固定V8堆上限512MiB；直接运行CLI时同样使用 `node --max-old-space-size=512 src/cli.mjs convert ...`，RSS总预算仍为1GiB。运行前在本目录执行 `npm ci`；正式自建夹具测试入口为 `npm test`。

```powershell
npm run inspect -- --mdx <源MDX> --mdd <源MDD>
npm run diagnose -- --mdx <源MDX> --out <新诊断目录>
npm run convert -- --mdx <源MDX> --mdd <源MDD> --out <新数据包目录> --dataset-version col-local-mvp-1
npm run validate -- --bundle <数据包目录> --allow-local-mvp
```

尖括号是路径占位，需要替换。输出目录不得存在；失败的 `.partial` 目录不能导入，不能直接改名伪装完成。完整转换同时在包外保留同名 `.diagnostic` 目录，不提交全文或诊断内容。诊断退出3；输入／文件错误退出2；成功校验退出0。

LOCAL_MVP 使用当前 COL 可安全提取的子集，保留全源处置和错误清单；不补词、不补写原文。必要区域错误仍整源隔离。see also／compare 非根附加目标失效只记警告，不连带删除独立释义；跳转／必要关系维持严格检查。完整 source pattern 列表和明确说明可以生成带证据的映射，不根据索引差异、删词尾或相邻词猜原型。

正式包为 readict-col-bundle-2，诊断仍为 readict-col-extraction-diagnostic-2。诊断固定 diagnosticOnly=true、releaseEligible=false，永远不可导入。LOCAL_MVP 正式包 diagnosticOnly=false，但完整质量 releaseEligible 仍为 false；显式 --allow-local-mvp 只允许采用该范围，不绕过摘要、身份、计数、引用、安全及预算检查。localMvpEligible 表示机器校验范围；源文对照抽查结果另归设计仓库，不等于全词典准确率。

身份采用 entry-v2／sense-v1、规范化 col-normalize-v1。主组件为0，子组件独立，不继承主词 IPA 或 lemma；保留标签、说明、引用和 UTF-16 源位置。UTF-8 无BOM、LF；单源2MiB、单行512KiB、Node RSS目标1GiB、完整包1GiB。脚本、远程资源和例句子树不执行／不进入释义。

原始词典、产物与秘密仅留本机忽略目录。软件许可和词典数据权利分别记录；当前 UNVERIFIED，快照及分发 false。Java 导入与查询运行方式见应用根 README；详细设计和验收见平级设计仓库 M02 记录。

## 独立发音库

音频与 COL 文字包独立。使用同一工具、`sound-map-v3` 和 `readict-audio-converter-4`，不在线补录或猜测原型。配置 JSON 仅存本机，字段为 `mdx`、`mdd`、`icons`、`ffmpeg`、`ffprobe` 的绝对路径；分别指向 Sound.mdx、Sound_us_uk.mdd、sound.mdd 和便携工具。不得提交源文件、工具二进制、私有音频或配置。

```powershell
npm run audio:inspect -- --config <本机配置JSON> --out <全新检查目录>
npm run audio:convert -- --config <本机配置JSON> --inspection <检查目录> --out <全新音频包目录> --allow-local-subset
# 中断后保留同一输入、配置、检查目录和输出参数，并显式增加 --resume。
npm run audio:validate -- --bundle <完成的音频包目录> --allow-local-subset
```

`--allow-local-subset` 采用用户允许的本机可用录音子集。只允许有明确摘要与位置的源格式、PCM、信号或转码质量缺陷隔离；进程失败、超时、路径、完整性和计数错误仍阻断。不放宽每条录音门槛，映射不返回隔离资源。默认校验完整范围，LOCAL_MVP 包必须显式允许。技术可用、完整音源、人工试听和数据权利分别记录；本机技术可用不代表发布授权。

包为 `readict-audio-bundle-1`，包含 manifest、assets、mappings、issues、quality、dispositions 与摘要寻址 media。临时 `.partial` 永远不可导入；成功后 checkpoint 保留在包外用于核查。两路有界 FFmpeg 进程，各次调用显式独立映射输入与输出，不拼接录音；每次调用30秒超时，失败回到单资源诊断。每条源和目标均解码检查信号、时长及格式。统一 `npm test` 同时执行文字与音频测试；合成媒体字节夹具只验证传输与身份，不作为实际播放或人工试听证据。

映射审计的 `identity-warnings.json` 单列根部 SEE 跳转的身份风险：目标存在不等于 lemma 等价。警告不改变现有映射算法或候选数量；E01 新增映射仍需独立语义审核，不能据此发布或导入。

## DEV1 身份与义项作用域诊断

新增模式 `e01-e02-e03-scope`，规则版本 `col-extract-r5-identity-scope-1-dev1`。仅用于 diagnose、trace、audit-mappings 和离线 coverage；convert 不接受该模式。旧六种模式保持原行为。此模式保留原 Sense 序号，输出 INDEPENDENT、RELATION_ONLY、UNRESOLVED；未确定内容继续整源阻断，附加导航在必要引用固定点之前判定，不采用 PARTIAL_ENTRY。

从仓库根目录运行（目录占位须替换为全新本机忽略目录）：

```powershell
node --max-old-space-size=512 tools/dictionary-import/src/cli.mjs diagnose --mdx <MDX> --experiment e01-e02-e03-scope --out <诊断目录>
node --max-old-space-size=512 tools/dictionary-import/src/cli.mjs audit-mappings --diagnostic <诊断目录> --out <映射目录>
node --max-old-space-size=512 tools/dictionary-import/src/cli.mjs coverage --evaluation-manifest <本机评估清单> --diagnostic <诊断目录> --mappings <映射目录> --out <覆盖目录>
```

诊断退出3是正常完成但不可发布；审计和覆盖成功退出0。所有结果固定 diagnosticOnly=true、releaseEligible=false；失败保留 `.partial`，不得用于后续投影。映射行使用目标 componentKey 和局部 pN Sense 键，包含显式非空 scope、claims 及 UTF16 源证据；ENTRY_ALL 也列出全部获证独立义项。不能证明的比较级、缩约及别名路径继续待定，同形关系仅留证据，不生成自重定向。审计逐条流式写 decisions.jsonl，拒绝摘要通过该文件复核，避免重复保留全量决策图。

coverage 清单 schemaVersion 为 `readict-coverage-evaluation-1`，sampleSize 固定2000；corpora 至少3项，各项包含 corpusId、sourceSha256、index、indexSha256。index 路径相对清单，须为未修改 M03 `readict-text-index-1`／`epub-safe-v1`／`segment-rules-v1` 产物。失败材料用 status=FAILED、reason 和 sourceSha256 显式登记，不虚构分母。evaluationCatalog 及其 SHA256 指向预先冻结的来源证据类别对象（查询键到 LEMMA／FORM／SPELLING_VARIANT／CONTRACTION／MULTI_ROLE／UNRESOLVED），不得只以新规则采用集合定义分类。可选 baselines 数组各项指定 name、diagnostic、mappings，比较输入必须是同一 MDX。dev1 名称保留给当前投影。

工具直接复用阅读器 wordAt 与 col-normalize-v1，校验块 UTF16 长度、文本哈希、索引哈希和字典输入前后指纹。在加载词典前按成功语料频次、UTF8 字节序冻结2000键；全语料 unique／weighted 结果仍覆盖全部查询键。结构命中、独立释义命中和关系说明可展示分别统计。allTokenUnits 包括可选英文词段及非空白的非词字符段；不是语言学分词准确率。正文、个人路径、索引与完整流水只留本机；提交频率键、摘要、源坐标、差异和报告。

这不是正式 Node／Java 双校验或 Provider 实现。具体质量缺口及是否允许进入 DEV2，以设计仓库对应 DEV1 执行报告为准；增加命中或减少歧义不能代替语义审核。

## DEV1-R1 完整记录与严格局部诊断

新增 `--experiment e01-e02-e03-scope-r1`（`col-extract-r5-identity-scope-2-dev1-r1`）和 `e01-e02-e03-scope-r1-partial`（独立 `-partial` 版本）。沿用上面的 diagnose → audit-mappings → coverage 入口，各步使用全新目录、512MiB 堆；诊断正常退出3。旧六模式和原 DEV1 保留原输出。新模式仍只用于诊断，正式 convert/validate 不接受这些实验参数。

R1 的目标交叉证据和局部依赖必须走完整诊断流水，CLI不支持用R1 trace替代此流程；旧trace入口及预算保持不变。

R1 以完整句、结构括注、明确数字定义、词形关系与目标词形表交叉证据修复边界和角色。英文目标缺失的屈折说明必须保留源缺陷，并由完整中文关系与实际目标词形表共同支持；其他缺失展开继续隔离。比较级必须有归属明确的词形表及具体义项的分级、标量定义或该义项自己的程度用例，不能从其他段落借用例证。用例只提供定位证据，不输出用例正文。`THIRD_PERSON` 仅表示现在时第三人称单数；其他人称、数和时态限制保留原文及坐标，`SOURCE_LISTED_FORM` 不暗示第三人称或名词复数。

映射决策增加本次尝试的 `validProofCount`、`newClaimCount`、`contribution`、`identityStatus` 和 `scopeStatus`；已有映射不能授权没有当前证明的尝试。`statistics.attemptStates` 区分 ACCEPTED/PENDING/EVIDENCE_ONLY；旧的 formPending 为全部未采用尝试，包含 EVIDENCE_ONLY，不能当作未确定身份数量。identity-warnings 与逐决策同源，身份与范围风险分别统计。

局部实验保留完整模式全部 FAIL、错误与隔离记录，另输出 `partial-candidates.jsonl` 及 `partialProjection`。只投影身份、归属、中文边界和词性已证明的独立义项，保持完整解析中的组件键及 pN，不重新编号。源/区域/组件结构和未知归属继续阻断；没有获证目标义项范围的必要引用不能因目标完整可用而放行。当前必要边没有此类范围证明，相关组件继续隔离；不扩展为正式 PARTIAL_ENTRY。

固定复测时，评估清单增加 `frozenFrequency`、`frozenFrequencySha256`，严格比较原2000键的顺序、频次及成功语料索引/源摘要。可用 `roleDiagnostic` 指定历史角色证据目录；历史缺角色时，只按相同源摘要、组件与段落范围、中文摘要和原始词性/标签对应，未匹配记 UNRESOLVED，禁止按 pN 转移角色。带角色的模式使用自己的证据。scope 查询按明确规则版本选择，未知版本拒绝，不按模式名称决定。coverage 额外输出固定50词投影，独立于阅读语料分母；三书和第四本失败材料均保留显式记录。

R1 执行报告与逐键索引位于平级设计仓库 `validation/implementation/m02/coverage-q01-05a-dev1-r1/`。原文、EPUB、正文索引、完整诊断和流水仍只保存在本机忽略目录。
