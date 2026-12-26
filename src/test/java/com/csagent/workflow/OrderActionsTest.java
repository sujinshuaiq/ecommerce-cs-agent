package com.csagent.workflow;

import com.csagent.Main;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext;
import com.csagent.data.MockDatabase;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.react.ReactAgent;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.time.Duration;
import java.util.ArrayList;

public class OrderActionsTest {
    public void testAddressAndCancellation() {
        var kb = new KnowledgeBaseService(new HashEmbeddingClient());
        var agent = Main.createWorkflowAgent(kb, new MockLlmClient());
        var other = Main.createWorkflowAgent(kb, new MockLlmClient());
        check(agent.chat("退款进度").contains("订单号"));
        check(agent.chat("10006").contains("暂无售后工单"));
        check(agent.chat("修改地址 10006").contains("门牌号"));
        String address = "北京市海淀区测试路88号";
        String preview = agent.chat(address);
        check(preview.contains("确认改址") && !preview.contains("测试路"));
        check(agent.getContext().getHistory().stream().noneMatch(m -> m.getContent().contains(address)));
        check(other.chat("确认改址").contains("没有有效"));
        check(agent.chat("确认改址").contains("已更新"));
        check(other.chat("查询收货地址 10006").contains("北京市***"));
        check(other.chat("改地址 10006 上海市浦东新区样例路95号").contains("确认改址"));
        check(agent.chat("取消订单 10006").contains("尚未执行"));
        check(agent.chat("取消").contains("未提交"));
        check(agent.chat("确认取消订单").contains("没有有效"));
        check(agent.chat("取消订单").contains("订单号"));
        check(agent.chat("10006").contains("确认取消订单"));
        check(agent.chat("确认取消订单").contains("订单已取消"));
        check(other.chat("确认改址").contains("状态已变化"));
        check(agent.chat("确认取消订单").contains("没有有效"));
        String progress = agent.chat("查退款进度 10006");
        check(progress.contains("退款中") && progress.contains(MockDatabase.findTicketByOrder("10006").ticketId));
        check(progress.equals(agent.chat("查询退款 ORD10006")));
    }

    public void testOwnershipShippingAndExpiredConfirmation() {
        var agent = Main.createWorkflowAgent(new KnowledgeBaseService(new HashEmbeddingClient()), new MockLlmClient());
        for (String task : new String[]{"改地址", "取消订单", "退款进度", "查询收货地址"}) {
            check(agent.chat(task + " 10005").equals(agent.chat(task + " 99999")));
        }
        check(agent.chat("取消订单 10002").contains("未修改"));
        check(agent.chat("修改收货地址 10001").contains("未修改"));
        var time = new java.util.concurrent.atomic.AtomicLong();
        var actions = new OrderActions(time::get);
        var ctx = new SessionContext();
        var classifier = new IntentClassifier();
        actions.handle(new AgentState("取消订单", ctx), classifier);
        time.set(Duration.ofMinutes(5).toNanos());
        var state = new AgentState("10004", ctx);
        check(actions.handle(state, classifier) && state.getAnswer().contains("已过期"));
    }

    public void testReactStatusAndAccess() {
        var agent = new ReactAgent(new MockLlmClient(), new ProductService(), new LogisticsService(),
                new RefundService(), new KnowledgeBaseService(new HashEmbeddingClient()));
        var ctx = new SessionContext();
        check(agent.run("退款进度", ctx, new ArrayList<>()).contains("订单号"));
        check(agent.run("10005", ctx, new ArrayList<>()).contains("未找到"));
        check(agent.run("取消订单 10002", ctx, new ArrayList<>()).contains("未修改"));
    }

    public void testUnsolicitedAddressAndReusedTrace() {
        var agent = new ReactAgent(new MockLlmClient(), new ProductService(), new LogisticsService(),
                new RefundService(), new KnowledgeBaseService(new HashEmbeddingClient()));
        var ctx = new SessionContext();
        var trace = new ArrayList<String>();
        check(agent.run("北京市海淀区示例路33号", ctx, trace).contains("请先输入"));
        agent.run("退款进度 10005", ctx, trace);
        check(ctx.getHistory().stream().noneMatch(m -> m.getContent().contains("示例路")));
        check(ctx.getHistory().stream().anyMatch(m -> m.getContent().equals("退款进度 10005")));
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("订单自助场景不符合预期");
    }
}
