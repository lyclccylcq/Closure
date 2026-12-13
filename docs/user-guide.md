# Closure 使用指南

[返回项目首页](../README.md) · [人物与交互](#人物与桌面交互) · [工作台](#工作台) · [账户查询](#api-账户与余额估算) · [额度提醒](#tibo-额度重置提醒) · [会话与记忆](#ai-对话与记忆) · [语音](#语音朗读) · [天气与日程](#天气与日常提醒)

本指南介绍当前版本的操作与配置。首次启动步骤见[项目首页](../README.md#快速开始)；以下命令均从项目根目录执行。

## 启动选项与运行目录

macOS 可双击 `scripts/launch-desktop.command`，macOS／Linux 也可运行 `python3 scripts/launch_desktop.py`。首次或源码、资源、依赖、JDK 变化时构建；后续校验缓存后直接启动 JVM。`./mvnw javafx:run` 是开发入口，不使用这条桌面缓存路径。

默认只显示桌宠，从模型右键菜单进入工作台。`--pet-only` 保留兼容；启动器不提供自动打开工作台的选项。已有配置位于其他目录时，指定原运行目录，源码仍来自当前工程：

```bash
python3 scripts/launch_desktop.py --runtime-directory "/原运行目录"
```

配置文件从运行目录的 `config/` 读取；启动器不会把私有配置复制进源码目录。Fish 动态语音需要显式设置 `CLOSURE_VOICE_BACKEND=fish`，可与上述参数同时使用。

```bash
CLOSURE_VOICE_BACKEND=fish python3 scripts/launch_desktop.py --runtime-directory "/原运行目录"
```

所需 Maven 与依赖已缓存在本机后，可用 `--offline --smoke` 检查实际运行目录、模型及仅桌宠启动；该模式会自动退出，跳过 AI、TTS、天气和提醒，不用于检验 API 认证或语音听感。

模型、美术、字体和六条默认固定语音已随项目提供。角色首次在后台准备版本化资源缓存，不需要 FFmpeg 或手动导入；自定义资源覆盖见[新版模型说明](character/new-model.md)。

### 本机安装与回退

在干净的 Git 副本中运行以下命令。安装过程用 JDK 21 和 Maven 准备当前平台的依赖，校验内置美术和固定语音，在临时目录中试开一次真实桌宠窗口并自动退出。窗口验证通过后才切换版本。已缓存全部依赖时可加 `--offline`。

```bash
python3 scripts/install_desktop.py --runtime-directory "/已有运行目录"
```

首次安装时省略运行目录会使用 `~/.closure/runtime`。已有配置的用户请指向原来含 `config/` 的目录。升级会记住上次选择，命令行 `--runtime-directory` 优先于环境变量 `CLOSURE_RUNTIME_DIRECTORY`，再使用安装记录。安装器不会复制密钥、移动日程或删除原工程。

在 macOS 上用下列命令启动。Linux 的同名脚本位于 `~/.local/share/closure/desktop/`。自定义安装位置可用 `--install-root`。日常启动只需要 Python 3、安装时的 JDK 21、已安装的模块和运行目录。

```bash
python3 -I "$HOME/Library/Application Support/Closure/Desktop/launch_installed.py"
```

- **启动耗时**　`CLOSURE_DESKTOP_READY` 记录启动器准备时间。`CLOSURE_MODEL_PREPARED` 和 `CLOSURE_FIRST_PAINT` 分别从 Java 主函数开始计时。首帧之后才启动可选服务。若需离线自检，在启动命令末尾加 `--smoke`。
- **程序与数据**　安装目录下的 `current.json` 记录当前版本、上一版本和默认运行目录，`releases/` 存放程序。运行目录的 `config/` 和 `.runtime/` 分别保存配置及服务缓存。会话与日程仍使用 `~/.closure/`，内置美术缓存位于 `~/.closure/assets/bundled/`。旧版散装美术可能仍被自定义路径引用。
- **故障恢复**　模块丢失或损坏时，重新运行安装命令。如果安装记录损坏，请显式指定原运行目录。已有上个完整版本时也可在源码目录执行 `python3 scripts/install_desktop.py --rollback`，自定义位置需传同一安装路径。回退也会先验证窗口。旧版本保留在本机，请勿清理当前、上一版本或仍被引用的私有运行目录。

## 人物与桌面交互

- **默认新版**：待机、思考、说话、开心、庆祝、难过和两种点击互动。右键「动作」可手动触发；思考包含进出场，说话随实际 TTS 开始与停止恢复。
- **按住与拖动**：保留抓取位置和方向翻转，提供整幅图像的轻微倾斜与回弹。拖动不会误触固定台词。
- **安静待机**：长时间未交互时暂停闲聊，仍使用待机画面。新版没有行走或睡眠素材，因此不提供行走和自主走动。
- **旧版保存**：旧模型及其播放器已归档到 [codex/legacy-model-archive-20261129](https://github.com/lyclccylcq/Closure/tree/codex/legacy-model-archive-20261129)，当前工程已移除旧模型资源、播放器、依赖和兼容入口。

[随附素材、动作与验证](character/new-model.md) · [旧版骨骼行为](character-behavior.md)

## 工作台

右键桌面可露，选择「工作台」。应用启动时不会创建或自动打开工作台；桌面模式仍可双击模型打开独立通讯窗口。

- **会话与项目**：左侧新建、切换会话，或打开本地项目。点标题栏左侧的分栏图标收起侧栏，再点标题旁的「＋」也能新建会话。右上角「摘要」控制项目面板显隐。右侧显示当前项目的 Git 改动文件、暂存状态及增删统计，点击文件可查看只读 diff。打开面板或点击「刷新」会更新摘要；未跟踪／二进制文件的未知行数会标明，长差异截取预览。未选择项目、工作区干净、目录未使用 Git 或读取失败时会显示对应状态。关闭重开可保留当前进程中的会话和草稿，正常会话和草稿会在本机保存并跨重启恢复；临时聊天不保存。
- **布局与模型**：进入后隐藏桌面模型，同一播放器的实时画面显示在工作台右下角。模型所在的右侧整列独立留空，聊天记录和输入框共用左侧内容列；关闭、隐藏或最小化工作台会恢复桌面模型。
- **聊天与语音**：新会话居中输入，开始对话后输入框移到下方；Enter 发送，Shift+Enter 换行。使用运行目录中的 AI 配置和共享朗读服务，当前会话完成后朗读 `speechText`；切换会话或隐藏窗口会停止对应语音，后台回复仍保留文字。
- **点击查账**：点击右下角可露，用同一次查询汇报消耗与余额。文字显示在模型上方的临时气泡，配合角色语音，不显示常驻账本。查询保持手形光标，文字提示进度；等待超过 15 秒会结束本次等待并允许重试。
- **设置与快捷入口**　左侧「新会话」下方可以直接打开「会话与记忆」和「额度重置提醒」。左下角的小蝙蝠按钮「设置／管理」也有这两个入口，另有「API 账户管理」。API 小窗口提供 Admin key 的「保存／重置」和「同步余额…」。工作台模型没有右键菜单；打开设置或保存密钥不会自动查询、播报。关闭工作台时同时关闭设置并取消未完成查询。

主题参考 DSH 可露皮肤的深靛紫配色、按钮图标与蓝青选中涂层，正文使用随应用分发的 Noto Sans SC 常规／粗体。用户消息没有头像和名称，采用随内容收缩的紫灰切角气泡。界面点击与完成音效及其开关已移除，角色 TTS 保留。[随附主题与自定义覆盖](art/README.md) · [字体来源与许可](../src/main/resources/ui/fonts/source-manifest.json)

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

右键桌宠或在工作台左侧打开「额度重置提醒」，点「手动检查并播报」。升级或更换配置后，请先从模型菜单退出旧进程，再使用当前工程的启动入口重新打开。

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

实现结构、来源与删除语义见 [会话与记忆说明](character/memory-design.md)。角色口吻评测仍需实际对话验收；离线夹具不代表模型风格评分。

角色与对话相关资料包括 [角色卡](character/closure-role-card.zh-CN.txt)、[对话验证说明](character/dialogue-local-validation.md)和[评估场景](character/dialogue-evaluation/README.md)。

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

可通过 `CLOSURE_FISH_MODEL=drama-3` 显式选择 Drama3。型号、环境变量、错误处理和本地语音入口见 [Fish 接入说明](../deploy/tts/FISH.md)。

Fish 路径会朗读一次时段天气启动问候，替换旧固定开场录音。主动聊天、余额汇报、Tibo 额度消息及未缓存的固定触碰台词使用当前语音服务；Tibo 自动提醒与手动检查都可朗读，后台闲聊和普通日程提醒仍只显示文字。项目已附带六条默认声线的固定触碰音频，精确匹配相同公共请求身份时直接播放，不请求云端。其他声线的固定台词首次成功生成后仍保存在被 Git 忽略的 `.runtime/fish-voice/fixed-lines/`，之后复用同一份音频。普通聊天、天气问候、余额汇报与额度消息实时合成，不写入固定台词缓存；相同文字重新合成时可能有不同读法。

### GPT-SoVITS 与本地 Qwen

本地语音路径继续保留。公开模板在 [voice.properties.example](../src/main/resources/voice.properties.example)，本地服务安装与部署见 [TTS 说明](../deploy/tts/README.md)。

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

如需固定地点，在 `config/local-weather.properties` 中设置 `weather.locationMode=fixed`、地点名及经纬度；`auto` 恢复系统定位。其他平台可使用 `fixed`。配置模板见 [天气示例](../config/local-weather.example.properties)。

课程表先由本地解析器处理；AI 辅助只在实际导入需要兜底时异步初始化，不在桌宠启动时提前读取其 AI 配置或建立客户端。格式无法识别且 AI 配置可用时，文件内容会发送给所选 AI 服务转换，再校验保存。课表 AI 辅助不可用不影响普通课表解析，也不能仅凭该提示判断聊天 API 的认证状态。聊天会发送输入与选中的近期上下文；Fish 合成会发送需要朗读的文本。真实密钥、本地路径、对话、日程与运行缓存均不应提交到仓库。

## 常见问题

### 提示需要 Java 21

确认 `JAVA_HOME` 或 `PATH` 选中了 JDK 21。macOS 可在当前终端执行后重新启动：

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
```

### 聊天可用，但账户查询要求 Admin key

普通对话 key 与 OpenAI Admin key 用途不同。工作台「API 账户管理」只管理账户查询凭据，不修改聊天端点或对话 key。请按「API 账户与余额估算」说明配置，并确保具备对应组织权限。

### 没有动态语音

确认已配置所选语音服务并显式选择对应后端，且没有关闭朗读。Fish 配置文件存在本身不会改变默认后端；可按首页示例使用 `CLOSURE_VOICE_BACKEND=fish` 启动。未配置动态服务时只提供默认的六条固定触碰录音，不会把任意聊天、天气或查账文本当作离线音频播放。

### 查询余额与官方账单不同

OpenAI 的剩余余额是手动同步后按新增消费估算；Costs 按组织与 UTC 日期汇总，数据可能延迟。充值、退款或额度变化后应重新同步，不应将本机估算视为官方实时余额。

### 打开项目后，可露没有自动阅读文件

项目摘要只读 Git 状态与 diff，供你在界面查看。它不自动加入模型上下文；当前版本也不执行开发命令或自动改代码。会话与记忆按本机保存的范围管理，详见[会话与记忆说明](character/memory-design.md)。
