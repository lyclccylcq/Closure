# 工作台主题素材

工作台保持原有布局和简中字体，参考 DSH 可露主题的紫色按钮、蓝青色选中涂层与轻量扫描线。使用的图标和 `click`/`coin` 无人声短音效来自以下固定公开版本：

- [dsh-closure-skin · e26d58d](https://github.com/fengshiyangrouguan/dsh-closure-skin/tree/e26d58d2042b88efdb2a66b93a8edb30a68a524a)
- [dsh-closure-pet · e1008aa](https://github.com/fengshiyangrouguan/dsh-closure-pet/tree/e1008aae230eeb65917593dae7de602d4c8e6204)

这些仓库的代码/样式按 MIT 许可；游戏美术与音效另有权利声明，仅用于个人本机。本项目不提交这些新素材，不安装/运行插件，不导入其字体或语音文件。来源 blob 清单见 `workbench-assets.json`；样式参考版权属于 FSYRG，MIT 文本附在本目录。

```bash
python3 scripts/import_workbench_assets.py --skin /本机/dsh-closure-skin --pet /本机/dsh-closure-pet
```

导入器验证固定 Git blob，PNG 原样复制，两个 Opus 效果转换为 JavaFX 支持的短 PCM WAV，写入 `~/.closure/assets/workbench/theme`。不修改现有角色动画、工作台 idle 资源或任何 key/余额配置。主题缺失、素材被修改或音频不可用时使用内置图标/静音；无需联网。`closure.workbenchThemeDirectory` 可覆盖个人主题目录。

工作台「音效」开关只控制本窗口的界面效果，不影响可露朗读。界面点击使用低音量短音效；查账完成提示等待本次朗读结束，取消或较新语音会抑制提示。测试用合成资源和静音播放替身。
