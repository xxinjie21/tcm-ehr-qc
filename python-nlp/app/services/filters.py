"""抽取产物的产物级过滤：模型吐出来的脏东西，在进归一层之前就地拦掉。

不依赖模型、不依赖词典，纯形态与语境判据 —— 所以它跑得最早、最便宜。

为什么放在 Python 侧而不是 Java 侧：这些 span 是 NER 的**原始输出**，越早剔除，
后面的归一、扣分、导出替换全都少背一份噪声。Java 侧的 `dropSingleCharFragments`
只认识「词典里有没有」，对「细胞角蛋白19」这种不在任何词典里的鬼词无能为力。

五条判据各自独立可测（文件内按 F 编号分节，最后是统一入口 `drop_noise`）：
    F1 单字残词    len(span) < 2 的无词典字段
    F2 假药名      中药名的形态合理性（全汉字 / 长度 / 机构语素 / 省份开头）
    F3 否定句阳性  span 自带否定词，或同段前文里存在否定辖域
    F4 否定泄漏    **任意实体类**（含疾病）被否定辖域覆盖时剔除 —— 否定判据只作用于
                   症状列时，「无脚气」会被抽成疾病名
    F5 症状噪声    含阿拉伯数字（「反复发作5」「经前3天乳房胀」）、以「为主」收尾（「头面为主」）、
                   纯常态陈述（「小便可」「纳可」）、描述性碎片（「反复发作」）
"""
import re
from typing import Dict, List, Optional

from app.schemas import ExtractResponse

# ---------------- F1 单字
# 只对无独立词典的字段（病因/治法）与长度判据；舌/脉/症状/疾病/中药/方剂的单字
# 交给 Java 侧按「是否精确命中词典」处理（词典里确有单字标准词，一刀切会误删）。
_SINGLE_CHAR_FIELDS = ("symptoms", "diseases", "patternList", "causeList", "treatmentList")

# ---------------- F2 中药形态
# 机构/检验语素：出现即不是药名（院名、化验项被抽成中药的主因）
HERB_STOP = ("蛋白", "细胞", "抗原", "抗体", "片段", "细菌", "病毒", "基因", "激素",
             "免疫", "检验", "检查", "结果", "报告", "医院", "大学", "学院", "研究院",
             "研究所", "中心", "妇保", "门诊", "科内", "系列")
# 化验指标：甘油三酯 / 总胆红素 / 肌酐 / 尿酸 / 血小板 这些化验单项目会被当成中药抽出来，
# 形态判据（全汉字 2~5 字）拦不住。
# ⚠️ 要用能覆盖**截断形态**的词根（胆红 / 血清 / 潜血 / 转氨 …）：原文里
#    「X胆红素」常被 NER 截成「总胆红」「间胆」「接胆红素」，只收全称挡不住。
#    但不要用会误伤真药名的宽词根（不收单独的「胆」，「蛇胆陈皮」会被误杀）。
HERB_LAB_TERMS = ("甘油三", "胆红", "胆固醇", "肌酐", "尿酸", "尿素", "葡萄糖",
                  "血小板", "谷草", "谷丙转氨", "血红蛋白", "白细胞", "红细胞",
                  "血糖", "血脂", "总蛋白", "白蛋白", "球蛋白", "转氨酶", "尿素氮",
                  "血沉", "血常规", "血常", "潜血", "间胆", "总胆", "总胆汁酸",
                  "甘胆酸", "糖化血红蛋", "血清")

# 人体部位 / 器官：`扁桃体肿大` 被截断成「扁桃」「扁桃体」抽成中药；同类的还有
# 淋巴 / 甲状腺结节 / 脂肪肝 / 肝内中强回。它们都不是药材，正确归属是症状或检查所见。
HERB_ANATOMY = ("扁桃", "淋巴", "甲状腺", "脂肪肝", "肝内")

