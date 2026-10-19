package com.csagent.rag;

import java.util.List;

/**
 * Embedding 模型抽象：文本 → 向量。
 * - HashEmbeddingClient：离线确定性实现，零依赖开箱即跑；
 * - OpenAiEmbeddingClient：真实 Embedding API（text-embedding-3-small 等）。
 */
public interface EmbeddingClient {

    float[] embed(String text);

    /** 批量向量化：大数据量入库时必须走批量，逐条调用会被网络 RTT 拖死 */
    default List<float[]> embedBatch(List<String> texts) {
        return texts.stream().map(this::embed).toList();
    }

    int dimension();

    String name();

    /**
     * 该 Embedding 实现对应的检索相关度阈值默认值。
     * 不同向量模型的分数分布差异巨大：
     * - 词面匹配（哈希）：无关文本分数接近 0，阈值可以很低；
     * - 真实语义向量：无关中文文本的余弦相似度也常聚集在 0.3~0.5，阈值必须大幅提高，
     *   否则无关问题会全部"过闸"走知识库，降级链形同虚设。
     */
    double defaultRelevanceThreshold();
}
