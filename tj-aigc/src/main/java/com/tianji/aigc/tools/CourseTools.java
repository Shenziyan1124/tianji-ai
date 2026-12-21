package com.tianji.aigc.tools;

import cn.hutool.core.map.MapUtil;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.tools.result.CourseInfo;
import com.tianji.api.client.course.CourseClient;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
@RequiredArgsConstructor
public class CourseTools {

    // 课程客户端
    private final CourseClient courseClient;

    @Tool(description = Constant.Tools.QUERY_COURSE_BY_ID)
    public CourseInfo queryCourseById(
            @ToolParam(description = Constant.ToolParams.COURSE_ID) Long courseId,
            ToolContext toolContext) {


        return Optional.ofNullable(courseId)
                .map(id -> courseClient.baseInfo(id, true))
                .map(CourseInfo::of)
                .map(courseInfo -> {
                    String requestId = MapUtil.get(toolContext.getContext(), Constant.REQUEST_ID, String.class);
                    // 【修复4】requestId 为空时直接跳过暂存：
                    // ToolResultHolder.put 里对 key 做了非空断言，传 null 会抛异常，
                    // 导致本来查询成功的课程因为"存卡片"这一步失败而报错。
                    if (requestId != null) {
                        // 字段名带上课程id，保证同一轮查多门课时不会互相覆盖
                        String field = Constant.COURSE_INFO_PREFIX + courseInfo.getId();
                        ToolResultHolder.put(requestId, field, courseInfo);
                    }
                    return courseInfo;
                })
                .orElse(null);
    }
}
