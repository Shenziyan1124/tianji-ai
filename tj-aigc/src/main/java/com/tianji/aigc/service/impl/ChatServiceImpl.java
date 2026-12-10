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

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {

    private final ChatClient chatClient;
    private final SystemPromptConfig systemPromptConfig;

    /**
     * 聊天
     *
     * @param question
     * @param sessionId
     * @return
     */
    @Override
    public Flux<ChatEventVO> chat(String question, String sessionId) {
        return Flux.defer(() -> chatClient.prompt()
                        .system(promptSystemSpec -> promptSystemSpec
                                .text(systemPromptConfig.getChatSystemMessage().get()) // 系统提示词
                                .param("now", DateUtil.now()) // 提示词中的变量 now
                        )
                        .user(question) // 用户问题
                        .stream()
                        .chatResponse()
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
}
