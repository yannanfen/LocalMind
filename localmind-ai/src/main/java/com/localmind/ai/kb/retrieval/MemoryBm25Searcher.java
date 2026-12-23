package com.localmind.ai.kb.retrieval;

import com.localmind.ai.kb.index.IndexedChunk;
import com.localmind.ai.kb.index.MemoryKbIndexService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * memory 模式下的一路「关键词」检索（VR-06）。
 *
 * <p>生产环境走 {@link ElasticBm25Searcher}，那里有真正的 BM25 倒排打分；本地 memory 模式没有
 * ES，因此这里用朴素词频打分把链路补齐：中文按字符二元组（bigram）、英文/数字按单词切词，
 * 命中词按「出现次数 × 词长」累加，再乘一个查询词覆盖率加成，最后按分数降序、同分按 chunkId
 * 升序返回，并标记 {@code source=BM25}。
 *
 * <p>它与真实 BM25 的差别（刻意保持简单，够测试与本地可用即可）：
 * <ul>
 *   <li>没有 IDF，也没有文档长度归一化，长篇文档天然占优；</li>
 *   <li>没有倒排索引，每次检索都全量扫描该门店已索引的 chunk，数据量大时请切到 ES。</li>
 * </ul>
 *
 * <p>入参约定与 {@link Bm25Searcher} 一致：{@code shopId} 为 {@code null}、查询为空白、
 * {@code limit <= 0} 时返回空列表；本方法永不返回 {@code null}。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "memory", matchIfMissing = true)
public class MemoryBm25Searcher implements Bm25Searcher {

    /** 平台通用知识库分块的 shopId：查询任一门店时一并纳入，便于回答下单/优惠券/秒杀等平台规则。 */
    private static final long PLATFORM_SHOP_ID = 0L;

    private final MemoryKbIndexService indexService;

    public MemoryBm25Searcher(MemoryKbIndexService indexService) {
        this.indexService = indexService;
    }

    @Override
    public List<ScoredChunk> search(Long shopId, String query, int limit) {
        if (shopId == null || query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        List<String> terms = tokenize(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        Map<Long, IndexedChunk> candidates = new LinkedHashMap<>();
        for (IndexedChunk chunk : indexService.chunksOfShop(shopId)) {
            if (chunk != null && chunk.chunkId() != null) {
                candidates.putIfAbsent(chunk.chunkId(), chunk);
            }
        }
        if (shopId != PLATFORM_SHOP_ID) {
            for (IndexedChunk chunk : indexService.chunksOfShop(PLATFORM_SHOP_ID)) {
                if (chunk != null && chunk.chunkId() != null) {
                    candidates.putIfAbsent(chunk.chunkId(), chunk);
                }
            }
        }
        List<ScoredChunk> hits = new ArrayList<>();
        for (IndexedChunk chunk : candidates.values()) {
            ScoredChunk hit = scoreChunk(chunk, terms);
            if (hit != null) {
                hits.add(hit);
            }
        }
        hits.sort(Comparator.comparingDouble(ScoredChunk::score).reversed()
                .thenComparingLong(ScoredChunk::chunkId));
        return hits.size() <= limit ? List.copyOf(hits) : List.copyOf(hits.subList(0, limit));
    }

    /**
     * 给单个 chunk 打分；一个查询词都没命中时返回 {@code null}（不进入结果集）。
     */
    private static ScoredChunk scoreChunk(IndexedChunk chunk, List<String> terms) {
        if (chunk == null || chunk.chunkId() == null || chunk.documentId() == null) {
            return null;
        }
        String content = chunk.content();
        if (content == null || content.isEmpty()) {
            return null;
        }
        String haystack = normalize(content);
        double frequencyScore = 0.0;
        int matched = 0;
        for (String term : terms) {
            int occurrences = countOccurrences(haystack, term);
            if (occurrences > 0) {
                matched++;
                frequencyScore += (double) occurrences * term.length();
            }
        }
        if (matched == 0) {
            return null;
        }
        double coverageBonus = 1.0 + (double) matched / terms.size();
        double score = frequencyScore * coverageBonus;
        int parentIndex = chunk.parentIndex() == null ? 0 : chunk.parentIndex();
        return new ScoredChunk(chunk.chunkId(), chunk.documentId(), chunk.shopId(), null,
                content, parentIndex, score, ScoredChunk.SOURCE_BM25);
    }

    /**
     * 切词：中文连续片段取字符二元组（长度为 1 时取该字），英文/数字取长度 &gt;= 2 的单词；
     * 结果去重并保持出现顺序，避免同一个词重复加分。
     */
    static List<String> tokenize(String text) {
        String normalized = normalize(text);
        Set<String> terms = new LinkedHashSet<>();
        StringBuilder cjk = new StringBuilder();
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (isCjk(ch)) {
                flushWord(word, terms);
                cjk.append(ch);
            } else if (Character.isLetterOrDigit(ch)) {
                flushCjk(cjk, terms);
                word.append(ch);
            } else {
                flushCjk(cjk, terms);
                flushWord(word, terms);
            }
        }
        flushCjk(cjk, terms);
        flushWord(word, terms);
        // 整句归一化文本也算一个词：短查询（如「退款」）本身就是一个 bigram，上面的 bigram 已覆盖；
        // 这里不再额外加入，避免长查询把「覆盖率加成」抬得过高。
        return List.copyOf(terms);
    }

    private static void flushCjk(StringBuilder buffer, Set<String> terms) {
        int length = buffer.length();
        if (length == 1) {
            terms.add(buffer.toString());
        } else if (length > 1) {
            for (int i = 0; i + 1 < length; i++) {
                terms.add(buffer.substring(i, i + 2));
            }
        }
        buffer.setLength(0);
    }

    private static void flushWord(StringBuilder buffer, Set<String> terms) {
        if (buffer.length() > 1) {
            terms.add(buffer.toString());
        }
        buffer.setLength(0);
    }

    /**
     * 归一化：转小写并把连续空白折叠成单个空格，让大小写与换行不影响命中。
     */
    static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static int countOccurrences(String haystack, String term) {
        if (term.isEmpty()) {
            return 0;
        }
        int count = 0;
        int from = 0;
        while (true) {
            int index = haystack.indexOf(term, from);
            if (index < 0) {
                return count;
            }
            count++;
            from = index + term.length();
        }
    }

    /**
     * 判断是否为 CJK 统一表意文字或常用中日韩标点外的汉字区间。
     */
    private static boolean isCjk(char ch) {
        return (ch >= '\u4E00' && ch <= '\u9FFF')
                || (ch >= '\u3400' && ch <= '\u4DBF')
                || (ch >= '\uF900' && ch <= '\uFAFF');
    }
}
