"""取段：从单个标点段里切出脉象 / 舌象候选。"""
import logging
from typing import List, Optional

from app.services.rules.matching import _cut_at, _pt_core, _seg_cjk
from app.services.rules.patterns import (
    _PULSE_HEADS, _PULSE_NOISE, _PULSE_STOP, _PT_BLACKLIST,
)

logger = logging.getLogger("nlp")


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
