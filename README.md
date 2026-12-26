# 电商智能客服 Agent（生产 v2.0）

基于 **Java 17 + Maven** 的电商客服 Agent，支持 **售前咨询、物流查询、退换货申请、政策知识问答**。
v2.0 升级为生产级编排架构：**Workflow 节点图 + ReAct 双引擎、完整 RAG 链路、三层幻觉防御、并发安全设计**。


---

## 1. 功能概览

| 场景 | 链路 | 示例输入 |
|---|---|---|
| 售前咨询 | 意图 → 商品工具直查（不调 LLM）→ 幻觉校验 | "查询iPhone18的价格"、"耳机和键盘哪个便宜" |
| 物流查询 | 意图 → 槽位补全 → 物流工具 | "帮我查下物流" → "10002" |
| 退换货申请 | 核对订单归属 → 补全原因 → 用户确认 → 售后工具 | "我要退货" → "10001" → "不喜欢" → "确认退款" |
| 售后咨询 | 中止待补全的申请 → 只读检索 → 带来源回复 | "退款多久到账"、"质量问题退货运费谁承担" |
| 政策/知识问答 | 意图 → RAG 检索 → 相关度打分 → 带引用回答 | "退货政策是什么"、"发票怎么开" |
| 知识库没有的问题 | RAG 低分 → **工具联查** → 无结果 → 诚实兜底 | "你是什么模型" |
| 退款进度 | 核对归属 → 只读查询售后工单 | "退款进度 10006" |
| 订单自助 | 校验订单状态 → 预览 → 确认时重新核验 | "取消订单 10006" → "确认取消订单" |
| 收货地址 | 校验新地址 → 脱敏预览 → 确认 | "改地址 10006" → "北京市海淀区示例路38号" → "确认改址" |
| 导购 | 场景和预算筛选现货，按标价对比 | "推荐500元以内的办公用品" |
| 转人工 | 登记脱敏工单 → 同会话查询坐席回复 | "转人工" → "人工进度" |

见[演示步骤、坐席操作和用量统计](docs/operations.md)及[售后分流设计与真实模型验收](docs/after-sales.md)。真实 API 测试仅按需运行，可能产生费用。

退款预览不会创建工单。请在同一会话中于 5 分钟内下一轮单独输入 `确认退款`，也可输入 `取消`。换话题、重置会话或超时都会使原确认失效。默认演示账号 `demo-a` 可访问订单 10001–10004 和 10006。以环境变量 `CS_DEMO_BUYER=demo-b` 启动时只能访问 10005。仅用于本机模拟，不能替代真实买家登录和授权。

## 2. 架构设计（v2.0）

### 2.1 整体分层

```
用户输入
  │
  ▼
WorkflowEngine（默认） / ReactAgent（AGENT_ENGINE=react 切换）
  │
  ├─ 工具层：ProductService / LogisticsService / RefundService
  │     （结构化数据确定性直查，不经过 LLM → 零幻觉）
  ├─ 知识层：KnowledgeBaseService（RAG：加载→清洗→切块→Embedding→向量库）
  ├─ 模型层：LlmClient（只在 compose 节点被调用）+ EmbeddingClient
  │     ├── Mock 离线实现（默认，开箱即跑）
  │     └── OpenAI 兼容实现（失败自动降级）
  └─ 数据层：MockDatabase（ConcurrentHashMap 保护唯一写共享点）
```

### 2.2 Workflow 节点图（主引擎）

```
slot_fill（槽位补全，多轮状态机）
   │ （无待补全槽位 / 用户切换话题）
   ▼
intent（意图识别 + 条件路由）
   ├─→ tool_product ─────────────→ compose ──→ verify ─→ END
   ├─→ tool_logistics ───────────→ compose ──→ verify ─→ END   （缺订单号→挂起槽位，END）
   ├─→ tool_refund → 补全信息或预览 → END（下一轮明确确认后才执行，直接返回工具结果）
   ├─→ retrieve → score ─┬─≥阈值─→ compose_rag → verify ─→ END
   │                     └─<阈值─→ joint_query ─┬─命中→ compose
   │                                            └─未命中→ fallback → END（无依据不回答）
   ├─→ greeting → END
   └─→ human → END
```

- **条件路由**：每个节点执行后返回下一个节点名（对照 LangGraph 的边函数）；
- **全链路 Trace**：每个节点耗时与走向都被记录，对话中输入 `/trace` 查看；
- **节点级容错**：任何节点异常 → 兜底话术，对话不崩；最大步数保护防路由成环。

### 2.3 ReAct 引擎（备选）

