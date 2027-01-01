# Lambda 主题素材

助手消息使用 40 像素的圆形头像，默认显示[可露希尔立绘](../../src/main/resources/images/char_4228_closure_2.png)。桌宠右键菜单的 Lambda 与应用图标沿用[黑白小蝙蝠](../../src/main/resources/images/closure-bat.png)。

可以在 `~/.closure/assets/workbench/avatar` 放置个人头像 `avatar.png` 和 `theme.properties`。也可通过 `-Dclosure.workbenchAvatarDirectory` 指定独立目录。下面的示例选取原图左上角的 100 像素见方区域。将哈希替换为原图的 SHA-256 小写十六进制值，保存后重启应用。

```properties
asset.avatar.file=avatar.png
asset.avatar.sha256=<sha256>
avatar.x=0
avatar.y=0
avatar.size=100
```

坐标从左上角开始，以像素计。PNG 文件上限为 1 MiB，宽高均不超过 4096 像素，选区边长为 40 至 512 像素。聊天只加载指定区域，原图保存在本机。素材缺失、校验失败或选区越界时使用随包立绘。

Lambda 沿用简中字体，采用紫色切角按钮、蓝青会话选中态和轻量扫描线。未选项目时显示灰色文件夹，打开后变黄。收起侧栏时可用标题栏的圆形加号新建会话。图标来自固定公开版本 [dsh-closure-skin · e26d58d](https://github.com/fengshiyangrouguan/dsh-closure-skin/tree/e26d58d2042b88efdb2a66b93a8edb30a68a524a)。设置按钮采用其中的 `src/icons/perm-full.png` 小蝙蝠。

代码/样式按 MIT 许可；游戏美术另有权利声明。维护者已确认公开再分发授权，原始来源与声明保留，详见[随附资源](bundled-resources.md)。当前七个图标已随仓库和构建产物提供，默认自动准备，无需用户手动安装皮肤；不安装或运行 DSH 插件，不恢复已移除的界面音效。随包七图和个人扩展四图的来源 blob 清单见 `workbench-assets.json`；样式参考版权属于 FSYRG，MIT 文本附在本目录。

自定义主题可选用原导入器：

```bash
python3 scripts/import_workbench_assets.py --skin /本机/dsh-closure-skin
```

导入器只读取并验证七个固定 PNG 的 Git blob，写入 `~/.closure/assets/workbench/theme`。重新导入前保留原目录备份，不修改角色动画、Lambda idle 资源、密钥或余额配置。旧 `--pet` 参数保留兼容但不会读取该目录。不再导入或播放点击/完成等界面音效，也不需要 ffmpeg。

默认使用随附主题；显式指定的主题目录缺少或损坏素材时，保留内置图标或蝙蝠轮廓回退，无需联网。`closure.workbenchThemeDirectory` 可覆盖个人主题目录。角色语音汇报仍使用原有 TTS。

导入自定义主题后，通过 JVM 参数 `-Dclosure.workbenchThemeDirectory=/自选主题目录` 指定它；默认启动仍优先使用随附主题。

## 可选的本机小图标

从上面固定版本的皮肤副本单独导入四张原图，仅供个人本机使用。这个命令只更新 `~/.closure/assets/workbench/accents`，并保留该目录的旧版备份。它不会改写默认七图主题或模型。

```bash
python3 scripts/import_workbench_assets.py --skin /本机/dsh-closure-skin --accents
```

| 原图 | Lambda 位置 |
| --- | --- |
| `plugin-cat.png` | 会话与记忆 |
| `bot-trim.png` | 额度重置提醒 |
| `add-workspace-dark-trim.png` | 摘要栏选择项目 |
| `perm-lock.png` | 差异预览的只读标识 |

导入时核对 Git blob，Lambda 加载时按图核对 SHA-256。缺图、损坏或未导入时分别使用内置线条图标或已有文件夹。显式指定主题目录时只使用该目录中声明的图标与内置回退。扩展图标无需放入公开仓库或随包缓存，运行中不下载素材。
