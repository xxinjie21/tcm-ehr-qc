"""钉死的模型版本：下载脚本与运行时指纹校验共用这一份。

上游主分支一更新，同一份病历的抽取结果就会变 —— 历史数据不可复现、
批次之间无法比较，所以 revision 与权重指纹都固定在这里。
"""

# 上游模型仓库（RoBERTa 中医 NER，13 标签 BIO）
MODEL_ID = "Monor/hwtcmner"

# 本地 model/ 里 6 个文件的 .metadata 首行都是这个 commit，说明来自同一次下载
MODEL_REVISION = "d61d95ac41ef68d455a0571ac7d6b96dbb6f7299"

# 权重文件指纹：即使有人手动替换了 model/ 里的权重，也能立刻发现
WEIGHTS_SHA256 = "0845ff75b9c5688d857049660691bca57fd8c5e67559f294b0e307a539115717"
