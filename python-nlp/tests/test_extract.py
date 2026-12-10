"""手动调试脚本：加载模型，对一段文本执行抽取并打印各字段数量。

不是自动化测试：依赖本机临时文件和模型权重，scripts/run_tests.py 故意不收录。
"""
import os
os.environ['TRANSFORMERS_OFFLINE']='1'
os.environ['HF_HUB_OFFLINE']='1'
from main import _load_model, extract, ExtractRequest
_load_model()
text = open(r'C:\Users\xxinj\AppData\Local\Temp\composed.txt', encoding='utf-8').read().strip()
resp = extract(ExtractRequest(text=text))
for k in ['diseases','symptoms','tongueList','pulseList','patternList','causeList','treatmentList','formulaList','herbs']:
    print(k, len(getattr(resp,k)))
print(resp.truncated)
