package com.csagent.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 向量库（内存 Mock，线程安全）。
 *
 * 生产替换：Milvus / Elasticsearch kNN / PGVector —— 它们用 HNSW 等近似最近邻索引
 * 支撑亿级向量毫秒检索；这里的线性扫描仅适合演示（万级以下）。
 * 接口保持一致：addBatch 入库、search 按余弦相似度 Top-K + 阈值过滤。
 *
 * 线程模型：CopyOnWriteArrayList —— 启动期批量写入，运行期只读，
 * 高并发查询无锁，重建索引时整体替换（读写分离）。
 */
public class VectorStore {

    /** 一条向量记录：文档块 + 向量 + 所属文档 */
    public record Entry(String chunkId, Document doc, String chunk, float[] vector) {}

    /** 一次命中的检索结果 */
    public record ScoredDoc(Document doc, String chunk, double score) {}

    private final List<Entry> entries = new CopyOnWriteArrayList<>();

    public void addBatch(List<Entry> batch) {
        entries.addAll(batch);
    }

    public int size() {
        return entries.size();
    }

    /**
     * 余弦相似度 Top-K 检索。
     * @param threshold 相关度阈值：低于该分数的结果直接丢弃（宁缺毋滥，防幻觉第一道闸）
     */
    public List<ScoredDoc> search(float[] query, int topK, double threshold) {
        List<ScoredDoc> scored = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            double sim = cosine(query, e.vector());
            if (sim >= threshold) {
                scored.add(new ScoredDoc(e.doc(), e.chunk(), sim));
            }
        }
        scored.sort(Comparator.comparingDouble(ScoredDoc::score).reversed());
        return scored.size() > topK ? scored.subList(0, topK) : scored;
    }

    /** 向量均已 L2 归一化，余弦 = 点积；未归一化时退化为完整公式 */
    static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return (na == 0 || nb == 0) ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
