# DeathCooldown

> Paper/Purpur 1.21.11 插件 · 仓库 `death-cooldown` · 版本 `1.0.0`

## 简介

玩家死亡后进入分级冷却，期间禁止重连，并追踪死亡掉落物的消失状态。

## 功能

- 死亡后立即踢出，冷却期间拒绝重新连接。
- 支持分级死亡惩罚：默认各等级冷却 5/15/30/60 分钟，结束后按 30/90/180/360 分钟逐级衰减（以配置为准）。
- 死亡广播、进服欢迎消息、冷却到期广播。
- 追踪死亡掉落物：保持死亡点区块加载，记录自然消失或被捡走，并在玩家进服时提示。

## 命令

| 命令 | 用法 | 说明 | 权限 |
| --- | --- | --- | --- |
| `deathcooldown` | `/deathcooldown <reload\|info\|clear\|set> [玩家] [小时]` | 死亡冷却管理（别名: dc, deathcd） | `deathcooldown.admin` |

## 权限

| 权限 | 说明 | 默认 |
| --- | --- | --- |
| `deathcooldown.admin` | 管理死亡冷却 | `op` |
| `deathcooldown.bypass` | 跳过死亡冷却 | `False` |

## 配置

默认配置见 [`src/main/resources/config.yml`](src/main/resources/config.yml)。插件首次启动后在服务器 `plugins/` 对应数据目录生成 `config.yml`。

- `enabled`、`kick-on-death`、`use-uuid`：基础开关与记录方式。
- `death-penalty.max-level`、`cooldowns-minutes`、`decay-minutes`：分级冷却与衰减。
- `death-message`、`kick-message`、`broadcast-*`、`welcome.*`、`expire-*`：所有界面和广播文本。
- `item.*`：死亡掉落物跟踪、区块加载和提示消息。

## 构建

### 环境要求

- JDK 21
- Paper API 1.21.11（`paper-api-1.21.11-R0.1-SNAPSHOT.jar`）
- Paper API 的传递依赖（Adventure 4.26.1、Gson 2.13.2 等）；通过 `-LibsDir` 指定所在目录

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
- `-LibsDir` 会加入目录下所有 `.jar`；其中需要包含 Paper API 的传递依赖（Adventure、Gson、bungeecord-chat 等）。仓库不包含 Paper API 及其传递依赖。
- 构建脚本会把 `src/main/resources` 的内容打到 jar 根目录。
- 产物：`dist/DeathCooldown.jar`；仓库中已包含一次由当前源码构建的产物。

## 源码结构

```text
src/main/java/      Java 源码
src/main/resources/ plugin.yml、默认配置等资源
build.ps1           构建脚本
dist/               编译后的插件 jar
```
