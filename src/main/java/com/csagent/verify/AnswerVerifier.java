package com.csagent.verify;

import com.csagent.workflow.AgentState;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 幻觉校验：回复中的关键事实（金额、订单号、工单号）必须能在
 * 工具返回/检索原文（ground truth）中找到出处，否则判定为幻觉并替换为安全回复。
 *
 * 这是"无依据不回答"原则的代码级兜底：Prompt 约束是第一道，阈值过滤是第二道，
 * 输出后校验是第三道。
 */
public class AnswerVerifier {

    private static final Pattern PRICE = Pattern.compile("¥\\s*\\d+(?:\\.\\d{1,2})?");
    private static final Pattern TICKET = Pattern.compile("RTN\\d+");
    private static final Pattern ORDER_NO = Pattern.compile("(?<![A-Za-z0-9])\\d{5,12}(?![A-Za-z0-9])");

    /**
     * @return 校验未通过的事实列表；空列表表示通过
     */
    public List<String> findHallucinations(String answer, AgentState state) {
        List<String> bad = new ArrayList<>();
        if (answer == null || answer.isEmpty()) return bad;

        String truth = String.join("\n", state.getGroundTruth());
        if (truth.isEmpty()) return bad; // 寒暄/转人工等无事实场景不校验

        check(answer, truth, PRICE, bad);
        check(answer, truth, TICKET, bad);
        check(answer, truth, ORDER_NO, bad);
        return bad;
    }

    private void check(String answer, String truth, Pattern p, List<String> bad) {
        Matcher m = p.matcher(answer);
        while (m.find()) {
            String fact = m.group();
            if (!truth.contains(fact) && !bad.contains(fact)) {
                bad.add(fact);
            }
        }
    }
}