# 食物：患者自述「吃苹果 / 胡萝卜」会被抽成中药。
HERB_FOOD = ("胡萝卜", "苹果", "花菜", "空心菜")
# 省份简称：`江西省` / `江西中`（后者是前者的截断）都以它开头
PROVINCE_HEADS = ("北京", "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江",
                  "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南",
                  "广东", "广西", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海",
                  "内蒙古", "新疆", "西藏", "宁夏", "香港", "澳门", "台湾")
HERB_MIN_LEN, HERB_MAX_LEN = 2, 5


def _all_cjk(s: str) -> bool:
    # 1. 非空且每字都是汉字
    return bool(s) and all("\u4e00" <= ch <= "\u9fff" for ch in s)


def is_plausible_herb(span: str) -> bool:
    """中药名的形态合理性：全汉字、2~5 字、无机构/检验语素、不以省份开头。"""
    # 1. 形态底线：全汉字，长度 2~5
    span = (span or "").strip()
    if not (_all_cjk(span) and HERB_MIN_LEN <= len(span) <= HERB_MAX_LEN):
        return False
    # 2. 出现机构 / 检验语素（医院、蛋白…）→ 不是药名
    if any(w in span for w in HERB_STOP):
        return False
    # 3. 是化验指标（胆红、肌酐…）→ 不是药材
    if any(w in span for w in HERB_LAB_TERMS):
        return False
    # 4. 是人体部位 / 器官（扁桃、甲状腺…）→ 不是药材
    if any(w in span for w in HERB_ANATOMY):
        return False
    # 5. 是食物（苹果、胡萝卜）→ 不是药材
    if any(w in span for w in HERB_FOOD):
        return False
    # 6. 以省份简称开头（江西省…）→ 是机构名
    if span.startswith(PROVINCE_HEADS):
        return False
    return True


# ---------------- F3 否定
# ⚠️ 判定集合刻意**不含** 欠/缺/忌/禁/寡：「睡眠欠佳」「纳欠佳」「忌口」是规范写法，
# 词自身就带这些字，收进来会把正常症状当否定句误删（「睡眠欠佳」会被删）。
NEG_HARD = ("无", "未", "莫", "非", "否认", "未见", "无明显", "排除")
# 「不X」里 X 属于这些语素时，是**规范说法**（症状名本身带「不」），不能当否定句
NEG_KEEP_TAIL = ("寐", "适", "安", "宁", "固", "化", "和", "利", "扬", "仁", "遂", "孕",
                 "消", "佳", "畅", "眠", "食", "欲", "得", "解", "知", "足", "均", "能",
                 "受", "育", "明", "振", "规", "思", "运", "痛", "调")
# 回看的上限（防超长文本 O(n²)）。真正决定「看到哪」的是**分句界**，不是这个长度。
NEG_WINDOW = 30
# 回看时遇到这些**分句界**就停：否定词不跨分句作用。
# ⚠️ 刻意**不**把顿号「、」当界 —— 「无 A、B、C」里 A/B/C 同属一个否定辖域，
# 把顿号当界会让枚举里靠后的项（打嗝）逃过否定判定。
NEG_BOUNDARY = "。；;！？，,:：\n"


def _has_normative_bu(span: str) -> bool:
    """span 里的「不」是否属于规范说法（食欲不振 / 大便不畅 / 不寐）。"""
    # 1. 逐个扫「不」，看后一个字是否属于规范语素（不振 / 不畅 / 不寐）
    for i, ch in enumerate(span):
        if ch == "不" and i + 1 < len(span) and span[i + 1] in NEG_KEEP_TAIL:
            return True
    # 2. 没有命中 → 这个「不」是真否定
    return False


def _span_self_negated(span: str) -> bool:
    """span 自身带否定词（规范「不X」除外）。"""
    # 1. 硬否定词（无 / 未 / 否认 / 排除…）出现即算
    if any(w in span for w in NEG_HARD):
        return True
    # 2. 否则只看「不」：是规范说法（不振/不畅）就不算否定
    return "不" in span and not _has_normative_bu(span)


