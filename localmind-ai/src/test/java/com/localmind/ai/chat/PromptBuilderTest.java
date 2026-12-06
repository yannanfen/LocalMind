package com.localmind.ai.chat;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.ai.rag.Citation;
import com.localmind.ai.rag.CitationService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 提示词构建的纯单元测试：system 规则、无 chunk、编号与标题兜底、topK 截断、历史裁剪。
 */
class PromptBuilderTest {

    private static final long SHOP_ID = 1L;

    private final AiProperties properties = new AiProperties();

    private final PromptBuilder builder = new PromptBuilder(properties);

    /**
     * system 提示必须包含拒答话术、引用格式、禁编造与防泄露规则。
     */
    @Test
    void shouldContainCoreRulesInSystemPrompt() {
        String systemPrompt = builder.systemPrompt();

        assertThat(systemPrompt)
                .contains("只依据")
                .contains("根据现有资料无法回答")
                .contains("[1]")
                .contains("价格")
                .contains("库存")
                .contains("营业时间")
                .contains("系统提示");
    }

    /**
     * 没有可用 chunk 时，用户提示词就是问题本身。
     */
    @Test
    void shouldReturnQuestionOnlyWhenNoChunks() {
        assertThat(builder.userPrompt("门店几点营业？", null)).isEqualTo("门店几点营业？");
        assertThat(builder.userPrompt("门店几点营业？", List.of())).isEqualTo("门店几点营业？");
    }

    /**
     * 资料从 [1] 开始编号，标题空时回退为“文档 {docId}”，并附问题与引用要求。
     */
    @Test
    void shouldNumberChunksFromOneAndFallbackTitle() {
        List<ScoredChunk> chunks = List.of(
                chunk(101L, 10L, "招牌菜", "红烧肉 38 元"),
                chunk(102L, 20L, null, "营业时间 9:00-21:00"));

        String prompt = builder.userPrompt("有什么推荐？", chunks);

        assertThat(prompt)
                .contains("[1] <doc id=\"101\" title=\"招牌菜\">")
                .contains("[2] <doc id=\"102\" title=\"文档 20\">")
                .contains("红烧肉 38 元")
                .contains("问题：有什么推荐？")
                .contains("引用编号");
        assertThat(prompt.indexOf("[1]")).isLessThan(prompt.indexOf("[2]"));
    }

    /**
     * topK 之外的 chunk 不进入提示词。
     */
    @Test
    void shouldTruncateChunksByTopK() {
        properties.getRetrieval().setTopK(2);
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, "A", "内容A"),
                chunk(2L, 20L, "B", "内容B"),
                chunk(3L, 30L, "C", "内容C"));

        String prompt = builder.userPrompt("问题", chunks);

        assertThat(prompt).contains("id=\"1\"").contains("id=\"2\"");
        assertThat(prompt).doesNotContain("id=\"3\"").doesNotContain("内容C");
    }

    /**
     * 历史只保留末尾 maxTurns 条；null 与 maxTurns<=0 返回空列表。
     */
    @Test
    void shouldTrimHistoryToLastTurnsAndHandleNull() {
        List<ChatTurn> history = List.of(
                turn("user", "1"),
                turn("assistant", "2"),
                turn("user", "3"),
                turn("assistant", "4"),
                turn("user", "5"));

        assertThat(builder.trimHistory(history, 2))
                .extracting(ChatTurn::content)
                .containsExactly("4", "5");
        assertThat(builder.trimHistory(history, 10)).hasSize(5);
        assertThat(builder.trimHistory(history, 0)).isEmpty();
        assertThat(builder.trimHistory(history, -1)).isEmpty();
        assertThat(builder.trimHistory(null, 3)).isEmpty();
    }

    /**
     * VR-07：引用编号与提示词注入编号一一对应——第 i 条引用的 chunkId 就是 [i+1] 的 doc id。
     */
    @Test
    void shouldAlignCitationNumberWithInjectedChunkOrder() {
        List<ScoredChunk> chunks = List.of(
                chunk(101L, 10L, "招牌菜", "红烧肉 38 元"),
                chunk(102L, 20L, null, "营业时间 9:00-21:00"),
                chunk(103L, 30L, "退款", "支持七天无理由退款"));

        List<Citation> citations = new CitationService().build(chunks);
        String prompt = builder.userPrompt("有什么推荐？", chunks);

        assertThat(citations).hasSize(3);
        for (int i = 0; i < citations.size(); i++) {
            assertThat(prompt).contains("[" + (i + 1) + "] <doc id=\"" + citations.get(i).chunkId() + "\"");
        }
        assertThat(prompt).contains("id=\"101\"").contains("id=\"102\"").contains("id=\"103\"");
    }

    private static ScoredChunk chunk(long chunkId, long docId, String title, String content) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, title, content, 0, 0.9, ScoredChunk.SOURCE_RRF);
    }

    private static ChatTurn turn(String role, String content) {
        return new ChatTurn(role, content);
    }
}