`AGENT_ENGINE=react` 切换为 Thought → Action → Observation 循环：规划器决定调用哪个工具
（search_product / query_logistics / apply_refund / search_knowledge），拿到观察结果后再规划，
直到输出最终答案，最大 5 轮。退款请求复用 Workflow 的确认流程，模型生成的 `apply_refund` 动作无法直接写入。
**生产取舍：强合规客服场景以 Workflow 为主（可控可审计），ReAct 适合复杂复合问题。**

### 2.4 RAG 完整链路

```
入库（启动一次）：
  KnowledgeCorpus（生产：DB/CMS 加载）
    → TextCleaner（去 HTML/控制字符/空白折叠）
    → TextChunker（300 字窗口 + 50 字重叠）
    → EmbeddingClient.embedBatch（批量 + 并行）
    → VectorStore（内存 Mock；生产换 Milvus/ES/PGVector，接口不变）

检索（每轮）：
  query 清洗 → 向量化 → 余弦相似度 Top-3 → ScoreNode 阈值判定
    → ≥阈值：compose_rag（回答只能来自命中块 + 来源引用）
    → <阈值：joint_query（工具联查）→ fallback（诚实兜底）
```

## 3. 三层幻觉防御

| 层 | 机制 | 代码 |
|---|---|---|
| ① 预防 | 结构化数据走工具直查不调 LLM；Prompt 硬性约束"事实只能来自工具结果" | `tool_*` 节点、`OpenAiCompatibleClient` |
| ② 过滤 | 检索相关度阈值，低分知识宁可不用；"无依据不回答"的兜底话术 | `ScoreNode`、`FallbackNode` |
| ③ 校验 | 输出后核对回复中的金额/订单号/工单号必须能在工具数据中找到出处，否则替换为安全回复 | `AnswerVerifier`、`VerifyNode` |

## 4. 并发与大数据量设计

- **确认隔离**：每个工作流按会话暂存退款预览，确认时先移除预览，再执行写入；
- **按请求隔离**：`AgentState` 每次请求新建（黑板模式），会话上下文按用户隔离；
- **工单去重**：同一订单串行校验和变更状态，工单表按订单号原子创建；
- **向量库**：`CopyOnWriteArrayList` 读写分离，重建索引整体替换；生产换 HNSW 索引支撑亿级检索；
- **批量向量化**：`embedBatch` 并行处理，大数据量入库不走逐条调用；
- **压测验证**：`com.csagent.perf.ConcurrentLoadTest` —— 32 线程 × 1600 会话 × 4002 条消息，
  0 异常，吞吐约 900+ 会话/秒（离线模式）。运行：
  `java -cp target/classes com.csagent.perf.ConcurrentLoadTest`

## 5. 环境要求与运行

- JDK 17+，Maven 3.6+（或 IDEA 内嵌），IntelliJ IDEA

**IDEA 运行**：
1. `File → Open` 选择 `pom.xml` 以项目方式打开；
2. Project SDK 选 17；
3. 打开 `src/main/java/com/csagent/Main.java`，运行 `main` 方法。

**开发与验收**

从 `develop` 切出 `feature/<任务名>`，验收后通过 PR 合入 `develop`，发布时从 `develop` 向 `main` 提交 PR。
`mvn test` 自动执行回归测试。测试仅使用模拟数据和本机回环 HTTP 服务，无需真实密钥。
完整验收在仓库根目录运行 `pwsh -NoProfile -File ./harness/verify.ps1`，缓存齐全后可加 `-Offline`。详见 [AGENTS.md](AGENTS.md)。

**命令行运行**：
```bash
mvn -q package && java -jar target/ecommerce-cs-agent-1.0.0.jar
# 或无 Maven：
mkdir -p target/classes
javac -encoding UTF-8 -d target/classes $(find src/main/java -name "*.java")
java -Dfile.encoding=UTF-8 -cp target/classes com.csagent.Main
```

用 `/exit` 退出，`/reset` 开启新会话，`/trace` 查看上一轮节点轨迹，`/stats` 查看本进程用量与费用估算。

## 6. 接入真实大模型（可选）

```bash
export OPENAI_API_KEY="sk-xxxxxxxx"             # 远程调用必填；Embedding 还需单独配置模型
export OPENAI_BASE_URL="https://api.deepseek.com/v1"   # 选填，任意 OpenAI 兼容端点
export OPENAI_MODEL="deepseek-chat"             # 选填
export OPENAI_EMBEDDING_MODEL="text-embedding-v3"      # 选填；⚠️ 仅当你的端点确实提供该 Embedding 模型时才配置
export AGENT_ENGINE="react"                     # 选填，切换 ReAct 引擎（默认 workflow）
export RAG_THRESHOLD="0.65"                     # 选填，覆盖检索相关度阈值（默认随 Embedding 实现自适应）
```

