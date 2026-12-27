# plan 2691 Phase 4 实测记录：llama-server vision 双入口 live（chat + /v1/responses）

- Date: 2026-12-27
- Status: done（双入口 live 回答均含图片内嵌字符串 `NOP-2691` 与背景色，反向对照成立）
- Executor: exec-image-finish（subagent of lead，plan 2691 Phase 3/4 收尾）
- 产物性质: 时效性实测记录（证据）

## 1. 环境

| 项 | 值 |
|---|---|
| 后端 | `/opt/homebrew/bin/llama-server`（本机 Homebrew 安装） |
| 主模型 | `/Volumes/data2/models/StartLux-Decision-v1.1-27B-AutoThink-GGUF/StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf` |
| mmproj | 同目录 `mmproj-StartLux-Decision-v1.1-27B-AutoThink-F16.gguf` |
| 启动命令 | `llama-server -m <主模型> --mmproj <mmproj> --host 127.0.0.1 --port 8092 -c 4096 -ngl 99 --temperature 0`（日志 `_tmp/nop2691/server.log`） |
| 就绪探针 | `GET /health` 轮询：`{"status":"ok"}`（实测 ~20s 就绪，远小于 10min 上限） |
| 端口 | 8092 |
| 测试图 | `_tmp/nop2691/nop2691.png`——800×300 白底黑字 Arial Bold 160px，内嵌 `NOP-2691`（PIL 生成） |
| 请求脚本 | `_tmp/nop2691/vision_live.py`（temperature=0，两入口同一问题，含无图反向对照） |

## 2. 前置裁定（review Major-3 探活）

`POST /v1/responses`（`{"model":"m","input":"hi"}`）→ llama-server 返回标准 Responses wire
（`resp_*` id、`output[]` 含 reasoning + output_text）——**本机 llama-server 原生支持
`/v1/responses` 端点**，故 responses 入口 live 直打，无需 plan 预设的 fallback
（backend=openai 转译形态）。

## 3. 载体裁定（plan Phase 4 item 1）

最小化裁定：**live 后端直打 llama-server 双入口，不经网关进程载体**。依据：
- plan 已明示「若 Phase 3 stub 面足够，live 面可最小化」；本轮 Phase 3 responses 入口
  stub e2e 已绿（root cause 修复后 `TestResponsesEntryGateway` 7/7，含
  `responsesEntry_inputImage_passthroughToUpstreamWire`——responses wire `input_image`
  逐字透传断言），网关内部转换链（入口 → converter → dialect → 上游 wire）已由
  stub e2e + dialect 单元面覆盖；
- 本记录补齐的是「真实 vision 后端对真实图片的语义响应」，直打即满足。

网关进程级 live（Spring Boot exec jar 8095 形态）未执行——如实登记，不计入本 plan
承诺面（stub e2e 已覆盖网关链）。

## 4. 实测结果（temperature=0）

问题（两入口同题）：`What text is written in this image and what is its background color? Answer briefly.`

| 入口 | 请求形态 | 回答 | 判定 |
|---|---|---|---|
| chat completions | `content=[{text},{image_url:{url:"data:image/png;base64,..."}}]` | `NOP-2691, white background.` | PASS：内嵌字符串逐字命中 + 背景色正确 |
| /v1/responses | `input[].content=[{input_text},{input_image:{image_url:"data:image/png;base64,..."}}]` | `NOP-2691, white background.` | PASS：同上（responses 入口原生 input_image 通道可用） |
| 反向对照（无图同题，chat） | `content=<纯文本>` | `I can't see the image. Please upload it.` | PASS：无图回答不成立，证明回答确由图片驱动 |

复现：`python3 _tmp/nop2691/vision_live.py _tmp/nop2691/nop2691.png`（llama-server 8092 在位时）。

## 5. 校准过程记录（time-box 内）

- 初版测试图（320×120、红底 40px 白字）两入口一致回答 `NOP-2631/NOP-201, red...`——
  **红底色命中但小字号数字误读**（Q4_K_M + mmproj 的 OCR 能力边界，非通道缺陷：
  两入口结果一致，且无图对照成立）。缩小图片分辨率/增大字号降级路径按 plan 时间盒
  预案执行：改为 800×300 白底黑字 160px 后两入口逐字命中 `NOP-2691`。
- 全程单请求 <120s 预算（实测每请求 ~10-30s）；Phase 4 总耗时 ~20min < 60min 时间盒。

## 6. 结论

plan 2691 Phase 4 Exit Criteria 满足：双入口 live 请求均得到与图片内容相关的回答
（内嵌字符串 + 颜色词逐字命中），反向对照成立；证据可复现（本文件 + `_tmp/nop2691/`
脚本与图；`_tmp` 为临时产物，本 md 为持久证据）。
