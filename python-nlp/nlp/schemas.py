"""NLP 抽取服务的 Pydantic 模型与共享字段清单。

单独成文件，是为了让三层都能引用它而不产生循环依赖。依赖方向固定为：

    schemas  <-  nlp_rules  <-  nlp_model  <-  main

（main 只做 HTTP 层与启动钩子；nlp_model 是唯一 import torch 的模块。）
"""
from typing import List, Optional

from pydantic import BaseModel, Field

# 单次请求的文本上限（字符）。超长由 ExtractRequest 的 Field 拦成 422，而不是悄悄截断。
# Java 侧 NlpExtractDTO 的 @Size(max = 20000) 与此同值 —— 改一处必须同时改另一处，
# 否则超长文本会走到这里拿 422，再被 Java 侧笼统降级成「服务不可用」。
MAX_TEXT_CHARS = 20000

# 9 类结构化字段的固定顺序（响应组装与前端展示都按它走）
FIELDS = ["diseases", "symptoms", "tongueList", "pulseList", "patternList",
          "causeList", "treatmentList", "formulaList", "herbs", "inquiry"]


class ExtractRequest(BaseModel):
    """抽取请求体：一条病历原文。

    ⚠️ 超长由 Field 拦成 422，**不静默截断** —— 截断会让「抽出来的比原文少」看起来像抽取失败。
    上限与 Java 侧 NlpExtractDTO 的 @Size(max = 20000) 同值，改一处必须同步另一处。
    """
    # 病历原文，≤ MAX_TEXT_CHARS 字符
    text: str = Field(max_length=MAX_TEXT_CHARS)


class Entity(BaseModel):
    """一个抽取实体：原文片段、来源、置信度。

    三个字段的语义要分清，答辩常问「为什么有两个文本」：
      content     当前内容（抽取阶段与 sourceText 相同；Java 归一后换成标准词、sourceText 保留原文）
      sourceText  原文片段，导出替换靠它定位
      source      model（NER 抽的）/ rule（正则或词典兜的）

    ⚠️ 不要在 Python 侧预置标准词：归一属 Java 侧职责，这里只是把原文交出去。
    """
    # 实体内容（抽取阶段 = 原文；Java 归一后 = 标准词）
    content: str
    # 原文片段，导出替换时用它在病历里定位
    sourceText: str
    # 模型置信度；规则侧不产置信度，为 None
    confidence: Optional[float] = None
    # 来源：model = NER 模型，rule = 正则 / 词典兜底
    source: str = "model"


class Herb(BaseModel):
    """中药实体：在 Entity 的基础上多一个 dosage。

    ⚠️ dosage 是「6g」这样的整串（含单位），不是数字 —— 单位换算与拼方在 Java 侧做。
    """
    # 药名
    name: str
    # 剂量整串（含单位，如「6g」「10克」）；无剂量为 None
    dosage: Optional[str] = None
    # 药名在原文里的片段
    sourceText: str
    # 模型置信度；规则侧为 None
    confidence: Optional[float] = None
    # 来源：model / rule
    source: str = "model"


class ExtractResponse(BaseModel):
    """一次抽取的完整结果：9 类字段 + inquiry + 两个状态位。

    字段顺序与 FIELDS 一致，响应组装与前端展示都按 FIELDS 遍历 —— 新增字段要同时改 FIELDS。

    ⚠️ 两个状态位别混：modelAvailable=False 说明只有规则兜底（降级，仍可用）；
    truncated 恒为 False（长文本已由 _ner 分窗口覆盖整段），保留只为兼容既有接口。
    """
    # 病名
    diseases: List[Entity] = []
    # 症状（已剔除舌脉要素与问诊子项）
    symptoms: List[Entity] = []
    # 舌象
    tongueList: List[Entity] = []
    # 脉象
    pulseList: List[Entity] = []
    # 证型
    patternList: List[Entity] = []
    # 病因
    causeList: List[Entity] = []
    # 治法
    treatmentList: List[Entity] = []
    # 方剂
    formulaList: List[Entity] = []
    # 中药（带剂量）
    herbs: List[Herb] = []
    # 问诊子项（十问结构化项，不计入症状归一）
    inquiry: List[Entity] = []
    # 模型是否加载成功；False 表示只走规则兜底
    modelAvailable: bool = False
    # 是否被截断：长文本现由 _ner 分窗口覆盖整段，恒为 False（保留该字段只为兼容既有 Java / 前端接口）
    truncated: bool = False
