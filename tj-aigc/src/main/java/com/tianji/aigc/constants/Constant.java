package com.tianji.aigc.constants;

public interface Constant {

    String USER_ID = "userId";
    String REQUEST_ID = "requestId";
    String COURSE_INFO_PREFIX = "courseInfo_";

    interface Tools {
        String QUERY_COURSE_BY_ID = "根据课程id查询课程详细信息";
        // 【修复6】新增课程关键词搜索工具的描述，供大模型判断何时调用
        String SEARCH_COURSES = "根据关键词搜索课程，返回匹配的课程列表（包含课程id、名称、价格等）；关键词为空时返回平台课程列表";
        String PRE_PLACE_ORDER = "购买课程预下单操作";
    }

    interface ToolParams {
        String COURSE_ID = "课程id";
        String COURSE_IDS = "课程id列表";
        // 【修复6】搜索工具的关键词参数描述
        String COURSE_KEYWORD = "搜索关键词，例如：Java、微服务、产品运营；为空时查询平台课程列表";
    }

}