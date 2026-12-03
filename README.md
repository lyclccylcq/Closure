# Closure · 可露希尔 AI 桌宠与工作台

> 「博士，你的终端好像又冒红光了哦？」

一个基于 **Java 21、JavaFX 和 Swing** 的非官方同人桌面项目，以《明日方舟》的可露希尔为角色原型，结合透明帧动画、AI 对话工作台、语音朗读和日常提醒。

目前重点是让人物动作、聊天与语音配合自然。开发环境感知、构建报错分析和代码修改仍属于后续目标。

## 当前进度

**更新于 2026-12-03。** 目前桌宠与工作台共用本机 AI/TTS 配置：启动只显示可露，从桌面模型右键菜单打开工作台；进入后，同一模型移到工作台右下角，点击即可取得文字与语音查账短报。会话与记忆已支持本机持久化；Tibo 额度重置提醒在后台检查，启动问候先播完，再按规则简短提醒。

| 能力 | 当前已实现 |
| --- | --- |
| 桌面启动 | 首次或文件变化时构建，后续校验缓存后直接启动 JVM；本机配置从指定运行目录读取 |
| 桌面模式 | 透明、无边框、置顶、拖动；右键进入工作台，双击打开独立通讯窗口 |
| 新版人物 | 十二段本地透明动画，待机／思考／说话／情绪与互动；高分屏绘制、分页缓存，旧版另存归档分支 |
| 对话工作台 | 参考 Codex 的会话与项目布局；多会话切换、输入草稿、Git 改动摘要与只读 diff 预览、可收起面板 |
| 模型联动 | 桌面与工作台共享一个播放器；右下角模型有独立保留列，聊天记录与输入框宽度对齐 |
| AI 对话 | 兼容 OpenAI Chat Completions、流式显示、独立角色卡、近期多轮上下文、停止生成与新对话 |
| 本机会话与记忆 | SQLite 会话／草稿恢复、桌面与工作台共享日常通讯、项目隔离、来源摘录、相关历史召回、记忆更正与遗忘、临时聊天 |
| 语音 | Fish 云端语音及 GPT-SoVITS／本地 Qwen 接口；显示正文、朗读口语摘要，动作跟随语音生命周期 |
| 账户短报 | 工作台点击可露，文字与语音汇报消耗／余额；OpenAI 使用组织 Costs 与手动同步后的余额估算 |
| 账户设置 | 左下角小蝙蝠「设置／管理」入口；macOS 钥匙串保存 Admin key，保存状态与输入内容分开显示 |
| 主题与排版 | DSH 可露主题配色、按钮图标、蓝青选中层；简中字体、无用户头像的切角气泡，界面音效已移除 |
| 固定触碰语音 | 六条台词首次成功生成后缓存，重启后复用；日常聊天与查账仍实时合成 |
| 额度重置监测 | 关注 Tibo 的公开公告，上线一次、之后每 12 小时后台检查；问候后播报简短日期，手动可重播最近消息 |
| 天气与提醒 | 按本地时间问候、简报当地天气且不念地名；工作休息提醒、课程／Deadline 导入与当天定时事项 |

项目摘要只读取本机 Git 改动，不会自动作为模型上下文；开发环境感知、工具执行与自动改代码仍未实现；会话与可管理记忆由应用本地保存。

## 快速开始

需要 **JDK 21 与 Python 3**。项目使用 Maven Wrapper，无需另外安装 Maven。运行完整桌宠需要图形桌面环境；AI 与语音需分别配置。

### 运行桌宠

```bash
git clone https://github.com/lyclccylcq/Closure.git
cd Closure
```

首次运行前，按[本机模型导入说明](docs/character/new-model.md)取得固定版本的角色动画，并安装支持 `libvpx-vp9` 的 FFmpeg。随后导入并启动：

```bash
python3 scripts/import_pet_model.py "/本机资源包/assets/video"
./mvnw javafx:run
```

角色动画保存在 `~/.closure/assets/pet/`，不随公开仓库分发；只有导入时需要 FFmpeg，应用运行时无需它。

