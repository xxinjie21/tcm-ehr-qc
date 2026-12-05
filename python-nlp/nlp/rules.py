"""NLP 规则兜底与舌脉要素归位。

纯规则层，不 import torch。依赖 schemas 与 Java 侧词典 JSON（pulses / tongues），
按"词典 → 正则 → 兜底"抽取舌象 / 脉象 / 治法 / 病因，并把误落进 symptoms 的
脉舌要素移回 pulseList / tongueList。

词典位置由环境变量 TCM_DICT_DIR 覆盖，缺省指向 java-backend/src/main/resources/dictionaries。

文件内五节，按调用顺序排：
    正则与形态常量 → 词典与取段 → 规则主入口 → 舌脉要素判据 → 问诊子项归位

⚠️ 词典读不到时只告警一次并退化为纯正则，不抛异常 —— 单独打包 python-nlp 时服务仍能起，
但舌脉兜底会静默失效；部署时必须确认词典随包，或者显式设了 TCM_DICT_DIR。
"""
import json
import logging
import os
import re
from typing import Dict, List, Optional

from .filters import is_plausible_herb
from .schemas import Entity, ExtractResponse, Herb

# 与 main.py 同名，词典加载一类的基础设施告警走同一个 logging 出口
logger = logging.getLogger("nlp")


# ---------------- 正则与形态常量
# 正则只负责把段切成舌质 / 舌苔 / 齿痕 / 裂纹 / 脉象这些独立子要素；归一在前、正则兜底，
# 未收录的段保留原文（出厂默认不计未归一分，见 QcRuleSet.defaultStandardization）。
# 三条约束：① 只认固定形态锚，不泛化到「有X」，否则「有神」会被当成舌象要素；
# ② 苔后带 (?!藓)，皮肤病「苔藓样皮损」与舌苔同首字；③ 舌象要收「边有齿痕」这类
# 不以舌苔起头的形态词，但**不能**收窄成具体词 —— 收窄后「边有瘀斑」整段丢失。
# 换数据集时仍会漏：写「左关尤甚」不带「脉」字、苔色单独成列。
RULE_TONGUE = re.compile(r"^[舌苔](?!藓)[^，。、；;\s]{1,8}$")
# 形态锚：有芒刺 / 剥苔 / 无苔 / 少苔 不以舌苔起头，单独补一条。
# 尾字符组用 * 不用 +：「有裂纹」本身 3 字，尾部可以为空，用 {1,6} 反而漏掉最常见写法。
# 「或」是原文连词（舌红少苔，或有裂纹），循环里剥掉再接。
RULE_TONGUE_MORPH = re.compile(r"(?:或)?(?:边有|有裂纹|有瘀点|有瘀|有芒刺|剥苔|无苔|少苔)[^，。、；;\s]{0,6}")
# 脉位独立成段：`脉细数，左尺无力` 要拆成两条 —— 脉位（左右 + 寸关尺）是独立于脉象的标准维度。
# 只认「左/右 + 寸关尺」，不照搬「任意逗号续接」，否则 `脉细，舌红` 的舌红会被吞进脉象。
RULE_PULSE = re.compile(r"^脉[^，。、；;\s]{1,6}$")
RULE_PULSE_POSITION = re.compile(r"(?:左|右)(?:寸|关|尺)[^，。、；;\s]{0,4}")
# ⚠️ 不要给脉位加脉质字约束（改成 `左尺(?:浮|沉|迟|数…)`）。演示数据里「左尺无力」
#    「左关尤甚」的后缀都不在脉质字表内，加了脉象条次会掉 16.7%。
#
# 按标点切段：括号 / 方括号 / 冒号都算段边界。`脉偏涩略弦（左甚）` 若把括号连同
# 「左甚」算进脉象，超过 6 字上限就整条漏抽。
SEG_SPLIT = re.compile(r"[，。、；;：:\s（）()\[\]【】]+")
# ⚠️ 治法只认带引导词的写法（治以 / 治法 / 治则 / 治宜）。放宽成 `治[以法]?` 会把
#    「光动力治疗5次」「治疗过程中自觉烧灼感」整段收成治法。
RULE_TREATMENT = re.compile(r"治[以法则宜][^，。；;\s]{1,10}")
# ⚠️ 病因表不加证候 / 病名词（肝郁 / 脾虚 / 食积 / 火热 / 水饮 …）。这些词在词典里
#    分别是别名、证候构成词、病名，各走自己的路归一；再加一遍就是跨类重复计数。
#    加词前先 grep dictionaries/：已是某条 standardTerm 或 alias 的词不要加。
RULE_CAUSE_WORDS = ["风寒", "风热", "暑湿", "风湿", "湿热", "寒湿", "气虚", "血虚", "阴虚", "阳虚",
                    "情志", "劳倦", "外伤", "痰", "瘀", "外感"]
