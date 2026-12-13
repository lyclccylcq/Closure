<div align="center">

# Closure

**可露希尔 AI 桌宠与对话工作台**

桌面陪伴 · 流式对话 · 角色语音 · 本地记忆

[![Closure checks](https://github.com/lyclccylcq/Closure/actions/workflows/ai-workflow.yml/badge.svg?branch=main)](https://github.com/lyclccylcq/Closure/actions/workflows/ai-workflow.yml)

[快速开始](#快速开始) · [界面预览](#界面预览) · [使用指南](docs/user-guide.md) · [问题反馈](https://github.com/lyclccylcq/Closure/issues)

</div>

Closure 是一个以《明日方舟》可露希尔为角色原型的非官方桌面项目。她可以在桌面陪伴、用语音回应，也可以进入独立工作台，与你持续对话、恢复会话、管理记忆和查看项目改动。

项目使用 **Java 21、JavaFX、Swing 与 SQLite**。当前以源码运行方式提供，角色动画、工作台美术、字体和六条固定触碰语音已随仓库分发；动态对话与朗读连接用户自行配置的 AI／TTS 服务。

## 界面预览

![Closure 工作台首页：会话侧栏、输入区、可露希尔形象与设置入口](docs/images/workbench.png)

*当前工作台的真实演示环境截图。工作台从桌宠右键菜单打开，启动时只显示桌宠。*

<details>
<summary>查看工作台中的角色提醒</summary>

![工作台右下角的可露希尔通过简短气泡提示额度重置消息](docs/images/reset-notice.png)

*演示消息仅展示提醒样式，日期不代表最新公告。截图来源与资源说明见[图片说明](docs/images/README.md)。*

</details>

## 核心功能

| 能力 | 使用体验 |
| --- | --- |
| 桌面陪伴 | 透明置顶桌宠、拖动与点击互动；十二段动画呈现待机、思考、说话和情绪反馈。 |
| 对话工作台 | 参考 Codex 的会话与项目布局，支持流式回复、多会话、草稿和只读 Git 改动预览。 |
| 本地记忆 | 自动恢复会话与草稿；管理用户／项目记忆，支持更正、遗忘、历史搜索和临时聊天。 |
| 角色语音 | 支持 Fish、GPT-SoVITS 与本地 Qwen 接口；长回复可显示全文、朗读摘要，动作跟随播放状态。 |
| 账户短报 | 点击工作台右下角的可露，用文字和语音汇报 API 消耗与余额状态；低余额时追加角色提醒。 |
| 日常提醒 | 启动天气问候、工作休息、课程／Deadline 提醒，以及 Tibo 的 Codex 额度重置公告监测。 |

工作台的项目摘要读取本机 Git 改动，**不会自动将代码或 diff 发给模型**。当前版本提供对话与只读预览，尚不执行开发工具或自动修改代码。

## 快速开始

### 1. 准备环境

- **JDK 21**：通过 `JAVA_HOME` 或 `PATH` 选择；macOS 启动器也会查找已安装的 Java 21。
- **Python 3** 和图形桌面环境。
- 首次构建需要网络，以下载 Maven Wrapper 对应的 Maven 与公开依赖；无需单独安装 Maven。

| 平台 | 当前支持情况 |
| --- | --- |
| macOS | 主要开发与桌面验证环境；支持系统钥匙串保存 Admin key，可选安装系统定位组件。 |
| Linux | CI 覆盖构建、相关单测与离线桌面启动；日常使用需要图形桌面，天气可配置固定地点。 |
| Windows | 尚未完成平台验证；当前缓存启动器面向 macOS／Linux，不承诺 Windows 桌面兼容性。 |

安装本机版本和查看项目改动摘要需要 Git。以下步骤从源码启动。

### 2. 启动桌宠

```bash
git clone https://github.com/lyclccylcq/Closure.git
cd Closure
python3 scripts/launch_desktop.py
```

macOS 也可以双击 `scripts/launch-desktop.command`。首次启动自动校验并准备内置资源，之后复用资源与构建缓存；**无需另找素材、安装 FFmpeg 或运行导入脚本**。

如果源码放在同步目录里，建议按[本机安装说明](docs/user-guide.md#本机安装与回退)把程序安装到同步目录外。安装版从已校验的本机 JAR 直接启动，日常打开无需扫描源码或运行 Maven。

启动后只显示可露：右键选择「工作台」，或双击打开独立通讯窗口。暂不配置在线服务，也可查看模型并播放默认的六条固定触碰语音；自由对话和动态朗读需完成下一节配置。

### 3. 配置 AI 对话

在项目根目录复制公开模板，再在本机编辑生成的文件：

```bash
cp -n config/local-ai.example.properties config/local-ai.properties
chmod 600 config/local-ai.properties
```

```properties
CLOSURE_AI_ENDPOINT=https://api.openai.com/v1/chat/completions
CLOSURE_AI_API_KEY=replace-with-your-api-key
CLOSURE_AI_MODEL=your-model-name
```

支持 OpenAI Chat Completions 兼容接口；填写完整聊天端点和服务商提供的模型名。环境变量优先于文件。配置文件从运行目录读取，更换配置后重启应用。

### 4. 启用动态语音（可选）

以 Fish 为例，复制模板并在本机填写 `fish.apiKey`：

```bash
cp -n config/fish-voice.example.properties config/local-fish-voice.properties
chmod 600 config/local-fish-voice.properties
CLOSURE_VOICE_BACKEND=fish python3 scripts/launch_desktop.py
```

默认型号为 `s2.1-pro-free`，使用模板中的社区音源；实际可用性与费用以服务商为准。六条默认固定语音可直接离线复用，聊天、天气和查账等动态内容由所选语音服务合成。更多参数、本地语音和联调入口见 [Fish 配置](deploy/tts/FISH.md)与 [TTS 部署说明](deploy/tts/README.md)。

## 常用操作

| 想做什么 | 从哪里进入 |
| --- | --- |
| 打开工作台 | 桌面可露右键 → 工作台 |
| 查看项目改动 | 工作台 → 打开项目 → 摘要；点击文件查看只读 diff |
| 查询消耗与余额 | 点击工作台右下角的可露；桌面模式也有独立账户查询菜单 |
| 配置 Admin key、同步余额 | 工作台左下角小蝙蝠 → 设置／管理 → API 账户管理 |
| 管理会话与记忆 | 设置／管理 → 会话与记忆 |
| 手动检查额度重置公告 | 设置／管理 → 额度重置提醒 → 手动检查并播报 |

**OpenAI 的 Admin Costs 接口不提供剩余充值余额。** 应用查询组织消耗，并根据手动同步的余额估算后续剩余金额；充值后需重新同步。Admin key 与对话 key 分开，工作台账户设置不会替代对话配置。详见[账户查询与余额说明](docs/user-guide.md#api-账户与余额估算)。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [使用指南](docs/user-guide.md) | 启动选项、桌面／工作台交互、账户、记忆、公告监测、天气与日程 |
| [角色模型](docs/character/new-model.md) | 随附动画、交互、缓存与自定义模型覆盖 |
| [会话与记忆](docs/character/memory-design.md) | 持久化、上下文预算、召回与删除语义 |
| [语音配置](deploy/tts/FISH.md) | Fish 连接、固定台词、静音与播放行为 |
| [随附资源](docs/art/bundled-resources.md) | 模型与美术清单、来源、授权记录 |
| [测试范围](docs/ai/test-scope.md) | 如何按精确提交选择相关检查 |
| [开发约定](CLAUDE.md) · [工程流程](docs/ai/automation.md) | 项目边界、任务契约、复核、CI 与交付 |

## 数据与隐私

会话、草稿与记忆保存在本机 `~/.closure/conversations/conversations.sqlite`。临时聊天不持久保存，也不读取长期记忆。macOS 的 Admin key 由系统钥匙串保存，其他平台当前使用会话模式；余额基准单独保存在本机。

在线对话会向所选 AI 服务发送输入及选中的上下文，动态语音会发送朗读文本；AI 辅助课表导入只在需要兜底解析时发送文件内容。公告监测读取公开消息源，不读取你的个人 Codex 配额。项目 Git 摘要只供本地查看。

不要将真实密钥、私人聊天、日程、模型权重或运行缓存提交到仓库。详细存储位置、删除语义和服务边界见[使用指南](docs/user-guide.md)。

## 开发与贡献

开发启动使用 `./mvnw javafx:run`。项目主体位于 `src/main/java/app`，按 AI、人物、界面、会话、语音、账户、天气与提醒划分模块。

提交修改前先确定本次改动的精确基线和提交，再生成相关检查计划：

```bash
export CLOSURE_TEST_BASE="$(git rev-parse origin/main)"
export CLOSURE_TEST_HEAD="$(git rev-parse HEAD)"
python3 scripts/check_affected.py plan
```

仅执行计划中的相关检查；文档修改不触发应用构建或窗口回归，CI 不调用真实 AI／TTS。具体执行阶段见[测试范围规则](docs/ai/test-scope.md)。

欢迎通过 [Issues](https://github.com/lyclccylcq/Closure/issues) 反馈问题或提出建议。请提供系统与 Java 版本、启动方式、复现步骤和脱敏日志；不要附带密钥。提交 PR 时说明改动目的、影响范围和验证结果，新增资源须注明来源与授权范围。

## 后续方向

- 持续改善角色口吻、语音一致性、动作表现和交互延迟。
- 根据长期使用完善记忆召回与日程管理。
- 提供可安装应用，简化首次配置。
- 探索经过授权的开发环境上下文与工具能力。

以上为规划方向；当前功能以[核心功能](#核心功能)和使用指南为准。

## 致谢与资源声明

角色形象来自《明日方舟》。新版动画与工作台主题参考 [dsh-closure-pet](https://github.com/fengshiyangrouguan/dsh-closure-pet) 和 [dsh-closure-skin](https://github.com/fengshiyangrouguan/dsh-closure-skin)，本项目使用其资源，不依赖运行 DSH 插件。感谢原作者及社区贡献者。

维护者已确认当前随附美术与固定语音的公开再分发授权。原始声明、来源和字体许可均予以保留；不同资源遵循各自权利范围，不应将美术或语音视作统一 MIT 授权。详见[美术资源记录](docs/art/bundled-resources.md)、[固定语音说明](src/main/resources/bundled/voice/NOTICE.md)及[字体来源与许可](src/main/resources/ui/fonts/source-manifest.json)。旧模型保存在[独立归档分支](https://github.com/lyclccylcq/Closure/tree/codex/legacy-model-archive-20261129)。

Closure 为非官方、非商业的同人学习与技术研究项目，与《明日方舟》官方、鹰角网络或 OpenAI 无隶属关系。角色、美术与语音相关权利归各自权利人；社区音源及资源再分发授权不等于通用商业授权。
