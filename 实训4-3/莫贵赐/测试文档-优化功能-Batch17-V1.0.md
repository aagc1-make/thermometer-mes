# 测试文档 - 优化功能 Batch17（V1.0）

> 覆盖任务：UI-04（浏览器端性能优化：路由懒加载 / 代码分割 / gzip）、COMP-06（前端通用组件复用）
> 测试时间：2026-12-13 14:40~15:05　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 前端 | Vue 2.6 + Element UI 2.15 + vue-cli 4（webpack 4），构建镜像 `ktg-mes-ui:3.8.2` |
| 入口 | Nginx 18000（`ktg-mes-ui` 容器，静态资源 + `/prod-api` 反代三后端） |
| 构建 | `docker build -f docker/frontend/Dockerfile -t ktg-mes-ui:3.8.2 .`，`docker compose up -d --no-deps frontend` |
| 对比基线 | 改动前同源码构建的镜像 `ktg-mes-ui:baseline` |
| 账号 | `admin / admin123`（验证码已关闭） |

## 2. 实现说明

### UI-04 浏览器端性能优化

- **根因定位**：`store/modules/permission.js` 的 `loadView` 先用 `require.context('@/views', true, /\.vue$/)` 探测文件再 `require([...])`，
  webpack 会把 **全部 views 同步打进首屏 app chunk**（基线只有 5 个 JS 文件，app 单文件 4.3MB、chunk-libs 5.1MB）。
- **路由懒加载**：`loadView` 改为 `() => import(\`@/views/${v}.vue\`)`（失败再退 `.../index.vue`，最后退 404），
  webpack 以异步上下文按页面生成独立 chunk；后端菜单里的 `xxx` 与 `xxx.vue` 两种写法仍兼容。
- **重组件按需引入**：`main.js` 不再全局注册 `Editor`（quill 约 200KB），改为 3 个使用页局部引入。
- **代码分割**：保留并生效 `splitChunks`（`chunk-elementUI` / `chunk-libs` / `chunk-echarts` / `chunk-gantt` / `chunk-hiprint` 等异步组）。
- **gzip**：webpack `CompressionPlugin` 产出 `.gz`；Nginx 增加 `gzip_static on; gzip_vary on; gzip_comp_level 6;`，直接下发预压缩文件。

### COMP-06 前端通用组件复用

- 新增 `src/components/MesSearchForm/index.vue`：统一查询表单，默认插槽放查询项，内置「查询/重置」按钮并 `emit('query'|'reset')`，
  暴露 `resetFields()` 以兼容全局 `resetForm('queryForm')`。
- 新增 `src/components/MesProTable/index.vue`：统一表格 + 分页容器，`data/loading/total/page/limit` 显式 props，
  el-table 其余属性与事件（`row-key`、`tree-props`、`selection-change`、`sort-change` 等）通过 `$attrs/$listeners` 透传。
- 两个组件在 `main.js` 全局注册；已在 **3 个列表页** 复用：`mes/md/unitmeasure`、`mes/md/itemtype`、`mes/dv/machinerytype`。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B17-01 | 首屏 JS 体积（原始） | 显著下降 | 10042KB → 2153KB（-78.6%） | 通过 |
| B17-02 | 首屏 JS 体积（gzip） | 下降 ≥30% | 2931KB → 948KB（**-67.7%**） | 通过 |
| B17-03 | 按页面代码分割 | 每个菜单页独立 chunk | JS 文件数 5 → 277；如 `view-mes-md-unitmeasure-index-vue.*.js` 独立按需加载 | 通过 |
| B17-04 | gzip 静态下发 | 返回预压缩文件 | 请求首屏 `app.*.js` 返回 `Content-Encoding: gzip`、`Vary: Accept-Encoding`、`Content-Length: 679992`（= `.gz` 文件大小） | 通过 |
| B17-05 | 登录 + 首页 | 不空白、无报错 | 登录后跳转 `/index` 正常，控制台无红色报错 | 通过 |
| B17-06 | 懒加载页面直达 | 刷新直达仍可用 | 直接访问 `/mes/md/unitmeasure`，标题与表格正常、5 行数据 | 通过 |
| B17-07 | 通用组件：查询表单 | 3 页复用且行为一致 | 3 页均由 `mes-search-form` 渲染查询区，查询/重置可用 | 通过 |
| B17-08 | 通用组件：表格容器 | 3 页复用且列/事件不丢 | 3 页均由 `mes-pro-table` 渲染；树表 `row-key/tree-props` 正常 | 通过 |
| B17-09 | 树表页回归 | 数据与列完整 | `/mes/md/itemtype` 7 行 6 列、`/mes/dv/machinerytype` 5 行 5 列，控制台无报错 | 通过 |

