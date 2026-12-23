package com.tianji.aigc.tools;

import cn.hutool.core.collection.CollStreamUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.convert.Convert;
import cn.hutool.core.util.StrUtil;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.tools.result.PrePlaceOrder;
import com.tianji.api.client.course.CourseClient;
import com.tianji.api.client.trade.TradeClient;
import com.tianji.api.constants.CourseStatus;
import com.tianji.api.dto.course.CourseSimpleInfoDTO;
import com.tianji.api.dto.trade.OrderConfirmVO;
import com.tianji.common.utils.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class OrderTools {

    private final TradeClient tradeClient;
    // 课程客户端
    private final CourseClient courseClient;

    @Tool(description = Constant.Tools.PRE_PLACE_ORDER)
    public PrePlaceOrder prePlaceOrder(@ToolParam(description =
                                                   Constant.ToolParams.COURSE_IDS) List<Number> ids,
                                       ToolContext toolContext) {

        // 1. 把工具入参转成课程id列表
        List<Long> courseIds = ids == null ? List.of() : CollStreamUtil.toList(ids, Number::longValue);
        if (CollUtil.isEmpty(courseIds)){
            throw  new IllegalArgumentException("请选择要购买的课程");
        }

        // 2. 【修复7】预下单前兜底校验：过期或下架的课程直接拒绝，不生成预下单卡片
        // 为什么这里还要校验：模型可能从历史上下文拿到过期课程id，不能只依赖推荐阶段过滤
        List<CourseSimpleInfoDTO> courses = courseClient.getSimpleInfoList(courseIds);
        if (CollUtil.size(courses) != courseIds.size()){
            throw new IllegalArgumentException("课程不存在，无法下单");
        }

        LocalDateTime now = LocalDateTime.now();
        for (CourseSimpleInfoDTO course : courses) {
            // 2：已上架
            if (CourseStatus.SHELF.equalsValue(course.getStatus())) {
                throw new IllegalArgumentException("课程「" + course.getName() + "」已下架，无法下单");
            }
            if (course.getPurchaseEndTime() != null && course.getPurchaseEndTime().isBefore(now)) {
                throw new IllegalArgumentException("课程「" + course.getName() + "」已过期，无法下单");
            }
        }

        // 3. 设置用户id，用于 Feign 调用的身份验证
        // 设置用户id,用于身份验证，否在在Feign调用时会出现401错误
        UserContext.setUser(Convert.toLong(toolContext.getContext().get(Constant.USER_ID)));
        OrderConfirmVO orderConfirmVO = tradeClient.prePlaceOrder(CollStreamUtil.toList(ids, Number::longValue));


        return Optional.ofNullable(orderConfirmVO)
                .map(PrePlaceOrder::of)
                .map(prePlaceOrder -> {
                    String field = StrUtil.lowerFirst(prePlaceOrder.getClass().getSimpleName());
                    String requestId = Convert.toStr(toolContext.getContext().get(Constant.REQUEST_ID));
                    ToolResultHolder.put(requestId, field, prePlaceOrder);
                    return prePlaceOrder;
                })
                .orElse(null);
    }


}
