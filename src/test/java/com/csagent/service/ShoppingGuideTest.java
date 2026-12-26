package com.csagent.service;

import com.csagent.Main;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.react.ReactAgent;

import java.util.ArrayList;

public class ShoppingGuideTest {
    private final ProductService products = new ProductService();

    public void testBudgetAndScenario() {
        String result = products.searchByUserInput("预算500元，推荐办公用品");
        check(result.contains("机械键盘") && result.contains("无线鼠标") && !result.contains("显示器"));
        check(products.searchByUserInput("预算199元推荐通勤用品").contains("蓝牙耳机"));
        check(!products.searchByUserInput("推荐200到400元的办公用品").contains("无线鼠标"));
        check(products.searchByUserInput("推荐6000元以内的手机").contains("Mate 70"));
        check(!products.searchByUserInput("预算6000推荐手机").contains("7999"));
    }

    public void testEmptyAndOutOfStock() {
        for (String input : new String[]{"推荐保温杯", "推荐100元以内的耳机", "预算500推荐洗衣机", "预算500推荐iPhone18 Pro"}) {
            check(!products.searchByUserInput(input).contains("¥"));
        }
        check(products.searchByUserInput("推荐800到100元的商品").contains("下限"));
    }

    public void testComparisonInBothEngines() {
        var kb = new KnowledgeBaseService(new HashEmbeddingClient());
        var model = new MockLlmClient();
        var workflow = Main.createWorkflowAgent(kb, model);
        var react = new ReactAgent(model, products, new LogisticsService(), new RefundService(), kb);
        String q = "耳机和键盘哪个便宜";
        String answer = workflow.chat(q);
        check(answer.contains("蓝牙耳机 Pro标价最低") && answer.contains("¥130.00"));
        check(answer.equals(react.run(q, workflow.getContext(), new ArrayList<>())));
        check(products.searchByUserInput("对比 P1001 和 P1003").contains("缺货"));
        check(products.searchByUserInput("耳机和相机对比").contains("两款商品"));
        check(!products.searchByUserInput("推荐iPhone18 Pro").contains("P2001"));
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("导购结果与在售目录不一致");
    }
}
