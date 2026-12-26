package com.csagent.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识库服务：RAG 完整链路的编排。
 *
 * 入库管线（启动时执行一次）：
 *   加载（KnowledgeCorpus/生产为 DB+CMS）→ 清洗（TextCleaner）
 *   → 切块（TextChunker）→ 批量 Embedding → 向量库入库
 *
 * 检索：query 清洗 → 向量化 → Top-K + 阈值过滤 → 带分数的命中结果。
 *
 * 线程安全：构建完成后所有组件只读，支撑高并发查询；重建索引时构建新实例整体替换。
 */
public class KnowledgeBaseService {

    /**
     * 相关度阈值：低于此分数视为"知识库没有"，走联查/兜底，防止答非所问。
     * 默认取 Embedding 实现的自适应阈值（词面向量 0.15 / 语义向量 0.65），
     * 可用环境变量 RAG_THRESHOLD 覆盖（生产应按标注集调优）。
     */
    public static final double DEFAULT_THRESHOLD = 0.15;

    private final EmbeddingClient embedding;
    private final VectorStore store = new VectorStore();
    private final TextCleaner cleaner = new TextCleaner();
    private final TextChunker chunker = new TextChunker(300, 50);
    private final double threshold;

    private volatile boolean ready = false;
    private int docCount;
    private int chunkCount;

    public KnowledgeBaseService(EmbeddingClient embedding) {
        this.embedding = embedding;
        String override = com.csagent.llm.EnvConfig.get("RAG_THRESHOLD");
        double t = embedding.defaultRelevanceThreshold();
        if (override != null) {
            try {
                t = Double.parseDouble(override);
            } catch (NumberFormatException ignored) { }
        }
        this.threshold = t;
    }

    /** 当前生效的检索相关度阈值 */
    public double getThreshold() {
        return threshold;
    }

    /** 建索引：加载 → 清洗 → 切块 → 批量向量化 → 入库 */
    public synchronized void buildIndex() {
        long t0 = System.currentTimeMillis();
        List<Document> docs = KnowledgeCorpus.documents();

        List<String> chunkTexts = new ArrayList<>();
        List<VectorStore.Entry> pending = new ArrayList<>();
        int seq = 0;
        for (Document doc : docs) {
            String cleaned = cleaner.clean(doc.getContent());
            for (String chunk : chunker.chunk(cleaned)) {
                String chunkId = doc.getId() + "#" + (seq++);
                chunkTexts.add(doc.getTitle() + "。" + chunk); // 标题参与向量化，提升召回
                pending.add(new VectorStore.Entry(chunkId, doc, chunk, null));
            }
        }

        // 批量 Embedding（大数据量场景的关键：批处理 + 并行）
        List<float[]> vectors = embedding.embedBatch(chunkTexts);

        List<VectorStore.Entry> entries = new ArrayList<>(pending.size());
        for (int i = 0; i < pending.size(); i++) {
            VectorStore.Entry e = pending.get(i);
            entries.add(new VectorStore.Entry(e.chunkId(), e.doc(), e.chunk(), vectors.get(i)));
        }
        store.addBatch(entries);

        this.docCount = docs.size();
        this.chunkCount = entries.size();
        this.ready = true;
        System.out.printf("[知识库] 索引构建完成：%d 篇文档 → %d 个文本块 → %d 条向量（%s，相关度阈值 %.2f），耗时 %d ms%n",
                docCount, chunkCount, store.size(), embedding instanceof OpenAiEmbeddingClient
                        ? "OpenAI 兼容向量接口" : embedding.name(), threshold,
                System.currentTimeMillis() - t0);
    }

    /**
     * 检索：返回带相关度分数的 Top-K 结果（可能为空——空结果是正常信号，上层负责兜底）。
     */
    public List<VectorStore.ScoredDoc> search(String query, int topK, double threshold) {
        if (!ready) throw new IllegalStateException("知识库索引尚未构建");
        float[] q = embedding.embed(cleaner.clean(query));
        return store.search(q, topK, threshold);
    }

    public boolean isReady() { return ready; }
    public int getDocCount() { return docCount; }
    public int getChunkCount() { return chunkCount; }
}