def _negated_before(text: str, pos: int) -> bool:
    """pos 之前、**同一分句内**是否有否定词（顿号不隔断辖域；分句界截断）。"""
    # 1. 只回看前 30 字：更早的否定不该管到这里，也防超长文本 O(n²)
    ctx = text[max(0, pos - NEG_WINDOW):pos]
    # 2. 从回看窗口尾部往前找最近的分句界，界前的全部丢掉
    cut = -1
    for i in range(len(ctx) - 1, -1, -1):
        if ctx[i] in NEG_BOUNDARY:
            cut = i
            break
    if cut >= 0:
        ctx = ctx[cut + 1:]
    # 3. 界内找否定词；「不」要再过规范语素表
    return any(w in ctx for w in NEG_HARD) or ("不" in ctx and not _has_normative_bu(ctx))


def _all_positions(text: str, span: str) -> List[int]:
    """span 在 text 里出现的全部位置（用于「所有出现都须是否定才算否定」）。"""
    # 1. 从第一个出现开始往后逐次 find，记下全部位置
    out: List[int] = []
    i = text.find(span)
    while i >= 0:
        out.append(i)
        i = text.find(span, i + 1)
    return out


def is_negated_span(span: str, text: str = "", start: Optional[int] = None,
                    end: Optional[int] = None) -> bool:
    """该 span 是否处于否定语境。

    ① span 自带否定词（非规范「不X」）→ 是；
    ② 给了 (text, start) → 只看该处；
       只给 text → 看**全部出现**，要求「每一处都在否定语境」才算否定
       —— 同一个词若既有肯定用法又有否定用法，不能整条删掉。
    """
    # 1. 空 span 不算否定
    span = (span or "").strip()
    if not span:
        return False
    # 2. span 自身带否定词（「无脚气」）→ 直接算否定，不用看上下文
    if _span_self_negated(span):
        return True
    # 3. 没给全文 → 只能靠 span 自身判断，到此为止
    if not text:
        return False
    # 4. 给了起点 → 只看这一处的上文
    if start is not None:
        return _negated_before(text, start)
    # 5. 只给全文 → 找出全部出现，**每一处**都在否定语境才算（避免误删同词的肯定用法）
    positions = _all_positions(text, span)
    if not positions:
        return False
    return all(_negated_before(text, p) for p in positions)


# ---------------- F4 否定泄漏的作用范围
# **所有**实体类（不只是症状）。舌/脉/治法同样会被「无/不」否定，
# 疾病尤其常见（「排除肿瘤」「无高血压」）。全出现都在否定语境才丢（见 is_negated_span）。
_ENTITY_FIELDS = ("diseases", "symptoms", "patternList", "formulaList",
                  "causeList", "treatmentList", "tongueList", "pulseList")
# ---------------- F5 症状噪声
_DIGIT_RE = re.compile(r"\d")
# 纯「常态陈述」：小便可 / 纳可 / 眠可 / 二便可 —— 是「正常」而非症状，进词表只会瞎命中
_NORMAL_STATE_RE = re.compile(r"^[\u4e00-\u9fff]{1,3}(可|正常)$")
# 描述性连接碎片：模型常把主诉里的「反复发作」整段当症状
_NOISE_EXACT = {"反复发作", "反复出现", "无明显异常", "无特殊"}
# 叙事/结局型碎片：以「为主」收尾（「头面为主」）、以「消失/好转/达全身」收尾
# （「经来痛消失」「病情好转」「运动后可汗出达全身」）——是转归描述而非症状本体，
# 归一化会把「经来痛消失」错配到「经行腹痛」，语义反转，必须整体丢弃。
_NOISE_SUFFIX = ("为主", "消失", "好转", "达全身")


def _is_noisy_symptom(s: str) -> bool:
    """非症状的抽取碎片：含阿拉伯数字（「反复发作5」「经前3天乳房胀痛」）、
    叙事型收尾（见 _NOISE_SUFFIX）、纯常态陈述（「小便可」「纳可」）、或描述性碎片（「反复发作」）。"""
    # 1. 四类噪声任一命中即丢：含数字 / 叙事收尾 / 描述碎片 / 纯常态陈述
    return (bool(_DIGIT_RE.search(s)) or s.endswith(_NOISE_SUFFIX)
            or s in _NOISE_EXACT or bool(_NORMAL_STATE_RE.match(s)))


