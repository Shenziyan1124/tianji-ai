package com.tianji.aigc.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.aigc.config.SessionProperties;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.mapper.ChatSessionMapper;
import com.tianji.aigc.service.ChatSessionService;
import com.tianji.aigc.vo.SessionVO;
import com.tianji.common.utils.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;


@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionServiceImpl extends ServiceImpl<ChatSessionMapper, ChatSession> implements ChatSessionService {

    private final SessionProperties sessionProperties;
    /**
     * 创建会话
     *
     * @param num 热门问题的数量
     * @return 会话信息
     */
    @Override
    public SessionVO createSession(Integer num) {
        // 将配置文件中的会话信息转换为SessionVO对象
        SessionVO sessionVO = BeanUtil.toBean(sessionProperties, SessionVO.class);

        // 随机选择num个示例问题
        sessionVO.setExamples(RandomUtil.randomEleList(sessionProperties.getExamples(), num));

        // 生成session id
        String sessionId = IdUtil.simpleUUID();
        sessionVO.setSessionId(sessionId);

        // 保存会话数据到数据库
        ChatSession session = ChatSession.builder()
                .sessionId(sessionId)
                .userId(UserContext.getUser()) // 获取当前用户ID
                .build();
        save(session);

        return sessionVO;
    }

    /**
     * 热门会话
     *
     * @param num 热门会话的数量
     * @return 热门会话列表
     */
    @Override
    public List<SessionVO.Example> hotExamples(Integer num) {
        return RandomUtil.randomEleList(sessionProperties.getExamples(), num);
    }
}
