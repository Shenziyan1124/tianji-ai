package com.tianji.aigc.service.impl;

import cn.hutool.core.date.DateUtil;
import com.tianji.aigc.config.SystemPromptConfig;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.vo.ChatEventVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {

    private final ChatClient chatClient;
    private final SystemPromptConfig systemPromptConfig;

    // 通过一个容器,保存当前会话的id 以及是否生成的标识, 用于后续停止会话
    // 为什么不用一个变量, 得考虑到多并发的情况, 多并发就不能用一个变量
    // 容器实现 1.map 2.后续考虑到分布式情况, 可以考虑redis
    private static final Map<String, Boolean> GENERATE_STATUS = new ConcurrentHashMap<>();

    /**
     * 聊天
     *
     * @param question
     * @param sessionId
     * @return
     */
    @Override
    public Flux<ChatEventVO> chat(String question, String sessionId) {
        // 设置生成标识, 表示正在生成中,在停止会话的时候需要用到
        // GENERATE_STATUS.put(sessionId, true);

        return Flux.defer(() -> chatClient.prompt()
                        .system(promptSystemSpec -> promptSystemSpec
                                .text(systemPromptConfig.getChatSystemMessage().get()) // 系统提示词
                                .param("now", DateUtil.now()) // 提示词中的变量 now
                        )
                        .user(question) // 用户问题
                        .stream() // 流式生成
                        .chatResponse() // 大模型生成的响应
                        .doFirst(() -> GENERATE_STATUS.put(sessionId, true)) // 第一次生成的时候设置生成标识
                        .doOnError(e -> GENERATE_STATUS.remove(sessionId)) // 异常结束 -> 移除生成标识
                        .doOnComplete(() -> GENERATE_STATUS.remove(sessionId)) // 正常结束 -> 移除生成标识
                        .takeWhile(
                                // 看GENERATE_STATUS中是否有 sessionId 的记录, 如果没有则返回 false, 表示停止生成
                                response -> GENERATE_STATUS.getOrDefault(sessionId, false)
                        ) // 后续生成内容的条件, true -> 继续生成, false停止生成

                        .map(chatResponse -> {
                            // 大模型生成的内容
                            String text = chatResponse.getResult().getOutput().getText();
                            return ChatEventVO.builder()
                                    .eventData(text)
                                    .eventType(ChatEventTypeEnum.DATA.getValue())
                                    .build();
                        })
                        .concatWith(Flux.just(ChatEventVO.builder()
                                .eventType(ChatEventTypeEnum.STOP.getValue())
                                .build())) // 添加结束标记
                )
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
     * 停止聊天
     * @param sessionId
     */
    @Override
    public void stop(String sessionId) {
        // 移除生成标识, 表示生成结束
        GENERATE_STATUS.remove(sessionId);
    }
}