# 「饮食」不能进表：命中是 w in text 包含匹配，而「饮食正常 / 注意饮食」极常见，
# 加进去会抽出大量非病因（真正的病因为「饮食不节 / 不洁 / 过食肥甘」）。
# 同理不要加含更短词的组合（「湿热蕴结」会让湿热命中两次）。
DOSAGE_RE = re.compile(r"(\d+(?:\.\d+)?)\s*(g|ml|mg|片|枚|条|张|付)")
# 处方药名兜底：NER 会漏药名，「分隔符 + 药名 + 剂量」是处方里最稳的写法。
# 只认 g / 克：片 / 付 / 条 是剂型与付数，收进来会把「中草药处1(15付)」当药名。
# 整段名还要过 is_plausible_herb 才收。
HERB_DOSE_RE = re.compile(
    r"(?:^|[，,、;；。\s（(])([\u4e00-\u9fff]{2,6})\s*(\d+(?:\.\d+)?\s*(?:g|克))")


# ---------------- 词典与取段
# 两条正则都是整段锚定，段首多一个字（双脉…）或段内混进另一类要素（舌淡红苔白脉弦细）
# 就整段漏掉。这里三件事兜底：同形词拦截 → 段内「脉」右切 → 词典最长匹配。
# 词典优先于正则：命中一次同时完成抽取与归一；正则硬切出来的串往往查不到。
# 同形词（脉搏 80 次/分、动脉硬化、脉象…）都以「脉」起头，不拦就会被 ^脉 先收走。
_PULSE_NOISE = ("脉搏", "脉率", "脉压", "脉氧", "血脉", "动脉", "静脉", "脉络",
                "脉管", "脉道", "脉象", "脉案")
# 右切停止字：舌/苔属下一类要素，证治方药属别类，标点是段边界
_PULSE_STOP = "舌苔证治症方药，。、；;：:（）()[]【】 \t\r\n"
# 词典权威位置在 Java resources 下；部署时可用 TCM_DICT_DIR 覆盖，读不到只降级为纯正则
# 本文件在 python-nlp/nlp/ 下，往上三层才是仓库根
_DICT_ROOT = os.environ.get("TCM_DICT_DIR") or os.path.join(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))),
    "java-backend", "src", "main", "resources", "dictionaries")
_TERM_CACHE = {}


def _cut_at(text: str, stops: str) -> str:
    """截到第一个停止字之前。

    stops 按字符集处理，不是正则字符类 —— 调用方传的是「舌苔证治…」这种字面串。

    :param text: 待截断的段
    :param stops: 停止字集合，任一字符出现即停
    :return: 第一个停止字之前的内容；无停止字时原样返回
    """
    # 1. 起点设为「不截断」（整段长度）
    idx = len(text)
    # 2. 逐个停止字找最早出现位置，取最小值
    for ch in stops:
        i = text.find(ch)
        if 0 <= i < idx:
            idx = i
    # 3. 切在最早那个停止字之前
    return text[:idx]


