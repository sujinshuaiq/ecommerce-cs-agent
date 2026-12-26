package com.csagent.workflow;

import com.csagent.Main;
import com.csagent.core.Agent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext.PendingSlot;
import com.csagent.data.MockDatabase;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.service.LogisticsService;
import com.csagent.service.RefundService;

import java.util.Objects;

import static com.csagent.core.SessionContext.PendingSlot.*;

/** 由 harness/verify.ps1 在独立 JVM 中运行，不依赖 -ea 或测试框架。 */
final class SlotFillChecks {
    public static void main(String[] args) {
        var kb = new KnowledgeBaseService(new HashEmbeddingClient());
        kb.buildIndex();
        logistics(Main.createWorkflowAgent(kb, new MockLlmClient()));
        refundInStages(Main.createWorkflowAgent(kb, new MockLlmClient()));
        refundWithReason(Main.createWorkflowAgent(kb, new MockLlmClient()));
        changeOrder(Main.createWorkflowAgent(kb, new MockLlmClient()));
        changeTopic(Main.createWorkflowAgent(kb, new MockLlmClient()));
        toolFailure();
        System.out.println("SlotFillChecks passed: 6 scenarios");
    }

    private static void logistics(Agent agent) {
        turn(agent, "查物流", "请提供您的订单号", LOGISTICS_WAIT_ORDER_NO, null);
        for (String invalid : new String[]{"   ", "1234", "1234567890123", "A10002"}) {
            turn(agent, invalid, "请您提供 5~12 位数字的订单号", LOGISTICS_WAIT_ORDER_NO, null);
        }
        turn(agent, "ord10002", "订单号：10002", NONE, null);
        turn(agent, "查物流", "请提供您的订单号", LOGISTICS_WAIT_ORDER_NO, null);
        turn(agent, "123456789012", "未查询到订单号 123456789012", NONE, null);
    }

    private static void refundInStages(Agent agent) {
        turn(agent, "我要退货", "请提供需要退换货的订单号", REFUND_WAIT_ORDER_NO, null);
        turn(agent, "1234", "请您提供需要退换货的订单号", REFUND_WAIT_ORDER_NO, null);
        turn(agent, "10001", "收到，订单号 10001", REFUND_WAIT_REASON, "10001");
        turn(agent, "嗯", "请问具体是什么原因", REFUND_WAIT_REASON, "10001");
        turn(agent, "不喜欢", "已为您提交退货退款申请", NONE, null);
        check("不喜欢".equals(MockDatabase.findTicketByOrder("10001").reason), "暂存订单的退货原因");
    }

    private static void refundWithReason(Agent agent) {
        turn(agent, "我要退款", "请提供需要退换货的订单号", REFUND_WAIT_ORDER_NO, null);
        turn(agent, "10004 拍错了", "已为您办理仅退款", NONE, null);
        check("拍错".equals(MockDatabase.findTicketByOrder("10004").reason), "同时补全订单号和原因");
    }

    private static void changeOrder(Agent agent) {
        turn(agent, "退货 10002", "收到，订单号 10002", REFUND_WAIT_REASON, "10002");
        turn(agent, "改成 10003 不喜欢", "超出七天无理由退货期限", NONE, null);
    }

    private static void changeTopic(Agent agent) {
        turn(agent, "退货 10002", "收到，订单号 10002", REFUND_WAIT_REASON, "10002");
        turn(agent, "查物流", "请提供您的订单号", LOGISTICS_WAIT_ORDER_NO, null);
        turn(agent, "转人工", "正在为您转接人工客服", NONE, null);
    }

    private static void toolFailure() {
        var refunds = new RefundService() {
            @Override
            public String applyRefund(String orderNo, String reason) {
                throw new IllegalStateException("simulated failure");
            }
        };
        var node = new SlotFillNode(new IntentClassifier(), new LogisticsService(), refunds);
        var agent = new Agent(new WorkflowEngine(node.name()).register(node).seal());
        agent.getContext().setPendingSlot(REFUND_WAIT_REASON);
        agent.getContext().setPendingOrderNo("10002");
        turn(agent, "破损", "系统繁忙，请稍后再试", NONE, null);
        check(agent.getLastTrace().stream().anyMatch(line -> line.endsWith("→ EXCEPTION")), "工具异常轨迹");
    }

    private static void turn(Agent agent, String input, String expected, PendingSlot slot, String orderNo) {
        String answer = agent.chat(input);
        check(answer.contains(expected), "回复不符合预期");
        check(agent.getContext().getPendingSlot() == slot, "待补槽位不符合预期");
        check(Objects.equals(agent.getContext().getPendingOrderNo(), orderNo), "暂存订单号不符合预期");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
