# ecommerce-cs-agent

## 工作范围

- 开工先读本文件并执行 `git status`。工作区不干净时停止并报告，用户明确允许保留的改动除外。不要覆盖、回退或提交他人的改动。
- 仅在本仓库工作。每轮只做 1–2 个相关优化，保持 HTTP 接口、消息协议、工具 schema 和公共符号兼容。禁止新增依赖或修改 `.github/`、`deploy/`、`infra/`、`.env`、密钥、CI 和 IDE 配置。
- 用 Mock 模型、离线向量和模拟订单验证。日志和测试失败信息不得包含密钥、个人信息或完整对话。

## 验收

使用 JDK 17、PowerShell 7 和 Maven（本项目验证过 3.9.9）。在仓库根目录，改动前和完成后各执行一次：

```powershell
pwsh -NoProfile -File ./harness/verify.ps1
```

可用 `-Maven '完整的 mvn.cmd 路径'` 指定 IDEA 内置 Maven。首次运行可能需要下载构建插件到 `target/harness/m2`，缓存齐全后可加 `-Offline`。脚本按顺序执行以下检查，任一步失败即停止。

1. **lint** 用 `javac --release 17 -encoding UTF-8 -Xlint:all,-auxiliaryclass -Werror` 编译全部源码。现有工作流按文件聚合包私有节点，因此只排除辅助类告警。
2. **test** 执行 `mvn test`，确认测试数大于零且无失败、错误或跳过。Surefire 自动运行 `*Test` 类的 `public void test*()` 方法。脚本随后独立运行 `ConcurrentLoadTest`，必须零异常、零空回复，随机消息数和耗时不作阈值。
3. **build** 执行 `mvn package`，生成 `target/ecommerce-cs-agent-1.0.0.jar`。

基线失败先报告并排除原因，再改代码。修改后失败只修复或撤销本轮改动并重跑。交付时列出基线与最终结果、`git diff --stat`、未跟踪的新文件、关键变化与遗留风险。

## 多轮对话回归

- 修改槽位逻辑前，先让新增用例在原实现上通过。逐轮检查回复、待补槽位和暂存订单号，特别检查补全、改口和工具异常后的清理。
- 订单号和原因在同一轮出现时，验证实际受理的订单与原因。使用独立 JVM 运行压测，避免共享模拟工单影响断言。
