"""中医电子病历 NLP 服务。

分层（依赖只允许自上而下）：
    api         HTTP 路由，不放业务
    services    业务：产物过滤 / 规则抽取 / 模型推理
    schemas     请求响应契约
    core        配置与模型版本
"""
