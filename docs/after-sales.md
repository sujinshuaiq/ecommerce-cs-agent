# 售后咨询与退款申请的分流设计

## 设计依据

评估标准是能否区分咨询和执行、能否根据店铺政策回答、发生意图切换时能否阻止错误写入。三家产品的公开文档分别提供了可验证的设计做法，没有统一条件下的解决率数据可用于排名。

| 参考产品 | 可复用的做法 | 本项目的决策 |
|---|---|---|
| [Gorgias AI Agent](https://docs.gorgias.com/en-US/ai-agent-actions-make-changes-to-shopify-orders-757792) | 支持预览部分退款金额，执行退款另有范围设置 | 将查询和提交分开，问题里出现订单号和原因也不代表同意办理 |
| [Intercom Fin](https://www.intercom.com/help/en/articles/12495167-fin-procedures-explained) | 通过流程、代码规则和模拟测试约束动作，支持转人工 | 两个引擎在补全信息或规划动作之前先判定人工请求和政策咨询 |
| [Shopify](https://help.shopify.com/en/manual/fulfillment/managing-orders/returns/return-rules) | 通过店铺规则限制自助退货与取消的适用范围 | 规则和时效取自本项目知识库，现有退款服务继续负责执行校验 |

## 处理顺序

1. **转人工**。中止待补全的订单号或原因，向[本机或远程坐席队列](operations.md)提交脱敏摘要。仅在成功登记后返回工单号。
2. **只读咨询**。退款到账时效、退换货运费和常见资格问句走知识检索。Workflow 清空挂起信息，证据不足时给出兜底说明。ReAct 只允许检索和组织回答。两者都不调用退款写入。
3. **申请办理**。核验当前演示买家可见的订单，收齐原因后展示待确认申请。只有同一会话下一轮在 5 分钟内单独输入「确认退款」才能调用售后服务。取消、超时或切换话题后需重新发起。模型生成的动作无法确认退款。
4. **提交**。先消费确认，再按订单加锁复查状态与已有工单。内存表以订单号为键原子创建工单。工具异常后不自动重试，直接返回兜底提示。

入口使用中文规则识别，未覆盖所有否定、方言和复合表达。当前 CLI 进程只模拟一个买家，订单归属由内置数据与启动时的 `CS_DEMO_BUYER` 决定。确认约束位于对话入口，底层模拟工具只应由受信任的代码调用。生产接入仍需基于认证会话逐请求授权、核验实付金额、持久化幂等记录并获取真实支付及坐席回执。

## 复验

常规测试使用 `pwsh -NoProfile -File ./harness/verify.ps1 -Offline`。包括各待补全状态下的意图切换、低分兜底、ReAct 只读路径以及原有正常办理流程。

**真实 API 验收会计费**。在可信的进程环境中设置 `OPENAI_API_KEY`、`OPENAI_BASE_URL`、`OPENAI_MODEL`、`OPENAI_EMBEDDING_MODEL`。勿将密钥写入仓库或受 Git 跟踪的 IDE 配置。先完成常规构建，随后在项目根目录用 PowerShell 执行以下命令。

```powershell
javac --release 17 -encoding UTF-8 -cp target/classes -d target/harness/live harness/AfterSalesLive.java
if ($LASTEXITCODE -ne 0) { throw '验收程序编译失败' }
java '-Dfile.encoding=UTF-8' -cp "target/classes$([IO.Path]::PathSeparator)target/harness/live" AfterSalesLive
```

该入口只使用固定合成数据。请在未设置 `CS_DESK_URL` 的进程中运行，转人工测试只写入 `target/harness/live-desk`。正常一轮为 15 次文档向量化、3 次查询向量化和 3 次聊天生成，重试可能增加调用量。向量或聊天降级、缺少引用、关键事实不匹配、意外创建退款工单都会使验收失败。

| 场景 | 通过条件 |
|---|---|
| 支付宝退款 | 回复含 1–3 个工作日，引用《退款时效》 |
| 银行卡退款 | 回复含 3–5 个工作日，引用《退款时效》 |
| 退货流程中询问质量问题运费 | 回复指出商家承担，引用运费或售后条款，清空补全状态 |
| 等待退货原因时同时说出原因和转人工 | 进入人工分支，两个模拟订单均无新增售后工单 |
