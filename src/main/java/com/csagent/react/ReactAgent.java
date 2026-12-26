package com.csagent.react;

import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext;
import com.csagent.llm.LlmClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.rag.VectorStore.ScoredDoc;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;
import com.csagent.workflow.AgentState;
import com.csagent.workflow.WorkflowEngine;
import com.csagent.workflow.WorkflowFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReAct 引擎：Thought → Action → Observation 循环（对照 LangChain Agent 范式）。
 * 与 Workflow 引擎的区别：Workflow 的路由是开发者预定义的 DAG（可控、可审计），
 * ReAct 的下一步由规划器（LLM）动态决定（灵活、能处理复合问题）。
 *
 * 生产取舍：客服这类强合规场景以 Workflow 为主链路，
 * ReAct 用于复杂复合问题或作为探索性兜底；两者共享同一套工具注册表。
 *
 * 规划器双模：配置了真实 LLM 时由模型输出 JSON 动作；离线时用规则规划器模拟同样的循环。
 */
public class ReactAgent {

    private static final int MAX_ITERATIONS = 5;

    private final Map<String, Function<Map<String, String>, String>> tools = new LinkedHashMap<>();
    private final LlmClient llm;
    private final IntentClassifier classifier = new IntentClassifier();
    private final boolean realLlm;
    private final WorkflowEngine refundWorkflow;
    private final RefundService refunds;

    public ReactAgent(LlmClient llm,
                      ProductService productService,
                      LogisticsService logisticsService,
                      RefundService refundService,
                      KnowledgeBaseService kb) {
        this.llm = llm;
        this.realLlm = !(llm instanceof com.csagent.llm.MockLlmClient);
        this.refundWorkflow = WorkflowFactory.create(kb, llm);
        this.refunds = refundService;

        // ---- 工具注册表：Workflow 与 ReAct 共享 ----
        tools.put("search_product", args ->
                productService.searchByUserInput(args.getOrDefault("keyword", "")));
        tools.put("query_logistics", args ->
                logisticsService.queryLogistics(args.getOrDefault("order_no", "")));
        // 模型可以提出退款建议，但其参数不能作为用户的确认。
        tools.put("apply_refund", args -> "尚未提交，请由用户发起退款申请并确认。");
        tools.put("search_knowledge", args -> {
                List<ScoredDoc> hits = kb.search(args.getOrDefault("query", ""), 2,
                        kb.getThreshold());
                if (hits.isEmpty()) return "知识库未找到相关内容";
                StringBuilder sb = new StringBuilder();
                for (ScoredDoc d : hits) {
                    sb.append("《").append(d.doc().getTitle()).append("》")
                      .append(String.format("（相关度 %.2f）", d.score())).append("：")
                      .append(d.chunk()).append("\n");
                }
                return sb.toString().trim();
        });
    }

    /**
     * ReAct 主循环。
     * @param trace 输出参数：收集 Thought/Action/Observation 轨迹
     */
    public String run(String userInput, SessionContext ctx, List<String> trace) {
        int start = trace.size();
        String answer = runTurn(userInput, ctx, trace);
        ctx.addUserMessage(trace.subList(start, trace.size()).contains("[order] CHANGE") ? "修改地址" : userInput);
        ctx.addAssistantMessage(answer);
        return answer;
    }

    private String runTurn(String userInput, SessionContext ctx, List<String> trace) {
        Intent intent = classifier.classify(userInput);
        AgentState state = new AgentState(userInput.trim(), ctx, refunds) {};
        refundWorkflow.run(state);
        if (state.getAnswer() != null) {
            trace.addAll(state.getTrace());
            return state.getAnswer();
        }
        // 人工与政策咨询走只读路径，模型仅基于检索结果生成答案。
        boolean allowPlanning = realLlm && intent != Intent.HUMAN && intent != Intent.FAQ && intent != Intent.PRE_SALE;
        String observation = null;
        for (int i = 1; i <= MAX_ITERATIONS; i++) {
            Action action = plan(userInput, observation, allowPlanning, trace);
            if (action.isFinal()) {
                trace.add("[react] 第" + i + "轮：输出最终答案");
                return action.finalAnswer();
            }
            trace.add("[react] 第" + i + "轮：Action = " + action.toolName());
            if ("apply_refund".equals(action.toolName())) {
                return tools.get("apply_refund").apply(action.args());
            }
            try {
                observation = tools.get(action.toolName()).apply(action.args());
            } catch (RuntimeException e) {
                trace.add("[react] 工具异常：" + e.getClass().getSimpleName());
                return "系统繁忙，请稍后再试，或输入「转人工」由人工客服为您服务。";
            }
            trace.add("[react] 第" + i + "轮：已收到工具结果");
            if ("search_product".equals(action.toolName())
                    && (observation.startsWith("现货推荐") || observation.startsWith("商品对比"))) return observation;
        }
        return "暂时无法完成，请输入「转人工」登记工单。";
    }

