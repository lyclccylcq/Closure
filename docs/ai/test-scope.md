# 按改动选择测试

用户于 2026-11-29 明确要求：每次只验证与本次修改相关的行为。开发、CI 和交付共用 `scripts/check_affected.py`，不默认运行全量 Maven、全部 Python 模块或所有窗口。

1. 根据任务的精确 base/head 生成 `python3 scripts/check_affected.py plan`，核对 `paths`、`groups` 和逐路径 `reasons`。先说明每项检查与改动的关系。发现无关模块时，先修正映射并重新生成计划。
2. `contract` 只验证本次变更的任务 Spec，并运行相关 Python 模块；`unit` 使用显式 `-Dtest=...` 运行相关 Java 测试，按需构建。
3. `runtime` 只在有关模块变化时运行启动和窗口检查；macOS 窗口用合成服务或独立测试数据，CI 不调用真实模型、TTS 或用户钥匙串。未执行的原生项会明确标记。
4. `delivery` 在合并树与受审树一致、CI 通过的前提下，只构建并验证有关运行项，沿用受审提交及 CI 的单测证据。

## 小改动如何选测

- 只改文档、已映射 Java 文件中的注释或空行时，无需启动应用。比较时保留字符串和字符字面量。遇到 Java 文本块、Unicode 转义等无法确定的情况，沿用原模块范围。
- 单独修改一份 Java 测试时，直接选择该测试类。例如改桌宠菜单测试不会连带运行动画解码测试。辅助文件、删除的测试和同时修改的业务代码仍按各自的路径选测。
- 只改 `WorkbenchWindow.DISPLAY_NAME` 时，保留构建，检查标题、菜单与会话列表、交接页返回按钮、账户配置提示。菜单用例已覆盖的同名示例文字无需再打开其他窗口。计划在 `method_scopes` 中解释收窄原因，在 `test_methods` 中列出只运行指定方法的类。
- 如果同一次改动还改了启动、动画、账户查询等逻辑，保留这些模块的检查。无法证明同一测试类的其他方法未变时，运行该类。未知运行路径或新依赖必须先补充映射并说明关联，不能静默略过或回退到全量测试。

调度器通过 `CLOSURE_TEST_BASE` / `CLOSURE_TEST_HEAD` 绑定范围并先提交待测源码。CI 明确检出 PR head 或 main 的实际提交，以事件中的 base/before 计算变更。手工运行可显式设置 `CLOSURE_TEST_BASE`；在 main 当前检出且没有事件时，默认比较第一父提交，不把整个历史当成改动。

项目分析的 `ChatProject*`、`ProjectReview*` 和专属样式使用 `project-review` 组，覆盖材料选择、差异、结构、回答和修改建议，以及工作台窗口。对话记录、声音和启动流程各自独立选测。

桌宠的 `PetPointer` 选中坐标与手势单测和实际点击、拖动、停靠、陪练窗口。`IdleChatter` 的时间与可用性由离线计时测试覆盖。`DesktopSchedule` 选中日程模块、桌面日程单测以及免打扰和暂离窗口。单独改动该窗口的测试辅助类只选中对应窗口。课表与日历解析沿用 `reminder` 组。

`WorkbenchSessions` 和 `WorkbenchSessionCell` 与工作台视图共用 `workbench-surface`、`memory-ui` 两组，覆盖列表重排、输入草稿、会话移除与恢复、记忆、排版和停靠。窗口测试使用临时存储和模拟客户端。

`WorkResumePane` 由记忆窗口验证，`DiagnosticsWindow` 由设置菜单窗口验证，共享样式 `daily-tools.css` 同时选中两者。记忆库、朗读与聊天渲染分别沿用已有分组。`DesktopBuild` 同时选中版本识别单测、安装器契约、安装运行与设置菜单检查，确保从程序输入到界面来源的链路可核对。

角色卡、对话提示与 `ChatCadence` 使用 `dialogue` 组，验证请求、回复协议、朗读文本与对话窗口。项目分析有独立入口和请求，改对话措辞无需读取项目文件。涉及 `ChatService` 或记忆层时叠加会话与记忆检查。

改动 `deploy/tts/qwen_runtime.py` 时运行 `test_qwen_voice_consistency`，使用合成模块验证分句、参考音色参数和音频分帧。无需下载模型或启动真实合成。

GitHub Actions 有 Java 构建时，执行单元阶段前用 `./mvnw -B --version` 准备 Maven。若 Wrapper 下载官方发行包时收到 HTTP 429，依次等待 30 秒和 75 秒，各重试一次。其他错误和次数耗尽时正常失败。测试和打包各自只按计划运行一次。此准备步骤不会添加到本机检查和交付阶段。

计划与执行命令记录在忽略的 `.ai-workflow/test-scope/<head>/`，空阶段标记 `NOT_APPLICABLE`。有新改动、失败或实际未覆盖的影响时才追加对应检查。保留精确提交复核、当前 CI、已授权合并、源码一致性与可运行交付门禁；技术通过不表示用户产品验收。