# ---------------- F2b 中药截断残片
# 排在 F5 之后是因为执行顺序跟着中药一起走（见 drop_noise），不是编号写错
# NER 会把「焦神曲6g」抽成「焦神」、「炒白芍10g」抽成「炒白」。
# 判据：该词在原文任何一处都不紧跟剂量，而存在一个更长的、以它开头、后面紧跟剂量的药名。
# 不会误伤「瓜蒌 / 荆芥」这类有效药名 —— 原文有「瓜蒌10g」即保留。
_HERB_DOSE_TAIL = re.compile(r"^\s*(\d+(?:\.\d+)?)\s*(g|克|ml|mg)")


def _occurs_with_dose(name: str, text: str) -> bool:
    """name 在 text 中是否至少有一处紧跟剂量。"""
    # 1. 空输入 → 视为「没有剂量」
    if not name or not text:
        return False
    # 2. 逐次 find，每次看紧跟其后的字符是否是剂量
    start = 0
    while True:
        idx = text.find(name, start)
        if idx < 0:
            return False
        if _HERB_DOSE_TAIL.match(text[idx + len(name):]):
            return True
        start = idx + 1


def drop_truncated_herbs(herbs: List, full_text: str) -> List:
    """丢弃「原文里没有独立出现、但有更长的同名药+剂量」的截断残片。"""
    # 1. 没有全文或没有药名 → 无从判断，原样返回
    if not full_text or not herbs:
        return herbs
    names = {(h.name or h.sourceText or "").strip() for h in herbs}
    kept = []
    for h in herbs:
        n = (h.name or h.sourceText or "").strip()
        # 2. 短于 2 字，或原文确实有一处「药名+剂量」→ 是真药名，保留
        if len(n) < 2 or _occurs_with_dose(n, full_text):
            kept.append(h)
            continue
        # 3. 自身没有剂量、但存在更长的同名药且有剂量 → 是截断残片，丢掉不丢信息
        if any(m != n and m.startswith(n) and _occurs_with_dose(m, full_text) for m in names):
            continue
        kept.append(h)
    return kept


# ---------------- F6 症状：脉舌要素 / 病程诱因不是症状
# 这两类都不产生 sourceText → 标准词 的替换，移走零损失；
# 留在 symptoms 里只会拉低症状归一率、并挤占「最该先补」清单。
_SYMPTOM_MISTYPE = (
    # 脉诊手法：切脉动作描述，正确归属是脉象字段或直接丢弃（无独立标准词）
    "不受按", "中取", "浮取", "沉取", "应指",
    # 舌象碎片：舌体/舌苔的子要素，正确归属是 tongueList
    "红点", "瘀点", "齿痕", "裂纹", "舌下", "边有",
)
_SYMPTOM_PROCESS_LEAD = (
    # 病程/诱因：是对症状的修饰（什么时候轻/重），不是症状本体
    "活动后", "活动时", "活动则", "休息后", "休息时", "劳累后", "劳累时", "劳则",
    "遇劳", "遇冷", "遇热", "遇风", "受凉后", "受寒后", "受风后",
    "进食后", "进餐后", "服药后", "饮水后", "大便后", "小便后",
    "持续性", "反复发作", "阵发性", "间歇性", "夜间明显", "晨起明显", "午后",
    "加重", "减轻", "缓解", "好转", "自行缓解",
)


def is_mistype_symptom(s: str) -> bool:
    """脉舌要素 / 病程诱因被当成症状 —— 应在抽取阶段就消费掉。"""
    # 1. 空串不是症状
    s = (s or "").strip()
    if not s:
        return False
    # 2. 含脉舌要素 / 脉诊手法 → 归属舌脉，不是症状
    if any(m in s for m in _SYMPTOM_MISTYPE):
        return True
    # 3. 以病程诱因开头（活动后 / 遇冷 / 加重…）→ 是修饰语，不是症状本体
    return s.startswith(_SYMPTOM_PROCESS_LEAD)


