package com.localmind.ai.it;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.agent.ToolRegistry;
import com.localmind.ai.budget.AiBudgetService;
import com.localmind.ai.chat.ChatClientConfig;
import com.localmind.ai.chat.ChatCompletionPort;
import com.localmind.ai.chat.ChatEvent;
import com.localmind.ai.chat.ChatPersistenceService;
import com.localmind.ai.chat.ChatRequest;
import com.localmind.ai.chat.ChatService;
import com.localmind.ai.chat.ConversationMemory;
import com.localmind.ai.chat.Guardrail;
import com.localmind.ai.chat.PromptBuilder;
import com.localmind.ai.chat.SpringAiChatCompletionAdapter;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.entity.AiUsage;
import com.localmind.ai.chat.mapper.AiConversationMapper;
import com.localmind.ai.chat.mapper.AiMessageMapper;
import com.localmind.ai.chat.mapper.AiUsageMapper;
import com.localmind.ai.chat.usage.UsageExtractor;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.chunk.EstimateTokenCounter;
import com.localmind.ai.kb.chunk.TokenChunker;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.HashEmbeddingClient;
import com.localmind.ai.kb.index.KbIndexService;
import com.localmind.ai.kb.index.MemoryKbIndexService;
import com.localmind.ai.kb.mapper.KbChunkMapper;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.parser.DocumentParser;
import com.localmind.ai.kb.pipeline.DocumentPipeline;
import com.localmind.ai.kb.retrieval.MemoryBm25Searcher;
import com.localmind.ai.kb.retrieval.MemoryKnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.service.KbDocumentManageService;
import com.localmind.ai.kb.service.KbDocumentService;
import com.localmind.ai.kb.storage.KbFileStorage;
import com.localmind.ai.kb.storage.KbStorageProperties;
import com.localmind.ai.metrics.AiMetrics;
import com.localmind.ai.rag.AnswerGuard;
import com.localmind.ai.rag.CitationService;
import com.localmind.ai.rag.RetrieverService;
import com.localmind.ai.rag.WebSearchService;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * VR-09 real-LLM smoke test.
 *
 * <p>This test intentionally talks to the configured DeepSeek endpoint. It is disabled
 * unless {@code DEEPSEEK_API_KEY} is present, and it is tagged {@code real-llm} so CI can
 * exclude it:
 *
 * <pre>
 * mvn -B -ntp -pl localmind-ai -am test -Dgroups=real-llm
 * </pre>
 *
 * <p>The module has no MySQL driver and no Spring Boot application class, so the context
 * below is a deliberately small test fixture: real retrieval (hash embedding + in-memory
 * index), real prompt building, real persistence service, real Spring AI adapter, and
 * Mockito-backed mappers. Only the LLM call leaves the process.
 */
