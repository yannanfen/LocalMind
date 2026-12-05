package com.localmind.ai.kb.chunk;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 父子块切分（AI-07）：父块 1200 token、子块 300 token，重叠 15%（父块 180、子块 45）。
 *
 * <p>设计取舍：
 * <ul>
 *   <li>所有长度判断都走 {@link TokenCounter}，默认实现见 {@link EstimateTokenCounter}；</li>
 *   <li>优先在句号/换行等句末标点处截断；若句末位置不足窗口一半，则按 token 上限硬切，
 *       保证「超长单段落」也能推进且不丢字；</li>
 *   <li>重叠从窗口末尾按 token 回退计算，因此重叠量稳定为配置值（文本末尾不足时除外）；</li>
 *   <li>父块、子块都保留原文切片（不做 strip），子块一定是父块的连续子串，
 *       便于外部用 offset 校验与回填上下文。</li>
 * </ul>
 *
 * <p>空文本/纯空白返回空列表；任何块都不会是空白块。
 */
@Component
public class TokenChunker {

    /** 父块 token 上限。 */
    public static final int PARENT_TOKENS = 1200;

    /** 子块 token 上限。 */
    public static final int CHILD_TOKENS = 300;

    /** 父块重叠 token 数（1200 * 15%）。 */
    public static final int PARENT_OVERLAP = 180;

    /** 子块重叠 token 数（300 * 15%）。 */
    public static final int CHILD_OVERLAP = 45;

    /** 句末截断至少要填满窗口的一半，避免一句话就切出一个过小的块。 */
    private static final int MIN_FILL_DIVISOR = 2;

    private final TokenCounter tokenCounter;

    public TokenChunker(TokenCounter tokenCounter) {
        this.tokenCounter = Objects.requireNonNull(tokenCounter, "tokenCounter 不能为空");
    }

    /**
     * 把整篇文档切成父块/子块。
     *
     * @param text 清洗后的文档文本，允许为 {@code null}
     * @return 按父块、子块顺序排列的切块结果；空文本返回空列表
     */
    public List<Chunk> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Chunk> chunks = new ArrayList<>();
        List<String> parents = splitParents(text);
        for (int parentIndex = 0; parentIndex < parents.size(); parentIndex++) {
            appendChildren(parents.get(parentIndex), parentIndex, chunks);
        }
        return chunks;
    }

    /** 第一层：按 1200 token 切父块，块间保留 180 token 重叠。 */
    private List<String> splitParents(String text) {
        List<String> parents = new ArrayList<>();
        int length = text.length();
        int start = 0;
        while (start < length) {
            int end = windowEnd(text, start, PARENT_TOKENS);
            end = preferSentenceEnd(text, start, end, PARENT_TOKENS);
            if (end <= start) {
                end = Math.min(length, start + 1);
            }
            String parent = text.substring(start, end);
            if (!parent.isBlank()) {
                parents.add(parent);
            }
            if (end >= length) {
                break;
            }
            start = nextStart(text, start, end, PARENT_OVERLAP);
        }
        return parents;
    }

    /** 第二层：在每个父块内按 300 token 切子块，子块间保留 45 token 重叠。 */
    private void appendChildren(String parentText, int parentIndex, List<Chunk> chunks) {
        int length = parentText.length();
        int start = 0;
        int childIndex = 0;
        while (start < length) {
            int end = windowEnd(parentText, start, CHILD_TOKENS);
            end = preferSentenceEnd(parentText, start, end, CHILD_TOKENS);
            if (end <= start) {
                end = Math.min(length, start + 1);
            }
            String child = parentText.substring(start, end);
            if (!child.isBlank()) {
                chunks.add(new Chunk(parentIndex, childIndex++, parentText, child, tokenCounter.count(child)));
            }
            if (end >= length) {
                break;
            }
            start = nextStart(parentText, start, end, CHILD_OVERLAP);
        }
    }

    /**
     * 二分查找以 {@code start} 开头、token 数不超过 {@code budget} 的最大结束下标。
     *
     * <p>依赖 {@link TokenCounter} 的单调性：前缀越长计数不减。
     */
    private int windowEnd(String text, int start, int budget) {
        int low = start;
        int high = text.length();
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (tokenCounter.count(text.substring(start, mid)) <= budget) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        if (low == start && start < text.length()) {
            // 单个字符就超过预算（或计数器返回 0/异常）时强制推进，避免死循环。
            low = start + 1;
        }
        return low;
    }

    /**
     * 若窗口内最后一个句末标点足够靠后，则截断到标点之后；否则保留硬切位置。
     *
     * <p>句末标点覆盖中英文句号/问号/叹号/分号与换行，英文句点要求后面是空白或文末，
     * 避免把 {@code 3.14}、{@code a.b} 误判为句子边界。
     */
    private int preferSentenceEnd(String text, int start, int end, int budget) {
        int cut = lastSentenceBoundary(text, start, end);
        if (cut <= start || cut >= end) {
            return end;
        }
        int prefixTokens = tokenCounter.count(text.substring(start, cut));
        return prefixTokens * MIN_FILL_DIVISOR >= budget ? cut : end;
    }

    /** 返回 {@code (start, end)} 内最后一个句末标点的下一位置；没有则返回 -1。 */
    private static int lastSentenceBoundary(String text, int start, int end) {
        for (int index = end - 1; index > start; index--) {
            char current = text.charAt(index);
            if (current == '\n' || current == '。' || current == '！' || current == '？'
                    || current == '；' || current == '!' || current == '?' || current == ';') {
                return index + 1;
            }
            if (current == '.' && (index + 1 == text.length() || Character.isWhitespace(text.charAt(index + 1)))) {
                return index + 1;
            }
        }
        return -1;
    }

    /**
     * 计算下一个窗口起点：从 {@code end} 回退约 {@code overlapTokens} 个 token。
     *
     * <p>必须落在 {@code (start, end)} 内：既保证有重叠，也保证循环能推进。
     */
    private int nextStart(String text, int start, int end, int overlapTokens) {
        if (end - start <= 1) {
            return end;
        }
        int next = overlapStart(text, start, end, overlapTokens);
        if (next <= start) {
            next = start + 1;
        }
        if (next >= end) {
            next = end - 1;
        }
        return next;
    }

    /**
     * 二分查找最小的 {@code s}，使 {@code text[s, end)} 的 token 数不超过重叠预算。
     *
     * <p>结果最大不超过 {@code overlapTokens}；若整段都不足预算则返回 {@code start}，
     * 由调用方兜底推进。
     */
    private int overlapStart(String text, int start, int end, int overlapTokens) {
        if (tokenCounter.count(text.substring(start, end)) <= overlapTokens) {
            return start;
        }
        int low = start + 1;
        int high = end;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (tokenCounter.count(text.substring(mid, end)) <= overlapTokens) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        return low;
    }
}
