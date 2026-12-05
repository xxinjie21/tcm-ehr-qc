"""结构化抽取入口：NER 与规则兜底合并后返回。"""
import logging

from fastapi import APIRouter

from app.schemas import FIELDS, ExtractRequest, ExtractResponse
from app.services import ner
from app.services.filters import drop_noise
from app.services.rules import _reroute_inquiry, _reroute_pulse_tongue, _rules

logger = logging.getLogger("nlp")

router = APIRouter(prefix="/api/nlp", tags=["抽取"])


@router.post("/extract", response_model=ExtractResponse)
def extract(req: ExtractRequest):
    """结构化抽取：模型 NER 与规则兜底的结果合并后返回。"""
    # 1. 取文本并初始化响应：modelAvailable 在这一刻定格
    text = (req.text or "").strip()
    resp = ExtractResponse(modelAvailable=ner._model is not None)
    # 2. 模型可用时先跑 NER
    if ner._model is not None:
        # 截断只在模型这条路发生；规则兜底（_rules）始终用全文，
        # 所以 truncated=true 只说明「模型没看全」，不代表规则也没看全
        result, truncated = ner._ner(text)
        resp.truncated = truncated
        for f in FIELDS:
            getattr(resp, f).extend(result.get(f, []))
    # 3. 规则兜底叠加（模型缺失时这里是唯一来源）
    rules = _rules(text)
    for f in ("tongueList", "pulseList", "causeList", "treatmentList", "herbs"):
        getattr(resp, f).extend(rules[f])
    # 4. 症状去脉/舌：把误落进 symptoms 的脉象 / 舌象要素归位
    _reroute_pulse_tongue(resp)
    # 5. 症状去问诊：把二便/睡眠/饮食/喜好/卧位/精神/面色整句挪进 inquiry
    _reroute_inquiry(resp)
    # 6. 产物过滤：单字残词 / 假药名 / 否定句（放在归位之后，归位靠词形前缀判据不受影响）
    dropped = drop_noise(resp, text)
    if dropped:
        logger.info("[nlp] 产物过滤丢弃: %s", dropped)
    return resp
