# RespawnCooldown

> Paper/Purpur 1.21.11 插件  `2.0.0`

## 简介

死亡冷却、死亡掉落物追踪，以及进服重生保护。
极限模式死亡就不可复活,使用此插件能让普通的生存模式也能感受到极限模式的压力,让死亡的代价更大。根据死亡频率累计惩罚,死亡频率越高,冷却时间越长。时长足以至掉落物消失。不过会返回死亡坐标,让你的朋友帮你捡东西吧

## 功能

- **死亡冷却**
  - 玩家死亡后进入分级冷却，冷却期间拒绝重新登录。
  - 冷却结束后按配置的衰减时间逐级降低死亡等级。
  - 支持死亡后踢出、踢出和重连的消息提示、全服死亡广播、欢迎消息、冷却列表和到期广播。
  - `deny-login-during-cooldown` 可关闭冷却期间拒绝登录；`kick-delay-ticks`、`auto-respawn-delay-ticks` 可调。
- **死亡掉落物追踪**
  - 记录死亡掉落物的预计消失时间，玩家重新进服时提示物品位置/剩余时间/被捡状态。
  - 可保持死亡点区块加载，检测玩家靠近视为被捡，自然消失时广播。
  - 物品消失时间、检测间隔、靠近半径、是否加载区块、是否进服提示和所有提示文本都可配置。
- **进服重生保护**
  - 进服后在配置时长内免伤、免击退/水流，主动移动立即解除。
  - 可分别开关：保护时长、只保护新玩家、无敌状态、伤害取消、速度锁定、进服清零速度、摔落距离重置、无输入位移取消、主动移动解除、解除提示时长、刷新间隔、绕过权限及动作栏消息。
  - 动作栏显示保护倒计时；解除后显示“保护解除”提示。
- **兼容旧命令**
  - 命令 `/respawncooldown` 保留别名 `rc`、`respawncd`、`deathcooldown`、`dc`、`deathcd`。
  - 数据目录改为 `plugins/RespawnCooldown`；从旧 DeathCooldown 升级时请迁移 `records.yml` 和配置。

## 命令

| 命令 | 用法 | 说明 | 权限 |
| --- | --- | --- | --- |
| `respawncooldown` | `/respawncooldown reload` | 重载配置 | `respawncooldown.admin` |
| `respawncooldown` | `/respawncooldown info <玩家>` | 查看玩家死亡记录 | `respawncooldown.admin` |
| `respawncooldown` | `/respawncooldown clear <玩家>` | 清除玩家死亡记录 | `respawncooldown.admin` |
| `respawncooldown` | `/respawncooldown set <玩家> <小时>` | 设置剩余冷却小时数 | `respawncooldown.admin` |

## 权限

| 权限 | 说明 | 默认 |
| --- | --- | --- |
| `respawncooldown.admin` | 使用 `/respawncooldown` 管理命令 | `op` |
| `respawncooldown.bypass` | 跳过死亡冷却（还需在 `bypass-permission` 中填写节点才会生效） | `false` |

## 配置

默认配置见 [`src/main/resources/config.yml`](src/main/resources/config.yml)，所有注释均为中文。首次启动后在 `plugins/RespawnCooldown/config.yml` 生成。

主要配置段：

- `enabled`、`kick-on-death`、`use-uuid`、`deny-login-during-cooldown`、`kick-delay-ticks`、`auto-respawn-delay-ticks`：死亡冷却模块开关和延迟。
- `death-message`、`kick-message`、`broadcast-*`、`welcome.*`、`expire-*`：所有界面和广播文本。
- `death-penalty.*`：分级冷却等级、冷却时长和衰减时长。
- `item.*`：死亡掉落物追踪、区块加载、靠近检测和进服提示。
- `spawn-protection.*`：重生保护的所有开关、数值、绕过权限和动作栏消息。

注意：

- 顶层 `enabled` 只控制死亡冷却模块；重生保护由 `spawn-protection.enabled` 独立控制。
- `bypass-permission` 留空时，包括 OP 在内都不会绕过死亡冷却。
- 原 DeathCooldown 的 `cooldown-hours` 未在本版本使用，已改用 `death-penalty.cooldowns-minutes` 分级配置。
- 从旧版升级时，把旧 `plugins/DeathCooldown/records.yml` 复制到 `plugins/RespawnCooldown/records.yml`。

## 构建

### 环境要求

- JDK 21
- Paper API 1.21.11
- Paper API 的传递依赖；通过 `-LibsDir` 指定所在目录

### 编译

在仓库根目录执行：

```powershell
pwsh ./build.ps1 `
  -JdkHome "C:\path\to\jdk-21" `
  -PaperApiJar "C:\path\to\paper-api-1.21.11-R0.1-SNAPSHOT.jar" `
  -LibsDir "C:\path\to\libs"
```

说明：

- 如果 JDK 21 的 `javac` 已在 `PATH` 中，可以省略 `-JdkHome`。
- `-LibsDir` 会加入目录下所有 `.jar`，其中需要包含 Paper API 的传递依赖（Adventure、Gson、bungeecord-chat 等）。
- 产物：`dist/RespawnCooldown.jar`；仓库中已包含由当前源码构建的产物。

## 源码结构

```text
src/main/java/      Java 源码
src/main/resources/ plugin.yml、默认 config.yml
build.ps1           构建脚本
dist/               编译后的插件 jar
```
