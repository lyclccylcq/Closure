![Closure · 可露希尔 AI 桌宠与 Lambda](docs/images/closure.png)

<p align="center">
  <a href="#快速开始"><strong>快速开始</strong></a> ·
  <a href="#lambda">Lambda</a> ·
  <a href="docs/user-guide.md">使用指南</a> ·
  <a href="docs/error-log.md">报错登记</a> ·
  <a href="https://github.com/lyclccylcq/Closure/issues">问题反馈</a>
</p>

# 欢迎来到罗德岛工程部

> 「博士，有事就说，维修费可以之后再算。」

**工程部夜班记录**　<sub>罗德岛本舰　03:17</sub>

随博士的个人终端一同送来的，还有一张凯尔希亲笔填写的检修单。故障栏里只有四个字。

**「无法休眠。」**

可露希尔翻完了过去七天的运行日志。每天凌晨两点，终端准时进入休眠，随后被手动唤醒。七天里，屏幕暗得最久的那一次，也只有十一秒。

「……凯尔希，你可真会给我找活儿。」

笔尖在「退回」一栏停了片刻。可露希尔把笔往下挪了半寸，在「检修人」后面签下了自己的名字。

第二天，博士取回终端。屏幕亮起，桌面一角多了个拎着工具箱的可露希尔。

「博士，下次睡不着，双击叫我一声就好。这个点，工程部的灯也还亮着呢。」

检修单背面，另有一行手写的小字。

「工时费折合早餐一份。明早七点，食堂。须由博士本人到场结算。」

毕竟是可露，账还是要算的。

## Lambda

双击桌面上的可露，或者右键选 **Lambda**。她会从屏幕角落搬到窗口右下角。关掉窗口或把它最小化，她就回到原来的位置。

[![Lambda 中的示例对话，可露给自己写更新日志，右侧展开了 CHANGELOG.md 的 Git 差异](docs/images/workbench.png)](docs/images/workbench.png)

<sub>桌面上的可露小了一圈，更新日志也交给她写了。图为默认主题下的<a href="docs/images/README.md">示例对话</a>。</sub>

**聊到一半就关了窗口？** 下次打开 Lambda，还是刚才那段对话，连打了一半的草稿也在。以前跟可露聊过的内容，去左侧的「日常通讯」里找，或者点「会话与记忆」直接搜。

