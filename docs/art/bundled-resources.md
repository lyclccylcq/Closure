# 随包美术资源与来源

本目录记录 Closure 当前使用的角色动画、工作台图标与欢迎页待机素材。项目维护者于 2026-12-03 明确确认已取得这些当前资源随 Closure 公开再分发的授权；本记录不代表独立核实授权，也不把游戏美术整体改为 MIT 许可。原角色、美术及素材的权利仍属于各自权利人。原始 NOTICE 与来源元数据按原字节保留，补充说明见随包的 `PACK-NOTICE.txt`。

## 当前清单

资源位于 `src/main/resources/bundled/art/`，随正常 Maven 构建进入类路径和 JAR。首次使用时应用自动准备版本化的本地资源缓存；之后复用缓存，用户不需要手动克隆素材仓库或运行 FFmpeg 导入。显式设置的素材目录与已有个人安装继续由加载器处理，打包资源不会覆盖个人安装。

| 资源 | 随包子目录 | 文件数 | 字节数 |
| --- | --- | ---: | ---: |
| 角色模型：manifest、57 张 atlas、NOTICE、provenance | `pet/` | 60 | 142,833,906 |
| 工作台：7 张 PNG、manifest、NOTICE | `theme/` | 9 | 15,046 |
| 欢迎页待机：PNG、manifest | `mascot/` | 2 | 1,018,939 |
| 当前美术合计 | | 71 | 143,867,891 |

补充的 `PACK-NOTICE.txt` 与 `index.properties` 不计入上表。索引 `format=1`，按相对路径字典顺序列出 72 个文件的路径、字节数与 SHA-256（含 `PACK-NOTICE.txt`，不含索引自身）。索引键与路径均为 ASCII；不包含本机绝对路径或生成时间。该索引用于资源完整性校验与缓存版本识别。

角色模型采用固定来源版本，包含 12 个动画片段、852 帧，帧尺寸 444×374，30 fps，每张 atlas 最多 16 帧。`pet/model.properties` 保留所有原始分页 SHA-256，运行时仍按分页验证素材。

## 来源与授权记录

- 角色与欢迎页素材：[dsh-closure-pet，固定提交 e1008aae230eeb65917593dae7de602d4c8e6204](https://github.com/fengshiyangrouguan/dsh-closure-pet/tree/e1008aae230eeb65917593dae7de602d4c8e6204)。模型原始 `NOTICE.txt` 与 `provenance.json` 位于 `pet/v2-fce0d3a07d8648a985c15a4734b1b8e4/`，记录公开源文件名、Git blob、SHA-256 与帧数。欢迎页 idle 图由相同来源的 `idle.webm` 生成，`mascot/idle.properties` 保留公开源文件 SHA-256。
- 工作台图标：[dsh-closure-skin，固定提交 e26d58d2042b88efdb2a66b93a8edb30a68a524a](https://github.com/fengshiyangrouguan/dsh-closure-skin/tree/e26d58d2042b88efdb2a66b93a8edb30a68a524a)。仅包含七个固定 PNG，`theme/theme.properties` 保留公开来源提交、Git blob 与 SHA-256；原始 `theme/NOTICE.txt` 保留。
- 原始说明限制无相应权利的再分发；本次纳入仓库依据维护者上述明确授权确认。不要把这些素材当作不受限制的 MIT 美术素材。

这批素材从当前生效 manifest 指向的安装文件逐个复制，复制后与源 SHA-256 完全一致。公开 manifest 与 provenance 中没有本机路径、私人信息或生成时间字段，因此无需删改；未导入历史备份目录。未来替换资源时，应重新确认权利范围，保留原始说明，并同步更新排序索引、大小与哈希。
