# WaveDog

说在最前面：为了更好的体验，建议打开眩晕破盾设置（破盾后可以马上受到击打）
WaveDog 是一套《我的世界》Java 版 PvP 训练机器人。机器人在 Paper 服务端运行，读取服务端位置、碰撞箱和战斗事件，按不同套件练习盾斧、剑斗、UHC、水晶和重锤。

**[第一次玩：下载盾斧套件](https://github.com/WaveJerry/WaveDog/raw/refs/heads/main/WaveDog%20Axe%20PvP%201.5.zip)** · **[其他套件下载](docs/安装.md)** · **[把机器人接入自己的插件或 Mod](docs/开发者接入.md)** · **[源码与模型](docs/源码.md)**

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

## 第一次玩：从下载到第一场盾斧

准备一台 **Windows x64** 电脑、一份可用于练习的 **Paper 1.21.11** 服务器、**Java 21** 和 **Node.js（含 npm）**。已验证的 Paper 构建号是 132。建议先用测试世界，开局会传送玩家并发放套件。下面用三个目录举例，可以替换成你的路径。

| 在哪里 | 打开后应该看见什么 |
| --- | --- |
| `D:\MC\Paper` | 你的服务端。将 Paper 启动 JAR 命名为 `server.jar`，先按 [Paper 官方入门](https://docs.papermc.io/paper/getting-started/) 完成首次启动，在服务器控制台输入 `stop` 停服 |
| `D:\MC\WaveDogKit` | 解压本页顶部的盾斧包，直到这一层直接看到 `manifest.json`、`plugins` 和 `work`。旧包网页名为 1.5，包内版本为 1.4 |
| `D:\MC\WaveDog-src` | 下载这个仓库的源码并解压，直到这一层能看到本 README 和 `tools`。下面的启动助手在这里 |

**1．把运行依赖装好。** 打开 Windows 的 PowerShell，复制下面三行。最后一步需要联网，等它执行结束再继续。

```powershell
java --version
Set-Location 'D:\MC\WaveDogKit\work\pvp-dual-brain'
npm.cmd ci --omit=dev
```

第一行应显示 Java 21；如果找不到 `npm.cmd`，先安装 Node.js，再重新打开 PowerShell。

**2．放插件，准备场地。** 确认服务器已停。把 `WaveDogKit\plugins` **里面的文件和子文件夹**复制到 `Paper\plugins`。完成后应该能直接看到 `Paper\plugins\WaveDogNativeControl.jar`。盾斧包依赖固定场地，旧 ZIP 没有附整张地图。请准备匹配的练习世界；场地坐标和地面要求见[安装页](docs/安装.md#盾斧场地)。只装好 JAR 可能会出现“控制器就绪，但无法开局”。

**3．启动服务器。** 在 PowerShell 中执行。启动助手自动查找 node.exe，并把套件路径交给 Paper。看到 Paper 控制台的 `Done` 后继续。

```powershell
Set-Location 'D:\MC\WaveDog-src'
.\tools\start-paper.ps1 -ServerDir 'D:\MC\Paper' -KitDir 'D:\MC\WaveDogKit'
```

如系统限制运行脚本，或要保留自己的开服参数，可直接用[手动启动命令](docs/安装.md#手动启动)。已经运行的服务器需先正常停服。

**4．开打。** 在**服务器控制台**输入 `wdnative status` 和 `wavedog status`（没有斜杠），确认服务端玩家已出现、控制器已就绪。自己用 Minecraft Java 1.21.11 进服，切到生存模式，用有 `wavedog.control` 权限的账号在**游戏聊天栏**输入下面的指令。把 `Steve` 换成你在线角色的完整名字。

```text
/wavedog duel Steve
```

想提前结束，在聊天栏输入 `/wavedog stop`。想看当前有没有对局，输入 `/wavedog status`。其他套件按各自包内的入口开局，实际人数看对应 `manifest.json` 的 `actors`。

## 想给自己的插件或 Mod 加一个挑战按钮？

有现成的 Paper 示例。它新增 `/practiceaxe`，玩家一输入，盾斧核心就按原来的权限、玩家状态和场地条件处理挑战。示例只依赖 Paper API，构建时无需训练模型或引用 WaveDog 内部类。客户端 Mod 可以调用同一条服务器命令。[示例源码](examples/paper-duel/src/example/wavedog/Practice.java) · [编译、安装及客户端接入步骤](docs/开发者接入.md)

## 已知限制

- 极限控距取决于双方运动、墙边空间、武器蓄力和服务器 tick，实战仍可能被抢先手。
- 盾牌冷却和近距离射击会压缩躲箭窗口。空中、贴墙和连续弹道需要分别验收。
- 下载包用于运行冻结策略。续训和复现实验曲线需要另外发布训练检查点、数据及训练配置。
- 基础快照提供九个插件的源码构建入口。当前原生库针对 Windows x64，已核验版本为 Paper 1.21.11。历史套件的变体和配置随各自发行包提供。五个套件对应不同玩法，暂无统一难度开关。[源码说明](docs/源码.md)

作者 [WaveJerry Zhou](https://github.com/WaveJerry) · [许可证](LICENSE) · [第三方致谢](THIRD_PARTY_NOTICES.md)
