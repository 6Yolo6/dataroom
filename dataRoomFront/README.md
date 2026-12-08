# DataRoom 前端开发

前端使用 Vue 3、TypeScript、Vite、Element Plus 和 ECharts，包含看板设计器、数据管理、智能体对话及模型源配置页面。

## 环境与命令

使用 Node.js 22.12 或以上，在本目录执行：

```sh
npm install
npm run dev
```

开发服务地址以 Vite 启动输出为准。后端默认地址在 `.env.development` 中配置；连接其他实例时使用 `.env.development.local` 覆盖环境变量：

- `VITE_API_BASE_URL`：后端接口根地址，包含部署的 context-path。
- `VITE_RESOURCE_BASE_URL`：素材资源访问地址。
- `VITE_TOKEN_KEY`：需与后端 `dataroom.jwt.tokenKey` 一致。

生产构建和类型检查：

```sh
npm run build
```

构建输出为 `front/`，同时执行 `vue-tsc` 类型检查。单独检查类型可用 `npm run type-check`；`npm run lint` 会检查并自动修复代码。

生产配置位于 `.env.production`，默认使用 `/dataRoom` 接口路径。部署路径有变化时，需同步调整环境变量及服务端静态资源配置。

## 定制入口

| 入口 | 路由 | 源码 |
| --- | --- | --- |
| 内置智能体 | `/dataRoom/agent` | `src/dataRoom/agent-home/` |
| 模型源配置 | `/dataRoom/console/model-sources` | `src/dataRoom/agent-models/index.vue` |

模型源配置仅向管理员开放，开发者可在新建智能体任务时选择已启用的来源。显示名称与模型 ID 独立；修改显示名称不会改变实际请求的模型 ID。

API Key 通过网页提交至后端，不写入前端环境变量。编辑时不回显 Key，留空保留原值。模型源请求失败时，不在浏览器控制台输出包含 Key 的请求配置。

智能体已有任务绑定创建时的来源与配置快照。切换来源应新建任务；图片与文件上传暂未接通。

## 部署

模型源页面依赖本仓库对应的后端接口，升级时同时部署 `front/` 和服务端 JAR。保留静态目录层级，使页面可通过部署实例的 `/dataRoom/static/front/index.html` 入口访问。

[返回项目说明](../README.md) · [二次开发与服务端配置](../CUSTOMIZATION.md)