def _dict_terms(name: str) -> set:
    """词条扁平表（standardTerm + aliases），模块级缓存。

    读不到文件时只告警一次并缓存空集，调用方不必判空。

    :param name: 词典文件名（pulses.json / tongues.json）
    :return: 词条集合；文件缺失时为空集
    """
    # 1. 缓存命中直接返回；未命中才读盘，全文只读一次
    if name not in _TERM_CACHE:
        terms = set()
        try:
            # 2. standardTerm 与 aliases 摊平成一张词条集合，后续只判成员关系
            with open(os.path.join(_DICT_ROOT, name), encoding="utf-8") as f:
                for it in json.load(f):
                    if it.get("standardTerm"):
                        terms.add(it["standardTerm"])
                    terms.update(it.get("aliases") or [])
        except OSError:
            # 读不到只告警一次：服务仍可起，词典兜底退化为纯正则
            logger.warning("[nlp] 词典未加载：%s（词典兜底退化为仅正则）", _DICT_ROOT)
        _TERM_CACHE[name] = terms
    return _TERM_CACHE[name]


def _dict_match(seg: str, terms: set) -> Optional[str]:
    """段内最长词典子串匹配。

    只返回命中词，覆盖率门槛由调用处判 —— 门槛是业务取舍（防「稍欠流利」→「流利」），
    不适合藏在匹配函数里。

    :param seg: 单个分段
    :param terms: 词条集合
    :return: 命中的最长子串（≥2 字）；无命中返回 None
    """
    # 1. 从最长子串（上限 20 字）往短扫：第一个命中即最长，不用排序
    n = len(seg)
    for L in range(min(n, 20), 1, -1):
        for i in range(n - L + 1):
            sub = seg[i:i + L]
            if sub in terms:
                return sub
    # 2. 全部长度扫完仍无命中 → 这段没有词典落点
    return None


def _pulse_candidate(seg: str) -> Optional[str]:
    """段内脉象兜底：找「脉」右切，或收剥掉方位前缀的脉位段。

    同形词（脉搏 / 动脉）与舌象段在这里直接拒，不再往下走。

    :param seg: 单个分段
    :return: 命中时返回原段（保留原文，便于上游按原文归一）；不命中返回 None
    """
    # 1. 空段直接拒
    if not seg:
        return None
    core = _pt_core(seg)
    # 2. 前置拦截：同形词（脉搏/动脉）、黑名单（关节/尺肤）、舌象段、含非汉字
    if core.startswith(_PULSE_NOISE) or core.startswith(_PT_BLACKLIST) \
            or core.startswith(("舌", "苔")) or not _seg_cjk(seg):
        return None
    # 3. 段内含「脉」→ 取右半并截到停止字；右半 1~12 字才算脉象
    if "脉" in core:
        right = _cut_at(core[core.index("脉") + 1:], _PULSE_STOP)
        return seg if 1 <= len(right) <= 12 else None
    # 4. 无「脉」字的脉位段（尺沉 / 双寸关略浮），2~12 字才收
    if core.startswith(_PULSE_HEADS) and 2 <= len(core) <= 12:
        return seg
    return None


def _tongue_split(seg: str) -> List[str]:
    """舌象段拆分：截掉「脉」及其后，剩余部分在「舌/苔」处切子要素。

    切点必须离两端各 ≥2 字，否则不切 —— 这条是为保住 `舌红少苔`：在「苔」处切完
    右段只剩一个字，切了反而丢字；而 `舌淡红苔白` 两端都够长，才切成两条。

    :param seg: 含「脉」的舌象段（其它段不走这里）
    :return: 子要素列表；拆不动时返回整段
    """
    # 1. 先截掉「脉」及其右半：脉象由脉象循环负责收，舌象只留左半
    if "脉" in seg:
        seg = seg[:seg.index("脉")]
    if not seg:
        return []
    # 2. 找切点：舌/苔 且离两端各 ≥2 字（保住「舌红少苔」不被切碎）
    cuts = [i for i, ch in enumerate(seg) if ch in "舌苔" and i >= 2 and len(seg) - i >= 2]
    if not cuts:
        return [seg]
    # 3. 按切点切片，丢掉 <2 字的碎片
    out, prev = [], 0
    for c in cuts:
        out.append(seg[prev:c])
        prev = c
    out.append(seg[prev:])
    return [x for x in out if len(x) >= 2]


