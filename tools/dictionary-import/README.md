# 独立音频构建工具

此目录仅保留音频工具。COL 词典解析、构建及实验规则已于 R03-04 删除；正式词典使用 [OALD10 工具](../oald10-import/README.md) 与 Java dictionary-tool。

在本目录执行 `npm ci`、`npm test`。音频命令保持原入口：

```powershell
npm run audio:inspect -- --config <本机音频配置> --out <检查目录>
npm run audio:convert -- --config <本机音频配置> --inspection <检查目录> --out <音频包目录>
npm run audio:validate -- --bundle <音频包目录>
```

保留 `js-mdict` 解析适配器、通用 UUID、严格 JSON/JSONL 和 `col-normalize-v1` 规范化，均为现有音频契约依赖。MDX/MDD 读取测试使用自编夹具，不包含真实词典内容。音频数据包、媒体、ID 和规范化版本未改变；正常启动不自动导入或转码。
