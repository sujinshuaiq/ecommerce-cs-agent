package com.csagent.perf;

import com.csagent.Main;
import com.csagent.core.Agent;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;

import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 并发压测：模拟多用户同时咨询，验证共享组件（工作流引擎 / 知识库 / 工具）的线程安全性。
 *
 * 运行：java -cp target/classes com.csagent.perf.ConcurrentLoadTest
 *
 * 线程模型（生产同款）：
 * - 无状态共享：WorkflowEngine、KnowledgeBaseService、VectorStore、各 Service —— 单例共享；
 * - 按会话隔离：每个用户会话一个 Agent/SessionContext 实例；
 * - 唯一写共享点（售后工单表）用 ConcurrentHashMap + AtomicInteger 保护。
 */
public class ConcurrentLoadTest {

    private static final String[][] CONVERSATIONS = {
            {"iPhone18多少钱", "帮我查下物流", "10002"},
            {"退货政策是什么", "我要退货", "10001", "不喜欢", "确认退款"},
            {"发票怎么开", "耳机和键盘哪个便宜"},
            {"运费怎么算", "查物流 10003"},
            {"你们支持花呗分期吗", "保温杯有货吗"},
            {"帮我查下 10005 的快递", "价保政策"},
    };

    public static void main(String[] args) throws InterruptedException {
        int threads = 32;          // 并发线程数（模拟同时在线用户）
        int tasksPerThread = 50;   // 每线程执行的会话数

        KnowledgeBaseService kb = new KnowledgeBaseService(new HashEmbeddingClient());
        kb.buildIndex();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        int total = threads * tasksPerThread;
        CountDownLatch latch = new CountDownLatch(total);
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger replies = new AtomicInteger();
        Random random = new Random();

        long t0 = System.currentTimeMillis();
        for (int i = 0; i < total; i++) {
            pool.submit(() -> {
                try {
                    // 每个会话独立的 Agent（会话隔离），共享底层引擎与知识库
                    Agent agent = Main.createWorkflowAgent(kb, new MockLlmClient());
                    for (String msg : CONVERSATIONS[random.nextInt(CONVERSATIONS.length)]) {
                        String reply = agent.chat(msg);
                        if (reply == null || reply.isEmpty()) {
                            errors.incrementAndGet();
                        } else {
                            replies.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }
        latch.await();
        long elapsed = System.currentTimeMillis() - t0;
        pool.shutdown();
        pool.awaitTermination(5, TimeUnit.SECONDS);

        System.out.println("========== 压测结果 ==========");
        System.out.printf("并发线程：%d，会话总数：%d，消息总数：%d%n", threads, total, replies.get() + errors.get());
        System.out.printf("成功回复：%d，异常/空回复：%d%n", replies.get(), errors.get());
        System.out.printf("总耗时：%d ms，吞吐量：%.0f 会话/秒%n", elapsed, total * 1000.0 / elapsed);
        System.out.println(errors.get() == 0 ? "✔ 并发安全验证通过" : "✘ 存在并发问题，请检查共享状态！");
    }
}
