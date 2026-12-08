# DataRoom 二次开发版

面向技术开发人员维护的数据可视化与 AI 辅助开发项目，用于通过 MCP、内置智能体和 JavaScript 创建、修改及复用看板。

仓库：[6Yolo6/dataroom](https://github.com/6Yolo6/dataroom)，日常开发分支为 `main`。

## 定制功能

- 原生 Responses API 适配，同时支持 Chat Completions 和 DashScope。
- 网页管理多个模型源：独立配置协议、API 地址、模型 ID、Key、显示名称和默认来源。
- 显示名称支持添加来源后缀，同一模型的不同 API 源可分别选择。
- 新建智能体任务时选择模型源，已有任务绑定创建时的来源及配置快照。
- API Key 在服务端使用 AES-GCM 加密保存，网页不回显，编辑时留空保留原值。
- 管理员维护模型源，开发者使用启用的来源。
- Responses 调用失败时展示脱敏错误信息和请求追踪 ID，失败响应中的工具调用不会执行。
- 独立 AgentScope 兼容模块，隔离 Schema、MCP 依赖冲突。

当前定制交付版本为 **1.0.3**，Maven 与前端包版本为 `3.5.0`。

## 获取与构建

```sh
git clone https://github.com/6Yolo6/dataroom.git
cd dataroom
```

后端使用 JDK 21，在仓库根目录执行：

```sh
mvn -pl dataRoomServer -am verify
```

前端使用 Node.js 22.12 或以上，在 `dataRoomFront` 目录执行：

```sh
npm install
npm run build
```

构建产物为 `dataRoomServer/target/dataRoomServer.jar` 和 `dataRoomFront/front/`。升级时同时部署前后端，配置与数据目录沿用目标环境设置。详细步骤见[二次开发说明](CUSTOMIZATION.md)。

## 模型源配置

在服务端启用 `dataroom.agent.enabled`，管理员登录后进入“控制台 → 模型源配置”，也可从智能体右上角“模型配置”进入。

填写显示名称、协议、模型 ID、API 地址和 Key 后保存。日常配置立即生效，无须在 Shell 输入 Key 或重启服务。切换模型源时新建任务，并在输入框右下角选择来源。

模型源存储目录由 `dataroom.agent.model-store-dir` 指定，须位于 Agent 工作区之外。目录中的 `sources.json` 与 `master.key` 应共同备份，不加入 Git、模板或交接包。

内置智能体暂未接通图片和文件上传；参考图需求通过支持视觉输入的外部客户端与 MCP 完成。

## 定制验收截图

以下截图来自本地定制版本的浏览器验收，图片文件位于 `doc/image/custom/`。模型源配置与错误诊断截图使用本机模拟源，展示配置和诊断效果。

### 多模型源配置与错误诊断

模型源页面支持自定义显示名称、独立模型 ID、多个 API 来源和默认来源。错误面板展示脱敏的上游错误字段与本机追踪 ID，便于定位 Responses 调用失败。

![多模型源配置](doc/image/custom/model-source-settings.png)

![Responses 错误诊断](doc/image/custom/agent-error-diagnostics.png)

### 年度组合图与交互下钻

测试看板基于测试表 `expert_score_detail`，默认展示 2021–2025 年度堆叠柱状图与同比折线。统计口径为评分记录数 `COUNT(*)`。点击类别进入分支，再点击分支进入子分支；年份范围筛选会同步更新横轴和下钻结果。

![年度堆叠柱状图与折线图](doc/image/custom/overview.png)

![年份范围筛选](doc/image/custom/range-2022-2024.png)

![类别下钻到分支](doc/image/custom/project-branches.png)

![分支下钻到子分支](doc/image/custom/patent-depth3.png)

组合图由原生 `DrEcharts` 组件承载，其他原生组件仍可在设计器中继续编辑。

![原生组件设计器](doc/image/custom/native-designer.png)

## 项目文档

- [二次开发说明：构建、配置、存储与验证](CUSTOMIZATION.md)
- [定制版本更新记录](CHANGELOG.md)
- [前端开发说明](dataRoomFront/README.md)
- [AgentScope 依赖兼容说明](dataRoom-agent-compat/README.md)

许可证：[Apache License 2.0](LICENSE)。

官方文档：https://www.yuque.com/gc-starter/dataroom-plus/start