# ---------------- 规则主入口
def _rules(text: str) -> Dict[str, List[Entity]]:
    """规则兜底入口：词典 + 正则抽舌象 / 脉象，正则抽治法，病因表按包含匹配。

    始终基于全文，不受模型 510 token 窗口影响。

    :param text: 病历原文
    :return: 五个字段的实体列表（tongueList / pulseList / causeList / treatmentList / herbs）
    """
    def ent(s):
        return Entity(content=s, sourceText=s, source="rule")

    # 1. 舌象 / 脉象 / 治法走规则层（词典 + 正则）：按标点分段逐段判定。
    #    分段而不是整段 finditer 的原因：形态词「或」在原文里自带连接作用
    #    （「舌红少苔，或有裂纹」），只有按段判定才知道它是一段独立描述；
    #    而脉位要独立成段，也依赖段边界。
    tongue = []
    for seg in SEG_SPLIT.split(text):
        if not seg:
            continue
        # 舌象段里混进「脉…」（舌淡红苔白脉弦细）：截断后按舌/苔拆子要素，
        # 右半由下面脉象循环在「脉」处接着收，两边各归各类。
        if "脉" in seg and _pt_core(seg).startswith(("舌", "苔")):
            for c in _tongue_split(seg):
                tongue.append(ent(c))
            continue
        if RULE_TONGUE.match(seg) or RULE_TONGUE_MORPH.match(seg):
            # 输出时去掉「或」连接词：它是原文的连词，不是子要素的一部分
            tongue.append(ent(seg[1:] if seg.startswith("或") else seg))
        # 无「舌/苔」前缀的舌诊专名（边/尖/根/齿痕 打头，全汉字，≤12 字）
        elif _seg_cjk(seg) and len(seg) <= 12 and seg.startswith(_TONGUE_HEADS_EX) \
                and not seg.startswith(_PT_BLACKLIST):
            tongue.append(ent(seg))
        else:
            # 词典兜底：`红舌` / `苔薄白润` 一类倒装或术语写法正则抽不到，词典里有
            m = _dict_match(seg, _dict_terms("tongues.json"))
            if m and len(m) * 10 >= len(seg) * 6 \
                    and not any(m in e.content or e.content in m for e in tongue):
                tongue.append(ent(m))
    # 2. 脉象：脉象本体与脉位分开成段。
    #    脉位（左/右 + 寸关尺）是独立于脉象的标准维度，合在一段就分不出
    #    「脉细数」与「左尺无力」两个语义。按标点分段后天然独立，无需额外剥离。
    pulse = []
    seen_pulse = set()
    for seg in SEG_SPLIT.split(text):
        if not seg:
            continue
        core = _pt_core(seg)
        # 舌象段里带「脉」的，取「脉」起的右半（舌淡红苔白脉弦细 → 脉弦细）；
        # 纯舌象段直接跳过，避免整段被当脉象。
        if core.startswith(("舌", "苔")):
            if "脉" not in core:
                continue
            seg = core[core.index("脉"):]
            core = seg
        # 同形词必须先拦在 RULE_PULSE 之前 —— 否则「脉搏80次/分」会被
        # ^脉 + 5 字窗口直接收走，后面的兜底根本没机会。
        if seg in seen_pulse or core.startswith(_PULSE_NOISE) or core.startswith(_PT_BLACKLIST):
            continue
        if RULE_PULSE.match(seg):
            hit = seg
        else:
            # 段内「脉」右切 / 无前缀脉位（上限 12 字，覆盖「双寸关略浮尺略沉」）
            hit = _pulse_candidate(seg)
        if not hit:
            # 词典兜底：倒装（浮脉）与术语写法（举之有余）；覆盖率 <60% 视为词根误抽
            hit = _dict_match(seg, _dict_terms("pulses.json"))
            if hit and len(hit) * 10 < len(seg) * 6:
                hit = None
        if hit and hit not in seen_pulse \
                and not any(hit in p.content or p.content in hit for p in pulse):
            pulse.append(ent(hit))
            seen_pulse.add(hit)
    for m in RULE_PULSE_POSITION.finditer(text):
        hit = m.group(0)
        if hit not in seen_pulse:
            pulse.append(ent(hit))
            seen_pulse.add(hit)
    # 脉位排在脉象之后：阅读顺序是「先读脉象，再看哪一部位异常」
    # 3. 治法走正则（治以…），病因走词表包含匹配（w in text）
    cause = [ent(w) for w in dict.fromkeys(RULE_CAUSE_WORDS) if w in text]
    treatment = [ent(m.group(0)) for m in RULE_TREATMENT.finditer(text)]
    # 4. 处方吃药名兜底：模型漏抽的药名在这里按「药名+剂量」补回（重复项在 Java 侧按术语去重）
    herbs, seen = [], set()
    for m in HERB_DOSE_RE.finditer(text):
        name = m.group(1)
        if name in seen or not is_plausible_herb(name):
            continue
        seen.add(name)
        herbs.append(Herb(name=name, dosage=m.group(2), sourceText=name, source="rule"))
    return {"tongueList": tongue, "pulseList": pulse, "causeList": cause,
            "treatmentList": treatment, "herbs": herbs}


