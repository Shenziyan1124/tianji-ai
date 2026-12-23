package com.tianji.aigc.service.impl;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.tianji.aigc.config.SystemPromptConfig;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.vo.ChatEventVO;
import com.tianji.common.utils.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {

    private final VectorStore vectorStore;

    public static final ChatEventVO STOP_EVENT = ChatEventVO.builder()
            .eventType(ChatEventTypeEnum.STOP.getValue())
            .build();
    private final ChatClient chatClient;
    private final SystemPromptConfig systemPromptConfig;

    // 通过一个容器,保存当前会话的id 以及是否生成的标识, 用于后续停止会话
    // 为什么不用一个变量, 得考虑到多并发的情况, 多并发就不能用一个变量
    // 容器实现 1.map 2.后续考虑到分布式情况, 可以考虑redis
    // 一 map版本
    // private static final Map<String, Boolean> GENERATE_STATUS = new ConcurrentHashMap<>();

    // 二 redis版本
    private final StringRedisTemplate redisTemplate;
    private static final String GEN_KEY = "chat:gen:";
    // TTL 只是兜底，防止实例崩溃后标记永久残留；要大于一次回答的最长耗时
    private static final Duration GEN_TTL = Duration.ofMinutes(10);

    // 三 本地缓存版：token 热路径只读本地开关，每 500ms 从 Redis 同步一次
    // key: sessionId, value: 这条流自己的开关（每个请求独一份，方便区分新旧请求）
    private final Map<String, AtomicBoolean> localFlags = new ConcurrentHashMap<>();
    private static final Duration SYNC_INTERVAL = Duration.ofMillis(500);


    private final ChatMemory chatMemory;
    // 会话记忆的底层存储（Redis/MySQL/Mongo 由 SpringAIConfig 按配置选择），
    // 这里用来把工具查到的卡片参数补写到最后一条 assistant 消息上
    private final ChatMemoryRepository chatMemoryRepository;

    /**
     * 聊天
     *
     * @param question
     * @param sessionId
     * @return
     */
    @Override
    public Flux<ChatEventVO> chat(String question, String sessionId) {
        // 将对话id转换为会话id
        String conversationId = ChatService.getConversationId(sessionId);

        // 获取用户id
        Long userId = UserContext.getUser();

        // 【修复1】requestId 必须每次请求生成一个，不能写成类的成员变量：
        // ChatServiceImpl 是单例 Bean，成员变量只在启动时初始化一次，
        // 所有请求共用同一个 requestId，并发时会互相覆盖工具结果。
        String requestId = IdUtil.simpleUUID();

        // 一 map版本
        // 设置生成标识, 表示正在生成中,在停止会话的时候需要用到
        // GENERATE_STATUS.put(sessionId, true);

        // 二 redis版本
        redisTemplate.opsForValue().set(GEN_KEY + sessionId, "1", GEN_TTL);

        // 本地开关：token 热路径只读它，不产生网络调用
        AtomicBoolean generating = new AtomicBoolean(true);
        // 从 Redis 同步状态的定时任务，流结束时释放
        AtomicReference<Disposable> poller = new AtomicReference<>();


        // 大模型输出内容的缓存器，用于在输出中断后的数据存储
        StringBuilder outputBuilder = new StringBuilder();

        // 创建RAG增强
        var qaAdvisor = QuestionAnswerAdvisor.builder(this.vectorStore)
                .searchRequest(
                        SearchRequest.builder().similarityThreshold(0.6d).topK(6).build()
                )
                .build();

        return Flux.defer(() -> {
                    // 订阅时向 Redis 确认一次：停止请求可能比订阅先到
                    if (!isGeneratingInRedis(sessionId)) {
                        return Flux.empty();
                    }
                    generating.set(true);
                    // 登记本地开关，并启动每 500ms 一次的同步
                    localFlags.put(sessionId, generating);
                    poller.set(Flux.interval(SYNC_INTERVAL)
                            // Redis 是阻塞调用，放到弹性线程池，别占用 parallel 调度线程
                            .publishOn(Schedulers.boundedElastic())
                            .subscribe(tick -> {
                                try {
                                    generating.set(isGeneratingInRedis(sessionId));
                                } catch (Exception e) {
                                    log.warn("同步生成状态失败, sessionId={}", sessionId, e);
                                }
                            }));

                    return chatClient.prompt()
                            .system(promptSystemSpec -> promptSystemSpec
                                    .text(systemPromptConfig.getChatSystemMessage().get()) // 系统提示词
                                    .param("now", DateUtil.now()) // 提示词中的变量 now
                            )
                            .advisors(advisor -> advisor
                                    // 设置RAG增强
                                    .advisors(qaAdvisor)
                                    .param(ChatMemory.CONVERSATION_ID, conversationId)) // 设置对话记忆中的对话id
                            .toolContext(Map.of(Constant.REQUEST_ID, requestId,Constant.USER_ID, userId))  // 向工具中添加请求id
                            .user(question) // 用户问题
                            .stream() // 流式生成
                            .chatResponse() // 大模型生成的响应
                            // 只读本地开关（纳秒级），停止延迟最多一个同步周期（500ms）
                            .takeWhile(response -> generating.get())
                            .map(chatResponse -> {
                                // 大模型生成的内容
                                String text = chatResponse.getResult().getOutput().getText();

                                // 追加到输出内容中
                                outputBuilder.append(text);

                                return ChatEventVO.builder()
                                        .eventData(text)
                                        .eventType(ChatEventTypeEnum.DATA.getValue())
                                        .build();
                            });
                })
                // 工具查到的课程结果通过 PARAM 事件带给前端，前端据此渲染课程卡片。
                // 这里必须用 defer 延迟执行：等到订阅这段流时，模型文本流已经结束，
                // 工具也早已执行完并把结果写进了 ToolResultHolder，此时才能取到数据。
                .concatWith(Flux.defer(() -> {
                    Map<String, Object> stringObjectMap = ToolResultHolder.get(requestId);
                    if (ObjectUtil.isNotEmpty(stringObjectMap)) {
                        // 【修复5】正常生成完成时，把本次工具结果补进最后一条 assistant 消息的 metadata，
                        // 这样 MessageUtil.toJson 才能把 params 存进 MySQL/Redis/Mongo 的消息 JSON，
                        // 历史会话查询时前端才能继续渲染卡片。
                        // 加 generating 判断是为了避免用户点“停止”时把本次卡片错误地挂到上一条回答上。
                        if (generating.get()) {
                            attachParamsToLastAssistant(conversationId, stringObjectMap);
                        }
                        return Flux.just(ChatEventVO.builder()
                                        .eventType(ChatEventTypeEnum.PARAM.getValue())
                                        .eventData(stringObjectMap)
                                        .build(),
                                STOP_EVENT
                        );
                    }

                    // 正常结束 / 被停止 / 异常，都补一个 STOP 事件
                    return Flux.just(STOP_EVENT);
                }))


                .doFinally(signal -> {
                    // 释放轮询任务，避免线程/任务泄漏
                    Disposable disposable = poller.getAndSet(null);
                    if (disposable != null) {
                        disposable.dispose();
                    }
                    // 只移除自己的开关，避免误删同一会话的新请求
                    localFlags.remove(sessionId, generating);

                    // 【修复2】无论正常完成、被停止还是异常，都要清掉本次请求暂存的工具结果。
                    // 如果只在 concatWith 里清理，用户点停止或流报错时不会走到那里，
                    // 静态 Map 里的数据就会一直留着，长期运行会内存泄漏。
                    ToolResultHolder.remove(requestId);

                    // 2. 只有"被中断"才补写半截回答
                    //    正常完成时，MessageChatMemoryAdvisor 已经写过完整回答了，别重复
                    boolean interrupted = signal == SignalType.CANCEL || !generating.get();
                    if (interrupted) {
                        saveStopHistoryRecord(conversationId, outputBuilder.toString());
                    }
                })
                .onErrorResume(e -> {
                    log.error("聊天失败", e);
                    return Flux.just(
                            ChatEventVO.builder()
                                    .eventType(ChatEventTypeEnum.DATA.getValue())
                                    .eventData("服务器繁忙, 请稍后再试")
                                    .build(),
                            ChatEventVO.builder()
                                    .eventType(ChatEventTypeEnum.STOP.getValue())
                                    .build()
                    );
                });

    }

    /**
     * 是否还在生成中：Redis 中存在标记表示继续生成，被删除表示停止
     */
    private boolean isGeneratingInRedis(String sessionId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(GEN_KEY + sessionId));
    }

    /**
     * 停止聊天
     *
     * @param sessionId
     */
    @Override
    public void stop(String sessionId) {
        // 1. 删除 Redis 标记：其他实例最多 500ms 后同步到本地开关
        redisTemplate.delete(GEN_KEY + sessionId);
        // 2. 本实例有这条流的话，立即关掉本地开关，不用等下一次同步
        AtomicBoolean flag = localFlags.get(sessionId);
        if (flag != null) {
            flag.set(false);
        }
    }

    /**
     * 把工具结果（卡片数据）补写到本次回答对应的 assistant 消息 metadata 中。
     * <p>
     * 为什么需要这一步：MessageChatMemoryAdvisor 保存 assistant 消息时只拿模型返回的文本，
     * 它不知道 ToolResultHolder 里的卡片数据；而 MessageUtil.toJson 又只从 metadata 里取 params。
     * 所以这里在模型流结束后，找到最后一条 assistant 消息，把 params 写进它的 metadata 再保存回去。
     *
     * @param conversationId 对话id
     * @param params         本次请求工具产生的参数（课程卡片等）
     */
    private void attachParamsToLastAssistant(String conversationId, Map<String, Object> params) {
        try {
            // chatMemory.get 返回的 List 可能不可变，先复制一份再修改
            List<Message> messages = new ArrayList<>(chatMemory.get(conversationId));

            // 从后往前找最后一条 assistant 消息
            for (int i = messages.size() - 1; i >= 0; i--) {
                if (messages.get(i) instanceof AssistantMessage assistant) {
                    // AssistantMessage 不可变，复制 metadata 后重新构造一条
                    Map<String, Object> metadata = new HashMap<>(assistant.getMetadata());
                    metadata.put("params", params);

                    messages.set(i, new AssistantMessage(
                            assistant.getText(),
                            metadata,
                            assistant.getToolCalls(),
                            assistant.getMedia()));

                    // 全量覆盖保存，下次 chatMemory.get 就能读到带 params 的消息
                    chatMemoryRepository.saveAll(conversationId, messages);
                    return;
                }
            }
        } catch (Exception e) {
            // 历史记录补写失败不能影响本次实时回答和卡片推送，只记录日志
            log.error("保存卡片参数到对话记忆失败, conversationId={}", conversationId, e);
        }
    }

    /**
     * 保存停止输出的记录
     *
     * @param conversationId 会话id
     * @param content        大模型输出的内容
     */
    private void saveStopHistoryRecord(String conversationId, String content) {
        if (StrUtil.isBlank(content)) {
            return;   // 还没吐第一个字就点了停止，没必要存一条空回答
        }

        try {
            chatMemory.add(conversationId, new AssistantMessage(content));
        } catch (Exception e) {
            // 必须自己 catch：Reactor 回调里抛出的异常会被丢弃，只会打一行 onErrorDropped
            log.error("保存中断回答失败,conversationId={}", conversationId, e);
        }
    }
}
