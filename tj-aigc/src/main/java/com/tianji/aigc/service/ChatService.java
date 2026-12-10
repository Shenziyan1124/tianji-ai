package com.tianji.aigc.service;

import com.tianji.aigc.vo.ChatEventVO;
import reactor.core.publisher.Flux;

public interface ChatService {

    /**
     * 聊天
     * @param question
     * @param sessionId
     * @return
     */
    Flux<ChatEventVO> chat(String question, String sessionId);

    /**
     * 停止聊天
     * @param sessionId
     */
    void stop(String sessionId);
}
