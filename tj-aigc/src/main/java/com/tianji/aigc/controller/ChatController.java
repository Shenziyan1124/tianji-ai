package com.tianji.aigc.controller;


import com.tianji.aigc.dto.ChatDTO;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.vo.ChatEventVO;
import com.tianji.common.annotations.NoWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.awt.*;

@Slf4j
@RestController// 表示这是一个REST控制器
@RequestMapping("/chat")
@RequiredArgsConstructor // 生成一个构造函数，该构造函数包含所有final属性和@NonNull属性
public class ChatController {

    private final ChatService chatService;

    /**
     * 聊天
     * @param chatDTO
     * @return 聊天结果
     */
    @NoWrapper // SSE 流式返回，不能被包装成 R
    @PostMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ChatEventVO> chat(@RequestBody ChatDTO chatDTO) {
        return chatService.chat(chatDTO.getQuestion(), chatDTO.getSessionId());
    }
}
