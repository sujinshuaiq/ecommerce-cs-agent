package com.csagent.workflow;

import com.csagent.Main;
import com.csagent.core.Agent;
import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext;
import com.csagent.core.SessionContext.PendingSlot;
import com.csagent.llm.LlmClient;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.react.ReactAgent;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.util.ArrayList;
import java.util.List;

public class AfterSalesTest {
    private final IntentClassifier classifier = new IntentClassifier();
    private final RefundService noWrites = new RefundService() {
        @Override
        public String applyRefund(String orderNo, String reason) {
            throw new AssertionError("咨询或转人工时不得提交退款");
        }
    };

    private KnowledgeBaseService knowledge() {
        var kb = new KnowledgeBaseService(new HashEmbeddingClient());
        kb.buildIndex();
        return kb;
    }

    public void testPolicyAndApplicationAreDistinct() {
        for (String question : List.of("支付宝退款多久能到账", "银行卡退款几天", "质量问题退货运费谁承担",
                "换货邮费谁出", "退款多久到账 10001 不喜欢", "质量问题可以退货吗", "能不能换货")) {
            check(classifier.classify(question) == Intent.FAQ);
        }
        check(classifier.classify("退货 10001 不喜欢") == Intent.RETURN_EXCHANGE);
        check(classifier.classify("退款政策 转人工") == Intent.HUMAN);
    }

    public void testQuestionDuringRefundUsesKnowledge() {
        Agent agent = Main.createWorkflowAgent(knowledge(), new MockLlmClient());
        agent.chat("我要退货");
        String answer = agent.chat("10001 不喜欢，支付宝退款多久能到账？");
        check(answer.contains("退款时效") && answer.contains("1-3"));
        check(agent.getContext().getPendingSlot() == PendingSlot.NONE);
        check(agent.getLastTrace().stream().noneMatch(s -> s.contains("tool_refund")));
    }

    public void testReadOnlyInterruptsEveryPendingSlot() {
        var node = new SlotFillNode(classifier, new LogisticsService(), noWrites);
        for (PendingSlot slot : PendingSlot.values()) {
            for (String question : List.of("10001 不喜欢，退款多久到账", "质量问题可以退货吗", "10004 质量问题，转人工")) {
                var ctx = new SessionContext();
                ctx.setPendingSlot(slot);
                if (slot == PendingSlot.REFUND_WAIT_REASON) ctx.setPendingOrderNo("10004");
                var state = new AgentState(question, ctx);
                check("intent".equals(node.execute(state)));
                check(ctx.getPendingSlot() == PendingSlot.NONE && ctx.getPendingOrderNo() == null);
                String next = new IntentNode(classifier).execute(state);
                check((question.contains("转人工") ? "human" : "retrieve").equals(next));
            }
        }
    }

    public void testNoLogisticsLookupForUnsupportedPolicy() {
        var state = new AgentState("10001 退款政策", new SessionContext());
        state.setIntent(Intent.FAQ);
        check("fallback".equals(new ScoreNode(0.65).execute(state)));
        state.setIntent(Intent.UNKNOWN);
        check("joint_query".equals(new ScoreNode(0.65).execute(state)));
    }

    public void testReactCannotPlanWritesForQuestionsOrHandoff() {
        LlmClient llm = new LlmClient() {
            public String modelName() { return "test"; }
            public String reply(SessionContext ctx, Intent intent, String input, String output) {
                throw new AssertionError("只读路径不应调用动作规划器");
            }
            public String answerWithContext(String question, List<String> contexts, List<String> sources) {
                check(sources.contains("退款时效"));
                return "policy-answer";
            }
        };
        var agent = new ReactAgent(llm, new ProductService(), new LogisticsService(), noWrites, knowledge());
        var trace = new ArrayList<String>();
        check(agent.run("银行卡退款多久到账", new SessionContext(), trace).equals("policy-answer"));
        check(agent.run("退款 10004 质量问题，转人工", new SessionContext(), trace).contains("人工"));
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("售后路由不符合预期");
    }
}
