package com.tcm.ehr.common.exception;

        /**
         * 业务错误码的唯一出处（前端按 code 出文案，HTTP 状态表达"哪一类失败"）。
         *
         * <p>为什么要有这张表：改造前同一个含义在不同文件里手写数字 —— 词典非法参数写 {@code 4001}、
         * 任务不存在写 {@code 1008} 或 {@code 404}、并发冲突写 {@code 4091} 或 {@code 409}。
         * 数字散落各处就没人能回答"这个码到底有几个出口"，前端也只能逐个特判。
         * 现在所有码都从这里取：新增出口只能加常量，改含义只改一处。</p>
         *
         * <p>编址规则（三段，互不重叠）：</p>
         * <ul>
         *   <li>{@code 1xxx} 服务端与依赖：{@link #ENTITY_NOT_FOUND 1006}、{@link #TASK_NOT_FOUND 1008}、
         *       {@link #LLM_PROBE_FAILED 1009}、{@link #TERM_INDEX_UNAVAILABLE 1010}、
         *       {@link #SERVICE_NOT_READY 1011}、{@link #AI_BUSY 1012}</li>
         *   <li>{@code 2xxx} 数据可用性：{@link #EXPORT_NO_QUALIFIED_RECORD 2001}（范围内无合格数据）</li>
         *   <li>{@code 4xxx} 请求与资源：{@link #INVALID_ARGUMENT 4001}、{@link #TASK_PAYLOAD_BROKEN 4003}、
         *       {@link #OPTIMISTIC_LOCK_CONFLICT 4091}</li>
         * </ul>
         *
         * <p>另有一组与 HTTP 状态同值的裸码（{@link #BAD_REQUEST 400} … {@link #INTERNAL_ERROR 500}）：
         * 只用于"一个 HTTP 状态对该接口只有一个原因"的场合（如请求体缺失、路由不存在），
         * 前端无需再细分。一个状态对应多个业务原因时，必须改用 4xxx 段的具体码。</p>
         */
public final class ApiCode {

    private ApiCode() {
    }

    // ── 与 HTTP 状态同值的裸码 ─────────────────────────────────────────────

    /** 参数缺失 / 非法 / 校验不通过。 */
    public static final int BAD_REQUEST = 400;
    /** 未登录或凭证无效。 */
    public static final int UNAUTHORIZED = 401;
    /** 无权限（数据域越权、角色不足）。 */
    public static final int FORBIDDEN = 403;
    /** 资源不存在（通用概念，具体资源用 1xxx 段细分）。 */
    public static final int NOT_FOUND = 404;
    /** 请求方法不支持。 */
    public static final int METHOD_NOT_ALLOWED = 405;
    /** 冲突（唯一键、并发互斥等）。 */
    public static final int CONFLICT = 409;
    /** 请求内容类型不支持。 */
    public static final int UNSUPPORTED_MEDIA_TYPE = 415;
    /** 触发限流。 */
    public static final int TOO_MANY_REQUESTS = 429;
    /** 后备系统异常（响应只给追踪码）。 */
    public static final int INTERNAL_ERROR = 500;

    // ── 1xxx 服务端与依赖 ────────────────────────────────────────────────

    /** 业务实体不存在（用户、组织、病历、复核记录）。 */
    public static final int ENTITY_NOT_FOUND = 1006;
    /** 批任务不存在（历史码，Qc 侧沿用）。 */
    public static final int TASK_NOT_FOUND = 1008;
    /** LLM 连通性探测失败：上游不可达或鉴权失败，HTTP 502。 */
    public static final int LLM_PROBE_FAILED = 1009;
    /** 术语索引（Elasticsearch）不可用，HTTP 503。 */
    public static final int TERM_INDEX_UNAVAILABLE = 1010;
    /** 服务未就绪（缺少必要配置），HTTP 503。 */
    public static final int SERVICE_NOT_READY = 1011;
    /** AI 任务并发已满，HTTP 503。 */
    public static final int AI_BUSY = 1012;

    // ── 2xxx 数据可用性 ──────────────────────────────────────────────────

    /** 导出范围内没有合格数据（不返回空文件），HTTP 400。 */
    public static final int EXPORT_NO_QUALIFIED_RECORD = 2001;

    // ── 4xxx 请求与资源 ──────────────────────────────────────────────────

    /** 参数非法（术语类型、词典作用域、标准词为空等），HTTP 400。 */
    public static final int INVALID_ARGUMENT = 4001;
    /** 批任务筛选载荷损坏（提交时写入的筛选条件无法解析），HTTP 400。 */
    public static final int TASK_PAYLOAD_BROKEN = 4003;
    /** 乐观锁冲突（词典已被他人修改），HTTP 409。 */
    public static final int OPTIMISTIC_LOCK_CONFLICT = 4091;
}
