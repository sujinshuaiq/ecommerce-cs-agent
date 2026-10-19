package com.csagent.llm;

import com.csagent.core.Intent;
import com.csagent.core.SessionContext;

import java.util.List;

/**
 * 大模型抽象层。
 * Agent 只依赖这个接口，底层可自由替换：
 * - MockLlmClient：离线模板回复，零依赖开箱即跑；
 * - OpenAiCompatibleClient：接入任意 OpenAI 兼容接口（GPT / DeepSeek / Qwen / Kimi 等）。
 */
public interface LlmClient {

    /**
     * 根据工具执行结果生成最终给用户的回复。
     *
     * @param ctx        会话上下文（含多轮历史）
     * @param intent     本轮识别到的意图
     * @param userInput  用户原始输入
     * @param toolOutput 工具（商品/物流/售后）查询结果
     */
    String reply(SessionContext ctx, Intent intent, String userInput, String toolOutput);

    /**
     * RAG 回答：基于检索到的知识原文生成回答（无依据不回答）。
     *
     * @param question 用户问题
     * @param contexts 检索命中的知识块（已按相关度排序）
     * @param sources  来源文档标题，与 contexts 一一对应（用于引用标注）
     */
    String answerWithContext(String question, List<String> contexts, List<String> sources);

    /** 当前模型名称，用于启动时打印 */
    String modelName();
}