# ---------------- F7 方剂残片
# 中草药 / 中草 / 中草药处 是「中草药处方」的残片；太阴 / 阳明 是六经名不是方剂名。
_LIUJING = ("太阳", "阳明", "少阳", "太阴", "少阴", "厥阴")


def is_formula_fragment(s: str) -> bool:
    """方剂名残片：中草药/中草（处方残字）或六经名（不是方剂）。"""
    # 1. 空串不算
    s = (s or "").strip()
    if not s:
        return False
    # 2. 「中草药处方」被截断 → 是残片
    if s.startswith("中草药") or s == "中草":
        return True
    # 3. 太阴 / 阳明 一类六经辨证名，不是方剂名
    return s in _LIUJING


# ---------------- 统一入口
def drop_noise(resp: ExtractResponse, full_text: str = "") -> Dict[str, int]:
    """就地过滤抽取结果，返回各字段丢弃条数（供日志/报表对账）。

    执行顺序 ≠ 判据编号：先丢单字残词（F1）与否定（F3/F4），再判症状噪声（F5），
    最后才动中药（F2/F2b）—— 中药形态判据最贵，放在样本最少的一步之后跑。

    :param resp: 抽取结果，原地修改
    :param full_text: 全文；给了才做否定辖域定位（由 is_negated_span 自行找 span 位置），
                      只给 span 的调用点仍走「span 自带否定」这一半
    :return: 各字段丢弃条数
    """
    # 1. 初始化各字段丢弃计数（返回时只留 >0 的，避免报表出现一串 0）
    counts: Dict[str, int] = {}
    # 2. F1 单字残词：无词典字段里长度 < 2 的一律丢
    for field in _SINGLE_CHAR_FIELDS:
        items: List = getattr(resp, field) or []
        kept = [e for e in items if len((e.content or "").strip()) >= 2]
        counts[field] = len(items) - len(kept)
        setattr(resp, field, kept)
    # 3. F3+F4 否定：所有实体类一起过（含疾病），传全文逐处定位
    for field in _ENTITY_FIELDS:
        items: List = getattr(resp, field) or []
        kept = [e for e in items
                if not is_negated_span(e.content or e.sourceText or "", full_text)]
        counts[field] = counts.get(field, 0) + (len(items) - len(kept))
        setattr(resp, field, kept)
    # 4. F5 症状形态噪声：数字 / 常态陈述 / 叙事碎片
    symptoms = resp.symptoms or []
    kept_s = [e for e in symptoms if not _is_noisy_symptom(e.content or e.sourceText or "")]
    counts["symptoms"] = counts.get("symptoms", 0) + (len(symptoms) - len(kept_s))
    resp.symptoms = kept_s
    # 5. F2 中药形态（丢了的连着 dosage 一起丢）
    herbs = resp.herbs or []
    kept_h = [h for h in herbs if is_plausible_herb(h.name or h.sourceText or "")]
    # 6. F2b 中药截断残片（先排除化验指标，再判截断）
    before_trunc = len(kept_h)
    kept_h = drop_truncated_herbs(kept_h, full_text)
    counts["herbs"] = len(herbs) - len(kept_h)
    if before_trunc != len(kept_h):
        counts["herbs_truncated"] = before_trunc - len(kept_h)
    resp.herbs = kept_h
    # 7. F6 症状：脉舌要素 / 病程诱因，零替换损失
    symptoms2 = resp.symptoms or []
    kept_s2 = [e for e in symptoms2 if not is_mistype_symptom(e.content or e.sourceText or "")]
    if len(kept_s2) != len(symptoms2):
        counts["symptoms_mistype"] = counts.get("symptoms", 0) + (len(symptoms2) - len(kept_s2))
    resp.symptoms = kept_s2
    # 8. F7 方剂残片
    formulas = resp.formulaList or []
    kept_f = [e for e in formulas if not is_formula_fragment(e.content or e.sourceText or "")]
    if len(kept_f) != len(formulas):
        counts["formulaList_fragment"] = len(formulas) - len(kept_f)
    resp.formulaList = kept_f
    return {k: v for k, v in counts.items() if v}
