package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 引用构建（AI-17 / VR-07）：把检索得到的 chunk 列表收敛成回答末尾的引用列表。
 *
 * <p>规则（顺序很重要，它决定了回答里 {@code [n]} 的编号）：
 * <ul>
 *   <li>按 {@code score} 降序排列；<b>稳定排序</b>，同分保持入参顺序，因此已经按分数降序的
 *       检索结果顺序不变；</li>
 *   <li>按 {@code chunkId} 去重并保留<b>首次</b>出现（即分数最高的那条）；</li>
 *   <li>最多返回 3 条，避免回答末尾引用过长；</li>
 *   <li>snippet 去掉换行、把连续空白折叠成单个空格并去掉首尾空白，超过 120 字符截断并追加 {@code …}；</li>
 *   <li>title 为 {@code null} 或空白时回退为 {@code "文档 " + docId}；</li>
 *   <li>{@code source} 与 {@code score} 原样透传，便于前端区分 BM25/KNN/RRF 并排障。</li>
 * </ul>
 *
 * <p>与提示词的对应关系：{@link com.localmind.ai.chat.PromptBuilder} 按同一个 chunk 列表
 * 从 1 开始编号，本类按同一顺序产出引用，因此「引用第 n 条」==「提示词 [n]」。
 * 引用条数可能少于注入的 chunk 数（上限 3 条），此时引用是注入列表的前缀，编号仍然对齐。
 *
 * <p>本类无状态，线程安全；空输入返回空列表而不是 {@code null}。
 */
@Component
public class CitationService {

    /** 单次回答最多展示的引用条数。 */
    private static final int MAX_CITATIONS = 3;

    /** snippet 最大字符数（不含省略号）。 */
    private static final int MAX_SNIPPET_LENGTH = 120;

    private static final String ELLIPSIS = "…";

    private static final String TITLE_FALLBACK_PREFIX = "文档 ";

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * 由检索结果构建引用列表。
     *
     * @param chunks 召回结果，按分数降序最佳（其他顺序会先按分数稳定排序），可为 {@code null}
     * @return 按 chunk 去重、按分数降序的引用，最多 3 条；永不为 {@code null}
     */
    public List<Citation> build(List<ScoredChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return List.of();
        }
        List<ScoredChunk> ordered = chunks.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingDouble(ScoredChunk::score).reversed())
                .toList();
        List<Citation> citations = new ArrayList<>(MAX_CITATIONS);
        Set<Long> seenChunkIds = new HashSet<>();
        for (ScoredChunk chunk : ordered) {
            if (citations.size() >= MAX_CITATIONS) {
                break;
            }
            if (!seenChunkIds.add(chunk.chunkId())) {
                continue;
            }
            citations.add(new Citation(chunk.chunkId(), chunk.docId(), titleOf(chunk),
                    snippetOf(chunk.content()), chunk.source(), chunk.score()));
        }
        return List.copyOf(citations);
    }

    /**
     * 标题兜底：空白标题用文档 ID 生成可读标题。
     */
    private static String titleOf(ScoredChunk chunk) {
        String title = chunk.title();
        return title == null || title.isBlank() ? TITLE_FALLBACK_PREFIX + chunk.docId() : title;
    }

    /**
     * 摘录归一化：折叠空白、截断到 120 字符并以省略号收尾。
     */
    private static String snippetOf(String content) {
        if (content == null) {
            return "";
        }
        String normalized = WHITESPACE.matcher(content).replaceAll(" ").trim();
        if (normalized.length() <= MAX_SNIPPET_LENGTH) {
            return normalized;
        }
        return normalized.substring(0, MAX_SNIPPET_LENGTH) + ELLIPSIS;
    }
}
