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
