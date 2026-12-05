"""健康检查：回报服务与模型状态。"""
from fastapi import APIRouter

from app.services import ner

router = APIRouter(tags=["系统"])


@router.get("/health")
def health():
    """健康检查入口：告诉调用方当前是否只剩规则兜底。"""
    # 1. 永远 200：模型没加载是降级，不是故障
    return {"status": "ok", "modelAvailable": ner._model is not None}
