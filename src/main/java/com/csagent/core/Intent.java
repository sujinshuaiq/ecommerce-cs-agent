package com.csagent.core;

/**
 * 用户意图枚举：客服 Agent 支持的核心业务意图。
 */
public enum Intent {
    PRE_SALE("售前咨询"),
    LOGISTICS("物流查询"),
    RETURN_EXCHANGE("退换货申请"),
    FAQ("政策/知识咨询"),
    GREETING("寒暄"),
    HUMAN("转人工"),
    UNKNOWN("未知意图");

    private final String label;

    Intent(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
