# WaveDog

WaveDog 是一套《我的世界》Java 版 PvP 训练机器人。机器人在 Paper 服务端运行，读取服务端位置、碰撞箱和战斗事件，按不同套件练习盾斧、剑斗、UHC、水晶和重锤。

**[下载 Releases](https://github.com/WaveJerry/WaveDog/releases)** · **[下载与安装](docs/安装.md)** · **[源码与模型](docs/源码.md)**

| 机器人 | 套件 | 可练习的内容 |
| --- | --- | --- |
| WaveDog | 盾斧 | 控距、破盾、盾反、弩同步 |
| WaveDogBrother | 剑 | 逼近后的控距、贴身剑斗 |
| WaveDogSon | UHC | 剑斗、蛛网和水岩浆操作、方块防箭 |
| WaveDogFather | 水晶 | 水晶和重生锚、爆炸推演、脱困再接敌、挖掘与拾取 |
| WaveDogSister | 重锤 | 风弹上传、鞘翅接近、落锤和安全落地 |

人数按下载包而定。盾斧包的清单为 `WaveDog` 和 `WaveDogSon`，完整家族的能力见上表。

水晶套件源码包含每方 128 块黑曜石。Father 会评估爆炸的自伤、对手撤路和后续爆炸机会，识别站桩和重复绕路，安全时回收本局放下的方块。

## 怎么运作

Son 根据服务端观测选择走位、出刀和副手动作。符合交接条件时，冻结的 GRU–GTrXL 模型为贴身剑斗提出动作。可选的 Tiny Language Transformer 把战况和聊天上下文编码为向量，按词元生成游戏内台词。

五个机器人共用服务端探测器，目标频率为 **1000 Hz**。正在对战的机器人按同一时钟采样。Paper 主线程负载会影响实际采样率，位置与动作仍按原生游戏刻结算。

## 安装概览

1. 准备 **Windows x64、Paper 1.21.11、Java 21 和 Node.js**，下载你要练习的套件包。
2. 解压后先读包内说明，在 `work/pvp-dual-brain` 安装 Node 依赖，再按说明放置 `plugins`、配置和竞技场地图。
3. 启动服务器，检查该包 `manifest.json` 的 `actors` 是否上线，再用竞技场按钮或该套件的指令开局。[详细步骤](docs/安装.md)

## 已知限制

- 极限控距取决于双方运动、墙边空间、武器蓄力和服务器 tick，实战仍可能被抢先手。
- 盾牌冷却和近距离射击会压缩躲箭窗口。空中、贴墙和连续弹道需要分别验收。
- 下载包用于运行冻结策略。续训和复现实验曲线需要另外发布训练检查点、数据及训练配置。
- 这个仓库提供源码快照和校验工具。[源码说明](docs/源码.md)列出依赖与当前构建覆盖范围。

作者 [WaveJerry Zhou](https://github.com/WaveJerry) · [许可证](LICENSE) · [第三方致谢](THIRD_PARTY_NOTICES.md)