普通 Maven 启动读取本机的 AI 和语音配置。使用 Fish 朗读请配置 API key 后运行对应脚本。[Fish 配置与启动](#fish-云端语音)

查看项目改动摘要需要本机安装 Git；摘要仅供查看，不提供暂存、丢弃或提交操作，也不会将 diff 自动发送给模型。

macOS 日常使用可以双击 `scripts/launch-desktop.command`。启动时只显示桌宠模型；右键模型，选择「工作台」后才打开工作台。`--pet-only` 保留兼容，启动脚本不提供自动打开工作台的选项。

桌面脚本在首次启动或源码、资源、依赖、JDK 变化时构建；后续校验本地缓存后直接启动 JVM。首次构建需要取得 Maven 与公开依赖；`./mvnw javafx:run` 仍是开发启动方式，不使用这条桌面缓存路径。

已有配置位于其他目录时，指定原运行目录，应用源码仍来自当前工程：

```bash
scripts/launch-desktop.command --runtime-directory "/原运行目录"
```

`--offline --smoke` 可检查实际运行目录、模型与仅桌宠启动；它跳过 AI、TTS、天气和提醒，且要求所需构建依赖已缓存在本机。启动器不会将私有配置复制进源码目录。

### 人物资源

当前工程只包含新版播放器。资源导入、动作与缺少资源时的处理见[新版模型说明](docs/character/new-model.md)。

如果本机有多个 JDK，可在当前终端设置 `JAVA_HOME` 指向 JDK 21 后再运行。macOS 可使用：

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
```

## 人物与桌面交互

- **默认新版**：待机、思考、说话、开心、庆祝、难过和两种点击互动。右键「动作」可手动触发；思考包含进出场，说话随实际 TTS 开始与停止恢复。
- **按住与拖动**：保留抓取位置和方向翻转，提供整幅图像的轻微倾斜与回弹。拖动不会误触固定台词。
- **安静待机**：长时间未交互时暂停闲聊，仍使用待机画面。新版没有行走或睡眠素材，因此不提供行走和自主走动。
- **旧版保存**：旧模型及其播放器已归档到 [codex/legacy-model-archive-20261129](https://github.com/lyclccylcq/Closure/tree/codex/legacy-model-archive-20261129)，当前工程已移除旧模型资源、播放器、依赖和兼容入口。

[新版素材、安装、动作与验证](docs/character/new-model.md) · [旧版骨骼行为](docs/character-behavior.md)

## 工作台

右键桌面可露，选择「工作台」。应用启动时不会创建或自动打开工作台；桌面模式仍可双击模型打开独立通讯窗口。

- **会话与项目**：左侧新建、切换会话，或打开本地项目。标题栏「侧栏」「摘要」分别控制面板显隐；右侧显示当前项目的 Git 改动文件、暂存状态及增删统计，点击文件可查看只读 diff。打开面板或点击「刷新」会更新摘要；未跟踪／二进制文件的未知行数会标明，长差异截取预览。未选择项目、工作区干净、目录未使用 Git 或读取失败时会显示对应状态。关闭重开可保留当前进程中的会话和草稿，正常会话和草稿会在本机保存并跨重启恢复；临时聊天不保存。
- **布局与模型**：进入后隐藏桌面模型，同一播放器的实时画面显示在工作台右下角。模型所在的右侧整列独立留空，聊天记录和输入框共用左侧内容列；关闭、隐藏或最小化工作台会恢复桌面模型。
- **聊天与语音**：新会话居中输入，开始对话后输入框移到下方；Enter 发送，Shift+Enter 换行。使用运行目录中的 AI 配置和共享朗读服务，当前会话完成后朗读 `speechText`；切换会话或隐藏窗口会停止对应语音，后台回复仍保留文字。
- **点击查账**：点击右下角可露，用同一次查询汇报消耗与余额。文字显示在模型上方的临时气泡，配合角色语音，不显示常驻账本。查询保持手形光标，文字提示进度；等待超过 15 秒会结束本次等待并允许重试。
- **设置／管理**：左下角的小蝙蝠按钮提供「API 账户管理」「会话与记忆」和「额度重置提醒」。API 小窗口仍仅提供 Admin key 的「保存／重置」和「同步余额…」。工作台模型没有右键菜单；打开设置或保存密钥不会自动查询、播报。关闭工作台时同时关闭设置并取消未完成查询。

主题参考 DSH 可露皮肤的深靛紫配色、按钮图标与蓝青选中涂层，正文使用随应用分发的 Noto Sans SC 常规／粗体。用户消息没有头像和名称，采用随内容收缩的紫灰切角气泡。界面点击与完成音效及其开关已移除，角色 TTS 保留。[主题素材与本机导入](docs/art/README.md) · [字体来源与许可](src/main/resources/ui/fonts/source-manifest.json)

## API 账户与余额估算

桌面右键提供相互独立的「账户管理…」和「账户查询」；后者包含「今日消耗」「查询余额」「同步余额…」。工作台通过点击可露取得短报；余额同步从左下角「设置／管理」操作。账户数据不会交给聊天模型，管理密钥不会用于对话或 TTS。

### OpenAI 官方连接

普通对话 key 与 **OpenAI Admin API key** 分开配置。Admin key 用于读取组织 Costs，消费按组织汇总，可能包含其他应用的调用；日期以 UTC 划分，官方数据可能延迟。这里只查询费用，不朗读 tokens、请求数或月度统计。

| 操作 | 当前行为 |
| --- | --- |
| 日常查询 | 简报今日消耗，金额保留一位小数；未同步余额时不猜余额 |
| 充值后同步 | 先在官方账单确认当前美元余额，再在「同步余额…」填写；本机记录余额与消费基准 |
| 后续估算 | 用同步余额减去基准之后的新增美元消耗，得到估算余额；内部计算保留精度 |
| 低余额提醒 | 未舍入的估算余额低于 5 美元时追加“采购费不足”等角色台词；耗尽时使用不同提醒 |

**Admin Costs 接口不返回剩余充值余额。** 估算不能代表官方实时余额；充值、退款、赠款或额度过期后应重新同步，费用延迟也会影响准确性。仅在用户主动查询时汇报，不自动充值或后台轮询。

macOS 将 Admin key 保存到**系统钥匙串**，退出后保留，后续查询自动读取；其他系统当前使用会话模式。首次未配置时密码框为空；保存成功后显示固定密码掩码，重新打开或重启后仍按保存状态显示。实际密钥不回填，掩码也不作为输入；只有输入新值才允许保存，空白不会覆盖旧值。「重置」清空输入并删除保存的密钥。保存状态只确认本机凭据存在，不代表网络、密钥有效性或组织权限已经验证；钥匙串访问失败、OpenAI 权限错误和网络失败需要按具体提示区分，不能把查询失败当作零余额或密钥丢失。

读取顺序为当前会话、钥匙串保存值、`CLOSURE_OPENAI_ADMIN_KEY` 启动环境变量。普通退出只清内存，不删除钥匙串条目；「重置」才删除保存值，并停止本次运行回退环境变量。密钥通过私有管道传给系统工具，不写入配置、余额记录、命令参数或日志。

余额同步记录位于 `~/.closure/billing/openai-funds.json`，只含余额、消费基准、时间和不可逆账户指纹，不保存密钥；重启后使用相同管理密钥可继续估算，更换密钥需重新同步。[创建 Admin API key](https://platform.openai.com/settings/organization/admin-keys)需相应组织权限。[官方 Costs 接口](https://developers.openai.com/api/reference/resources/admin/subresources/organization/subresources/usage/methods/costs)

### 其他兼容平台

目前适配 DeepSeek 官方余额接口、SiliconFlow 账户接口及 New API／One API 兼容额度接口。平台识别依据当前 API 地址和同站点接口响应，不能只凭 token 格式识别。令牌额度与账户余额分别标明；没有币种时保留原始单位，令牌未设上限也不表示账户资金无限。接口不支持、权限不足或网络失败会提示，不能当作零余额。

[DeepSeek 余额](https://api-docs.deepseek.com/zh-cn/api/get-user-balance/) · [New API 令牌额度](https://doc.newapi.pro/en/api/token-usage/) · [New API 兼容接口](https://github.com/QuantumNous/new-api/blob/main/controller/billing.go) · [SiliconFlow 账户信息](https://github.com/siliconflow/siliconcloud/blob/main/openapi.yaml)

## Tibo 额度重置提醒

启动时先显示并播完时段天气问候，结束后留 3 秒间隔，再播报符合规则的额度消息。手动与自动额度播报均使用正式朗读通道，Fish 模式也会朗读；其他后台闲聊仍保持原有策略。文字和语音简短汇报重置公告、预告日期、额度补给或检查状态；没有明确日期时如实说明，不从原文猜日期。

手动入口：桌宠右键或工作台左下角「设置／管理 → 额度重置提醒 → 手动检查并播报」。更新后请先从旧可露的菜单下线，再使用原「启动可露.command」重新打开；正在运行的旧进程不会自动加载新版本。

可露运行时会关注 **[@thsottiaux](https://x.com/thsottiaux)** 的 Codex 重置公告，默认每次上线检查一次，之后每 12 小时检查一次。默认开启；桌宠右键或工作台左下角「设置／管理 → 额度重置提醒」可以暂停、手动检查，并查看最近消息和原帖。HTTP 客户端初始化与抓取在独立后台进行，模型显示和启动问候无需等待抓取完成，也不调用 AI 分析推文。失败后仍按 12 小时检查，遇到更长的限流要求则继续延后；退出可露后不继续监控。

新消息通过当前模式的可露文字气泡提醒，桌面和工作台气泡都不显示来源行；来源与原帖入口保留在监测设置中。语音遵循已有朗读设置。自动检查没有新消息时不出气泡、不播报。首次上线可提醒最近 24 小时内的新公告；已有明确重置时间且尚未到期的预告，每次上线允许再提醒一次，运行期间的自动检查不会重复提醒。自动检查不重复提醒已完成、过期或没有明确时间的旧消息；预告时间以消息源的结构化时间窗口为准，不从推文文字猜测。开关、最近记录和事件去重保存在 `~/.closure/reset-watch.properties`，重启后保留。点击「手动检查并播报」会明确通报最近一条消息，即使它已经播报过；没有新消息、使用缓存或检查失败时会说明情况，历史预告不当作仍然有效的新重置。没有历史记录时会如实说明。手动操作仍遵守至少一分钟及限流等待，并且不改变自动检查时间或已暂停的开关。

数据来自免费、无需密钥的独立监测站 **[codex-reset.com](https://codex-reset.com/)** 的[公开接口](https://codex-reset.com/developers)，监测设置中保留可点击来源和 Tibo 原帖。它是公开公告的转述，不直接读取 X 或你的个人 Codex 配额，也不复用 OpenAI Admin key。已公告的重置、明确预告、可储存的重置次数分别处理；不把预告、概率或源站观察的账户当成你已到账。消息源过期、断网或数据不完整时不推断新重置。

## AI 对话与记忆

复制公开配置模板，编辑新文件填写自己的端点、密钥和模型名：

```bash
cp -n config/local-ai.example.properties config/local-ai.properties
```

```properties
CLOSURE_AI_ENDPOINT=https://api.openai.com/v1/chat/completions
CLOSURE_AI_API_KEY=replace-with-your-api-key
CLOSURE_AI_MODEL=your-model-name
```

支持兼容 OpenAI Chat Completions 的服务，具体模型由配置决定。环境变量优先于本地文件；项目不绑定某个 GPT 型号。

角色卡与输出协议独立维护，日常接话按语境组织。模型返回的 `displayText` 用于显示，`speechText` 用于简短口语朗读，`dominantEmotion` 用于情绪与动作反馈。技术长文可以完整显示，同时朗读摘要。

本机会话与上下文：

- 正常启动使用 `~/.closure/conversations/conversations.sqlite`，与工程副本、API key 和语音配置分开。桌面通讯对应工作台中的「日常通讯」；其他会话按 ID 和项目隔离，关闭窗口不销毁共享会话。
- 重启恢复会话列表、最近原文、草稿和所选会话；失败、取消与中断状态可查看，但不会作为成功助手回答进入上下文。恢复历史不会自动朗读。
- 每次请求按预算携带最多最近 12 轮完整问答、较早消息的带来源本地摘录、最多 6 条相关记忆和最多 3 条同范围历史片段。原始历史不随上下文压缩而删除。较早摘要是摘录缓存，不声称理解或完整总结全部历史。
- 预算使用 UTF-8 字节作为保守 token 上界估算，并预留 4096 的回复空间，默认窗口预算 32000，可在设置调整；不是精确 tokenizer，也不自动识别供应商上下文窗口。单条输入过长会明确拒绝，请拆分或按实际模型调预算。
- 「会话与记忆」可搜索历史、查看／编辑／遗忘记忆、单独删除会话或清空记忆；搜索显示有界结果。最近会话视图最多载入 1000 轮，旧记录仍保留并可按原文搜索。遗忘后相关来源与派生回复退出后续模型上下文；可见原文仅在明确删除记录时移除。
- 支持 `记住：名称=内容`、`记住项目：名称=内容`、`更正记忆：名称=新内容`、`忘掉：名称`。应用本地事务成功后才确认；含“今天／今晚”的明确记忆在当地次日零点过期。自动记忆默认关闭，开启后仅识别简短独立陈述中的称呼与回复偏好。
- 临时聊天仅在本次进程中使用，不读取或写入长期记忆。普通「新对话」将原会话归档，随后开始新记录；停止会取消当前及排队回复并停止朗读。

实现结构、来源与删除语义见 [会话与记忆说明](docs/character/memory-design.md)。角色口吻评测仍需实际对话验收；离线夹具不代表模型风格评分。

角色与对话相关资料包括 [角色卡](docs/character/closure-role-card.zh-CN.txt)、[对话验证说明](docs/character/dialogue-local-validation.md)和[评估场景](docs/character/dialogue-evaluation/README.md)。

## 语音朗读

### Fish 云端语音

使用[可露希尔社区音源](https://fish.audio/m/4632f51d7f524e6da1952135e498a6a3)，无需下载模型权重或准备本地参考录音。需要自己的 Fish API key；账号权限、限额和计费以服务商为准，应用不会自动更换型号。

在项目根目录复制配置模板。

```bash
cp -n config/fish-voice.example.properties config/local-fish-voice.properties
chmod 600 config/local-fish-voice.properties
```

只在本机编辑 `config/local-fish-voice.properties`，填写 `fish.apiKey`。默认配置为：

```properties
fish.model=s2.1-pro-free
fish.referenceId=4632f51d7f524e6da1952135e498a6a3
voice.autoSpeak=true
```

`s2.1-pro-free` 是完整型号名。配置完成后退出已有桌宠，再用下方脚本启动。这个入口为当前进程选择 Fish，默认使用 `s2.1-pro-free`，并关闭本地语音服务自动启动。

```bash
bash deploy/tts/start-fish-preview.sh
```

可通过 `CLOSURE_FISH_MODEL=drama-3` 显式选择 Drama3。型号、环境变量、错误处理和本地语音入口见 [Fish 接入说明](deploy/tts/FISH.md)。

Fish 路径会朗读一次时段天气启动问候，替换旧固定开场录音。主动聊天、余额汇报、Tibo 额度消息及未缓存的固定触碰台词使用当前语音服务；Tibo 自动提醒与手动检查都可朗读，后台闲聊和普通日程提醒仍只显示文字。六条固定触碰台词首次成功生成后保存在被 Git 忽略的 `.runtime/fish-voice/fixed-lines/`，之后复用同一份音频。普通聊天、天气问候、余额汇报与额度消息实时合成，不写入固定台词缓存；相同文字重新合成时可能有不同读法。

### GPT-SoVITS 与本地 Qwen

本地语音路径继续保留。公开模板在 [voice.properties.example](src/main/resources/voice.properties.example)，本地服务安装与部署见 [TTS 说明](deploy/tts/README.md)。

```bash
cp -n src/main/resources/voice.properties.example config/local-voice.properties
```

GPT-SoVITS 需要配置服务地址、权重路径和参考音频／文本；服务自动启动可通过 `gptSovits.server.*` 配置。切换本地模型需使用对应配置与服务，不能只修改 Fish 的型号字符串。

## 天气与日常提醒

- **天气**：macOS 默认通过系统定位获取当前位置，再向 Open-Meteo 查询当天预报；只在启动时查询，不持续跟踪或保存定位历史。启动时按系统本地时间问候，简报天气和当天温度范围，接一句关心，不念地名。定位不可用时明确说明天气未取得，不继续播报旧城市天气。静音时不朗读；天气回来前若已发起其他语音，启动问候不再打断它。
- **工作休息**：右键 `定时提醒...` 可开启、暂停、重置及调整工作提醒间隔，也可添加当天定时事项。
- **课程与 Deadline**：右键 `课程表提醒...` 导入 `.csv`、`.txt`、`.tsv`、`.ics`、`.ical` 或 `.xlsx`。默认上课前 15 分钟、Deadline 前 24 小时提醒，课程保存在 `~/.closure/course-schedule.csv`。

macOS 定位组件需先安装一次（需要 Xcode Command Line Tools 的 Swift 编译器）：

```bash
bash deploy/location/install-macos-location.sh
```

如需固定地点，在 `config/local-weather.properties` 中设置 `weather.locationMode=fixed`、地点名及经纬度；`auto` 恢复系统定位。其他平台可使用 `fixed`。配置模板见 [天气示例](config/local-weather.example.properties)。

课程表先由本地解析器处理；AI 辅助只在实际导入需要兜底时异步初始化，不在桌宠启动时提前读取其 AI 配置或建立客户端。格式无法识别且 AI 配置可用时，文件内容会发送给所选 AI 服务转换，再校验保存。课表 AI 辅助不可用不影响普通课表解析，也不能仅凭该提示判断聊天 API 的认证状态。聊天会发送输入与选中的近期上下文；Fish 合成会发送需要朗读的文本。真实密钥、本地路径、对话、日程与运行缓存均不应提交到仓库。

## 开发与验证

开发、CI 和合并交付只验证与改动有关的范围，不默认跑全量 Maven、全目录 Python 测试或无关窗口。先在功能分支上确定实际基线与当前提交，再查看选择理由；基线应按本次任务调整。

```bash
export CLOSURE_TEST_BASE="$(git rev-parse origin/main)"
export CLOSURE_TEST_HEAD="$(git rev-parse HEAD)"
python3 scripts/check_affected.py plan
python3 scripts/check_affected.py contract
python3 scripts/check_affected.py unit
python3 scripts/check_affected.py runtime
```

选择器将提交解析为精确 SHA，按路径运行相关契约、单元测试、构建与运行项；文档改动不会触发 Java 或原生窗口回归。未知运行路径必须补映射，不能静默少测或回退全量。合并树与受审树一致时沿用单测和 CI 证据，交付阶段只执行相关构建／运行项。[测试范围规则](docs/ai/test-scope.md)

实际窗口检查需要图形环境。离线启动检查会跳过 AI、TTS、天气和提醒等服务；CI 使用离线测试与模拟服务，不消费真实模型额度，也不能代替真实服务连通性、回复效果和听感验收。

```text
src/main/java/app/ai          模型客户端、请求与配置
src/main/java/app/character   人物状态、动作调度与新版透明动画
src/main/java/app/service     对话、上下文、朗读与服务编排
src/main/java/app/ui          桌宠、工作台、聊天、账户与提醒窗口
src/main/java/app/voice       本地与云端语音适配
src/main/java/app/reminder    课程、Deadline 和定时提醒
src/main/java/app/weather     定位天气与启动问候
src/main/resources           界面样式、字体、公开配置与提示词
docs                         配置、设计、评估与开发记录
```

开发约定见 [CLAUDE.md](CLAUDE.md) 和 [自动化指南](docs/ai/automation.md)。当前由 Codex 直接实现与复核；具体任务通过版本化 Spec、检查与 PR 记录进度。

## 后续方向

- 持续评估文本角色感、技术回答质量、语音一致性和响应时间。
- 连续使用评估本地记忆与召回效果，按证据完善中文语义检索。
- 增加独立创作的动作、情绪反馈及更细的口型同步。
- 完善课程表编辑、删除、重复规则与自然语言提醒。
- 接入开发环境上下文、Maven／Gradle／JUnit 失败分析及代码定位；代码修改需用户授权。
- 打包为可安装应用，减少首次配置步骤。

## 资源与声明

本项目为非官方、非商业的同人学习与技术研究项目，与《明日方舟》官方及鹰角网络无关联。角色形象、美术与语音相关权利归各自权利方，使用社区音源不等于取得其商业授权。

旧模型的来源声明、许可和历史实现一并保存在[归档分支](https://github.com/lyclccylcq/Closure/tree/codex/legacy-model-archive-20261129)。
