package com.csagent.core;

import com.csagent.workflow.AgentState;
import com.csagent.workflow.WorkflowEngine;

import java.util.List;

/**
 * 客服 Agent 门面：对外暴露 chat()，对内驱动工作流引擎。
 *
 * 线程模型：Agent 持有会话上下文（SessionContext），一个会话一个 Agent 实例；
 * WorkflowEngine / 工具 / 知识库全部无状态共享 —— 详见 perf.ConcurrentLoadTest 压测。
 */
public class Agent {

    private final SessionContext ctx = new SessionContext();
    private final WorkflowEngine engine;
    private volatile List<String> lastTrace = List.of();

    public Agent(WorkflowEngine engine) {
        this.engine = engine;
    }

    public String chat(String userInput) {
        AgentState state = new AgentState(userInput.trim(), ctx);
        engine.run(state);

        String reply = state.getAnswer() != null ? state.getAnswer()
                : "系统繁忙，请稍后再试，或输入「转人工」。";
        ctx.addUserMessage(state.getTrace().contains("[order] CHANGE") ? "修改地址" : userInput);
        ctx.addAssistantMessage(reply);
        lastTrace = state.getTrace();
        return reply;
    }

    public SessionContext getContext() {
        return ctx;
    }

    /** 上一轮的节点执行轨迹（/trace 命令查看） */
    public List<String> getLastTrace() {
        return lastTrace;
    }
}
