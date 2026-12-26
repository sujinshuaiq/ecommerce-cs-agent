package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.core.SessionContext;
import com.csagent.rag.VectorStore;
import com.csagent.service.RefundService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Agent 执行状态（黑板）：一次用户请求在工作流各节点间传递的全部上下文。
 * 每次请求新建实例，无共享状态 —— 这是工作流引擎并发安全的基础。
 */
public class AgentState {

    // ---- 输入 ----
    private final String userInput;
    private final SessionContext session;
    final RefundService refundService;

    // ---- 意图与槽位 ----
    private Intent intent = Intent.UNKNOWN;
    private String orderNo;
    private String reason;

    // ---- 工具与检索结果 ----
    private String toolOutput;
    private List<VectorStore.ScoredDoc> retrievedDocs = List.of();
    /** 事实依据集合：工具返回 + 检索命中的原文，供幻觉校验节点核对 */
    private final List<String> groundTruth = new ArrayList<>();

    // ---- 输出 ----
    private String answer;

    // ---- 可观测性：全链路 Trace ----
    private final List<String> trace = new ArrayList<>();

    public AgentState(String userInput, SessionContext session) {
        this(userInput, session, null);
    }

    /** ReAct 复用工作流时保留构造时注入的售后服务。 */
    protected AgentState(String userInput, SessionContext session, RefundService refundService) {
        this.userInput = userInput;
        this.session = session;
        this.refundService = refundService;
    }

    public String getUserInput() { return userInput; }
    public SessionContext getSession() { return session; }

    public Intent getIntent() { return intent; }
    public void setIntent(Intent intent) { this.intent = intent; }

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getToolOutput() { return toolOutput; }
    public void setToolOutput(String toolOutput) {
        this.toolOutput = toolOutput;
        if (toolOutput != null) groundTruth.add(toolOutput);
    }

    public List<VectorStore.ScoredDoc> getRetrievedDocs() { return retrievedDocs; }
    public void setRetrievedDocs(List<VectorStore.ScoredDoc> docs) {
        this.retrievedDocs = docs;
        for (VectorStore.ScoredDoc d : docs) {
            groundTruth.add(d.chunk());
        }
    }

    public List<String> getGroundTruth() { return groundTruth; }

    public String getAnswer() { return answer; }
    public void setAnswer(String answer) { this.answer = answer; }

    public void addTrace(String nodeName, long elapsedMs, String next) {
        trace.add(String.format("[%s] %dms → %s", nodeName, elapsedMs, next == null ? "END" : next));
    }

    public void addTraceNote(String nodeName, String note) {
        trace.add(String.format("[%s] %s", nodeName, note));
    }

    public List<String> getTrace() { return Collections.unmodifiableList(trace); }
}
