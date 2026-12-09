# OALD10 正式离线构建工具（R03-01）

本工具只构建和验证文件，不连接 MySQL，不导入或激活词典，不清空收藏。输入为已经解包的 OALD10 Yomitan format 3；不解析 MDX，不调用旧 COL 工具。正式查询和生产 Java 包校验接入属于 R03-02。

## 环境与安装

已验证 Python 3.10.8、JDK 21。运行依赖仅 LemmInflect 0.2.3、NumPy 2.2.6、unicodedata2 15.0.0；不安装 spaCy 或模型。Unicode 数据版本对齐 JDK 21（Unicode 15），避免 Python 3.10 内置 Unicode 14 与 Java 规范化的接受范围不同。小写采用 Python 的 Unicode 默认上下文规则，通过共享样例及全量包的真实 Java 规范化验证，不声称完成所有 Unicode 字符串的穷举证明。

在本目录执行：

```powershell
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements-dev.lock
.venv/Scripts/python -m pip check
.venv/Scripts/python -m pytest tests -q
```

资源摘要固定在 `resource-lock.json`。只枚举锁定逆向词典的 surface，再调用公开 `getAllLemmas`；前向公开 `getAllInflections` 用于对照。资源格式或摘要不同直接拒绝，不能静默使用另一份词库；不调用 OOV API。固定依赖包摘要见 `dependency-artifacts.json`，开发测试依赖与运行依赖分开。

## 可复现命令

以下路径以本目录为基准，输出必须尚不存在，输入和输出可替换为其他显式路径：

```powershell
.venv/Scripts/python cli.py inventory --source ../../../readict-design/dictionary-data/OALD10 --report .local/input-manifest.json
$sourceFingerprint = (Get-Content .local/input-manifest.json -Raw | ConvertFrom-Json).sourceHash
.venv/Scripts/python cli.py build --source ../../../readict-design/dictionary-data/OALD10 --output .local/package-06 --dataset-version 2026.08.23-r03.1 --expected-source-hash $sourceFingerprint --report .local/package-06-summary.json
.venv/Scripts/python cli.py build --source ../../../readict-design/dictionary-data/OALD10 --output .local/package-07 --dataset-version 2026.08.23-r03.1 --expected-source-hash $sourceFingerprint --report .local/package-07-summary.json
.venv/Scripts/python cli.py validate --bundle .local/package-06 --report .local/python-validation.json
.venv/Scripts/python cli.py inspect --bundle .local/package-06
.venv/Scripts/python cli.py verify-morphology --bundle .local/package-06 --report .local/morphology-summary.json
.venv/Scripts/python cli.py evaluate --source ../../../readict-design/dictionary-data/OALD10 --bundle .local/package-06 --frequency ../../../readict-design/validation/implementation/m02/lexical-r02/frequency-freeze.json --samples fixtures/quality-freeze.json --private-output .local/evaluation-final --report .local/coverage-summary.json
```

`evaluate` 的完整候选中文、语料逐项结果仅写入指定的本机目录。公共报告不含完整释义。样本参考答案在新包结果之前冻结；该样本是有意选择的阶段探针，不代表随机总体估计，也不等于人工验收。1000 普通原型、正式 MySQL/HTTP、界面、音频及切换验收留给后续阶段。

独立 Java 校验在应用仓库 `backend` 目录运行，不启动 Spring、不执行 Flyway、不连接数据库：

```powershell
mvn '-Dspring.profiles.active=test' '-Dtest=Oald10OfflineContractTest' '-Doald10.bundle=../tools/oald10-import/.local/package-06' '-Doald10.report=../tools/oald10-import/.local/java-package-06.json' test
```

未提供 `oald10.bundle` 时，全量私有输入测试明确跳过；共享规范化/身份计算、合成包及坏包测试仍执行。生产包导入器没有因此接受新 schema，当前活动词典和收藏不变。

## 契约与身份

`schema.json` 固定字段类型；Python 和独立 Java 校验另行检查跨记录约束。包只有 manifest 和四个 payload，顺序为 entries、senses、forms、quality-report。JSONL 为 UTF-8、无 BOM、LF、结尾 LF、无空行；单行不超过 512 KiB，总包不超过 1 GiB。中文还须满足现有 MySQL TEXT 的 65535 UTF-8 字节限制，不截断。