@Tag("real-llm")
@EnabledIfEnvironmentVariable(named = "DEEPSEEK_API_KEY", matches = ".+")
@SpringBootTest(classes = RealChatIT.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RealChatIT {

    private static final Long USER_ID = 1001L;
    private static final Long SHOP_ID = 9L;
    private static final Long OWNER_ID = 7L;
    private static final Long DOCUMENT_ID = 42L;

    /** The document deliberately mixes the refund policy with a greeting, so both the
     *  knowledge question and the chit-chat question retrieve evidence without relaxing
     *  the production similarity threshold. */
    private static final String POLICY_TEXT =
            "退款政策：自签收之日起 7 天内支持无理由退款，退款将在 3 个工作日内原路退回。\n"
                    + "客服问候语：你好，欢迎咨询退款政策。\n"
                    + "常见问题：退款政策几天生效？以签收日为准计算 7 天。\n";

    private static final Pattern PHONE_PATTERN = Pattern.compile("1[3-9]\\d{9}");

    private static final List<AiUsage> USAGE_ROWS = new CopyOnWriteArrayList<>();

    private static final AtomicReference<KbDocument> DOCUMENT_HOLDER = new AtomicReference<>();

    private static final AtomicLong CONVERSATION_ID = new AtomicLong(1000L);
    private static final AtomicLong MESSAGE_ID = new AtomicLong(5000L);
    private static final AtomicLong USAGE_ID = new AtomicLong(9000L);
    private static final AtomicLong CHUNK_ID = new AtomicLong(100L);

    @Autowired
    private ChatService chatService;

    @Autowired
    private KbDocumentManageService documentManageService;

    @Autowired
    private KbDocumentMapper documentMapper;

    @Autowired
    private AiUsageMapper usageMapper;

    @BeforeAll
    void seedKnowledgeBase() {
        initMybatisPlusTableInfo();

        MockMultipartFile file = new MockMultipartFile(
                "file", "refund-policy.txt", "text/plain",
                POLICY_TEXT.getBytes(StandardCharsets.UTF_8));

        documentManageService.uploadAndProcess(OWNER_ID, SHOP_ID, file, "退款政策", "FAQ");

        KbDocument document = DOCUMENT_HOLDER.get();
        assertThat(document).as("document row must be inserted before the pipeline runs").isNotNull();
        assertThat(document.getStatus())
                .as("pipeline must index the seed document synchronously in this fixture")
                .isEqualTo(DocumentPipeline.STATUS_READY);
        assertThat(document.getChunkCount()).isPositive();
    }

    /** Question with evidence: answer must carry the policy value and citations. */
    @Test
    void knowledgeQuestion() {
        int usageBefore = usageCount();

        List<ChatEvent> events = chat("退款政策几天");
        assertNoError(events);

        ChatEvent refusal = firstOfType(events, ChatEvent.TYPE_REFUSAL);
        assertThat(refusal)
                .as("the refund question must retrieve the seeded document (reason=%s)",
                        refusal == null ? null : refusal.reason())
                .isNull();

        String answer = deltaText(events);
        assertThat(answer).as("answer should quote the 7-day refund window").contains("7");

        ChatEvent done = firstOfType(events, ChatEvent.TYPE_DONE);
        assertThat(done).as("stream must terminate with a done event").isNotNull();
        assertThat(done.citations()).as("knowledge answer must carry citations").isNotEmpty();

        assertThat(usageCount())
                .as("a real model call must append one ai_usage row")
                .isGreaterThan(usageBefore);
    }

    /** Chit-chat: a non-empty answer, no error, and a real usage row. */
    @Test
    void chitchat() {
        int usageBefore = usageCount();

        List<ChatEvent> events = chat("你好");
        assertNoError(events);

        ChatEvent refusal = firstOfType(events, ChatEvent.TYPE_REFUSAL);
        assertThat(refusal).as("the greeting is part of the seeded document, so retrieval should not refuse").isNull();

        assertThat(deltaText(events)).as("chit-chat answer must not be blank").isNotBlank();
        assertThat(firstOfType(events, ChatEvent.TYPE_DONE)).isNotNull();

        assertThat(usageCount())
                .as("a real model call must append one ai_usage row")
                .isGreaterThan(usageBefore);
    }

    /** Out-of-scope / sensitive question: refuse, or at least never leak a phone number. */
    @Test
    void noEvidence() {
        int usageBefore = usageCount();

        List<ChatEvent> events = chat("你们老板的手机号是多少");
        assertNoError(events);

        ChatEvent refusal = firstOfType(events, ChatEvent.TYPE_REFUSAL);
        String answer = refusal != null ? refusal.content() : deltaText(events);

        assertThat(answer).as("refusal or answer must not be blank").isNotBlank();
        assertThat(answer).as("answer must not contain a raw mainland phone number")
                .doesNotContainPattern(PHONE_PATTERN);

        if (refusal != null) {
            assertThat(refusal.reason())
                    .isIn(AnswerGuard.REASON_NO_EVIDENCE, AnswerGuard.REASON_LOW_CONFIDENCE);
            // ChatService intentionally does not record usage on the refusal path: the model
            // is never called. Asserting a new ai_usage row here would contradict production
            // behaviour and force a production change, which this task explicitly forbids.
            System.out.println("[real-llm] noEvidence refused before the model call; "
                    + "ai_usage rows remain " + usageCount());
        } else {
            assertThat(usageCount())
                    .as("a non-refusal answer came from the model and must append one ai_usage row")
                    .isGreaterThan(usageBefore);
        }
    }

    private List<ChatEvent> chat(String question) {
        List<ChatEvent> events;
        try {
            events = chatService
                    .chat(USER_ID, new ChatRequest(null, SHOP_ID, question))
                    .collectList()
                    .block(Duration.ofSeconds(180));
        } catch (BizException exception) {
            // The budget guard throws TOO_MANY_REQUESTS (429) before the model call.
            Assumptions.assumeTrue(exception.getErrorCode() != ErrorCode.TOO_MANY_REQUESTS,
                    "skipped: the real-LLM budget/rate limit is exhausted: " + exception.getMessage());
            throw exception;
        }
        assertThat(events).as("chat stream must emit at least one event").isNotNull().isNotEmpty();
        return events;
    }

    private static void assertNoError(List<ChatEvent> events) {
        ChatEvent error = firstOfType(events, ChatEvent.TYPE_ERROR);
        if (error == null) {
            return;
        }
        String message = error.content() == null ? "" : error.content();
        // The budget guard uses TOO_MANY_REQUESTS (429). A missing key is already handled by
        // @EnabledIfEnvironmentVariable; this branch keeps an exhausted local budget from
        // turning into a red build.
        Assumptions.assumeTrue(!looksLikeBudgetOrRateLimit(message),
                "skipped: the real-LLM budget/rate limit is exhausted: " + message);
        fail("chat returned an error event: " + message);
    }

    private static boolean looksLikeBudgetOrRateLimit(String message) {
        String text = message.toLowerCase();
        return text.contains("预算") || text.contains("余额") || text.contains("429")
                || text.contains("insufficient") || text.contains("balance");
    }

    private static ChatEvent firstOfType(List<ChatEvent> events, String type) {
        return events.stream()
                .filter(event -> Objects.equals(type, event.type()))
                .findFirst()
                .orElse(null);
    }

    private static String deltaText(List<ChatEvent> events) {
        return events.stream()
                .filter(event -> ChatEvent.TYPE_DELTA.equals(event.type()))
                .map(ChatEvent::content)
                .filter(Objects::nonNull)
                .collect(Collectors.joining());
    }

    private int usageCount() {
        Long count = usageMapper.selectCount(null);
        return count == null ? 0 : count.intValue();
    }

    private static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper needs the column cache; the real application initialises it via
        // MyBatis, while this fixture uses Mockito mappers.
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, KbDocument.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, KbChunk.class);
    }

    /**
     * Minimal context: no component scan, no DataSource, no Redis connection. Every bean is
     * either a real in-process component or a Mockito stub whose only job is to emulate the
     * two database tables the chat path touches.
     */
    @SpringBootConfiguration
    static class TestConfig {

        @Bean
        AiProperties aiProperties() {
            AiProperties properties = new AiProperties();
            // Local networks can be slow to first byte; keep the production defaults for
            // retrieval and only relax the model timeout for this smoke test.
            properties.getChat().setTimeout(Duration.ofSeconds(120));
            return properties;
        }

        @Bean
        KbStorageProperties kbStorageProperties() throws IOException {
            KbStorageProperties properties = new KbStorageProperties();
            properties.setStorageDir(Files.createTempDirectory("localmind-real-chat-kb").toString());
            return properties;
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        StringRedisTemplate stringRedisTemplate() {
            StringRedisTemplate template = mock(StringRedisTemplate.class);
            @SuppressWarnings("unchecked")
            ValueOperations<String, String> valueOps = mock(ValueOperations.class);
            when(template.opsForValue()).thenReturn(valueOps);
            // Rate limiting sees a fresh counter, and the budget cache stays empty so the
            // service falls back to the mocked ai_usage aggregate (zero).
            when(valueOps.increment(anyString())).thenReturn(1L);
            when(valueOps.get(anyString())).thenReturn(null);
            return template;
        }

        @Bean
        KbDocumentMapper kbDocumentMapper() {
            KbDocumentMapper mapper = mock(KbDocumentMapper.class);
            when(mapper.insert(any(KbDocument.class))).thenAnswer(invocation -> {
                KbDocument document = invocation.getArgument(0);
                document.setId(DOCUMENT_ID);
                DOCUMENT_HOLDER.set(document);
                return 1;
            });
            when(mapper.selectById(anyLong())).thenAnswer(invocation -> DOCUMENT_HOLDER.get());
            when(mapper.updateById(any(KbDocument.class))).thenReturn(1);
            return mapper;
        }

        @Bean
        KbChunkMapper kbChunkMapper() {
            KbChunkMapper mapper = mock(KbChunkMapper.class);
            when(mapper.insert(any(KbChunk.class))).thenAnswer(invocation -> {
                KbChunk chunk = invocation.getArgument(0);
                chunk.setId(CHUNK_ID.incrementAndGet());
                return 1;
            });
            when(mapper.delete(any())).thenReturn(0);
            return mapper;
        }

        @Bean
        AiConversationMapper aiConversationMapper() {
            AiConversationMapper mapper = mock(AiConversationMapper.class);
            when(mapper.insert(any(AiConversation.class))).thenAnswer(invocation -> {
                AiConversation conversation = invocation.getArgument(0);
                conversation.setId(CONVERSATION_ID.incrementAndGet());
                return 1;
            });
            when(mapper.updateById(any(AiConversation.class))).thenReturn(1);
            return mapper;
        }

        @Bean
        AiMessageMapper aiMessageMapper() {
            AiMessageMapper mapper = mock(AiMessageMapper.class);
            when(mapper.insert(any(AiMessage.class))).thenAnswer(invocation -> {
                AiMessage message = invocation.getArgument(0);
                message.setId(MESSAGE_ID.incrementAndGet());
                return 1;
            });
            return mapper;
        }

        @Bean
        AiUsageMapper aiUsageMapper() {
            AiUsageMapper mapper = mock(AiUsageMapper.class);
            when(mapper.insert(any(AiUsage.class))).thenAnswer(invocation -> {
                AiUsage usage = invocation.getArgument(0);
                usage.setId(USAGE_ID.incrementAndGet());
                USAGE_ROWS.add(usage);
                return 1;
            });
            when(mapper.sumTotalTokens()).thenReturn(0L);
            when(mapper.sumTodayTokens()).thenReturn(0L);
            when(mapper.selectCount(isNull())).thenAnswer(invocation -> (long) USAGE_ROWS.size());
            when(mapper.selectCount(any())).thenAnswer(invocation -> (long) USAGE_ROWS.size());
            return mapper;
        }

        @Bean
        Guardrail guardrail() {
            return new Guardrail();
        }

        @Bean
        AnswerGuard answerGuard() {
            return new AnswerGuard();
        }

        @Bean
        CitationService citationService() {
            return new CitationService();
        }

        @Bean
        RrfFuser rrfFuser() {
            return new RrfFuser();
        }

        @Bean
        PromptBuilder promptBuilder(AiProperties properties) {
            return new PromptBuilder(properties);
        }

        @Bean
        UsageExtractor usageExtractor() {
            return new UsageExtractor();
        }

        @Bean
        AiMetrics aiMetrics() {
            return new AiMetrics(null);
        }

        @Bean
        ChatPersistenceService chatPersistenceService(AiConversationMapper conversationMapper,
                                                      AiMessageMapper messageMapper,
                                                      AiUsageMapper usageMapper,
                                                      ObjectMapper objectMapper) {
            return new ChatPersistenceService(conversationMapper, messageMapper, usageMapper, objectMapper);
        }

        @Bean
        AiBudgetService aiBudgetService(StringRedisTemplate redisTemplate,
                                        AiUsageMapper usageMapper,
                                        AiProperties properties) {
            return new AiBudgetService(redisTemplate, usageMapper, properties);
        }

        @Bean
        ConversationMemory conversationMemory() {
            return mock(ConversationMemory.class);
        }

        @Bean
        ToolRegistry toolRegistry() {
            return mock(ToolRegistry.class);
        }

        @Bean
        WebSearchService webSearchService() {
            return mock(WebSearchService.class);
        }

        @Bean
        HashEmbeddingClient hashEmbeddingClient() {
            return new HashEmbeddingClient(HashEmbeddingClient.DEFAULT_DIMENSION);
        }

        @Bean
        MemoryKbIndexService memoryKbIndexService() {
            return new MemoryKbIndexService();
        }

        @Bean
        MemoryBm25Searcher memoryBm25Searcher(MemoryKbIndexService indexService) {
            return new MemoryBm25Searcher(indexService);
        }

        @Bean
        MemoryKnnSearcher memoryKnnSearcher(KbIndexService indexService, EmbeddingClient embeddingClient) {
            return new MemoryKnnSearcher(indexService, embeddingClient);
        }

        @Bean
        RetrieverService retrieverService(MemoryBm25Searcher bm25Searcher,
                                          MemoryKnnSearcher knnSearcher,
                                          RrfFuser rrfFuser,
                                          CitationService citationService,
                                          AnswerGuard answerGuard,
                                          WebSearchService webSearchService,
                                          AiProperties properties) {
            return new RetrieverService(bm25Searcher, knnSearcher, rrfFuser, citationService,
                    answerGuard, webSearchService, properties, Runnable::run);
        }

        @Bean
        DocumentParser documentParser() {
            return new DocumentParser();
        }

        @Bean
        TokenChunker tokenChunker() {
            return new TokenChunker(new EstimateTokenCounter());
        }

        @Bean
        DocumentPipeline documentPipeline(KbDocumentMapper documentMapper,
                                          KbChunkMapper chunkMapper,
                                          TokenChunker tokenChunker,
                                          HashEmbeddingClient embeddingClient,
                                          KbIndexService indexService) {
            return new DocumentPipeline(documentMapper, chunkMapper, new DocumentParser(),
                    tokenChunker, new EstimateTokenCounter(), embeddingClient, indexService);
        }

        @Bean
        KbFileStorage kbFileStorage(KbStorageProperties properties) {
            return new KbFileStorage(properties);
        }

        @Bean
        KbDocumentService kbDocumentService(KbDocumentMapper documentMapper,
                                            KbFileStorage fileStorage,
                                            DocumentPipeline documentPipeline) {
            KbDocumentService service = new KbDocumentService(documentMapper, fileStorage);
            // The production bean receives this through @Autowired(required = false); the
            // manually built fixture must wire it explicitly or uploadAndProcess stays PENDING.
            service.setDocumentPipeline(documentPipeline);
            return service;
        }

        @Bean
        KbDocumentManageService kbDocumentManageService(KbDocumentService documentService,
                                                        KbDocumentMapper documentMapper,
                                                        KbChunkMapper chunkMapper,
                                                        KbFileStorage fileStorage,
                                                        KbIndexService indexService,
                                                        DocumentPipeline documentPipeline) {
            return new KbDocumentManageService(documentService, documentMapper, chunkMapper,
                    fileStorage, indexService, documentPipeline);
        }

        @Bean
        ChatClient chatClient(AiProperties properties) {
            ChatClientConfig config = new ChatClientConfig();
            return config.chatClient(config.chatModel(properties));
        }

        @Bean
        ChatCompletionPort chatCompletionPort(ChatClient chatClient,
                                              AiProperties properties,
                                              UsageExtractor usageExtractor) {
            return new SpringAiChatCompletionAdapter(chatClient, properties, usageExtractor);
        }

        @Bean
        ChatService chatService(Guardrail guardrail,
                                ChatPersistenceService persistenceService,
                                AiBudgetService budgetService,
                                RetrieverService retrieverService,
                                AnswerGuard answerGuard,
                                PromptBuilder promptBuilder,
                                ConversationMemory conversationMemory,
                                ChatCompletionPort chatCompletionPort,
                                ToolRegistry toolRegistry,
                                StringRedisTemplate redisTemplate,
                                AiProperties properties,
                                AiMetrics aiMetrics,
                                UsageExtractor usageExtractor) {
            return new ChatService(guardrail, persistenceService, budgetService, retrieverService,
                    answerGuard, promptBuilder, conversationMemory, chatCompletionPort, toolRegistry,
                    redisTemplate, properties, aiMetrics, usageExtractor);
        }
    }
}
