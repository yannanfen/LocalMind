package com.localmind.ai.kb.index;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * VR-05：{@link HashEmbeddingClient} 的维度、确定性、归一化与区分度。
 */
class HashEmbeddingClientTest {

    @Test
    void shouldUseConfiguredDimensionAndDefaultTo1024() {
        assertThat(new HashEmbeddingClient().dimension()).isEqualTo(HashEmbeddingClient.DEFAULT_DIMENSION);
        assertThat(new HashEmbeddingClient().embedOne("退款政策")).hasSize(1024);
        assertThat(new HashEmbeddingClient(8).embedOne("退款政策")).hasSize(8);
    }

    @Test
    void shouldRejectNonPositiveDimension() {
        assertThatThrownBy(() -> new HashEmbeddingClient(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("向量维度必须为正数");
    }

    @Test
    void shouldBeDeterministicForSameText() {
        HashEmbeddingClient first = new HashEmbeddingClient(64);
        HashEmbeddingClient second = new HashEmbeddingClient(64);

        float[] left = first.embedOne("支持七天无理由退款");
        float[] right = second.embedOne("支持七天无理由退款");

        assertThat(left).containsExactly(right);
        // 同一实例多次调用也必须一致，不能依赖任何可变状态
        assertThat(first.embedOne("支持七天无理由退款")).containsExactly(left);
    }

    @Test
    void shouldNormalizeToUnitLength() {
        HashEmbeddingClient client = new HashEmbeddingClient(128);

        for (String text : List.of("退款", "退款规定", "a", "营业时间 10:00-22:00", "招牌菜")) {
            float[] vector = client.embedOne(text);
            double norm = 0.0;
            for (float value : vector) {
                norm += (double) value * value;
            }
            assertThat(Math.sqrt(norm)).as("L2 模长: %s", text).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
        }
    }

    @Test
    void shouldGiveLowCosineSimilarityForDifferentTexts() {
        HashEmbeddingClient client = new HashEmbeddingClient(HashEmbeddingClient.DEFAULT_DIMENSION);

        float[] refund = client.embedOne("退款规定");
        float[] businessHours = client.embedOne("营业时间是几点");

        assertThat(KbIndexSupport.cosine(refund, businessHours)).isLessThan(0.99);
        // hash 向量没有语义，实际相似度应在噪声量级（1024 维约 ±0.03）
        assertThat(Math.abs(KbIndexSupport.cosine(refund, businessHours))).isLessThan(0.2);
        // 同一文本自身必须完全相似
        assertThat(KbIndexSupport.cosine(refund, client.embedOne("退款规定"))).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void shouldReturnZeroVectorForEmptyText() {
        float[] zero = new HashEmbeddingClient(16).embedOne("");
        assertThat(zero).containsOnly(0.0f);
        assertThat(new HashEmbeddingClient(16).embedOne(null)).containsOnly(0.0f);
        // 零向量与任何向量的余弦都是 0，不会误命中
        assertThat(KbIndexSupport.cosine(zero, new float[16])).isZero();
    }

    @Test
    void shouldEmbedBatchInOrderAndHandleEmptyInput() {
        HashEmbeddingClient client = new HashEmbeddingClient(32);
        List<String> texts = new ArrayList<>(List.of("退款", "规定"));

        List<float[]> vectors = client.embed(texts);

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).containsExactly(client.embedOne("退款"));
        assertThat(vectors.get(1)).containsExactly(client.embedOne("规定"));
        assertThat(client.embed(null)).isEmpty();
        assertThat(client.embed(List.of())).isEmpty();
    }
}
