package com.csagent.workflow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作流引擎（LangGraph-lite）：按节点返回的路由名执行，直到返回 null。
 *
 * 特性：
 * - 条件路由：每个节点根据执行结果决定走向（意图路由 / 打分路由 / 兜底路由）；
 * - 全链路 Trace：记录每个节点的耗时与走向，/trace 命令可查看，生产对接 OpenTelemetry；
 * - 无状态设计：引擎与节点全部无实例状态，会话数据在 AgentState 中按请求隔离，
 *   天然支持高并发；最大步数保护防止节点路由成环。
 */
public class WorkflowEngine {

    private static final int MAX_STEPS = 30;
    private static final String FALLBACK_ANSWER = "系统繁忙，请稍后再试，或输入「转人工」由人工客服为您服务。";

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final String startNode;
    /** 注册完毕后冻结标志，防止运行时误注册 */
    private volatile boolean sealed = false;

    public WorkflowEngine(String startNode) {
        this.startNode = startNode;
    }

    /**
     * 注册节点。所有节点注册应在首次 run() 之前完成（WorkflowFactory 装配阶段）。
     */
    public WorkflowEngine register(Node node) {
        if (sealed) {
            throw new IllegalStateException("引擎已冻结，不允许追加节点");
        }
        nodes.put(node.name(), node);
        return this;
    }

    /**
     * 冻结引擎：禁止后续注册，保证节点图在并发读取时不可变。
     * 若不调用，只要遵循「先注册后使用」的 happens-before 约定同样安全。
     */
    public WorkflowEngine seal() {
        this.sealed = true;
        return this;
    }

    public void run(AgentState state) {
        // 只读视图：消除运行时对外部意外修改 nodes 的隐患
        final Map<String, Node> graph = Collections.unmodifiableMap(nodes);
        final long runStart = System.nanoTime();

        String next = startNode;
        int steps = 0;

        while (next != null && steps++ < MAX_STEPS) {
            Node node = graph.get(next);
            if (node == null) {
                state.addTraceNote("engine", "节点不存在：" + next + "，流程终止");
                break;
            }

            long t0 = System.nanoTime();
            String nxt;
            try {
                nxt = node.execute(state);
            } catch (Exception e) {
                // 节点级容错：任何节点失败都不让对话崩掉，走兜底话术
                long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
                state.addTrace(node.name(), elapsedMs, "EXCEPTION");
                state.addTraceNote(node.name(), "异常：" + e.getClass().getSimpleName());
                state.setAnswer(FALLBACK_ANSWER);
                recordTotalElapsed(state, runStart);
                return;
            }

            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
            state.addTrace(node.name(), elapsedMs, nxt);
            next = nxt;
        }

        if (steps >= MAX_STEPS) {
            state.addTraceNote("engine", "超过最大步数保护，流程强制终止");
        }

        recordTotalElapsed(state, runStart);
    }

    private void recordTotalElapsed(AgentState state, long runStartNanos) {
        long totalMs = (System.nanoTime() - runStartNanos) / 1_000_000;
        state.addTraceNote("engine", "总耗时 " + totalMs + "ms");
    }
}
