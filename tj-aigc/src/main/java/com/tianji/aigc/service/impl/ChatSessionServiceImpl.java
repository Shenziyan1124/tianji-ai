package com.tianji.aigc.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.stream.StreamUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.aigc.config.SessionProperties;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.enums.MessageTypeEnum;
import com.tianji.aigc.mapper.ChatSessionMapper;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.service.ChatSessionService;
import com.tianji.aigc.vo.MessageVO;
import com.tianji.aigc.vo.SessionVO;
import com.tianji.common.utils.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;


@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionServiceImpl extends ServiceImpl<ChatSessionMapper, ChatSession> implements ChatSessionService {

    private final SessionProperties sessionProperties;
    private final ChatMemory chatMemory;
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

    /**
     * 查询单个历史对话详情
     *
     * @param sessionId
     * @return 对话记录列表
     */
    @Override
    public List<MessageVO> queryBySessionId(String sessionId) {
        // 将sessionId转换conversationId
        String conversationId = ChatService.getConversationId(sessionId);

        // 从chatMemory中获取对话记录
        List<Message> messages = chatMemory.get(conversationId);


        return StreamUtil.of(messages)
                .filter(message ->
                        message.getMessageType() == MessageType.ASSISTANT ||
                                message.getMessageType() == MessageType.USER)
                .map(message -> {
                    Object params = message.getMetadata().get("params");

                    return MessageVO.builder()
                            .type(MessageTypeEnum.valueOf(message.getMessageType().name()))
                            .content(message.getText())
                            .params(params instanceof Map<?, ?> map
                                    ? (Map<String, Object>) map
                                    : null)
                            .build();
                })
                .toList();

    }
}
