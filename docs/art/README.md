# 工作台主题素材

工作台保持原有布局和简中字体，参考 DSH 可露主题的紫色按钮、蓝青色选中涂层与轻量扫描线。图标来自固定公开版本 [dsh-closure-skin · e26d58d](https://github.com/fengshiyangrouguan/dsh-closure-skin/tree/e26d58d2042b88efdb2a66b93a8edb30a68a524a)。设置按钮采用其中的 `src/icons/perm-full.png` 小蝙蝠。

代码/样式按 MIT 许可；游戏美术另有权利声明，仅用于个人本机。本项目不提交这些新素材，不安装/运行插件，不导入其字体或音频。来源 blob 清单见 `workbench-assets.json`；样式参考版权属于 FSYRG，MIT 文本附在本目录。

```bash
python3 scripts/import_workbench_assets.py --skin /本机/dsh-closure-skin
```

导入器只读取并验证七个固定 PNG 的 Git blob，写入 `~/.closure/assets/workbench/theme`。重新导入前保留原目录备份，不修改角色动画、工作台 idle 资源、密钥或余额配置。旧 `--pet` 参数保留兼容但不会读取该目录。不再导入或播放点击/完成等界面音效，也不需要 ffmpeg。

缺少主题、素材被修改时使用内置图标或蝙蝠轮廓回退，无需联网。`closure.workbenchThemeDirectory` 可覆盖个人主题目录。角色语音汇报仍使用原有 TTS。