canonical JSON：紧凑分隔符，Unicode 直接 UTF-8 编码，JSON 控制符/引号/反斜杠标准转义，不转义斜杠，禁止非有限数值。所有身份元组只用数组、字符串、整数，避免对象键序和浮点差异。

- sourceHash：按 UTF-8 文件名排序的 `[[name,sizeBytes,sha256],...]`，只含实际使用的 index、term bank、tag/meta 文件；样式和资源不参与语义构建。`bankRows` 记录源行数并校验 sourceOrdinal。
- identityHash：`[schemaVersion,sourceHash,datasetVersion,converterVersion,normalizationVersion,morphologyVersion,rulesVersion]` 的 SHA256。
- datasetId：identityHash 前 16 字节，置 UUID version=8、variant=RFC4122，沿用现有 DictionaryJson 规则。
- entryId：`["oald10-entry-v1",datasetId,bank,row,ownerPath]`；senseId：`["oald10-sense-v1",entryId,sensePath]`，使用同一 hash/UUID 规则。
- contentHash：四个正式 payload 的 `[[name,sizeBytes,sha256],...]`。manifest 不参与自己的内容哈希；全文件确定性对照仍包含 manifest。

规则、依赖或提取语义改变时必须更新对应版本。构建先写同父目录的临时目录，自校验后发布；既有输出不覆盖，包括同版本的不同内容。失败诊断保留在包外，不发布半成品。构建时间、环境和峰值内存不进入确定性包。

## 提取与关系边界

源行与明确 owner 保留独立记录，不按词头合并 homograph。保留原始义项中文、编号头部定义、真实源顺序和定位；不按分号拆中文。子义项、短语、例句、面板是边界；语法说明和引用不能生成独立中文义项。音标仅在明确 UK/US 前缀下指定口音，否则 unknown；复合或无法判定的词性保留 rawPos 并使用 unknown。

EXACT 通过 entry 的 lemmaKey 表示。INFLECTION 必须有目标真实 POS 相容的证据；原生优先级 10、LemmInflect 20。原始未类型化跳转及不确定原生关系为 NAVIGATION，优先级 30、identityConfirmed=false，只一跳。不存在有效目标的关系不写入 form。明确别名 REDIRECT 为契约保留类型，本版没有经过证明的显式别名提取规则，因此不生成，校验器也不接受无相应证据实现的 REDIRECT。不为扩大覆盖而把普通链接升级为身份。

后续 Provider 必须始终保留精确候选和其他合法原型，普通导航只在需要时作为相关词条补充；不能让导航建立收藏身份。词条保留所有可信义项，当前工具不实现语境首义排序。

完整数据、输入、依赖、审核原文和临时诊断放在忽略目录。合成测试包是自编内容；真实结构抽查只提交定位、摘要和独立评语。阶段结果和已知限制见 [设计仓库 R03 证据](../../../readict-design/validation/implementation/m02/oald10-r03/README.md)。

结构规则 v2 排除源 POS 明确标为 prefix/suffix/combining-form 的附着词条。源包有些后缀直接以 `an`、`able` 等检索键保存，另一些附着形式带连字符，不能仅凭拼写外观判断。普通词自身同名的合法记录仍保留；不更改规范化算法。v1 开发包保留在本机用于诊断，不作为本阶段正式交付。

词形版本 corroborated-v1 只发布逆向 API 与前向非原型屈折标签共同支持的关系，并再按目标真实 POS 过滤。逆向表还包含拼写/词汇变体（例如 real→rial），单凭 getAllLemmas 不能宣称同一词形身份；反向独有边统一排除并报告。这会保留有限缺口，不逐词修补。

结构规则 v3 另外保留顶层 oald-variant 中明确标注的单一名词复数（可带音标），例如原包已经明确提供的 people/person、oxen/ox 关系。复杂、多选或嵌在义项中的变体不推导身份，另记诊断。该修正是在冻结样本的开发验证中发现，因此不声称300项是未用于适配的独立测试集；参考答案未改变。最终正式交付以 v3 的 package-06/07 为准。
