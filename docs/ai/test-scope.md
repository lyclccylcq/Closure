# 按改动选择测试

用户于 2026-11-29 明确要求：每次只验证与本次修改相关的行为。开发、CI 和交付共用 `scripts/check_affected.py`，不默认运行全量 Maven、全部 Python 模块或所有窗口。

1. 根据任务的精确 base/head 生成 `python3 scripts/check_affected.py plan`，核对 `paths`、`groups` 和逐路径 `reasons`。
2. `contract` 只验证本次变更的任务 Spec，并运行相关 Python 模块；`unit` 使用显式 `-Dtest=...` 运行相关 Java 测试，按需构建。
3. `runtime` 只在有关模块变化时运行启动和窗口检查；macOS 窗口用合成服务或独立测试数据，CI 不调用真实模型、TTS 或用户钥匙串。未执行的原生项会明确标记。
4. `delivery` 在合并树与受审树一致、CI 通过的前提下，只构建并验证有关运行项，沿用受审提交及 CI 的单测证据。

例如：账单或 Admin key 改动选择账单服务和账户面板，人物、天气、字体等其他窗口不会跟着重跑。人物动画改动选择播放器、角色控制、窗口和工作台模型对接；文档改动不启动应用。Spine/gdx 删除按模型影响处理。未知运行路径或新依赖必须先补充映射并说明关联，不能静默略过或回退到全量测试。

调度器通过 `CLOSURE_TEST_BASE` / `CLOSURE_TEST_HEAD` 绑定范围并先提交待测源码。CI 明确检出 PR head 或 main 的实际提交，以事件中的 base/before 计算变更。手工运行可显式设置 `CLOSURE_TEST_BASE`；在 main 当前检出且没有事件时，默认比较第一父提交，不把整个历史当成改动。

计划与执行命令记录在忽略的 `.ai-workflow/test-scope/<head>/`，空阶段标记 `NOT_APPLICABLE`。有新改动、失败或实际未覆盖的影响时才追加对应检查。保留精确提交复核、当前 CI、已授权合并、源码一致性与可运行交付门禁；技术通过不表示用户产品验收。
