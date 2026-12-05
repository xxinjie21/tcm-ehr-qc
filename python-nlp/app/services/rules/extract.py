"""规则主入口：词典 + 正则抽舌象 / 脉象 / 治法 / 病因 / 药名，始终基于全文。"""
import logging
from typing import Dict, List

from app.schemas import Entity, Herb
from app.services.filters import is_plausible_herb
from app.services.rules.matching import _dict_match, _dict_terms, _pt_core, _seg_cjk
from app.services.rules.patterns import (
    HERB_DOSE_RE, RULE_CAUSE_WORDS, RULE_PULSE, RULE_PULSE_POSITION,
    RULE_TONGUE, RULE_TONGUE_MORPH, RULE_TREATMENT, SEG_SPLIT,
    _PT_BLACKLIST, _PULSE_NOISE, _TONGUE_HEADS_EX,
)
from app.services.rules.segment import _pulse_candidate, _tongue_split

logger = logging.getLogger("nlp")


def _rule_entity(s: str) -> Entity:
    """把规则命中的原文片段包成实体（source=rule）。"""
    # 1. 只落原文：归一放在 Java 侧做，这里不预置标准词
    return Entity(content=s, sourceText=s, source="rule")


# ---------------- 规则主入口
def _rules(text: str) -> Dict[str, List[Entity]]:
    """规则兜底入口：词典 + 正则抽舌象 / 脉象，正则抽治法，病因表按包含匹配。

    始终基于全文，不受模型 510 token 窗口影响。

    :param text: 病历原文
    :return: 五个字段的实体列表（tongueList / pulseList / causeList / treatmentList / herbs）
    """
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
                tongue.append(_rule_entity(c))
            continue
        if RULE_TONGUE.match(seg) or RULE_TONGUE_MORPH.match(seg):
            # 输出时去掉「或」连接词：它是原文的连词，不是子要素的一部分
            tongue.append(_rule_entity(seg[1:] if seg.startswith("或") else seg))
        # 无「舌/苔」前缀的舌诊专名（边/尖/根/齿痕 打头，全汉字，≤12 字）
        elif _seg_cjk(seg) and len(seg) <= 12 and seg.startswith(_TONGUE_HEADS_EX) \
                and not seg.startswith(_PT_BLACKLIST):
            tongue.append(_rule_entity(seg))
        else:
            # 词典兜底：`红舌` / `苔薄白润` 一类倒装或术语写法正则抽不到，词典里有
            m = _dict_match(seg, _dict_terms("tongues.json"))
            if m and len(m) * 10 >= len(seg) * 6 \
                    and not any(m in e.content or e.content in m for e in tongue):
                tongue.append(_rule_entity(m))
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
            pulse.append(_rule_entity(hit))
            seen_pulse.add(hit)
    for m in RULE_PULSE_POSITION.finditer(text):
        hit = m.group(0)
        if hit not in seen_pulse:
            pulse.append(_rule_entity(hit))
            seen_pulse.add(hit)
    # 脉位排在脉象之后：阅读顺序是「先读脉象，再看哪一部位异常」
    # 3. 治法走正则（治以…），病因走词表包含匹配（w in text）
    cause = [_rule_entity(w) for w in dict.fromkeys(RULE_CAUSE_WORDS) if w in text]
    treatment = [_rule_entity(m.group(0)) for m in RULE_TREATMENT.finditer(text)]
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
