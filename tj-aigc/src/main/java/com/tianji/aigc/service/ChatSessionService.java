package com.tianji.aigc.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.vo.MessageVO;
import com.tianji.aigc.vo.SessionVO;

import java.util.List;

public interface ChatSessionService extends IService<ChatSession> {

    /**
     * 创建会话
     * @param num 热门问题的数量
     * @return 会话信息
     */
    SessionVO createSession(Integer num);

    /**
     * 热门会话
     * @param num 热门会话的数量
     * @return 热门会话列表
     */
    List<SessionVO.Example> hotExamples(Integer num);

    /**
     * 查询单个历史对话详情
     *
     * @param sessionId
     * @return 对话记录列表
     */
    List<MessageVO> queryBySessionId(String sessionId);
}