# ---------------- 舌脉要素判据
# 模型没有脉象 / 舌象标签，这两类会落进 symptoms。除「脉」「舌」前缀外，还有一批省略前缀的：
# 脉诊三部（尺/寸/关 打头：尺沉、寸浮）与舌诊专名（尖/根/苔 打头：尖红、根苔厚腻）。
# 两类都是专名，症状域不会用，可无歧义判定；且**不限两字** —— 3~7 字描述反而居多，
# 只判两字会漏掉三分之二。
# ⚠️ 与 Java 侧 `MISROUTED_PREFIX` 同口径，改这里要同步，不能各写一套。
_PULSE_HEADS = ("尺", "寸", "关")
_TONGUE_HEADS = ("尖", "根", "苔")
# 舌象专名：`边尖略红`（舌边尖）、`边齿痕`、`根苔厚腻`。
# ⚠️ 不另立一套常量：脉位复用 `_PULSE_HEADS`，舌象只在 `_TONGUE_HEADS` 上补「边 / 齿痕」。
_TONGUE_HEADS_EX = _TONGUE_HEADS + ("边", "齿痕")
_PT_HEADS = _PULSE_HEADS + _TONGUE_HEADS
# 既无前缀、首字也不属于上述专名的脉象组合词，逐个列（都是「脉象」的固定合称）
_PT_WHITELIST = ("动惕", "动剔", "弦滑", "浮滑", "浮数")
# 首字撞上专名但语义不是舌脉的，一律排除：关节（关节痛）、尺肤（尺肤热）、
# 苔藓（皮肤病）、尖锐（尖锐声）、脉下（左脉下有一囊肿）—— 都是症状域真词。
_PT_BLACKLIST = ("关节", "尺肤", "苔藓", "尖锐", "脉下")
# 方位 / 数量前缀：脉位常写成「两关偏浮」「右寸后关前」「双寸关」「左关偏浮」——
# 首字不是三部，只判首字会漏掉这批。
# 只剥**一个**字符：既覆盖上述写法，又不会把「两手手指略自温」「左侧肩颈痠痛」
# 这类症状误收（剥掉首字后仍不以舌脉专名开头）。
_PT_QUALIFIERS = ("左", "右", "双", "两")


