"""兼容入口：`uvicorn main:app`。

真正的装配在 app/main.py；这里只把 app 与测试/工具需要的符号重新导出，
让既有 `from main import xxx` 继续可用。
"""
from app.main import app  # noqa: F401
from app.api.routes.extract import extract  # noqa: F401
from app.schemas import Entity, ExtractRequest, ExtractResponse, FIELDS  # noqa: F401
from app.services.filters import drop_noise  # noqa: F401
from app.services.ner import _load_model, _ner  # noqa: F401
from app.services.rules import _reroute_inquiry, _reroute_pulse_tongue, _rules  # noqa: F401
