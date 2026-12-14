package com.tcm.ehr.service;

import com.tcm.ehr.domain.dto.AiQueryDTO;

import java.util.Map;
import com.tcm.ehr.common.api.ResourceNotFoundException;

/**
 * AI 异步任务的生命周期：提交（校验动作、校验必填、限流、丢后台）与查询任务态。
 *
 * <p>为什么从 Controller 搬出来：kind 路由、必填判定、限流先后顺序都是业务决定，
 * 不是参数绑定。放在 Controller 里意味着换一种动作就得改 HTTP 层。</p>
 *
 * <p>对外只有异步一条路：提交拿任务号、轮询取结果。同步接口已下线。</p>
 */
public interface IAiTaskService {

    /**
     * 提交一个 AI 任务，立即返回任务号。
     *
     * <p>校验顺序是刻意的：动作非法 → 必填缺失（400）→ 限流。<br>
     * 限流放在参数校验之后，打错字不会消耗额度。</p>
     *
     * @param kind interpret / review / termsuggest
     * @param dto  interpret 与 review 必填 recordId；termsuggest 必填 terms
     * @return 任务号
     */
    String submit(String kind, AiQueryDTO dto);

    /**
     * 查一个 AI 任务的当前状态与结果。
     *
     * @return state / reply / error 三项视图
     * @throws ResourceNotFoundException 任务不存在或已过期
     */
    Map<String, Object> result(String taskId);
}
