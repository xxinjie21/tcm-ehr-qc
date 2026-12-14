package com.tcm.ehr.common.api;

import com.tcm.ehr.common.web.GlobalExceptionHandler;


import org.springframework.http.HttpStatus;

/**
 * 业务异常：携带业务错误码 + 可展示文案 + HTTP 状态。
 *
 * 业务失败一律抛本异常，由 {@link GlobalExceptionHandler} 统一转成 {@code Result} 错误体
 * （如 GovernanceController 的 4001 术语类型非法、2001 导出被拒），
 * 与 {@link IllegalStateException} / {@link ResourceNotFoundException} 共用同一个出口。
 */
public class BusinessException extends RuntimeException {

    private final int code;
    private final HttpStatus status;

    /**
     * @param code    业务错误码（写进 Result.code）
     * @param message 可展示文案
     * @param status  HTTP 状态
     */
    public BusinessException(int code, String message, HttpStatus status) {
        super(message);
        this.code = code;
        this.status = status;
    }

    /** 默认 HTTP 400 的便捷构造（绝大多数业务参数错误） */
    public BusinessException(int code, String message) {
        this(code, message, HttpStatus.BAD_REQUEST);
    }

    /** 错误码 */
    public int getCode() {
        return code;
    }

    /** 对应的 HTTP 状态 */
    public HttpStatus getStatus() {
        return status;
    }
}
