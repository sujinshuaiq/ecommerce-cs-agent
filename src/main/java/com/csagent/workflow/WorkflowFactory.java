package com.csagent.workflow;

import com.csagent.core.IntentClassifier;
import com.csagent.llm.LlmClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

/**
 * 工作流装配工厂：注册全部节点并定义入口。
 * 节点图：
 *   slot_fill → intent ─┬─→ tool_product ─────────→ compose ─→ verify → END
 *                       ├─→ tool_logistics ───────→ compose ─→ verify → END
 *                       ├─→ tool_refund → 补全或预览 → END（下一轮在 slot_fill 核对确认）
 *                       ├─→ retrieve → score ─┬─→ compose_rag → verify → END
 *                       │                     └─→ joint_query ─┬─→ compose
 *                       │                                      └─→ fallback → END
 *                       ├─→ greeting → END
 *                       └─→ human → END
 */
public final class WorkflowFactory {

    private WorkflowFactory() { }

    public static WorkflowEngine create(KnowledgeBaseService kb, LlmClient llm) {
        IntentClassifier classifier = new IntentClassifier();
        ProductService productService = new ProductService();
        LogisticsService logisticsService = new LogisticsService();
        RefundService refundService = new RefundService();
        RefundConfirmation confirmation = new RefundConfirmation(System::nanoTime);

        return new WorkflowEngine("slot_fill")
                .register(new SlotFillNode(classifier, logisticsService, refundService, confirmation))
                .register(new IntentNode(classifier))
                .register(new ProductToolNode(productService))
                .register(new LogisticsToolNode(classifier, logisticsService))
                .register(new RefundToolNode(classifier, refundService, confirmation))
                .register(new RetrieveNode(kb))
                .register(new ScoreNode(kb.getThreshold()))
                .register(new JointQueryNode(classifier, productService, logisticsService))
                .register(new ComposeNode(llm))
                .register(new RagComposeNode(llm, kb))
                .register(new VerifyNode())
                .register(new GreetingNode())
                .register(new HumanNode())
                .register(new FallbackNode())
                .seal(); // 冻结节点图，后续注册将抛异常
    }
}
