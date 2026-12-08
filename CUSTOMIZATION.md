# 二次开发说明

本仓库维护面向技术开发人员的看板与智能体定制实现。当前定制交付版本为 1.0.3，项目 Maven/前端包版本为 3.5.0。

## 本次新增

- 原生 Responses API 模型适配，保留 Chat Completions 和 DashScope。
- 网页多模型源管理，支持独立地址、协议、模型 ID、Key、自定义显示名称与默认来源。
- 新建智能体任务选择来源；已有任务绑定原来源和配置快照。停用或删除来源阻止后续调用。
- Key 在服务端使用 AES-GCM 加密保存，不在配置接口回显。编辑时留空保留原 Key。
- Responses 错误保留脱敏 code、message、param、reason、response_id/request_id 和本机 trace_id；失败响应不执行其中的工具调用，不自动重试。
- 独立 AgentScope 兼容模块，隔离应用与 AgentScope 不兼容的 Schema/MCP 依赖。

## 构建

后端使用 JDK 21，在仓库根目录执行：

```sh
mvn -pl dataRoomServer -am verify
```

兼容模块需要先完成打包，不能仅用 reactor test 代替此验证。Windows 构建时不要让运行中的 Java 进程占用输出 JAR；可用独立源码副本构建。

前端使用符合 package.json engines 的 Node.js（建议 22.12 或以上）：

```sh
cd dataRoomFront
npm install
npm run build
```

同时部署后端 JAR 和前端 front 静态目录。模型源页面依赖新的前端与后端接口，不能只替换其中一侧。

## 配置与使用

在服务端启用 Agent，并将模型源目录放在 Agent 工作区之外，例如：

```yaml
dataroom:
  agent:
    enabled: true
    workspace-dir: ./agentWorkspace
    model-store-dir: ./data/agent-models
```

管理员登录控制台的“模型源配置”（前端路由 /dataRoom/console/model-sources），或智能体右上角“模型配置”，新增来源。日常设置无需 Shell 或重启服务。

“显示名称”只用于下拉显示，可以写 gpt-6.1-sol（源 A）等后缀；“模型 ID”是实际发送给服务的模型名称。Responses 协议填写 responses，带末尾 s。输入 API 地址和 Key 后保存，在智能体新任务右下角选择来源。

编辑 Key 留空保留原值。管理员管理来源，开发者使用启用的来源。旧任务未记录来源 ID 时请新建继续。来源持久化不代表原有服务端对话内存会在重启后恢复；历史消息记录仍由原任务模块维护。

来源目录中的 sources.json 与 master.key 需要共同备份，由部署账户的文件权限保护；不要提交到 Git、模板或交接包。丢失加密密钥时不会自动重新生成替代密钥。本功能不新增数据库表。

图片/文件上传入口仍未接通；参考图任务可继续由支持视觉输入的外部客户端通过 MCP 制作。

## 验收截图

浏览器验收截图集中在 `doc/image/custom/`：

- `model-source-settings.png`：多模型源新增、改名和默认来源。
- `agent-error-diagnostics.png`：脱敏错误码、消息、请求 ID 和 trace ID。
- `overview.png`：`expert_score_detail` 的年度堆叠柱状图与折线图。
- `range-2022-2024.png`：年份范围改变后的横轴结果。
- `project-branches.png`、`patent-depth3.png`：类别、分支两级下钻。
- `native-designer.png`：组合图与原生组件在设计器中的编辑状态。

看板截图的统计口径是评分记录数 `COUNT(*)`，不是去重成果数；年度同比按当前下钻层级汇总，上年无数据时显示 `—`。截图使用本机测试库数据，图片中不包含 API Key 或数据库凭据。

## 验证基线

1.0.3 通过 539 项后端测试、前端类型检查和生产构建。本机浏览器验收覆盖双来源新增/编辑/默认设置、改名、独立 Key 路由、会话绑定及错误详情显示。模拟测试未调用付费外部模型；第三方网关的真实兼容性须按其服务实测。

源码不包含本机账号、真实 Key、模型源配置、测试库数据、数据库文件或编译产物。