**昨天做到哪了？** 聊到「Lambda 的风格定下来了，启动速度还得再优化一下」，下次打开同一个项目的会话，点顶部的[继续上次工作](docs/user-guide.md#继续上次工作)，就能核对约定、待办和原话。点「回到原会话」可以接着写草稿。临时聊天不读写长期记忆。

**文字出来了，声音还没跟上？** 从「设置／管理 → 版本与语音诊断」[核对运行版本](docs/user-guide.md#核对当前版本)，按需开启[逐轮计时](docs/user-guide.md#在-lambda-里排查)，查看从首字到起播，哪一段等得最久。

**边写代码边聊。** 左侧打开本地项目，右侧「摘要」会列出 Git 改动。点文件名就能看具体改了哪几行。差异只在本机预览，想和可露讨论哪一段，贴到对话里就行。

**切换工具。** 在左侧[组件](docs/user-guide.md#组件)里打开 Logos 或 Evolve 管理。点「返回会话」继续写草稿，点「组件」收起入口，给会话列表腾出空间。

**更新简历。** 在带有[简历助手](docs/user-guide.md#简历助手)的 macOS 版中，直接右键桌宠 →「简历助手…」，就能选择 PDF 和招聘平台。

## 在桌面上

| 操作 | 可露会做什么 |
| --- | --- |
| 点一下 | 平时从六句自带语音里挑一句回你。春节、中秋、平安夜等 [16 个节日](docs/user-guide.md#人物与桌面交互)有特别问候，等气泡出现后再点一次就会换一句。 |
| 双击 | 打开 Lambda，接着上次的会话聊。接好语音后，长回复可以看全文，听她讲重点。 |
| 右键 → 课程表提醒 | 导入课表，默认上课前 15 分钟、Deadline 前 24 小时提醒。 |
| 右键 → 定时提醒 | 设个休息间隔，或者记一件今天要办的事。 |
| 右键 → [力扣陪练](docs/user-guide.md#力扣陪练) | 开启本题后，单击可露即可求助。纯读题 2 分钟、光标进入编辑器 1 分钟还没动笔或停笔约 20 秒时，她也会主动问一句。卡片会说明是否发送代码，点一次确认才交给模型。 |

启动时她会按时段打招呼，顺带报一下天气。可露在后台准备一个 GitHub 热门项目的简短介绍，也会留意 Tibo 的 Codex 额度重置消息。准备好后，她会分别弹一个无声小气泡。想听哪条就点哪条的「现在播报」，忽略就会自动收起。右键桌宠或在 Lambda 左侧打开「GitHub 与重置」，可以查看原文、手动播报或分别关闭提醒。

[人物与动作](docs/character/new-model.md) · [天气与课表](docs/user-guide.md#天气与日常提醒) · [GitHub 与重置](docs/user-guide.md#github-与重置)

## 快速开始

在 macOS 或有图形桌面的 Linux 上准备好 **JDK 21、Python 3 和 Git**。第一次启动时，Maven Wrapper 会联网下载构建依赖。

```bash
git clone https://github.com/lyclccylcq/Closure.git
cd Closure
python3 scripts/launch_desktop.py
```

macOS 也可以双击 `scripts/launch-desktop.command`。看到可露之后先点她一下试试，12 段动画和 6 句触碰语音都在仓库里，离线就能用。

### 和可露聊天

在项目根目录复制一份配置模板。

```bash
cp -n config/local-ai.example.properties config/local-ai.properties
chmod 600 config/local-ai.properties
```

打开 `config/local-ai.properties`，填入你的服务商提供的完整 Chat Completions 地址、API Key 和模型名，保存后退出并重启可露。

```properties
CLOSURE_AI_ENDPOINT=https://api.openai.com/v1/chat/completions
CLOSURE_AI_API_KEY=replace-with-your-api-key
CLOSURE_AI_MODEL=your-model-name
```

<details>
<summary><strong>让她把回复念出来</strong></summary>

以 Fish 为例，先复制语音配置。

```bash
cp -n config/fish-voice.example.properties config/local-fish-voice.properties
chmod 600 config/local-fish-voice.properties
```

在 `config/local-fish-voice.properties` 里填好 `fish.apiKey`，退出可露，用下面的命令启动。

```bash
CLOSURE_VOICE_BACKEND=fish python3 scripts/launch_desktop.py
```

[Fish 配置](deploy/tts/FISH.md) · [本地 GPT-SoVITS 和 Qwen](deploy/tts/README.md)

</details>

<details>
<summary><strong>装到本机，日常启动更快</strong></summary>

如果项目放在 iCloud 等同步目录里，我建议装一份到本机。之后启动直接加载安装好的程序，省去检查源码和构建环境的时间。

在干净的 Git 副本里执行下面的命令，沿用项目根目录里的配置。

```bash
python3 scripts/install_desktop.py --runtime-directory "$PWD"
```

macOS 启动安装版用这条命令。

```bash
python3 -I "$HOME/Library/Application Support/Closure/Desktop/launch_installed.py"
```

Linux 入口在 `~/.local/share/closure/desktop/launch_installed.py`。已有其他运行目录、需要升级或回退时，见[本机安装与回退](docs/user-guide.md#本机安装与回退)。

</details>

<details>
<summary><strong>让可露帮忙查账</strong></summary>

点 Lambda 左下角的小蝙蝠，打开「设置／管理 → API 账户管理」。配好账户之后，点右下角的可露听她报账。

OpenAI 账户用单独的 Admin key 查询组织消耗。手动同步一次余额后，可露会根据后续消耗估算剩余金额，充值后再同步一次。其他平台的查询方式见[账户与余额](docs/user-guide.md#api-账户与余额估算)。

</details>

<details>
<summary><strong>对话、记忆和数据存在哪里</strong></summary>

普通会话、草稿和记忆保存在本机 `~/.closure/conversations/conversations.sqlite`。在线对话会把输入和选中的上下文发给你配置的模型，动态语音服务会收到朗读文本。导入课表时会先在本机解析，需要 AI 辅助时才会发送文件内容。

[会话与记忆](docs/character/memory-design.md) · [配置与常见问题](docs/user-guide.md#常见问题)

</details>

## 一起开发

Closure 使用 Java 21、Swing、JavaFX 和 SQLite。开发时运行 `./mvnw javafx:run`。遇到问题，欢迎带上系统版本、启动方式和复现步骤来 [Issues](https://github.com/lyclccylcq/Closure/issues) 找我。

[产品与开发计划](docs/roadmap.md) · [重构计划](docs/refactoring-plan.md) · [开发约定](CLAUDE.md) · [测试范围](docs/ai/test-scope.md) · [工程流程](docs/ai/automation.md) · [构建状态](https://github.com/lyclccylcq/Closure/actions/workflows/ai-workflow.yml)

## 致谢

感谢 [dsh-closure-pet](https://github.com/fengshiyangrouguan/dsh-closure-pet) 和 [dsh-closure-skin](https://github.com/fengshiyangrouguan/dsh-closure-skin) 的作者。可露的动作、Lambda 里的小蝙蝠和文件夹图标都来自这两个项目。

Closure 是《明日方舟》的非官方、非商业同人项目。角色、美术和语音的相关权利归各自权利人所有。

[美术来源与授权](docs/art/bundled-resources.md) · [固定语音](src/main/resources/bundled/voice/NOTICE.md) · [字体许可](src/main/resources/ui/fonts/source-manifest.json) · [旧版模型归档](https://github.com/lyclccylcq/Closure/tree/codex/legacy-model-archive-20261129)