> 📌 **相关度阈值自适应**：词面哈希向量默认 0.15（无关问题约 0.06），真实语义向量默认 0.65
> （语义向量的特性是无关文本相似度也常聚集在 0.3~0.5，阈值必须相应提高，否则无关问题会全部过闸）。
> 生产环境建议用标注集调优后通过 `RAG_THRESHOLD` 下发。

> ⚠️ **Embedding 配置特别注意**：
> - Embedding 模型 ≠ 聊天模型，**不要把 OPENAI_EMBEDDING_MODEL 填成聊天模型名**（如 qwen3.8-flash），否则报 HTTP 400；
> - 阿里云百炼**公共端点**（dashscope.aliyuncs.com）配 `text-embedding-v3`；
> - **专属部署端点**（URL 含 `ws-xxx.maas.aliyuncs.com`）一般只绑定了你部署的那个聊天模型、没有 `/embeddings` 能力——此时**不要配置** `OPENAI_EMBEDDING_MODEL`，知识库会自动使用离线向量，不影响对话和 LLM 回复质量（仅 RAG 检索用语义向量降级为词面匹配）；
> - 远程 Embedding 首次失败后自动熔断，后续全部走离线向量，不会反复重试。

**在 IDEA 中运行**时，请通过受信任的进程环境注入凭据。不要把密钥保存到项目运行配置中。验收会检查 Git 索引中的本地配置文件和常见模型密钥格式。已提交过的凭据仍存在于历史版本中，须在服务商处停用或轮换，参见[阿里云百炼处置说明](https://help.aliyun.com/zh/model-studio/api-key-leak-investigation)。

> 启动日志显示 `[环境] OPENAI_API_KEY：已配置` 和 `[模型] OpenAI 兼容接口` 时，程序已选择远程客户端。日志不会打印密钥片段和服务地址。

聊天请求的总时限为 30 秒，包含响应体读取。仅当返回 502、503 或 504 且没有 `Retry-After` 时，在剩余时间允许的情况下等待 200 毫秒后重试一次。超时、限流、鉴权失败和无效回复直接降级到离线实现。工具执行失败不会触发退款重试。向量请求单独限时 30 秒，失败后沿用离线熔断策略。

## 7. 项目结构

```
ecommerce-cs-agent
├── pom.xml  ├── README.md  └── docs/面试问题与解答.md
└── src/main/java/com/csagent/
    ├── Main.java                        入口（建索引→装配引擎→对话循环）
    ├── core/
    │   ├── Agent.java                   Agent 门面（驱动工作流，持有会话）
    │   ├── Intent / IntentClassifier    意图枚举 + 规则分类器（可替换 LLM 分类）
    │   ├── Message / SessionContext     消息 + 会话上下文（含待补全槽位）
    ├── workflow/                        ★ Workflow 编排（v2.0 核心）
    │   ├── Node / AgentState            节点接口 + 按请求隔离的执行状态（黑板）
    │   ├── WorkflowEngine               引擎：条件路由 + Trace + 容错 + 步数保护
    │   ├── WorkflowFactory              节点装配与节点图定义
    │   ├── CoreNodes                    槽位补全/意图路由/寒暄/转人工/兜底
    │   ├── ToolNodes                    商品/物流/退款工具节点 + 工具联查
    │   └── AnswerNodes                  检索/打分/LLM 生成/RAG 生成/幻觉校验
    ├── react/ReactAgent                 ★ ReAct 引擎（备选编排范式）
    ├── rag/                             ★ RAG 完整链路
    │   ├── Document / KnowledgeCorpus   文档模型 + 内置语料（14 篇政策/FAQ）
    │   ├── TextCleaner / TextChunker    清洗 + 切块（窗口 300 / 重叠 50）
    │   ├── EmbeddingClient              向量化抽象
    │   ├── HashEmbeddingClient          离线哈希向量（bigram + TF 加权，512 维）
    │   ├── OpenAiEmbeddingClient        真实 Embedding API（失败降级）
    │   ├── VectorStore                  内存向量库（线程安全，余弦 Top-K + 阈值）
    │   └── KnowledgeBaseService         入库管线 + 检索编排
    ├── verify/AnswerVerifier            幻觉校验（金额/单号必须有出处）
    ├── llm/                             LLM 抽象 + Mock / OpenAI 兼容实现
    ├── service/                         商品 / 物流 / 售后 业务工具
    ├── data/MockDatabase                内存数据（11 商品 / 5 订单 / 并发安全工单表）
    └── perf/ConcurrentLoadTest          并发压测入口
```