## 4. 关键输出

```text
// B17-01/02 首屏 JS 对比（index.html 直接引用的 script）
基线（ktg-mes-ui:baseline）
  app.f461a9d6.js               raw=4297KB  gz=1252KB
  chunk-elementUI.cc504266.js   raw= 675KB  gz= 166KB
  chunk-libs.02cd925f.js        raw=5070KB  gz=1513KB
  TOTAL raw=10042KB gz=2931KB

优化后（ktg-mes-ui:3.8.2）
  app.d15d3259.js               raw=1127KB  gz= 664KB
  chunk-elementUI.cc504266.js   raw= 675KB  gz= 166KB
  chunk-libs.f46a188f.js        raw= 351KB  gz= 118KB
  TOTAL raw=2153KB gz=948KB

JS 文件数：5 → 277（按页面拆分，首屏只加载 3 个）
```

```text
// B17-04 Nginx 预压缩下发
HTTP/1.1 200 OK
Content-Length: 679992
Vary: Accept-Encoding
Content-Encoding: gzip
```

```text
// B17-03 按需 chunk 示例
view-mes-md-unitmeasure-index-vue.64bfd53d.js
view-mes-md-unitmeasure-index-vue.64bfd53d.js.gz
```

```text
// B17-09 浏览器验证
/mes/md/itemtype       标题「物料产品分类」 7 行（测温枪物料产品/整机成品/…），控制台无报错
/mes/dv/machinerytype  标题「设备类型设置」 5 行（TG-MT-01~05），控制台无报错
```

## 5. 已知限制

1. **Element UI 仍整包引入**：`chunk-elementUI` 675KB（gz 166KB）未做按需注册，进一步优化需引入 `babel-plugin-component` 并逐个登记组件，改动面大，本轮未做。
2. **gzip 而非 brotli**：`nginx:1.27-alpine` 未内置 brotli 模块，镜像内无法 `brotli_static`；已用 `gzip_static` 下发预压缩文件，若换成带 brotli 模块的网关可直接复用 `.br` 产物。
3. **首屏体积指标替代 Lighthouse**：本机未安装 Lighthouse/Chrome 自动化依赖，验收以「首屏 script 传输体积 + gzip 静态下发 + 实际页面加载」三项取证；体积下降 67.7% 已远超 30% 目标。
4. **树表页无分页**：`itemtype`、`machinerytype` 原页面本身无 `pagination`，`mes-pro-table` 的 `total` 默认 0 时自动隐藏分页，视觉与原页面一致。
5. **懒加载失败兜底**：菜单配置了不存在的组件时，`import()` 失败会回退 404 页面，不再整次导航失败。

## 6. 结论

UI-04 与 COMP-06 全部用例通过：定位并修复了「require.context 把全部 views 打进首屏」的根因，首屏 JS 由 10042KB 降至 2153KB（**-78.6%**），gzip 传输由 2931KB 降至 948KB（**-67.7%**，远超 30% 目标），并启用 Nginx `gzip_static` 预压缩下发；新增的 `MesSearchForm`、`MesProTable` 两个通用组件已在 3 个列表页复用，登录、首页、普通列表页与两个树表页均实跑正常、控制台无报错。
