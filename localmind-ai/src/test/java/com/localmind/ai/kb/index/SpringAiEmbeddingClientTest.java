package com.localmind.ai.kb.index;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SpringAiEmbeddingClientTest {

    private static final int DIMENSIONS = 1024;

    @Mock
    private EmbeddingModel embeddingModel;

    /** 记录退避调用的毫秒数，替代真实 sleep。 */
    private final List<Long> sleepCalls = new ArrayList<>();

    private SpringAiEmbeddingClient client() {
        return new SpringAiEmbeddingClient(embeddingModel, 16, 3, DIMENSIONS, sleepCalls::add);
    }

    private static float[] vector() {
        return new float[DIMENSIONS];
    }

    @Test
    void shouldReturnEmptyListForNullOrEmptyInput() {
        SpringAiEmbeddingClient client = client();

        assertThat(client.embed(null)).isEmpty();
        assertThat(client.embed(List.of())).isEmpty();
        verifyNoInteractions(embeddingModel);
        assertThat(sleepCalls).isEmpty();
    }

    @Test
    void shouldSplitTextsIntoBatchesOfSixteen() {
        when(embeddingModel.embed(anyList())).thenAnswer(invocation -> {
            List<String> batch = invocation.getArgument(0);
            return batch.stream().map(text -> vector()).toList();
        });
        List<String> texts = IntStream.range(0, 33).mapToObj(i -> "text-" + i).toList();

        List<float[]> vectors = client().embed(texts);

        assertThat(vectors).hasSize(33);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(embeddingModel, times(3)).embed(captor.capture());
        assertThat(captor.getAllValues().stream().map(List::size).toList()).containsExactly(16, 16, 1);
        assertThat(captor.getAllValues().get(2)).containsExactly("text-32");
    }

    @Test
    void shouldRetryOnceAfterTransientFailure() {
        when(embeddingModel.embed(anyList()))
                .thenThrow(new IllegalStateException("timeout"))
                .thenReturn(List.of(vector()));

        List<float[]> vectors = client().embed(List.of("hello"));

        assertThat(vectors).hasSize(1);
        assertThat(sleepCalls).containsExactly(200L);
        verify(embeddingModel, times(2)).embed(anyList());
    }

    @Test
    void shouldUseExponentialBackoffUntilFourthAttemptSucceeds() {
        when(embeddingModel.embed(anyList()))
                .thenThrow(new IllegalStateException("first"))
                .thenThrow(new IllegalStateException("second"))
                .thenThrow(new IllegalStateException("third"))
                .thenReturn(List.of(vector()));

        List<float[]> vectors = client().embed(List.of("hello"));

        assertThat(vectors).hasSize(1);
        assertThat(sleepCalls).containsExactly(200L, 400L, 800L);
        verify(embeddingModel, times(4)).embed(anyList());
    }

    @Test
    void shouldThrowBizExceptionAfterRetriesExhausted() {
        when(embeddingModel.embed(anyList())).thenThrow(new IllegalStateException("boom"));

        BizException exception = catchThrowableOfType(() -> client().embed(List.of("hello")),
                BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).contains("文本向量化失败").contains("boom");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        verify(embeddingModel, times(4)).embed(anyList());
        assertThat(sleepCalls).containsExactly(200L, 400L, 800L);
    }

    @Test
    void shouldRejectVectorWithWrongDimensionsWithoutRetrying() {
        when(embeddingModel.embed(anyList())).thenReturn(List.of(new float[1023]));

        BizException exception = catchThrowableOfType(() -> client().embed(List.of("hello")),
                BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).isEqualTo("向量维度不一致");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        verify(embeddingModel, times(1)).embed(anyList());
        assertThat(sleepCalls).isEmpty();
    }

    @Test
    void shouldRejectVectorCountMismatchWithoutRetrying() {
        when(embeddingModel.embed(anyList())).thenReturn(List.of(vector()));

        BizException exception = catchThrowableOfType(() -> client().embed(List.of("hello", "world")),
                BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).isEqualTo("向量数量与输入不一致");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
        verify(embeddingModel, times(1)).embed(anyList());
        assertThat(sleepCalls).isEmpty();
    }

    @Test
    void shouldRejectNullText() {
        BizException exception = catchThrowableOfType(
                () -> client().embed(Arrays.asList("hello", null)), BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).isEqualTo("待向量化文本不能为 null");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        verifyNoInteractions(embeddingModel);
    }
}
