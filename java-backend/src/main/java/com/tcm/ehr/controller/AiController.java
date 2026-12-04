package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.domain.dto.AiQueryDTO;
import com.tcm.ehr.service.IAiTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AI 消费端接口：质控解读、复核预检、术语补词。
 *
 * <p>对外只有异步一条路：提交拿任务号、轮询取结果。读病历受组织数据域约束；
 * LLM 不可用时退回简单处理为规则输出，不阻塞也不外泄底层异常。</p>
 *
 * <pre>
 * 前端页面：病历详情「AI 解读」、复核页「AI 预检」、词典导入「AI 补词」
 * 数据表：读 records、user_llm_config；任务态写 Redis
 * 接口一览（方法 / 请求 / 路径）：
 *   submitAsync                   POST   /api/ai/async/{kind}
 *   asyncResult                   GET    /api/ai/async/{taskId}
 * </pre>
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    /** 任务提交与状态查询都在服务里：动作路由、必填判定、限流顺序属业务决定 */
    private final IAiTaskService aiTaskService;

    /** 提交一个 AI 任务（解读、复核或术语建议），马上返回任务号，后台慢慢跑 */
    @PostMapping("/async/{kind}")
    public ResponseEntity<Result<Map<String, String>>> submitAsync(@PathVariable String kind,
                                                                  @Valid @RequestBody AiQueryDTO dto) {
        return ResponseEntity.accepted().body(
                Result.ok(Map.of("taskId", aiTaskService.submit(kind, dto))));
    }

    /** 用任务号查 AI 任务跑完没有，跑完了一起返回结果 */
    @GetMapping("/async/{taskId}")
    public Result<Map<String, Object>> asyncResult(@PathVariable String taskId) {
        return Result.ok(aiTaskService.result(taskId));
    }
}
