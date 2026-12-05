package com.localmind.ai.chat;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.SecurityUtils;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * AI 对话接口（AI-23）。
 *
 * <p>对话本身以 SSE 返回：每个 {@link ChatEvent} 作为一条命名事件下发，另外每
 * 15 秒发送一次 comment 心跳，防止网关/浏览器因空闲断开。主事件流出现
 * {@code done} 或 {@code error} 后通过 {@code takeUntil} 结束合并流，否则心跳
 * 会让 SSE 连接永久保持。客户端断开时 reactor 会取消订阅，{@code doFinally}
 * 记录取消信号。
 */
@RestController
@RequestMapping("/api/v1/ai")
public class ChatController {

    /** 心跳间隔。 */
    static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(15);
    /** SSE 结束事件类型。 */
    private static final String EVENT_DONE = ChatEvent.TYPE_DONE;
    /** SSE 错误事件类型。 */
    private static final String EVENT_ERROR = ChatEvent.TYPE_ERROR;

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatService chatService;
    private final ChatPersistenceService persistenceService;

    public ChatController(ChatService chatService, ChatPersistenceService persistenceService) {
        this.chatService = chatService;
        this.persistenceService = persistenceService;
    }

    /**
     * 流式提问。
     *
     * @param request 会话 ID（可空表示新建）、店铺 ID 与问题
     * @return 命名 SSE 事件流，附带 15 秒心跳
     */
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<ChatEvent>> chat(
            @RequestBody(required = false) ChatRequest request) {
        Long userId = SecurityUtils.currentUserId();
        Flux<ServerSentEvent<ChatEvent>> events = Flux.defer(() -> chatService.chat(userId, request))
                .map(event -> ServerSentEvent.builder(event).event(event.type()).build())
                .doFinally(signal -> log.debug("AI 对话流结束: {}", signal));
        Flux<ServerSentEvent<ChatEvent>> heartbeat = Flux.interval(HEARTBEAT_INTERVAL)
                .map(tick -> ServerSentEvent.<ChatEvent>builder().comment("ping").build());
        return events.mergeWith(heartbeat).takeUntil(ChatController::isTerminal);
    }

    /**
     * 当前用户的会话分页。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数，服务端上限 100
     * @return 会话分页结果
     */
    @GetMapping("/conversations")
    public ApiResponse<PageResult<ChatConversationResponse>> conversations(
            @RequestParam(value = "page", defaultValue = "1") long page,
            @RequestParam(value = "size", defaultValue = "20") long size) {
        return ApiResponse.ok(persistenceService.listConversations(
                SecurityUtils.currentUserId(), page, size));
    }

    /**
     * 会话历史消息。
     *
     * @param id 会话 ID
     * @return 消息列表；非本人会话按“会话不存在”返回 404
     */
    @GetMapping("/conversations/{id}/messages")
    public ApiResponse<List<ChatMessageResponse>> messages(@PathVariable("id") Long id) {
        return ApiResponse.ok(persistenceService.listMessages(id, SecurityUtils.currentUserId()));
    }

    /**
     * 删除会话及其消息。
     *
     * @param id 会话 ID
     * @return 空响应
     */
    @DeleteMapping("/conversations/{id}")
    public ApiResponse<Void> deleteConversation(@PathVariable("id") Long id) {
        persistenceService.deleteConversation(id, SecurityUtils.currentUserId());
        return ApiResponse.ok();
    }

    /**
     * 消息反馈。
     *
     * @param id      消息 ID
     * @param request 反馈内容，{@code rating} 只能为 1 或 -1
     * @return 空响应
     */
    @PostMapping("/messages/{id}/feedback")
    public ApiResponse<Void> feedback(@PathVariable("id") Long id,
                                      @RequestBody(required = false) FeedbackRequest request) {
        Integer rating = request == null ? null : request.rating();
        // 先做参数校验再取当前用户：非法请求不依赖登录态，也不会触达数据库。
        if (rating == null || (rating != 1 && rating != -1)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "反馈只能是 1（赞）或 -1（踩）");
        }
        persistenceService.feedback(id, SecurityUtils.currentUserId(), rating);
        return ApiResponse.ok();
    }

    private static boolean isTerminal(ServerSentEvent<ChatEvent> event) {
        if (event == null || event.event() == null) {
            return false;
        }
        return EVENT_DONE.equals(event.event()) || EVENT_ERROR.equals(event.event());
    }

    /**
     * 反馈请求体。
     *
     * @param rating 1 赞、-1 踩
     */
    public record FeedbackRequest(Integer rating) {
    }
}
