# Incision 6.5：真实插件、旧二进制、玩家与性能矩阵

小改动仍使用框架侧独立 JVM 测试。这里是涉及 Paper、实际插件生命周期或性能回归时才使用的集成矩阵。每个节点独立启动一次 Paper，写入新目录并保留全部证据。不在生产服上执行。

## 测试范围

| 入口 | 每个后端的进程 | 验收 |
|---|---:|---|
| `mixed` | 2 | 历史 Peer 最先启用、Third 最先启用，各执行 393 例。先验证三个真实 ClassLoader 同目标各命中一次，再禁用 Third，确认仅减一份租约、其余两个仍各命中一次。随后原 392 例不改顺序，包括禁用 Peer、主插件仍命中。|
| `player` | 1 | 独立进程禁用控制台自动测试，由 Mineflayer 登录后发 `/itest all`，核对玩家收到的 392 条逐例状态和完整汇总，不是抽样 `/itest run`。|
| `jmh` | 2 | `before` 和 `after` 独立启动；不装 Adyeshach，不跑自动回归，执行 `itest jmh`。要求全部六项均有 ns/op 和 GC 分配 B/op。|

`mixed` 和 `player` 加载官方 Adyeshach，任何 FAIL、NA、链接异常、顺序或计数不符均失败。`mixed` 验证的是运行中禁用和撤销，不等同于重载旧插件、卸载 ClassLoader 或 GC 成功。实际 `Enabling` 顺序从 Paper 日志读取，不以文件名推断。双后端默认为 JVMTI、Instrumentation，单独复查用 `--backend jvmti` 或 `--backend instrumentation`。

## 准备

在 Incision-Test 仓库根目录执行，需要 JDK 21、Node、Python 3.12+、Git。模板必须含单份 Paper JAR、已接受的 EULA、离线模式和需要的缓存；玩家矩阵从模板 `node_modules` 取 Mineflayer。隔离目录绑定本机，使用新世界、不复制旧插件和 TabooLib 缓存。预先将两个完整版本发布到本机 Maven 仓库，确保服务器 JVM 和 Gradle 使用相同用户。只在已授权的测试主机执行。

```sh
export JAVA_HOME="$HOME/.local/share/mise/installs/java/21"
export JAVA_BIN="$JAVA_HOME/bin/java"
F="${INCISION_FIXTURES:?请先指定包含测试依赖的夹具目录}"
# 从框架提交 6f792e4 执行 ./gradlew publishToMavenLocal -PdevLocal -Pversion=6.5.2
V=6.5.2-6f792e4-local-dev
./gradlew build -PtaboolibVersion="$V" -PthirdFirst=false
cp bridge-third/build/libs/bridge-third-1.0.0.jar "$F/third-last.jar"
./gradlew :bridge-third:clean :bridge-third:build -PtaboolibVersion="$V" -PthirdFirst=true
cp bridge-third/build/libs/bridge-third-1.0.0.jar "$F/third-first.jar"
```

只有第三插件的描述符不同：`third-last` 软依赖 Main，而 Main 软依赖 Peer，`third-first` 声明 `loadbefore: [Incision-Bridge-Peer]`。历史 Peer 不改包、不改版本、不改顺序元数据。默认使用 `../test-service/incision-1.21.11/plugins/Incision-Bridge-Peer-1.0.0.jar`，其内嵌版本是 `6.5.0-960ed04-local-dev`，SHA-256 为 `0f1e1e9139769ce715cd75b402462af4b5255cf79edabc9ddb76e4814191f336`。这是现场留存的旧二进制，不声称编译自 `ec445348`。`ady-i4` 里的 Peer 声明 `6.5.1-ec44534-local-dev`，不可作为该历史夹具。

没有留存 JAR 时，可在下一节的 `before` 工程构建后通过 `--peer "$F/jmh-pair/before/bridge-peer/build/libs/bridge-peer-1.0.0.jar"` 显式指定。它属于用历史源码和旧依赖重新构建的夹具，应固定摘要后重复使用，不能标作留存原包。默认官方 Adyeshach 路径为 `$F/ady-i4/plugins/Adyeshach.jar`，可用 `--adyeshach` 覆盖。`--fixtures` 替换夹具根，`--server` 替换模板；`--port` 为起始端口，各节点顺次加一。输出目录必须不存在。

```sh
python3 scripts/runtime-matrix.py mixed "$F/mixed-final" --fixtures "$F" --port 25660
python3 scripts/runtime-matrix.py player "$F/player-final" --fixtures "$F" --port 25670
```

每组保留 `inputs.json`（插件声明版本、SHA-256）和 `status.json`（进程退出码）。各节点的 `artifacts.json` 记录已部署插件和实际下载模块摘要、启用顺序及汇总。`loaded-classes.log` 用 JDK 21 类加载日志核实 `TheatreDispatcher` 来源；若旧插件实际在另一份旧核内运行，不接受为新核 ABI 测试通过。`player-full.log` 保留玩家原始回执，`itest-<backend>.log` 保留服务端输出。该检查不代表所有历史 API 已覆盖。

## JMH 独立对照

```sh
python3 scripts/prepare-jmh.py "$F/jmh-pair"
(cd "$F/jmh-pair/before" && ./gradlew build)
(cd "$F/jmh-pair/after" && ./gradlew build)
python3 scripts/runtime-matrix.py jmh "$F/jmh-final" --fixtures "$F" --port 25680
```

准备脚本从 Incision-Test `8cfa6c08f16974b62956a0d22e4ecf5963f5d83f` 解出两份独立源码，均增加相同 JMH `GCProfiler`，仅依赖版本不同：旧 `6.5.0-960ed04-local-dev`，新 `6.5.2-6f792e4-local-dev`。不切分支、不覆盖现有构建，保留 `fixture.json`。提交前的测量使用 `6.5.2-ec44534-local-dev` 工作区产物，复现时以实际模块 SHA-256 和源码版本为准。不要同时运行其他基准或测试服。

两个后端各跑全六项 `baseline`、`lead`、`leadTrail`、`predicateTrue`、`spliceProceed`、`siteInvoke`。单线程，预热 3×500ms，测量 7×500ms，`forks=0` 保证实际织入。每节点保留 `plugins/Incision-Test/jmh/<backend>.json`，比较脚本验证版本、JVM 参数、轮次、单位和项目完整性，生成 `comparison.md`。也可在已有成功结果上重跑 `node scripts/compare-jmh.mjs "$F/jmh-final"`。`gc.alloc.rate.norm` 为规范化分配量，不是存活对象或泄漏大小；后台线程、JIT 和 GC 会影响读数，单轮结果不能证明统计显著性。此前没有 GCProfiler 的 JSON 不能替代这组数据。