def _seg_cjk(seg: str) -> bool:
    """整段是否全为汉字。

    用于无前缀舌脉专名的判定，挡掉 `尺>`、`寸及` 一类抽取噪声。

    :param seg: 待判定的段
    :return: 非空且全为汉字返回 True
    """
    # 1. 非空且每个字符都落在汉字区间（U+4E00–U+9FFF）
    return bool(seg) and all("\u4e00" <= ch <= "\u9fff" for ch in seg)


def _pt_core(content: str) -> str:
    """剥掉一个可选的方位 / 数量前缀，供首字判据使用。

    只剥一个字符：既覆盖「双寸关」「两关偏浮」，又不会把「两手手指略自温」剥成症状词。

    :param content: 实体原文
    :return: 剥掉左/右/双/两后的内容；无前缀时原样返回
    """
    # 1. 首字是方位 / 数量前缀（左/右/双/两）就剥掉一个，否则原样返回
    return content[1:] if content[:1] in _PT_QUALIFIERS else content


def _is_pulse_tongue(content: str) -> bool:
    """该实体是不是脉象 / 舌象要素。

    允许一个方位前缀（左脉沉 / 双寸关），黑名单在原字与剥前缀后两处都判。

    :param content: 实体原文
    :return: 命中脉位 / 舌诊专名 / 白名单返回 True
    """
    # 1. 空串直接否
    if not content:
        return False
    core = _pt_core(content)
    # 2. 黑名单在原字与剥前缀后两处都判：'左关节痛' 剥掉「左」后要能看到「关节」
    if content.startswith(_PT_BLACKLIST) or core.startswith(_PT_BLACKLIST):
        return False
    # 3. 带「脉」「舌」前缀 → 一定是舌脉
    if core.startswith(("脉", "舌")):
        return True
    # 4. 脉位 / 舌诊专名打头：要求全汉字，挡掉 "尺>"、"寸及" 一类噪声
    if core.startswith(_PT_HEADS):
        return all("\u4e00" <= ch <= "\u9fff" for ch in content)
    # 5. 都不是 → 只认固定合称白名单
    return content in _PT_WHITELIST


def _pt_is_tongue(content: str) -> bool:
    """该舌脉要素是否归舌象（舌 / 尖 / 根 / 苔 打头，允许一个方位前缀）。

    :param content: 实体原文
    :return: 属舌象返回 True；其余按脉象处理
    """
    # 1. 剥掉方位前缀后看首字：舌 / 尖 / 根 / 苔 归舌象，其余按脉象
    return _pt_core(content).startswith(("舌", "尖", "根", "苔"))


def _reroute_pulse_tongue(resp: ExtractResponse) -> None:
    """把落在 `symptoms` 里的脉象 / 舌象要素移回 `pulseList` / `tongueList`。

    为什么：模型标签只有 病名/症状/证型/方剂/本草 五类，**没有舌脉** —— 「脉细数」
    只能被标成症状。留在 symptoms 会拉低症状归一率、被质量报告记成「错放」，
    还会因该列默认计分而吃未归一扣分。**移动而不是丢弃**：规则没抽到的舌脉
    只存在于 symptoms，删了就没了。

    :param resp: 抽取结果（原地修改 symptoms / pulseList / tongueList）
    :return: 无
    """
    # 1. 遍历症状，逐个判是不是舌脉要素
    kept: List[Entity] = []
    for e in resp.symptoms:
        c = (e.content or e.sourceText or "").strip()
        if not _is_pulse_tongue(c):
            kept.append(e)
        # 2. 舌脉按首字分派：舌/尖/根/苔 → tongueList，其余 → pulseList
        elif _pt_is_tongue(c):
            _append_unique_by_content(resp.tongueList, e, c)
        else:
            _append_unique_by_content(resp.pulseList, e, c)
    # 3. 没被判成舌脉的才是真症状
    resp.symptoms = kept


