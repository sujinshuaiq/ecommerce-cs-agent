package com.csagent;

import com.csagent.core.Agent;
import com.csagent.core.IntentClassifier;
import com.csagent.llm.LlmClient;
import com.csagent.llm.MockLlmClient;
import com.csagent.llm.OpenAiCompatibleClient;
import com.csagent.rag.EmbeddingClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.rag.OpenAiEmbeddingClient;
import com.csagent.react.ReactAgent;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;
import com.csagent.workflow.WorkflowEngine;

import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * 电商客服 Agent 命令行入口。
 *
 * 启动流程：RAG 知识库建索引（加载→清洗→切块→Embedding→入库）→ 装配工作流引擎 → 对话循环。
 *
 * 交互命令：
 *   /exit 或 /quit  退出
 *   /reset          开启新会话（清空上下文）
 *   /trace          查看上一轮对话的节点执行轨迹（可观测性）
 *   /stats          查看当前进程的累计用量和估算费用
 *   其他任意文本     与客服 Agent 对话
 *
 * 环境变量：
 *   OPENAI_API_KEY / OPENAI_BASE_URL / OPENAI_MODEL   接入真实大模型
 *   OPENAI_EMBEDDING_MODEL                            接入真实 Embedding
 *   AGENT_ENGINE=react                                切换 ReAct 引擎（默认 workflow）
 */
public class Main {

    public static void main(String[] args) {
        UsageReport usage = new UsageReport(System.getenv());
        System.out.println("======================================================");
        System.out.println("        电商智能客服 Agent（生产编排版 v2.0）");
        System.out.println("======================================================");

        // ---- ① RAG 知识库建索引 ----
        // 注意：只有显式配置了 OPENAI_EMBEDDING_MODEL 才使用远程 Embedding。
        // 专属部署端点（URL 含 ws-xxx）通常只绑定了聊天模型、没有 /embeddings 能力，
        // 此时不要配置 OPENAI_EMBEDDING_MODEL，知识库会自动使用离线向量。
        String embeddingModel = com.csagent.llm.EnvConfig.get("OPENAI_EMBEDDING_MODEL");
        EmbeddingClient embedding = (embeddingModel != null && OpenAiEmbeddingClient.available())
                ? new OpenAiEmbeddingClient() {
                    @Override protected void onResponse(int status, String body) {
                        usage.record(true, status, body);
                    }
                }
                : new HashEmbeddingClient();
        KnowledgeBaseService kb = new KnowledgeBaseService(embedding);
        kb.buildIndex();

        // ---- ② 装配 LLM ----
        boolean online = OpenAiCompatibleClient.available();
        System.out.println("[环境] OPENAI_API_KEY：" + (online ? "已配置" : "未配置（离线模式）"));
        LlmClient llm = online
                ? new OpenAiCompatibleClient() {
                    @Override protected void onResponse(int status, String body) {
                        usage.record(false, status, body);
                    }
                }
                : new MockLlmClient();
        System.out.println("[模型] " + (online ? "OpenAI 兼容接口" : llm.modelName()));

        // ---- ③ 装配引擎 ----
        String engineMode = System.getenv().getOrDefault("AGENT_ENGINE", "workflow");
        System.out.println("[引擎] " + ("react".equalsIgnoreCase(engineMode) ? "ReAct（Thought→Action→Observation 循环）"
                : "Workflow（节点图编排 + 条件路由）"));

        Agent agent = createWorkflowAgent(kb, llm);
        ReactAgent reactAgent = new ReactAgent(llm, new ProductService(), new LogisticsService(),
                new RefundService(), kb);
        boolean useReact = "react".equalsIgnoreCase(engineMode);

        List<String> lastReactTrace = new ArrayList<>();

        System.out.println("======================================================");
        System.out.println("输入 /exit 退出，/reset 新会话，/trace 查看执行轨迹，/stats 查看用量");
        System.out.println("======================================================");
        System.out.println("\n小E：" + agent.chat("你好"));

        Scanner scanner = new Scanner(System.in);
        while (true) {
            System.out.print("\n我：");
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine().trim();
            if (input.isEmpty()) continue;

            switch (input.toLowerCase()) {
                case "/exit", "/quit" -> {
                    System.out.println("小E：感谢您的咨询，再见！");
                    return;
                }
                case "/reset" -> {
                    agent = createWorkflowAgent(kb, llm);
                    lastReactTrace.clear();
                    System.out.println("小E：已为您开启新会话，请问有什么可以帮您？");
                    continue;
                }
                case "/stats" -> {
                    System.out.println(usage.summary());
                    continue;
                }
                case "/trace" -> {
                    System.out.println("---- 上一轮执行轨迹 ----");
                    List<String> trace = useReact ? lastReactTrace : agent.getLastTrace();
                    trace.forEach(System.out::println);
                    System.out.println("------------------------");
                    continue;
                }
            }

            long started = System.nanoTime();
            if (useReact) {
                lastReactTrace.clear();
                System.out.println("小E：" + reactAgent.run(input, agent.getContext(), lastReactTrace));
            } else {
                System.out.println("小E：" + agent.chat(input));
            }
            usage.turn(System.nanoTime() - started, useReact ? lastReactTrace : agent.getLastTrace());
        }
    }

    /** 装配工作流引擎：注册全部节点（节点实现为包私有类，由引擎工厂方法统一装配） */
    public static Agent createWorkflowAgent(KnowledgeBaseService kb, LlmClient llm) {
        WorkflowEngine engine = com.csagent.workflow.WorkflowFactory.create(kb, llm);
        return new Agent(engine);
    }
}
