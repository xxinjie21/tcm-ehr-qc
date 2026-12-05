"""归位：把误落进 symptoms 的舌脉要素与问诊子项挪回各自字段。

挪不是删 —— 规则没抽到的舌脉只存在于 symptoms，删了就没了。
"""
import logging
from typing import List

from app.schemas import Entity, ExtractResponse
from app.services.rules.matching import _pt_core
from app.services.rules.patterns import _PT_BLACKLIST, _PT_HEADS, _PT_QUALIFIERS, _PT_WHITELIST

logger = logging.getLogger("nlp")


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
