# 厂商品牌图标出处

`app/src/main/res/drawable/logo_*.xml`（deepseek / qwen / zhipu / kimi /
minimax / doubao / stepfun / siliconcloud / gemini / openrouter / grok /
openai / anthropic / ollama / vllm）为原版品牌标志，来源：

- 项目：Lobe Icons（https://github.com/lobehub/lobe-icons）
- 包：`@lobehub/icons-static-svg` 1.107.0，`icons/<brand>.svg` /
  `icons/<brand>-color.svg`
- 转换：SVG 路径原样转 Android vector drawable（viewport 24），
  仅把 `currentColor` 落为标志本色、线性渐变转 aapt gradient，未改绘路径。
- 许可证：MIT（见下）

每家实际使用的源文件变体（2027-01-01 逐个核对后）：

| 厂商 | drawable | 源文件 |
| --- | --- | --- |
| DeepSeek | `logo_deepseek.xml` | `deepseek-color.svg` |
| 通义千问 Qwen | `logo_qwen.xml` | `qwen-color.svg`（现行蓝色几何标志） |
| 智谱 GLM | `logo_zhipu.xml` | `zai.svg`（Z.ai 现行 Z 形标志，currentColor 落 #111111） |
| Kimi | `logo_kimi.xml` | `kimi-color.svg`（currentColor 部分落 #111111） |
| MiniMax | `logo_minimax.xml` | `minimax-color.svg` |
| 豆包 | `logo_doubao.xml` | `doubao-color.svg` |
| 阶跃星辰 | `logo_stepfun.xml` | `stepfun.svg` 路径（圆形阶梯标志）+ `stepfun-color.svg` 蓝色渐变 |
| 硅基流动 | `logo_siliconcloud.xml` | `siliconcloud-color.svg` |
| Gemini | `logo_gemini.xml` | `gemini-color.svg`（四角星火花，含透明渐变层） |
| OpenRouter | `logo_openrouter.xml` | `openrouter-color.svg`（配黑底） |
| Grok | `logo_grok.xml` | `grok.svg`（currentColor 落 #111111） |
| OpenAI | `logo_openai.xml` | `openai.svg`（currentColor 落 #111111） |
| Anthropic | `logo_anthropic.xml` | `claude-color.svg`（Claude 橙色星芒，配米白底） |
| Ollama | `logo_ollama.xml` | `ollama.svg`（currentColor 落 #111111） |
| vLLM | `logo_vllm.xml` | `vllm-color.svg` |

各品牌名称与标志的商标权归其厂商所有；此处仅用于在模型设置中识别厂商，
不表示厂商背书。

参考项目 AiCode（https://github.com/jieapi/AiCode，GPL-3.0）的供应商
列表排版（独立圆角卡 + logo + 标签 pill + 状态/箭头），未复制其代码或图标文件。

---

MIT License

Copyright (c) 2023 LobeHub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
