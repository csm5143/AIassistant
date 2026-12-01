<div align="center">

# AIassistant

### 个人 AI 助手与版本感知 RAG

围绕自己的资料提问、核对出处、处理文件，并查看每轮任务的执行与用量。

![Java](https://img.shields.io/badge/Java-17-orange)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.4-green)
![Vue](https://img.shields.io/badge/Vue-3-42b883)
![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ed)
![License](https://img.shields.io/badge/License-MIT-blue)

[快速部署](#快速部署) · [核心能力](#核心能力) · [架构](#架构) · [评测与边界](#评测与边界) · [部署指南](docs/public/DEPLOYMENT.md)

</div>

AIassistant 是一个面向个人使用的开源 AI 助手，使用 Java / Spring Boot / LangChain4j 和 Vue 3 构建。上传试卷、讲义、报告或表格后，可以限定回答依据，结合附件与知识库提问，并从引用中核对原文与 PDF 页码。

项目围绕资料变化和任务可追溯性展开。文档更新后可以固定历史版本、查看差异和追溯旧引用。多步问答与文件任务保存检查点，控制台记录模型、嵌入、重排和工具的调用情况。

## 可以这样使用

- 上传一份 PDF，问「这份资料主要讲什么？」或「解释第 3 页的内容」。默认优先读取文字，复杂版面和扫描页可按需补读。
- 上传试卷并选择讲义知识库，问「结合这份试卷和知识库讲义解析第 5 题，标出对应页码」，接着追问某个选项。
- 明确说「只看刚上传的附件」，本轮会限定附件范围；提问「结合附件与知识库」时，分别保留两类出处。
- 在同一逻辑文档下导入新版本，固定旧版本问答，或对比两版原文及变化。可将旧版本重新设为当前版本。
- 当前对话只有一份 PDF 时，说「把这份 PDF 的第 3–5 页导出」。参数明确的提取、拆分和旋转由本机直接执行，成果以可下载卡片交付。

## 核心能力

| 能力 | 已实现内容 |
| --- | --- |
| 流式对话 | 多会话、SSE 回复、停止生成、深浅主题；模型支持时可切换四档思考强度 |
| 附件阅读 | 拖拽图片和文件到聊天框；PDF 优先读取文字层，支持指定页补读、按需增强版面和后续追问；多附件分别返回读取状态和续读位置 |
| 文档解析与索引 | PDF、Office、CSV、Markdown 等资料；PDFBox 文本提取，可选 Docling 版面解析与 RapidOCR；保留页码、来源及解析报告 |
| 混合检索 | pgvector 向量召回 + MySQL ngram 全文检索，结合资料范围过滤、相关性重排与上下文控制 |
| 文档版本 | 独立保存原件、分块和索引；支持固定历史版本问答、全文差异与双侧原文、按需解释、回滚及历史引用追溯；[规则与边界](docs/public/DOCUMENT_VERSIONS.md) |
| 单轮任务路由 | 后端判断普通聊天、附件、知识库、混合问答和文件操作；校验本轮附件与知识库范围，追问沿用来源，并按任务控制调用次数 |
| 引用溯源 | 按回答正文实际引用筛选来源，支持原文查看、页码定位；用户可主动触发引用支持性核验 |
| 可核验统计 | 在完整已解析表格上执行条件筛选、分组、去重及 BigDecimal 十进制聚合，保留行级审计与源文件定位 |
| 聊天记忆 | 当前会话内的事实、版本、来源消息与任务状态；支持查看、修改、删除、清空、暂停及项目范围隔离 |
| 任务恢复 | 保存文档处理进度及可复用结果，记录聊天与工具任务状态、步骤和结果；服务重启后提供手动继续入口 |
| 文件与研究工具 | 资料比较、联网补充、表格分析、图表及报告导出、PDF 操作；多个成果生成完成后统一显示，失败任务保留执行状态 |
| 个人控制台 | 聊天页账户菜单打开弹窗，提供仪表盘、对话日志、工具调用日志、评测看板和 API 配置；单轮详情显示耗时、调用次数及用量上报完整性 |

检索的词项召回由 MySQL ngram 全文索引提供，部分历史字段沿用 `bm25` 命名。

## 架构

```mermaid
flowchart LR
    U[Vue 3 聊天与控制台弹窗] --> N[Nginx / SSE 代理]
    N --> B[Spring Boot / LangChain4j]
    B --> Q[单轮任务与资料范围]
    Q --> C[会话记忆 / 工具执行 / 任务检查点]
    B --> P[文档解析 / 统计审计]
    P -. 可选 .-> D[Docling / RapidOCR]
    B --> M[(MySQL：业务与全文检索)]
    B --> V[(PostgreSQL / pgvector)]
    B --> R[(Redis：令牌状态)]
    B --> F[(运行文件 / 检查点)]
    B -. 配置后启用 .-> L[模型 API / 联网服务]
```

**技术栈**

- **服务端：** Java 17、Spring Boot 3、Spring Security、MyBatis-Plus、LangChain4j、Flyway、JWT。
- **数据层：** MySQL 8、PostgreSQL 16 + pgvector、Redis 7.4。
- **前端：** Vue 3、TypeScript、Vite、Pinia、Element Plus、ECharts。
- **解析：** Apache PDFBox、Apache POI、Tika；可选 Python 3.12、Docling、RapidOCR、FastAPI。
- **交付：** Docker 多阶段构建、Compose、Nginx、JUnit、Node 内置测试。

## 快速部署

需要 Git、Python 3 和支持 Linux 容器的 Docker Compose v2。首次构建需要下载镜像与依赖；基础服务建议预留至少 4 GB 可用内存，增强解析建议 8 GB 或更多，实际需求随资料大小变化。

```bash
git clone https://github.com/csm5143/AIassistant.git
cd AIassistant
python deployment/init-env.py
docker compose --env-file .env.docker up --build -d
```

打开 **http://localhost:8080**。管理员用户名为 `admin`，密码取自本机生成的 `.env.docker` 中 `BOOTSTRAP_ADMIN_PASSWORD`。生成器不会在终端显示密码，也不会覆盖已有配置。

1. 用管理员账户登录，在聊天页左下角菜单打开「控制台 → API 配置」。
2. 配置对话模型的接口地址、模型名称与密钥。也可以在 `.env.docker` 中填写 `DEEPSEEK_KEY`，然后重新创建后端容器。
3. 配置知识库嵌入 API 后再上传资料。默认模板为 `BAAI/bge-m3`、**1024 维**；可以在控制台保存密钥并测试连接。仅更新已选模型的密钥可立即生效。更换模型、地址或维度需重启后端，更换模型或维度还需重新索引并核对向量表维度。
4. 创建知识库并上传自己的资料。仓库不包含用户数据、模型权重或预置知识库。

未配置模型密钥也可以启动并打开控制台；依赖模型的请求需要先完成配置。默认关闭联网搜索与本机文件夹绑定。

完整 Docker 部署通过管理员账户登录。本机直连开发支持免登录模式，需要后端仅监听 `127.0.0.1`、关闭转发头并指定已有管理员身份。配置要求见[部署说明](docs/public/DEPLOYMENT.md#本机直连免登录)。

### 可选：增强 PDF 解析

```bash
docker compose --env-file .env.docker --profile parser up --build -d
```

解析服务首次启动会下载版面、表格与 OCR 模型到独立数据卷，可能耗时较长。基础部署不启动该服务，PDF 文本提取仍可使用 PDFBox；扫描件识别及复杂版面效果取决于可用的解析与视觉配置。

### 可选：绑定本机资料目录

支持 Windows 任意盘符，以及 Linux / macOS 的本机目录。在 `.env.docker` 中设置要绑定的**一个资料目录**，例如：

```dotenv
# Windows 示例；也可使用 Linux 的 /srv/documents 等绝对路径
LOCAL_DOCUMENTS_DIR=D:/documents
```

默认值为 `E:/资源`，可按自己的环境修改。使用 Windows 路径时推荐正斜杠。目录需已存在，且绑定始终为只读；只有执行下方命令才启用，不会自动开放整个磁盘或其他目录。

```bash
docker compose --env-file .env.docker -f compose.yaml -f deployment/compose.local-folders.yaml up -d
```

容器内资料路径为 `/documents`。详见 [部署与备份](docs/public/DEPLOYMENT.md)。

## 评测与边界

最新源码的测试与部署验证记录在[评测说明](docs/public/EVALUATION.md)。后端回归、模型替身验证和真实模型评测各自记录执行日期、样本与适用范围。

| 历史评测场景 | 结果 | 适用范围 |
| --- | --- | --- |
| 长历史下的简单问答成本控制 | 10 题真实 API 对照中，输入 token **17,575 → 4,384，减少 75.1%** | 含合成历史的小样本；不代表所有问题、所有模型或整体延迟 |
| 完整表格统计核对 | 使用 **1,599 行真实 CSV** 与独立计算结果核对 | 验证表格统计与行定位，不等同于所有复杂 PDF 均可正确解析 |

以上为历史评测摘要。当前版本的发布检查与复现命令见[评测说明](docs/public/EVALUATION.md)。

**当前边界**

- 引用出现不自动证明结论成立；支持性核验需用户触发，并可能增加模型调用。
- 统计基于完整的**已解析**表格，源文件漏页、OCR 错误或表格解析缺失仍可能影响结果。
- 记忆限定在当前会话，有容量与检索边界，不承诺无限记忆或跨会话全局记忆。
- 恢复以单后端实例及持久化数据卷为前提；聊天继续可能重新生成未完成部分，外部操作不承诺只执行一次。
- 模型与联网功能会向所配置的外部服务发送必要输入。API 费用由服务商计费，本项目不附带免费额度。
- 默认配置面向本机试用。公网部署前需设置 HTTPS、访问控制与备份策略，参见 [安全说明](SECURITY.md)。

## 项目结构

```text
backend/                 Java 服务、业务模块、数据库迁移与测试
user-frontend/           Vue 对话界面与控制台弹窗
deployment/pdf-parser/   可选 Docling / RapidOCR 服务
deployment/nginx.conf    Web 与流式 API 代理
scripts/                公开发布检查与无模型调用冒烟测试
docs/public/            部署、评测与开发说明
compose.yaml            完整容器部署
```

## 本地开发与贡献

参见 [开发指南](CONTRIBUTING.md)。反馈问题时请提供版本、复现步骤及脱敏日志，不要粘贴密钥或私人资料。

## 许可证

遵循仓库已有的 [MIT License](LICENSE)。第三方组件、模型权重、数据集与模型服务遵循各自许可证及服务条款。
