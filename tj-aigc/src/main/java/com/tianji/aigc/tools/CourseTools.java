package com.tianji.aigc.tools;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.map.MapUtil;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.tools.result.CourseInfo;
import com.tianji.api.client.course.CourseClient;
import com.tianji.api.constants.CourseStatus;
import com.tianji.api.dto.course.CourseBaseInfoDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component
@RequiredArgsConstructor
public class CourseTools {

    // 每轮搜索最多返回的课程数量，避免返回过多数据导致模型上下文过大、卡片刷屏
    private static final int SEARCH_LIMIT = 2;

    // 课程客户端
    private final CourseClient courseClient;

    @Tool(description = Constant.Tools.QUERY_COURSE_BY_ID)
    public CourseInfo queryCourseById(
            @ToolParam(description = Constant.ToolParams.COURSE_ID) Long courseId,
            ToolContext toolContext) {

        // 【修复7】按 id 查详情时也过滤过期/下架课程：
        // 避免知识库或历史上下文给出过期课程 id 后，模型还能把它查出来推荐
        if (courseId == null) {
            return null;
        }
        CourseBaseInfoDTO baseInfo = courseClient.baseInfo(courseId, true);
        if (!isSellable(baseInfo)) {
            return null;
        }

        CourseInfo courseInfo = CourseInfo.of(baseInfo);
        if (courseInfo == null) {
            return null;
        }

        String requestId = MapUtil.get(toolContext.getContext(), Constant.REQUEST_ID, String.class);
        // requestId 为空时跳过暂存，避免 ToolResultHolder.put断言抛异常
        if (requestId != null) {
            // 字段名带上课程id，保证同一轮查多门课时不会互相覆盖
            String field = Constant.COURSE_INFO_PREFIX + courseInfo.getId();
            ToolResultHolder.put(requestId, field, courseInfo);
        }

        return courseInfo;
    }

    @Tool(description = Constant.Tools.SEARCH_COURSES)
    public List<CourseInfo> searchCourses(
            @ToolParam(description = Constant.ToolParams.COURSE_KEYWORD) String keyword,
            ToolContext toolContext) {

        // 【修复6】新增按关键词搜索课程的工具：
        // 之前只有 queryCourseById，模型必须先靠知识库拿到课程id才能查课程，
        // 知识库没命中（比如用户说"对人工智能感兴趣"）时只能反问用户要课程id。
        // 现在先按关键词模糊查询课程id，再逐个查课程基础信息返回给模型。
        // 关键词传空字符串时，课程服务会返回平台全部课程id，用于兜底推荐。
        List<Long> courseIds = courseClient.queryCourseIdByName(keyword == null ? "" : keyword);
        if (CollUtil.isEmpty(courseIds)) {
            return Collections.emptyList();
        }

        String requestId = MapUtil.get(toolContext.getContext(), Constant.REQUEST_ID, String.class);

        List<CourseInfo> result = new ArrayList<>();
        for (Long courseId : courseIds) {
            if (result.size() >= SEARCH_LIMIT) {
                break;
            }

            CourseBaseInfoDTO baseInfo = courseClient.baseInfo(courseId, true);
            if (!isSellable(baseInfo)) {
                continue;// 过期/下架的课程直接跳过，不推荐、不写卡片
            }

            CourseInfo courseInfo = CourseInfo.of(baseInfo);
            if (courseInfo == null) {
                continue;
            }

            // 和 queryCourseById 保持一致：把每门课都写入 ToolResultHolder，
            // 这样实时 PARAM(1003) 事件和历史会话 params 都能渲染课程卡片
            if (requestId != null) {
                // 字段名带上课程id，保证同一轮搜索多门课时不会互相覆盖
                String field = Constant.COURSE_INFO_PREFIX + courseInfo.getId();
                ToolResultHolder.put(requestId, field, courseInfo);
            }
            result.add(courseInfo);
        }
        return result;
    }


    private boolean isSellable(CourseBaseInfoDTO course) {
        if (course == null) return false;

        // 2：已上架，未上架/已下架都不能售卖
        if (!CourseStatus.SHELF.equalsValue(course.getStatus())) return false;

        LocalDateTime endTime = course.getPurchaseEndTime();
        // 购买有效期已过，不能再下单
        return endTime == null || endTime.isAfter(LocalDateTime.now());
    }
}
