package com.csagent.llm;

import com.csagent.core.Intent;
import com.csagent.core.SessionContext;

import java.util.List;

/**
 * 离线 Mock 大模型：基于模板的回复生成。
 * 保证项目在无网络、无 API Key 的情况下也能完整演示 Agent 流程。
 */
public class MockLlmClient implements LlmClient {

    @Override
    public String reply(SessionContext ctx, Intent intent, String userInput, String toolOutput) {
        return switch (intent) {
            case PRE_SALE -> "您好，为您查到以下商品信息：\n" + toolOutput
                    + "\n\n还想了解其他商品或具体参数吗？";
            case LOGISTICS -> "已为您查询物流信息：\n" + toolOutput
                    + "\n\n如物流长时间未更新，我可以帮您登记催件。";
            case RETURN_EXCHANGE -> "关于您的退换货申请：\n" + toolOutput
                    + "\n\n还有其他可以帮您的吗？";
            case GREETING -> toolOutput;
            case HUMAN -> "正在为您转接人工客服，请稍候……（当前排队 2 人）您的问题我已同步给人工客服，无需重复描述。";
            default -> "抱歉，我没有完全理解您的意思。我可以帮您：\n"
                    + "1. 售前咨询（商品、价格、优惠、库存）\n"
                    + "2. 物流查询（请提供订单号）\n"
                    + "3. 退换货申请（请提供订单号）\n"
                    + "您也可以直接输入「转人工」。";
        };
    }

    @Override
    public String answerWithContext(String question, List<String> contexts, List<String> sources) {
        // 离线模式：直接引用最相关的知识原文 + 对应来源标注（引什么答什么，一一对应）
        return "为您查到相关规定：\n" + contexts.get(0)
                + "\n\n（来源：《" + sources.get(0) + "》；如需人工解读可输入「转人工」）";
    }

    @Override
    public String modelName() {
        return "mock-llm（离线模板模式）";
    }
}
