package com.csagent.workflow;

/**
 * 工作流节点：编排的最小执行单元。
 * 每个节点读写共享的 AgentState（黑板模式），并返回下一个节点名实现条件路由。
 */
public interface Node {

    String name();

    /**
     * 执行节点逻辑。
     * @return 下一个节点的名字；返回 null 表示流程结束
     */
    String execute(AgentState state);
}
