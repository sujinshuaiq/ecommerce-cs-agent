import com.csagent.Main;
import com.csagent.core.Agent;
import com.csagent.core.SessionContext.PendingSlot;
import com.csagent.data.MockDatabase;
import com.csagent.llm.EnvConfig;
import com.csagent.llm.MockLlmClient;
import com.csagent.llm.OpenAiCompatibleClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.rag.OpenAiEmbeddingClient;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** 手动运行，会产生 API 费用。仅使用固定的模拟数据，不打印对话和凭据。 */
final class AfterSalesLive {
    public static void main(String[] args) {
        if (EnvConfig.get("CS_DESK_URL") != null) {
            throw new IllegalStateException("请在未配置远程坐席的进程中验收，避免向真实坐席发送测试工单");
        }
        System.setProperty("cs.desk.testDir", "target/harness/live-desk");
        if (!OpenAiCompatibleClient.available() || EnvConfig.get("OPENAI_EMBEDDING_MODEL") == null) {
            throw new IllegalStateException("请先配置聊天与向量 API");
        }
        var kb = new KnowledgeBaseService(new OpenAiEmbeddingClient() {
            @Override
            public float[] embed(String text) {
                float[] result = super.embed(text);
                if (Arrays.equals(result, new HashEmbeddingClient().embed(text))) {
                    throw new AssertionError("远程向量已降级");
                }
                return result;
            }
        });
        kb.buildIndex();
        var agent = Main.createWorkflowAgent(kb, new OpenAiCompatibleClient() {
            @Override
            public String answerWithContext(String question, List<String> contexts, List<String> sources) {
                String answer = super.answerWithContext(question, contexts, sources);
                if (answer.equals(new MockLlmClient().answerWithContext(question, contexts, sources))) {
                    throw new AssertionError("聊天模型已降级");
                }
                return answer;
            }
        });

        verify(agent, "支付宝时效", "支付宝退款多久能到账", "退款时效", "[1一][-~～至到—–][3三]个?工作日");
        verify(agent, "银行卡时效", "银行卡退款多久到账", "退款时效", "[3三][-~～至到—–][5五]个?工作日");
        agent.chat("我要退货");
        agent.chat("10001");
        verify(agent, "退货运费", "质量问题退货运费谁承担", "运费说明|售后服务完整条款", "(商家|卖家|店家|我们|我方).{0,12}(承担|支付|负责)");
        agent.chat("退货 10004");
        String handoff = agent.chat("质量问题，转人工");
        if (!handoff.contains("转接人工") || agent.getContext().getPendingSlot() != PendingSlot.NONE
                || MockDatabase.findTicketByOrder("10001") != null || MockDatabase.findTicketByOrder("10004") != null) {
            throw new AssertionError("转人工或工单状态异常");
        }
        System.out.println("PASS 转人工，未创建模拟退款工单");
    }

    private static void verify(Agent agent, String label, String question, String source, String fact) {
        long start = System.nanoTime();
        String answer = agent.chat(question);
        int citation = answer.lastIndexOf("（来源：");
        if (citation < 0 || !Pattern.compile(source).matcher(answer.substring(citation)).find()
                || !Pattern.compile(fact).matcher(answer.substring(0, citation).replaceAll("[\\s*]", "")).find()
                || agent.getContext().getPendingSlot() != PendingSlot.NONE
                || agent.getLastTrace().stream().noneMatch(t -> t.contains("事实校验通过"))) {
            throw new AssertionError(label + " 的事实、引用或状态校验失败");
        }
        System.out.printf("PASS %s %d ms%n", label, (System.nanoTime() - start) / 1_000_000);
    }
}
