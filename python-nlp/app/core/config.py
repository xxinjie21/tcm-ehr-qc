"""运行配置：模型目录、窗口长度、推理并发。全部可用环境变量覆盖。"""
import os


# ---------------- 路径与长度
# 模型目录：默认相对路径 "model"，可用 NLP_MODEL_DIR 覆盖。
# 相对路径按**当前工作目录**解析 —— 在 python-nlp/ 之外启动会静默加载失败
# （服务照常起、/health 也 ok，只是 modelAvailable=false），所以启动时把解析结果打出来。
MODEL_DIR = os.environ.get("NLP_MODEL_DIR", "model")

# 模型单窗口的 token 上限（含 [CLS]/[SEP]）。长文本由 ner._ner 按标点切成多窗，
# 逐段前向再合并 —— 不再把超出部分整段丢掉（规则兜底始终用全文）
NER_MAX_TOKENS = 510
# 无标点长句按 token 硬切时的窗口重叠量：让被切断的实体在相邻窗口各出现一次，
# 合并时按字符区间重叠复原成完整实体
NER_WINDOW_OVERLAP = 24

# ---------------- 并发
# extract 是同步 def，会被投进 anyio 线程池（默认 40 线程）；torch 推理是 CPU 密集型，
# 一起跑只争抢 GIL 与内存。用信号量把同时在跑的推理收住，超出排队。
# 实测（32 核、263 字病历、每档 24 请求）：16 线程 × 信号量 4 恒定 ~7 条/s；
# 4 线程 × 信号量 8 峰值 10.3 条/s（+45%）；8 线程 × 信号量 8 为 9.6 条/s。
# 结论：batch=1 的小模型不开大线程数，「少线程 × 多并发」才对。
_CPU = os.cpu_count() or 4
# 单条推理的 torch 线程数：按 1/8 核数取，上限 4（实测超过 4 反而更慢）
_DEFAULT_TORCH_THREADS = max(1, min(4, _CPU // 8))
# 同时在跑的推理条数：用剩下的核数补满，上限 12（实测 16 并发开始掉吞吐）
_DEFAULT_INFER_CONCURRENCY = max(2, min(12, _CPU // _DEFAULT_TORCH_THREADS))


# 生效值要靠它算，所以它插在常量区中间是必须的依赖顺序，不是摆放错误
def _env_int(name: str, default: int, lo: int, hi: int, allow_non_positive: bool = False) -> int:
    """读整型环境变量并夹到合法区间；非法值退默认并告警。"""
    # 1. 未设或空串 → 用默认值
    raw = os.environ.get(name)
    if raw is None or str(raw).strip() == "":
        return default
    # 2. 不是整数 → 告警并用默认值（不抛异常，避免 import 期服务起不来）
    try:
        value = int(str(raw).strip())
    except ValueError:
        print(f"[warn] {name}={raw!r} 不是整数，改用默认值 {default}", flush=True)
        return default
    # 3. 允许非正值的变量（NLP_TORCH_THREADS 的 0 = 沿用默认）原样放行
    if allow_non_positive and value <= 0:
        return value
    # 4. 越界夹到 [lo, hi] 并告警
    if value < lo or value > hi:
        clamped = max(lo, min(hi, value))
        print(f"[warn] {name}={value} 超出允许范围 [{lo}, {hi}]，已夹到 {clamped}", flush=True)
        return clamped
    return value


INFER_CONCURRENCY = _env_int("NLP_INFER_CONCURRENCY", _DEFAULT_INFER_CONCURRENCY, 1, 64)
# 每个推理允许使用的 torch 线程数；显式设 0 = 沿用 torch 默认（不推荐）。
# 与 INFER_CONCURRENCY 相乘才是真实 CPU 占用，两者一起设才能避免 oversubscribe。
TORCH_NUM_THREADS = _env_int("NLP_TORCH_THREADS", _DEFAULT_TORCH_THREADS, 1, 64,
                             allow_non_positive=True)
