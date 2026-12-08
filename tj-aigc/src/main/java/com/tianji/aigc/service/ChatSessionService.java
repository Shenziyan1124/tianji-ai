package com.tianji.aigc.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.vo.SessionVO;

public interface ChatSessionService extends IService<ChatSession> {

    /**
     * 创建会话
     * @param num 热门问题的数量
     * @return 会话信息
     */
    SessionVO createSession(Integer num);
}
