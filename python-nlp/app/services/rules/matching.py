"""底层匹配工具：截断、词典读取与最长匹配、汉字与前缀判定。

这里不做业务判断（覆盖率门槛、该不该收，都由调用方定）。
"""
import json
import logging
import os
from typing import Optional

from app.services.rules.patterns import _DICT_ROOT, _PT_QUALIFIERS, _TERM_CACHE

logger = logging.getLogger("nlp")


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
