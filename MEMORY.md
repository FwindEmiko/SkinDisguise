# SkinDisguise 项目记忆

## 架构

- 平台：Paper 1.21.4+（生产服为 Leaf 26.2 = MC 26.2，Java 25 运行；插件字节码 release 21）
- 技术核心：Paper 原生 PlayerProfile API（player.setPlayerProfile），零硬依赖；不用 ProtocolLib / NMS（方案书明确禁止）
- 软依赖：SkinsRestorer 15.x（compile 依赖 skinsrestorer-api 15.0.6 provided，运行时兼容 15.12.5）

### 包结构与职责

- SkinDisguise：主类，配置加载/重载（reloadPlugin → loadConfiguration + skinCache.rebuild + skinResolver.refresh）
- manager/DisguiseManager：状态机（originalProfiles 快照 / contexts / lastChangeMillis 冷却）
  - 伪装来源：自动（头盔，pinned=false）与命令（pinned=true，无视头盔状态直到 clear/退出）
  - 恢复：SR applySkin 优先 → 快照兜底 → playerListName(null)
- util/HelmetStateChecker：统一判定器，事件只 scheduleCheck → 1 tick 后读头盔实际状态（去重合并）
- skin/：SkinData(record) / SkinExtractor / TexturesCodec(Gson) / SkinResolver(异步) / RemoteSkinFetcher(HttpClient)
- cache/SkinCache：Guava positive/negative + inFlight 并发合并
- listener/：ArmorChange / InventoryHelmet(click+drag+close) / BlockDispense / ItemBreak / Session(join+death+respawn) / PlayerQuit / SkinCommand 拦截
- integration/：SkinsRestorerIntegration（全入口 catch Throwable 防 SR 旧版 NoClassDefFoundError）+ SkinsRestorerEventListener（订阅 SR SkinApplyEvent 重新断言伪装）
- command/SkinDisguiseCommand：reload/status/clear/disguise + Tab 补全

## 约定/规范

- 消息风格：灰色斜体 §7§o，中文全汉化，模板在 config.yml messages: 节（占位符 {player}/{target}/{usage}）
- JAR 名：[M][头颅伪装]SkinDisguise-1.0.0.jar（pom finalName 带中文方括号，版本 1.0.0）
- 权限：skindisguise.use(默认true)/admin(op)/bypass
- 代码注释与日志全部中文

## 关键决策

- 换皮方案：Paper setPlayerProfile（方案书选项 A），构造新 profile 时 UUID 保持玩家自身、只替换 textures property
- 事件覆盖：不信单个事件参数，统一 1 tick 延迟读头盔栏实际状态（覆盖 click/drag/dispense/break/death/respawn/join）
- SR 冲突处理：摘下时调 SR applySkin（快照兜底）；SR 刷新皮肤时订阅 SkinApplyEvent 下一 tick reapply；/skin 命令 LOWEST 优先级拦截 + bypass 权限
- 无纹理头颅：异步解析 SR→Mojang→crafatar（合成无签名纹理值），三级缓存（成功/失败/并发合并）
- 命令伪装 pinned 语义：头盔摘除/死亡不清除，只有 clear/退出清除；戴上新头颅会被头颅接管
- 不做：LibsDisguises 冲突检测、Geyser 适配（仅文档说明）；self-visible/helmet-only/clear-on-quit 为保留配置（无实际效果，文档诚实声明）

## 模块/组件

- TexturesCodec.buildValue：合成 textures base64（Gson 构造 JSON）
- RemoteSkinFetcher：sessionserver.mojang.com + api.mojang.com + crafatar.com/skins/{uuid}
- SkinCommandListener：拦截名单 settings.skin-commands（兼容 /minecraft:skin 冒号前缀）

## 踩坑记录

- 26.2 的 minecraft-data 缺失（mineflayer 只支持到 26.1=775/1.21.11=774），E2E 机器人测试用 Paper 1.21.4 服（端口 25599）跑；Leaf 26.2 只做加载验证
- Paper 1.21.4+ 的 /reload 需要二次确认（reload confirm）
- 发射器 jar：/tmp/leaf.jar 与 /root/FCelestial/tmp/leaf-26.2-63.jar 是 paperclip（可 java -jar）；/tmp/leaf26.jar 是已补丁服务端 jar，直接跑会报 joptsimple 缺失
- 服务器后台运行要挂 FIFO stdin（tail -f console.in | java ...）才能用 /proc/PID/fd/0 注入控制台命令；nohup 会把 stdin 指向 /dev/null
- 1.21.4 头颅 give 语法：minecraft:give @p minecraft:player_head[minecraft:profile="玩家名"]；profile 组件不接受 UUID 字符串/对象字符串 id
- 测试服首次启动需下载 mojang jar（30M）；flat 世界 + 视距 3 + 256M 堆即可
- SR 15 事件总线：getEventBus().subscribe(插件实例, SkinApplyEvent.class, consumer)，getPlayer(Player.class) 取玩家
- SR console 无法执行 apply 类命令（"Only players may execute this command"）

## 进行中的工作

- 已全部实现并验证（2026-09-08）：
  - Paper 1.21.4 + Leaf 26.2 双端加载/启用/禁用验证
  - E2E（mineflayer 机器人）：装备/摘除、无纹理异步补全（crafatar）、/skin 拦截、SR 事件防御重断言、冷却、死亡掉落恢复、pinned 伪装存活、退出清理、管理命令全套
