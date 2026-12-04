package com.tcm.ehr.common.web;

import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.api.BadCredentialsException;
import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.api.ConcurrentOperationException;
import com.tcm.ehr.common.api.ForbiddenException;
import com.tcm.ehr.common.api.LlmProbeException;
import com.tcm.ehr.common.api.RateLimitedException;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.api.ServiceNotReadyException;
import com.tcm.ehr.common.api.TermIndexUnavailableException;
import com.tcm.ehr.common.api.UnauthorizedException;
import lombok.extern.slf4j.Slf4j;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 异常出口：各类异常统一转成 Result 错误体，技术细节不外泄。
 *
 * 状态码与业务错误码的分工：HTTP 状态表达"哪一类失败"，code 表达"具体原因"，
 * 前端据此提示用户；缺省都回 500 会把客户端错误说成系统故障，所以参数类异常一律落 400。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 统一错误响应：HTTP 状态 + {@code Result{code,msg}}。 */
    private static ResponseEntity<Result<Void>> error(HttpStatus status, int code, String msg) {
        return ResponseEntity.status(status).body(Result.error(code, msg));
    }

    /** 用户名或密码错误。 */
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<Result<Void>> handleBadCredentials(BadCredentialsException e) {
        return error(HttpStatus.UNAUTHORIZED, ApiCode.UNAUTHORIZED, e.getMessage());
    }

    /** 凭证不可用（账号被停用等）。 */
    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Result<Void>> handleUnauthorized(UnauthorizedException e) {
        return error(HttpStatus.UNAUTHORIZED, ApiCode.UNAUTHORIZED, e.getMessage());
    }

    /** 业务参数非法。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgument(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, e.getMessage());
    }

    /** 通用业务异常（下沉）：异常自带业务码与 HTTP 状态。 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e) {
        return error(e.getStatus(), e.getCode(), e.getMessage());
    }

    /** 数据域越权。 */
    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<Result<Void>> handleForbidden(ForbiddenException e) {
        return error(HttpStatus.FORBIDDEN, ApiCode.FORBIDDEN, e.getMessage());
    }

    /** LLM 连通性探测失败。 */
    @ExceptionHandler(LlmProbeException.class)
    public ResponseEntity<Result<Void>> handleLlmProbe(LlmProbeException e) {
        return error(HttpStatus.BAD_GATEWAY, ApiCode.LLM_PROBE_FAILED, e.getMessage());
    }

    /** 术语索引不可用。 */
    @ExceptionHandler(TermIndexUnavailableException.class)
    public ResponseEntity<Result<Void>> handleTermIndexUnavailable(TermIndexUnavailableException e) {
        log.error("[全局异常] 术语索引不可用: {}", e.getMessage(), e);
        return error(HttpStatus.SERVICE_UNAVAILABLE, ApiCode.TERM_INDEX_UNAVAILABLE, e.getMessage());
    }

    /** 服务未就绪（缺少必要配置，如未配 TCM_LLM_ENC_KEY）。 */
    @ExceptionHandler(ServiceNotReadyException.class)
    public ResponseEntity<Result<Void>> handleServiceNotReady(ServiceNotReadyException e) {
        log.error("[全局异常] 服务未就绪: {}", e.getMessage());
        return error(HttpStatus.SERVICE_UNAVAILABLE, ApiCode.SERVICE_NOT_READY, e.getMessage());
    }

    /** 触发接口限流。 */
    @ExceptionHandler(RateLimitedException.class)
    public ResponseEntity<Result<Void>> handleRateLimited(RateLimitedException e) {
        return error(HttpStatus.TOO_MANY_REQUESTS, ApiCode.TOO_MANY_REQUESTS, e.getMessage());
    }

    /** 资源不存在（病历 ID 无效等）。 */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Result<Void>> handleNotFound(ResourceNotFoundException e) {
        return error(HttpStatus.NOT_FOUND, e.getCode(), e.getMessage());
    }

    /** 请求体字段校验失败（@Valid）。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValidation(MethodArgumentNotValidException e) {
        List<FieldError> errors = e.getBindingResult().getFieldErrors();
        // 1. 拿不到字段错误就只给通用文案
        if (errors.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "请求参数非法");
        }
        // 2. 只有一个错误时直接说那一条，不要"字段：xxx"的前缀噪音
        if (errors.size() == 1) {
            return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, messageOf(errors.get(0)));
        }
        // 3. 多个错误逐条拼（去重：同一字段可能触发多条约束）
        String msg = errors.stream()
                .map(fe -> fe.getField() + "：" + messageOf(fe))
                .distinct()
                .collect(Collectors.joining("；"));
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, msg);
    }

    /** 取字段校验的提示文案 */
    private static String messageOf(FieldError fe) {
        return fe.getDefaultMessage() == null ? "不合法" : fe.getDefaultMessage();
    }

    /** 请求体缺失或 JSON 格式错误。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleNotReadable(HttpMessageNotReadableException e) {
        log.warn("[全局异常] 请求体不可读: {}", e.getMessage());
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "请求体缺失或格式错误");
    }

    /** 缺少必填查询参数。 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "缺少必填参数：" + e.getParameterName());
    }

    /** 参数类型不匹配（如路径参数非数字）。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "参数类型不正确：" + e.getName());
    }

    /** 上传文件超过大小上限。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "文件超过大小上限（单文件/请求 50MB）");
    }

    /** 非 multipart 请求。 */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<Result<Void>> handleMultipart(MultipartException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "请以 multipart/form-data 上传文件");
    }

    /** multipart 请求缺少文件部件。 */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<Result<Void>> handleMissingPart(MissingServletRequestPartException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, "缺少文件参数：" + e.getRequestPartName());
    }

    /** 路由未匹配。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResource(NoResourceFoundException e) {
        return error(HttpStatus.NOT_FOUND, ApiCode.NOT_FOUND, "接口不存在");
    }

    /** 请求方法不支持（如对只读端点发 POST）。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return error(HttpStatus.METHOD_NOT_ALLOWED, ApiCode.METHOD_NOT_ALLOWED, "请求方法不支持：" + e.getMethod());
    }

    /** 请求媒体类型不支持（如往只收 JSON 的端点发 form）。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ApiCode.UNSUPPORTED_MEDIA_TYPE, "请求内容类型不支持，请使用 application/json");
    }

    /**
     * 响应媒体类型不可接受（客户端 Accept 里没有服务端能产出的类型，例如带 {@code Accept: text/plain} 调一
     * 个 JSON 端点）。
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Result<Void>> handleMediaTypeNotAcceptable(HttpMediaTypeNotAcceptableException e) {
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
    }

    /** 方法级参数校验失败（@RequestParam 上的约束，如 @Min 分页下限）。 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Void>> handleConstraintViolation(ConstraintViolationException e) {
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, e.getMessage());
    }

    /** 表单/查询参数绑定失败（类型转换不合法等）。 */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<Result<Void>> handleBind(BindException e) {
        String msg = e.getFieldErrors().stream()
                .map(fe -> fe.getField() + " " + fe.getDefaultMessage())
                .collect(Collectors.joining("；"));
        return error(HttpStatus.BAD_REQUEST, ApiCode.BAD_REQUEST, msg.isEmpty() ? "参数格式错误" : msg);
    }

    /** 数据完整性约束冲突（唯一键 / 外键 / 非空）。 */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Result<Void>> handleDataIntegrity(DataIntegrityViolationException e) {
        log.warn("[全局异常] 数据完整性约束冲突: {}", e.getMessage());
        return error(HttpStatus.CONFLICT, ApiCode.CONFLICT, "数据冲突：该记录已存在或仍被其他数据引用");
    }

    /** 并发互斥未获锁（同一操作正在进行）。 */
    @ExceptionHandler(ConcurrentOperationException.class)
    public ResponseEntity<Result<Void>> handleConcurrentOperation(ConcurrentOperationException e) {
        log.warn("[全局异常] 并发互斥未获锁: {}", e.getMessage());
        return error(HttpStatus.CONFLICT, ApiCode.CONFLICT, e.getMessage());
    }

    /** 后备异常。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception e) {
        // 1. 生成追踪码：用户报障时凭它定位日志，响应里不带堆栈
        String traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        log.error("[全局异常][trace={}] {}", traceId, e.getMessage(), e);
        // 2. 异常原文只进日志，不回给前端
        return error(HttpStatus.INTERNAL_SERVER_ERROR, ApiCode.INTERNAL_ERROR, "系统异常，请联系管理员（追踪码 " + traceId + "）");
    }
}
