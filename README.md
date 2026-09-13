# SkinDisguise 头颅皮肤伪装

把「玩家头颅」戴到头盔栏，你的皮肤立刻变成头颅主人的模样；摘下头颅，恢复原本外观。

- **平台**：Paper 1.21.4+（Leaf 26.2 已实测兼容）
- **Java**：JDK 21+（字节码 release 21，可在 Java 21/25 服务器运行）
- **依赖**：零硬依赖；软依赖 [SkinsRestorer](https://github.com/SkinsRestorer/SkinsRestorer) 15.x（离线服强烈建议安装）与 Floodgate（基岩版互通，可选）
- **技术核心**：Paper 原生 `PlayerProfile` API（`setPlayerProfile`）— 无需 ProtocolLib，无需 NMS

## 使用方式

1. 获得任意「玩家头颅」（真实玩家掉落 / `/give @s player_head[profile="Notch"]` 生成）
2. 右键（或拖入、shift 点击、快捷栏交换）装备到头盔栏
3. 皮肤立刻切换为头颅主人的皮肤；摘下 / 换成其他头盔即恢复

## 管理命令（权限 `skindisguise.admin`，默认 op）

| 命令 | 说明 |
|------|------|
| `/skindisguise reload` | 重载 config.yml（无需重启） |
| `/skindisguise status [玩家]` | 查看伪装状态（缺省查看自己） |
| `/skindisguise clear [玩家]` | 清除伪装；若头盔栏有头颅则取下归还 |
| `/skindisguise disguise <玩家> <目标>` | 手动伪装（在线玩家 / SkinsRestorer 皮肤 / Mojang 名称） |

## 权限节点

| 权限 | 默认 | 说明 |
|------|------|------|
| `skindisguise.use` | 所有人 | 佩戴头颅触发伪装 |
| `skindisguise.admin` | op | 管理命令 |
| `skindisguise.bypass` | 否 | 伪装期间不受皮肤命令拦截影响 |

## 与 SkinsRestorer 的协作（离线服关键）

- **恢复**：摘下头颅时优先调用 SR 重新应用玩家存储的皮肤；SR 的 applySkin 是异步受理，插件会保留原始 profile 快照并延迟校验，SR 实际恢复失败时仍能用快照兜底，不会把离线玩家的皮肤恢复成 Steve；
- **防御刷新**：订阅 SR 的 `SkinApplyEvent`——SR 在换世界/传送/手动 `/skin` 时重新应用皮肤会覆盖伪装，本插件会在下一 tick 自动重新断言伪装；
- **命令拦截**：伪装期间 `/skin`、`/sr`、`/skinsrestorer`、`/setskin` 默认被阻止（可配置、可 bypass）；
- **纹理补全**：无纹理头颅优先走 SR 自带的 Mojang 连接（继承 SR 的代理/重试配置）；
- SR 以 Velocity 代理模式部署时，请确认子服 SR 配置了 `server.proxyMode.api`（详见 SR 官方文档）；
- **代理端命令拦截**：代理端执行的 `/skin` 命令无法被子服 `PlayerCommandPreprocessEvent` 拦截，但伪装中玩家触发 SR 皮肤应用时，插件会直接取消 `SkinApplyEvent` 并下一 tick 重新断言伪装（依赖 proxyMode.api 事件回传），作为替代兜底。

## 基岩版（Floodgate）与 Velocity 代理支持

- **Floodgate（软依赖）**：子服安装 Floodgate 后，插件自动识别基岩版玩家：
  - 管理命令支持直接用基岩版 Gamertag（去前缀）解析在线玩家；
  - 基岩版 UUID 不是 Mojang UUID，解析其皮肤时不会请求 Mojang，优先走 SR 皮肤库或在线玩家 profile；
  - 伪装状态机本身对 JE/BE 玩家一致（Bukkit Player 层面）。
- **Velocity 代理（VC）**：SR 以 proxyMode.api=true 部署时，代理端皮肤应用事件会回传子服；伪装中直接取消 SR 皮肤应用并下一 tick 重断言，防止 /skin 覆盖伪装。代理端命令的“硬拦截”需代理插件配合，本插件以事件取消兜底。
- **Geyser 位于 Velocity 代理端**：后端插件不直接调用 Geyser API（不在同一进程）；BE 客户端看到 JE 玩家换皮依赖 Geyser 对 PlayerInfo/PlayerSkin 的自动同步。

## 配置要点（config.yml）

```yaml
settings:
  change-display-name: true     # 换皮同时改名（Tab/头顶/聊天）
  update-tab-list: true         # Tab 列表跟随伪装名
  disguise-cooldown-ticks: 0    # 换皮冷却（0=不限）
  block-skin-commands: true     # 伪装期间拦截皮肤命令
  skin-commands: [skin, sr, skinsrestorer, setskin]

texture:
  remote-lookup: true           # 无纹理头颅异步补全纹理
  lookup-timeout-ms: 5000
  fallback-provider: crafatar   # Mojang 不可达时的第三方兜底（会先校验 Crafatar 可达）
  cache-size: 500               # 成功缓存
  cache-expire-hours: 4
  negative-cache-minutes: 10    # 确定“查无此人/无纹理”的失败缓存（瞬时故障不写失败缓存）
  max-concurrent-lookups: 4     # 全局并发纹理查询上限（防请求风暴）
```

所有玩家可见消息均可在 `messages:` 节自定义（支持 `{player}`/`{target}`/`{usage}` 占位符），风格为 MiragEdge 统一灰色斜体 `§7§o`。

## 触发场景覆盖

戴上/摘下检测统一采用「事件触发 → 1 tick 后读取头盔栏实际状态」策略，覆盖：

右键装备 · 快捷栏交换 · 物品栏点击/shift/拖拽 · 发射器自动穿戴 · 头盔损坏 · 死亡掉落 · 重生 · 重新登录

## 构建与部署

```bash
mvn clean package
# 产物：target/[M][头颅伪装]SkinDisguise-1.0.0.jar
cp 'target/[M][头颅伪装]SkinDisguise-1.0.0.jar' <服务器>/plugins/
```

## 已知限制（诚实声明）

| 项目 | 状态 |
|------|------|
| 自己看到自己（第一人称） | Minecraft 原版第一人称看不到自己全身；第三人称 F5 可见伪装效果 |
| `self-visible: false` | Paper 公共 API 无法只对他人可见；该配置项为扩展预留，当前无实际效果 |
| `helmet-only` / `clear-on-quit` | 当前版本只检测头盔栏、退出必然清理内存；两项保留为配置兼容 |
| 基岩版（Geyser/Floodgate） | 部分支持：已接入 Floodgate 识别基岩版玩家与 Gamertag 解析，基岩版 UUID 不再走 Mojang 查询（改走 SR 皮肤库/在线 profile）；Geyser 在 Velocity 代理端时 BE 看 JE 换皮由 Geyser 自动同步；BE 玩家自身刷新、恢复原皮、Tab 名仍需真机实测 |
| 中国服务器访问 Mojang | 无纹理头颅的远程补全依赖网络；确定查无此人会失败缓存 10 分钟，瞬时故障不会错误长期缓存；Crafatar 兜底会先校验可达性 |
| 与 LibsDisguises 等换皮插件 | 未做冲突检测，同服同时使用可能互相覆盖 profile |

## 技术说明

- 伪装时新建 `PlayerProfile`：**UUID 保持玩家自身**，名称按配置替换，仅替换 `textures` property；
- `setPlayerProfile` 只改在线会话的 profile，退出后自动失效，不污染存档；
- 无纹理头颅的解析链：SkinsRestorer → Mojang 会话服务器 → Crafatar（合成无签名纹理值，客户端按 URL 渲染；Crafatar 会先做连通性校验）；
- 全程无主线程阻塞：网络查询在异步线程，结果回调主线程应用；缓存去重合并并发请求，并发查询有全局信号量上限；
- 自带单元测试（mvn test）：覆盖 UUID 归一化（Mojang 32 位无连字符格式）、纹理编解码等纯逻辑。
