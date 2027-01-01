# Fish 云端语音：默认使用免费版 S3 Pro

本接入默认使用 Fish 云端的 `s3-pro-free` 和用户指定的[可露希尔社区音源](https://fish.audio/m/4632f51d7f524e6da1952135e498a6a3)，固定 `reference_id=4632f51d7f524e6da1952135e498a6a3`。`drama-3` 保留为明确选择的付费备选。此处不下载模型、参考录音，也不继续训练当前 Qwen；听感由用户验收。

Fish 于 2026 年 12 月 2 日[更新了免费型号](https://docs.fish.audio/developer-guide/getting-started/changelog)。新安装使用完整的 `s3-pro-free`。已有启动器和配置文件中的 `s2.1-pro-free` 会在发出请求前映射为 `s3-pro-free`，无需修改密钥。免费版受公平使用限制，价格与可用期以[官方计价](https://docs.fish.audio/developer-guide/models-pricing/pricing-and-rate-limits)为准。

## 准备 API key

1. 登录 [Fish 开发者页面](https://fish.audio/developers/)，使用其 **Get API key** 入口创建密钥；操作参考[官方 API 入门](https://docs.fish.audio/api-reference/introduction)。密钥只保存在本机，不发到聊天、截图或 Git。
2. 默认免费型号仍需要有效 API key，并受免费使用限制。只有明确选择付费 Drama3 时才检查对应 API 额度；网页试听不代表账号已经能通过 API 调用该音源。
3. 在项目根目录执行以下命令，填写新文件里的 `fish.apiKey`。`cp -n` 保留已有文件；不要替换原来的 `local-voice.properties`。

```bash
cp -n config/fish-voice.example.properties config/local-fish-voice.properties
chmod 600 config/local-fish-voice.properties
open -e config/local-fish-voice.properties
```

新文件已被 Git 忽略。也可以通过 `CLOSURE_FISH_API_KEY` 提供密钥；不要把包含真实密钥的 `export` 命令留在终端历史中。环境变量优先于配置文件。

日常运行副本与开发副本的配置相互独立。代理协助启用时，先安装受审代码，并在日常运行目录准备该文件，由用户在本机编辑器中私下填写；代理只核对文件是否存在和权限，不打开密钥内容。原 AI、天气和本地语音配置保留原位，不需要重新提供。

## 启动与试听

准备好 API key 和额度后，先退出正在运行的桌宠，避免同时打开两个实例，再在项目根目录运行：

```bash
bash deploy/tts/start-fish-preview.sh
```

预览入口仅为这次进程设置 `CLOSURE_VOICE_BACKEND=fish`，默认显式设置 `CLOSURE_FISH_MODEL=s3-pro-free`，并关闭本地 Qwen/GPT-SoVITS 自动启动；它不会修改原启动入口或现有语音配置。需要 Java 21；脚本优先使用已选中的 Java 21，macOS 上也可自动查找已安装版本。

启动和就绪检查不合成云端预热语音。启动问候使用时段与天气短报。Tibo 自动提醒和手动播报走正式朗读通道，普通后台闲聊和日程提醒仍保持文字策略。主动聊天会发送朗读文本到 Fish。固定触碰台词仅在缓存未命中时合成。每次新合成固定一个音源、一次请求，不自动重试或换模型。免费接口报错也不会转到付费型号。

### 对照试听

免费版动态朗读默认用 [HTTP 流式输出](https://docs.fish.audio/features/text-to-speech/realtime)。请求仍走 `POST /v1/tts`，选择 `balanced`、44.1 kHz 单声道 PCM16 和原语速。接收和播放并行，通常先缓冲约 240 毫秒的声音，再从同一条输出线连续播放。短句不满缓冲量时在收齐后播放。网络中断可能已经播出一部分，程序会停止本轮并保留文字。

想对比原效果，退出应用，再用 `CLOSURE_FISH_STREAMING=false bash deploy/tts/start-fish-preview.sh` 启动。使用同一句简短对白比较声线、重音和停顿。原模式先收完整的 `normal` WAV 再播放，固定台词、Drama3 和仅支持文件的播放器也沿用这个路径。不要用已有录音的触碰台词对比。流式播放能省去等待音频尾部的时间，实际首音仍受聊天模型、网络和服务响应影响。

还可以手动运行 `FishVoiceSmoke --listen` 试听同一句公开短文。它只允许官方端点、默认音源和免费型号。每次运行按 `CLOSURE_FISH_STREAMING` 选择一种模式，发起一次真实免费合成，使用应用的播放路径，不调用聊天模型，不保存试听录音。两次独立合成可能有自然差异。

先用几条短句检查音色相似、整段声线稳定、语气自然和响应时间。停止朗读会终止播放；普通聊天取消本地网络请求，固定台词可以继续完成首次缓存，详见下文。停止不能撤销服务端已经完成的计费。账号、额度或音源权限错误会显示提示，文字聊天继续可用。

退出预览后，原启动入口使用已安装的日常默认型号。若在终端手动设置过后端，先执行 `unset CLOSURE_VOICE_BACKEND CLOSURE_FISH_MODEL`，清除这次预览的进程选择。

## 日常入口与回退

已有的 `启动可露.command` 可继续使用。旧入口即使指定旧免费型号，更新后的客户端也会发送 `s3-pro-free`。如安装了单独的 `启动可露-Drama3付费.command` 或 `启动可露-本地语音.command`，它们分别保留付费 Drama3 和本地 Qwen/GPT-SoVITS。切换入口前先退出当前桌宠。

切换程序版本后重新启动桌宠，在控制台查看 `CLOSURE_VOICE_CONFIGURED fish model=s3-pro-free`。这条记录只证明本地配置通过检查。

付费型号返回 HTTP 402 时应检查 API 额度。免费型号失败时先确认完整型号、账号权限和使用限制，不自动充值、重试或切换付费服务。

## 配置与验证范围

公开模板是 `config/fish-voice.example.properties`；应用只在显式选择 Fish 时读取 `config/local-fish-voice.properties`。可选环境变量如下：

| 环境变量 | 配置项 | 默认值 |
| --- | --- | --- |
| `CLOSURE_FISH_API_KEY` | `fish.apiKey` | 必填 |
| `CLOSURE_FISH_MODEL` | `fish.model` | `s3-pro-free` |
| `CLOSURE_FISH_REFERENCE_ID` | `fish.referenceId` | 本页的社区音源 ID |
| `CLOSURE_FISH_BASE_URL` | `fish.baseUrl` | `https://api.fish.audio` |
| `CLOSURE_VOICE_AUTO_SPEAK` | `voice.autoSpeak` | `true` |
| `CLOSURE_FISH_CONNECT_TIMEOUT_SECONDS` | `fish.connectTimeoutSeconds` | `10` |
| `CLOSURE_FISH_REQUEST_TIMEOUT_SECONDS` | `fish.requestTimeoutSeconds` | `60` |
| `CLOSURE_FISH_STREAMING` | `fish.streaming` | `true`，仅免费版动态朗读 |

客户端始终明确发送完整的 `model` 值。由于[官方接口](https://docs.fish.audio/api-reference/endpoint/openapi-v1/text-to-speech)可能将拼写错误或省略的型号按付费 `s3-pro` 计费，应用会在本机拒绝未知型号及付费 `s2.1-pro`、`s3-pro`。通用 `fish` 后端默认免费。仅在明确指定 `drama-3` 或旧 `fish-drama3` 后端时使用付费 Drama3。模型环境变量优先于配置文件，配置文件优先于后端默认值。

语音请求保留相同音源和语速，不添加口吻提示。更换模型或再次生成同一段文字时，读法可能有变化。

六条内置触碰台词保留最初的 S2.1 录音和清单。未配置动态语音，或在默认端点使用免费档与默认音源时，直接播放匹配的内置台词。其他固定台词成功生成后缓存在被 Git 忽略的 `.runtime/fish-voice/fixed-lines/`。缓存键包含端点、实际请求型号、音源、请求参数和文本的哈希。旧型号的派生缓存不会冒充新型号的生成结果，普通聊天不写入固定台词缓存。

连续触碰触发相同台词时，共享尚未完成的首次生成。停止播放会取消当前播放等待，已发出的固定台词合成可以继续完成并保存，完成后不会补播已经取消的请求；普通聊天仍按原方式取消网络请求。失败音频不入缓存，不自动重试；损坏缓存仅在下一次主动触发时重新生成。磁盘不可写时，`CLOSURE_FISH_FIXED_CACHE_MEMORY_ONLY` 脱敏标记表示当前进程暂用内存复用，持久保存恢复前不保证重启后复用。

其他声线的派生缓存保留第一次成功生成的读法，听感仍由用户验收。需要重新生成这些缓存时，退出应用后仅删除上述派生缓存目录；下次触碰将重新合成，不要删除私有配置或其他运行目录。默认身份的六条内置录音仍优先播放，删除派生缓存不会使它们重新合成。固定台词验证证据保存在 `.ai-workflow/fish-fixed-local/`。

离线检查用回环服务、合成测试数据和模拟声卡验证请求、PCM、WAV、错误、取消及播放生命周期。账号、音源可用性、真实延迟和听感需要在线确认。

Fish 的[兼容性说明](https://docs.fish.audio/developer-guide/compat/capabilities#audio-formats)列出了常见的 RIFF 和 data 占位长度。附加区块会改变 data 起点。完整接收 HTTP 响应后，客户端按区块长度和偶数字节对齐规则找到 data，校验 PCM 格式与样本完整性。对于 Fish 特有的占位头，仅在 data 长度为 `4294967040` 且 RIFF 长度等于它加上 data 标记偏移时回填实际长度。参见[报错登记 ERR-0001](../../docs/error-log.md)。

控制台的 `CLOSURE_FISH_WAV_PLACEHOLDER_NORMALIZED` 表示占位头已修正，`CLOSURE_FISH_WAV_REJECTED` 表示校验失败。诊断只记录字节数、原始长度字段及 data 标记偏移，尚未解析到的字段显示为 `-1`。

`FishVoiceSmoke.java` 是仅供手动联调的独立诊断：`--check` 只通过应用正常配置读取器检查格式，不联网；`--render output.wav` 使用固定合成测试文字调用一次所选音源，不自动重试；`--fixed-replay output.wav` 仅允许免费 S3 Pro，以一条公开触碰台词取得首份音频（可来自内置资源），再验证删除播放副本后的再次复用及新客户端复用，后两次严格禁止缓存未命中时调用云端；`--playback generated.wav` 只用已保存的合成结果验证本机停止和完整重播，不再次调用云端。真实调用与主观听音状态分别记录，CI 不执行该诊断。控制台的 `CLOSURE_VOICE_CONFIGURED`、`CLOSURE_FISH_SYNTHESIS_REQUEST` 和 `CLOSURE_FISH_FIXED_CACHE_HIT` 只记录状态或计数，不包含密钥或对话内容。

- [Drama3 官方文档](https://docs.fish.audio/features/text-to-speech/drama-3)
- [Text to Speech API](https://docs.fish.audio/api-reference/endpoint/openapi-v1/text-to-speech)
