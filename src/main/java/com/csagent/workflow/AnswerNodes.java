package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.llm.LlmClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.rag.VectorStore.ScoredDoc;
import com.csagent.verify.AnswerVerifier;

import java.util.List;
import java.util.stream.Collectors;

/**
 * RAG 检索节点：query 向量化 → 向量库 Top-K（带阈值过滤）。
 */
class RetrieveNode implements Node {

    private final KnowledgeBaseService kb;
    private static final int TOP_K = 3;

    RetrieveNode(KnowledgeBaseService kb) {
        this.kb = kb;
    }

    @Override
    public String name() { return "retrieve"; }

    @Override
    public String execute(AgentState state) {
        List<ScoredDoc> hits = kb.search(state.getUserInput(), TOP_K, 0.0); // 先全取，打分交给下一节点
        state.setRetrievedDocs(hits);
        state.addTraceNote(name(), hits.isEmpty() ? "向量库无候选"
                : hits.stream().map(d -> "%s(%.2f)".formatted(d.doc().getTitle(), d.score()))
                      .collect(Collectors.joining(", ")));
        return "score";
    }
}

/**
 * 相关度打分节点：检索分数 ≥ 阈值才允许用知识库回答，
 * 否则降级为工具联查 —— "宁缺毋滥"，低于阈值的知识比没有知识更危险（幻觉来源）。
 */
class ScoreNode implements Node {

    private final double threshold;

    ScoreNode(double threshold) {
        this.threshold = threshold;
    }

    @Override
    public String name() { return "score"; }

    @Override
    public String execute(AgentState state) {
        List<ScoredDoc> hits = state.getRetrievedDocs();
        if (!hits.isEmpty() && hits.get(0).score() >= threshold) {
            state.addTraceNote(name(), String.format("最高分 %.2f ≥ 阈值 %.2f，采用知识库", hits.get(0).score(), threshold));
            return "compose_rag";
        }
        double top = hits.isEmpty() ? 0 : hits.get(0).score();
        if (state.getIntent() == Intent.FAQ) {
            state.addTraceNote(name(), "政策依据不足，不使用订单号联查物流");
            return "fallback";
        }
        state.addTraceNote(name(), String.format("最高分 %.2f < 阈值 %.2f，转工具联查", top, threshold));
        return "joint_query";
    }
}

/**
 * 回复生成节点：整个工作流中唯一调用 LLM 的地方（需要大模型才调大模型）。
 * 离线模式下调 MockLlmClient（模板），行为一致。
 */
class ComposeNode implements Node {

    private final LlmClient llm;

    ComposeNode(LlmClient llm) {
        this.llm = llm;
    }

    @Override
    public String name() { return "compose"; }

    @Override
    public String execute(AgentState state) {
        state.setAnswer(llm.reply(state.getSession(), state.getIntent(),
                state.getUserInput(), state.getToolOutput()));
        return "verify";
    }
}

/**
 * RAG 回复节点：基于检索到的知识原文组织回答，并附来源引用。
 * 无依据不回答在此落地：回答内容只能来自命中块。
 */
class RagComposeNode implements Node {

    private final LlmClient llm;
    private final KnowledgeBaseService kb;

    /** LLM 拒答特征：回答中明确说"答不了/转人工"时，按无命中处理（去掉引用，走兜底话术） */
    private static final List<String> REFUSAL_MARKERS = List.of(
            "建议咨询人工客服", "无法回答", "无法准确回答", "帮不上忙", "知识库中没有", "没有找到相关信息");

    RagComposeNode(LlmClient llm, KnowledgeBaseService kb) {
        this.llm = llm;
        this.kb = kb;
    }

    @Override
    public String name() { return "compose_rag"; }

    @Override
    public String execute(AgentState state) {
        // 只把过阈值的知识块交给生成层，引用来源与上下文严格一致
        List<ScoredDoc> used = state.getRetrievedDocs().stream()
                .filter(d -> d.score() >= kb.getThreshold()).toList();
        List<String> contexts = used.stream().map(ScoredDoc::chunk).toList();
        List<String> sources = used.stream().map(d -> d.doc().getTitle()).toList();
        String answer = llm.answerWithContext(state.getUserInput(), contexts, sources);

        // 拒答识别：分数过了阈值但 LLM 判断原文答不了 → 视为无命中，切换兜底话术（不带引用）
        if (isRefusal(answer)) {
            state.addTraceNote(name(), "LLM 拒答（知识原文未覆盖问题），按无命中兜底");
            state.setAnswer("抱歉，这个问题超出了我目前能准确回答的范围。为了不给您错误信息，建议您：\n"
                    + "1. 换个说法描述您的问题（如商品名、订单号）\n"
                    + "2. 咨询商品、物流、退换货、政策类问题\n"
                    + "3. 输入「转人工」，由人工客服为您解答");
            return null; // 拒答内容无需幻觉校验
        }
        state.setAnswer(answer);
        return "verify";
    }

    static boolean isRefusal(String answer) {
        if (answer == null) return false;
        for (String m : REFUSAL_MARKERS) {
            if (answer.contains(m)) return true;
        }
        return false;
    }
}

/**
 * 幻觉校验节点：核对回复中的金额/订单号/工单号是否都有出处；
 * 发现幻觉 → 替换为基于原始事实的安全回复，并在 Trace 中记录告警（生产对接告警平台）。
 */
class VerifyNode implements Node {

    private final AnswerVerifier verifier = new AnswerVerifier();

    @Override
    public String name() { return "verify"; }

    @Override
    public String execute(AgentState state) {
        List<String> bad = verifier.findHallucinations(state.getAnswer(), state);
        if (!bad.isEmpty()) {
            state.addTraceNote(name(), "⚠ 检测到 " + bad.size() + " 项无依据数据，已替换为安全回复");
            String facts = state.getToolOutput() != null ? state.getToolOutput()
                    : state.getRetrievedDocs().isEmpty() ? "" : state.getRetrievedDocs().get(0).chunk();
            state.setAnswer("为您查询到以下信息：\n" + facts
                    + "\n\n（以上内容均来自系统数据；如未解决您的问题，可输入「转人工」）");
        } else {
            state.addTraceNote(name(), "事实校验通过");
        }
        return null;
    }
}