- 部署协作：jar 已产出 target/[M][头颅伪装]SkinDisguise-1.0.0.jar，交给用户部署到 M:\MainServer\plugins\ 并重启（游戏内命令由用户执行）

## 审查发现（多子代理审查 2026-09）

- 高优缺陷：
  1. RemoteSkinFetcher.fetchByName / TexturesCodec.profileId 对 Mojang 32 位无连字符 UUID 直接 UUID.fromString 必失败（名称路径无 SR 时不可用）；需补连字符归一化。
  2. HelmetStateChecker 换到无纹理/解析失败头颅时不清理旧自动伪装（头盔与皮肤不一致）。
  3. SkinsRestorerIntegration.restoreSkin 只表示“SR 已受理”，SR applySkin 实为异步；removeDisguise 已删快照，SR 失败/玩家离线则无法兜底；应保留快照到确认生效。
  4. SkinsRestorerEventListener 的 lambda 创建点可能在 try/catch 外抛 NoClassDefFoundError（SR 14/16 不兼容时插件启用失败）；需整体 try/catch 或反射探测。
- 中优先：playerListName 无备份接管并破坏其他昵称插件；SR 事件未在 onDisable 退订；异步回调未判 plugin.isEnabled()；isAvailable 永久缓存 false；/skindisguise clear 会误摘任意玩家头颅；inFlight 合并非原子；SR 查询无超时/inFlight 悬挂；Crafatar 兜底不校验可达性且假成功缓存 4h；reload/disable 未清 inFlight；失败缓存不区分 404/429/5xx 且无限流；命令拦截命名空间剥离过宽；代理端 SR 命令拦截盲区；消息前缀与模板内颜色码重复。
- 基岩版：Geyser 2.11.1 字节码证实 JE setPlayerProfile 会经 PlayerInfo ADD_PLAYER + PlayerSkinPacket 同步皮肤到 BE（BE 看 JE 换皮可行）；但插件无 Geyser/Floodgate 软依赖与显式 sendSkin，BE 玩家自身刷新、恢复原皮、Floodgate 名称解析未适配；结论“部分支持/未验证”，需实测 + 可选 GeyserIntegration/FloodgateIntegration。
- 版本/工程：Paper 1.21.4 / Leaf 26.2 兼容；非 Paper 服务端不支持；api-version 1.21 可接受；无测试/CI 是主要工程风险；建议补 TexturesCodec UUID 归一化等 JUnit。


## 修复记录（2026-09-13 全量修复）

- H1 已修：新增 util/UuidUtil（32 位无连字符→36 位），RemoteSkinFetcher.fetchByName 与 TexturesCodec.profileId 改用宽松解析。
- H2 已修：HelmetStateChecker 对无纹理/解析失败头颅先 clearStaleAutoDisguise（非 pinned 且 owner 已变化时清除旧自动伪装）。
- H3 已修：DisguiseManager.removeDisguise 在 SR 可用时保留 originalProfiles 快照，延迟 20 tick 校验 profile 是否仍为伪装纹理，失败则 setPlayerProfile 快照兜底。
- H4 已修：SkinsRestorerEventListener 整个注册流程（含 lambda 创建）包 try/catch Throwable。
- M 类已修：playerListName 备份/还原且仅 change-display-name=true 接管；SR 可用性改为主线程 refreshAvailability + PluginEnable/Disable 事件刷新；异步回调判 plugin.isEnabled()；/clear 只摘触发伪装的头颅；inFlight 原子合并 computeIfAbsent + 超时兜底 + reload/disable clearInFlight；Crafatar 先校验可达性；失败缓存仅确定 not-found（瞬时故障不写）；全局 Semaphore 并发上限（texture.max-concurrent-lookups）；命令拦截命名空间白名单；消息前缀去重；SkinExtractor 增加 OwningPlayer 回退。
- 工程：pom 增加 JUnit5 + Surefire，新增 UuidUtilTest / TexturesCodecTest（8 个用例全绿）；mvn package 产出 target/[M][头颅伪装]SkinDisguise-1.0.0.jar。
- 未做（需真机）：Geyser/Floodgate 显式集成（BE 自身刷新/恢复/命名），代理端 SR 命令拦截（平台限制），Folia 支持。

## 基岩版/VC 代理兼容增强（2026-09-13）

- 新增 integration/FloodgateIntegration（反射，零硬依赖）：识别基岩版玩家/UUID、Gamertag 去前缀解析在线玩家；plugin.yml softdepend 增加 Floodgate。
- SkinResolver：基岩版 UUID 不再走 Mojang/Crafatar，优先 SR 皮肤库（lookupStoredSkin）或在线玩家 profile。
- SkinDisguiseCommand：status/clear/disguise 的目标与皮肤目标均支持 Floodgate 去前缀 Gamertag 解析。
- SkinsRestorerEventListener：伪装中直接 event.setCancelled(true) 并下一 tick 重断言——对 Velocity 代理端 /skin（proxyMode.api 回传）形成“取消应用”兜底，弥补子服无法拦截代理端命令的盲区。
- 已部署服务器环境核实：VC 代理 = /mnt/miragedge/vc（Geyser-Velocity + Floodgate-Velocity + SkinsRestorer + VelocityCommandForward），子服有 floodgate-spigot + SR proxyMode.api=true。