    // ---------------- 规划器 ----------------

    private record Action(String toolName, Map<String, String> args, String finalAnswer) {
        static Action tool(String name, Map<String, String> args) { return new Action(name, args, null); }
        static Action fin(String answer) { return new Action(null, null, answer); }
        boolean isFinal() { return finalAnswer != null; }
    }

    private Action plan(String input, String observation, boolean allowPlanning, List<String> trace) {
        if (allowPlanning) {
            Action a = planByLlm(input, observation, trace);
            if (a != null) return a;
            trace.add("[react] LLM 规划失败，降级为规则规划");
        }
        return planByRule(input, observation);
    }

    /** 规则规划器（离线）：第一轮按意图选工具，第二轮基于观察组织回复 */
    private Action planByRule(String input, String observation) {
        if (observation != null) {
            return Action.fin(composeFromObservation(input, observation));
        }
        Intent intent = classifier.classify(input);
        Map<String, String> args = new LinkedHashMap<>();
        return switch (intent) {
            case PRE_SALE -> {
                args.put("keyword", input);
                yield Action.tool("search_product", args);
            }
            case LOGISTICS -> {
                String no = classifier.extractOrderNo(input);
                if (no == null) yield Action.fin("请提供您的订单号（5~12 位数字），我马上为您查询物流。");
                args.put("order_no", no);
                yield Action.tool("query_logistics", args);
            }
            case HUMAN -> Action.fin("正在为您转接人工客服，请稍候……");
            case GREETING -> Action.fin("您好！我是智能客服小E，请问有什么可以帮您？");
            default -> {
                args.put("query", input);
                yield Action.tool("search_knowledge", args);
            }
        };
    }

    /** LLM 规划器：要求模型输出 JSON 动作 {"action": "...", "args": {...}} 或 {"final": "..."} */
    private Action planByLlm(String input, String observation, List<String> trace) {
        String prompt = """
                你是客服 Agent 的规划器。可用工具：search_product(keyword)、query_logistics(order_no)、
                apply_refund(order_no, reason)、search_knowledge(query)。
                只输出 JSON：{"action":"工具名","args":{"参数名":"值"}}；信息足够回答时输出 {"final":"回复内容"}。
                禁止输出 JSON 以外的内容。""";
        String user = "用户问题：" + input + (observation == null ? "" : "\n上轮工具结果：" + observation);
        try {
            String out = llm.reply(null, Intent.UNKNOWN, user, prompt);
            String json = extractJson(out);
            if (json == null) return null;
            String finalText = matchField(json, "final");
            if (finalText != null) return Action.fin(finalText);
            String tool = matchField(json, "action");
            if (tool == null || !tools.containsKey(tool)) return null;
            Map<String, String> args = new LinkedHashMap<>();
            for (String key : List.of("keyword", "order_no", "reason", "query")) {
                String v = matchField(json, key);
                if (v != null) args.put(key, v);
            }
            return Action.tool(tool, args);
        } catch (RuntimeException e) {
            trace.add("[react] 规划异常：" + e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 基于工具观察结果组织最终回复：
     * 知识库结果 → RAG 模板（带来源引用）；业务工具结果 → 按场景模板；无结果 → 诚实兜底。
     */
    private String composeFromObservation(String input, String observation) {
        if ("知识库未找到相关内容".equals(observation)) {
            return "抱歉，这个问题超出了我目前能准确回答的范围，建议您换个说法，或输入「转人工」。";
        }
        if (observation.startsWith("《")) {
            List<String> chunks = List.of(observation.split("\n"));
            List<String> sources = observation.lines()
                    .map(l -> {
                        Matcher m = Pattern.compile("《([^》]+)》").matcher(l);
                        return m.find() ? m.group(1) : null;
                    })
                    .filter(s -> s != null)
                    .toList();
            // 去掉引用标注后作为上下文
            List<String> cleanChunks = chunks.stream()
                    .map(c -> c.replaceAll("《[^》]+》（相关度 [\\d.]+）：", ""))
                    .toList();
            return llm.answerWithContext(input, cleanChunks, sources);
        }
        Intent intent = classifier.classify(input);
        return llm.reply(null, intent, input, observation);
    }

    private static final Pattern JSON_OBJ = Pattern.compile("\\{.*\\}", Pattern.DOTALL);

    private String extractJson(String text) {
        if (text == null) return null;
        Matcher m = JSON_OBJ.matcher(text);
        return m.find() ? m.group() : null;
    }

    private String matchField(String json, String field) {
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
}