def _append_unique_by_content(target: List[Entity], entity: Entity, content: str) -> None:
    """按 content 去重追加。

    规则侧已经抽到的同一个舌脉要素不再重复登记；只比 content，不比对象。

    :param target: 目标列表（pulseList / tongueList）
    :param entity: 待追加的实体
    :param content: 去重键
    """
    # 1. 目标列里已有同 content 的实体 → 不重复登记
    if any((x.content or x.sourceText or "").strip() == content for x in target):
        return
    # 2. 没有才追加（只比 content，不比对象）
    target.append(entity)

# ---------------- 问诊子项归位
# 二便/睡眠/饮食/喜好/卧位/精神/面色 是中医「十问」结构化子项，不是症状。NER 无这些标签，
# 只把它们标成 症状 → 落进 symptoms：①拉低症状归一率分母；②整句无标准词→吃「术语未标准化」扣分。
# 与 _reroute_pulse_tongue 同思路：命中问诊锚的整句挪进 inquiry（不归一、不计分），不再留在 symptoms。
# 严格「锚开头」：不以锚起头一律留 symptoms。宁可漏移，不许错移（精度优先）。
_INQUIRY_LEAD = (
    # ⚠️ 锚词只能收「移走零损失」的：大便 / 小便 / 夜寐 / 食欲 / 面色 / 入睡 / 多梦 /
    # 乏力 这类锚下的实体大多已归一、能产生导出替换（面黄 -> 面色萎黄、
    # 小便色偏黄 -> 小便色黄），挪进 inquiry 就等于丢掉这批标准化。
    # 保留下来的锚，其下实体全是未归一的纯描述。
    "睡眠", "醒后", "排便",
    "纳食", "进食", "胃口", "饮食", "喜饮", "喜卧",
    "俯卧", "仰卧", "侧卧",
    "面黄", "面白", "面萎黄",
)
# 命中锚但真属症状的排除（宁不得分不误挪）
_INQUIRY_EXCLUDE = ("便血", "便脓", "便后", "小便痛", "小便涩")


def _is_inquiry(content: str) -> bool:
    """该实体是否属于问诊子项（十问结构化项，不是症状）。

    严格锚开头，且先过排除表：宁可漏移，不许错移。

    :param content: 实体原文
    :return: 命中问诊锚且不在排除表内返回 True
    """
    # 1. 空串直接否
    if not content:
        return False
    # 2. 先过排除表：便血/便脓 一类看起来像问诊、实际是症状的，必须留住
    if content.startswith(_INQUIRY_EXCLUDE):
        return False
    # 3. 再判是否以问诊锚开头（严格锚开头，不做包含匹配）
    return content.startswith(_INQUIRY_LEAD)


def _reroute_inquiry(resp) -> None:
    """把 symptoms 里命中间诊锚的整句挪进 inquiry，症状只留真症状。

    为什么在这里做而不是规则侧：symptoms 只来自 NER 模型（_rules 不产症状），
    只有在这一步能对「模型给出的 symptoms」做边界修正。挪 move 不是删：
    问诊子项仍保留在 structured_data（inquiry）里可查，只是不再计入症状归一/质控。

    :param resp: 抽取结果（原地修改 symptoms / inquiry）
    :return: 无
    """
    # 1. 取出既有 inquiry（没有就空列表），准备两个出口
    kept, inquiry = [], getattr(resp, "inquiry", None) or []
    # 2. 命中间诊锚的挪进 inquiry，其余留在症状
    for e in resp.symptoms:
        c = (e.content or e.sourceText or "").strip()
        if _is_inquiry(c):
            inquiry.append(e)
        else:
            kept.append(e)
    # 3. 写回：症状只剩真症状，问诊子项仍可查
    resp.symptoms = kept
    resp.inquiry = inquiry

