"""FastAPI 装配：创建 app、挂路由、启动加载模型。"""
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.api.routes import extract as extract_route
from app.api.routes import health as health_route
from app.services.ner import _load_model

logger = logging.getLogger("nlp")
logging.basicConfig(level=logging.INFO,
                    format="%(asctime)s %(levelname)s %(name)s: %(message)s")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    """启动时加载模型，失败即降级为纯规则兜底。"""
    # 1. 加载一次；内部已捕获异常，不会阻断启动
    _load_model()
    yield


app = FastAPI(title="tcm-nlp", version="1.0", lifespan=lifespan)
app.include_router(health_route.router)
app.include_router(extract_route.router)
