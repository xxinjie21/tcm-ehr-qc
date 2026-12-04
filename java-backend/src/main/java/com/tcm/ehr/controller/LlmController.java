package com.tcm.ehr.controller;

import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.domain.dto.LlmConfigDTO;
import com.tcm.ehr.domain.vo.LlmConfigVO;
import com.tcm.ehr.domain.vo.LlmTestVO;
import com.tcm.ehr.service.ILlmConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RestController;

        /**
         * LLM 运行时配置：读取、保存、连通性探测。
         *
         * 三条都是登录即可，且都只作用于当前用户自己的配置：
         * 读取只回掩码、保存写自己的行、探测用自己的参数试连通。
         * 管理员同样只能改自己的 —— 配置含三方通道密钥，属个人设置而非系统级设置。
         *
         * - 保存只改运行时配置（写入数据库到 qc 之外的 llm-config.json），不写回 application.yml，重启仍沿用；
         * - 密钥不落明文：读取只回掩码，保存时空值或掩码都表示"不修改"；
         * - 先试后存：探测用请求里的参数试连通，不改变当前生效配置。
         *
         * <pre>
         * 前端页面：模型设置弹窗 LlmConfigDialog
         * 数据表：user_llm_config
         * 接口一览（方法 / 请求 / 路径）：
         *   getConfig                     GET    /api/llm/config
         *   revealApiKey                  GET    /api/llm/config/api-key
         *   updateConfig                  PUT    /api/llm/config
         *   test                          POST   /api/llm/test
         * </pre>
         */
@RestController
@RequestMapping("/api/llm")
@RequiredArgsConstructor
public class LlmController {

    private final ILlmConfigService llmConfigService;

    /** 读当前的大模型配置，密钥只显示一部分 */
    @GetMapping("/config")
    public Result<LlmConfigVO> getConfig() {
        return Result.ok(llmConfigService.get());
    }

    /** 把密钥完整显示出来 */
    @GetMapping("/config/api-key")
    public Result<String> revealApiKey() {
        return Result.ok(llmConfigService.revealApiKey());
    }

    /** 保存大模型配置，保存完立刻生效 */
    @PutMapping("/config")
    public Result<LlmConfigVO> updateConfig(@Valid @RequestBody LlmConfigDTO dto) {
        return Result.ok("配置已生效", llmConfigService.update(dto));
    }

    /** 用当前配置试连一次模型服务，看通不通 */
    @PostMapping("/test")
    public Result<LlmTestVO> test(@Valid @RequestBody(required = false) LlmConfigDTO dto) {
        return Result.ok("连接正常", llmConfigService.test(dto));
    }
}