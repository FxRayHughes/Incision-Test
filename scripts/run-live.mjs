// Incision-Test 实机回归驱动（macOS / Linux）。
//
// 流程：复制两个插件 → 启动 Paper → 等待插件自动全量回归输出“结果:” →
// Mineflayer 模拟玩家进服、获取 OP、以玩家身份执行 /itest 命令（覆盖玩家线程触发路径）→
// 收集玩家侧收到的结果行 → 关服并输出汇总。退出码非 0 表示存在 FAIL 或流程失败。
//
// 用法：
//   node scripts/run-live.mjs --server <模板> --isolate <不存在的新目录> [--port 25575] [--backend jvmti|instrumentation] [--player-cases a,b,c]
// 不传 --isolate 则沿用原地部署方式，会清缓存、覆盖测试插件和 ops.json，仅限专用测试服。
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { createInterface } from 'node:readline'
import { createHash } from 'node:crypto'
import { validateJmh } from './validate-jmh.mjs'

const args = Object.fromEntries(process.argv.slice(2).reduce((acc, cur, i, arr) => {
  if (cur.startsWith('--')) acc.push([cur.slice(2), arr[i + 1]])
  return acc
}, []))

const projectRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const template = fs.realpathSync(args.server ?? '../test-service/incision-1.21.11')
if ('isolate' in args && (!args.isolate || args.isolate.startsWith('--'))) throw new Error('--isolate 需要指定新目录')
const serverDir = args.isolate ? path.resolve(args.isolate) : template
const backend = args.backend ?? 'jvmti'
if (!['jvmti', 'instrumentation'].includes(backend)) throw new Error(`unknown backend: ${backend}`)
const java = args.java ?? process.env.JAVA_BIN ?? 'java'
const timeoutMs = Number(args.timeout ?? 8 * 60) * 1000
const playerCases = (args['player-cases'] ?? '').split(',').map(s => s.trim()).filter(Boolean)
const playerAll = args['player-cases'] === 'all'
const jmhOnly = args.jmh === 'only'
if ((args.third || args.peer || args.project || playerAll || jmhOnly) && !args.isolate) throw new Error('矩阵只允许使用 --isolate')
if (jmhOnly && (args.adyeshach || args.third || playerCases.length)) throw new Error('JMH 独立进程不可混装')
if (args.third && !['third-first', 'peer-first'].includes(args.order)) throw new Error('请指定 --order third-first|peer-first')
const expected = Number(args['expected-total'] ?? (args.third ? 393 : 392))
const sourceRoot = path.resolve(args.project ?? projectRoot)
const port = Number(args.port ?? readProp('server-port') ?? 25565)
if (!Number.isInteger(port) || port < 1 || port > 65535 || (args.port && !args.isolate)) throw new Error('--port 仅适用于隔离目录，范围 1..65535')
const username = 'IncisionBot'
const paper = fs.readdirSync(template).filter(f => /^paper-.*\.jar$/.test(f))
if (paper.length !== 1) throw new Error('模板中必须恰有一个 paper-*.jar')

// 只在需要玩家时从模板加载，不复制 node_modules。
const require = createRequire(path.join(template, 'package.json'))
const mineflayer = playerCases.length ? require('mineflayer') : null

if (args.isolate) {
  const destination = path.join(fs.realpathSync(path.dirname(serverDir)), path.basename(serverDir))
  if (destination.startsWith(template + path.sep)) throw new Error('隔离目录不能位于模板内')
  fs.mkdirSync(serverDir) // 已存在则拒绝，避免误清理已有测试服
  for (const name of [paper[0], 'eula.txt', 'versions', 'libraries', 'cache', 'config', 'spigot.yml', 'bukkit.yml']) {
    const source = path.join(template, name)
    if (!fs.existsSync(source)) continue
    fs.cpSync(source, path.join(serverDir, name), { recursive: true, filter: file => {
      const rel = path.relative(template, file).split(path.sep).join('/')
      return !fs.lstatSync(file).isSymbolicLink() && rel !== 'cache/taboolib' && rel !== 'libraries/io/izzel/taboolib'
    } })
  }
  const properties = fs.readFileSync(path.join(template, 'server.properties'), 'utf8')
  fs.writeFileSync(path.join(serverDir, 'server.properties'), properties +
    `\nserver-ip=127.0.0.1\nserver-port=${port}\nlevel-name=itest-world\nenable-query=false\nenable-rcon=false\nmanagement-server-enabled=false\n`)
}

function readProp(key) {
  const file = path.join(template, 'server.properties')
  if (!fs.existsSync(file)) return null
  const line = fs.readFileSync(file, 'utf8').split('\n').find(l => l.startsWith(key + '='))
  return line?.split('=')[1]?.trim()
}

const strip = s => s.replace(/\u001b\[[0-9;]*m/g, '').replace(/§./g, '')

// 1. 部署插件；清除共享运行时与 local-dev 模块缓存，保证使用本次构建产物
const pluginsDir = path.join(serverDir, 'plugins')
fs.mkdirSync(pluginsDir, { recursive: true })
if (args.adyeshach) {
  if (!args.isolate) throw new Error('--adyeshach 只用于隔离测试服')
  fs.copyFileSync(args.adyeshach, path.join(pluginsDir, 'Adyeshach.jar'), fs.constants.COPYFILE_EXCL)
}
const digest = file => createHash('sha256').update(fs.readFileSync(file)).digest('hex')
const artifacts = {}
function deploy(file, name) {
  const dst = path.join(pluginsDir, name)
  fs.copyFileSync(file, dst)
  artifacts[name] = { source: path.resolve(file), sha256: digest(dst) }
  if (digest(file) !== artifacts[name].sha256) throw new Error(`JAR 校验失败: ${name}`)
}
deploy(path.join(sourceRoot, 'build/libs/Incision-Test-1.0.0.jar'), 'Incision-Test-1.0.0.jar')
deploy(args.peer ?? path.join(sourceRoot, 'bridge-peer/build/libs/bridge-peer-1.0.0.jar'), 'Incision-Bridge-Peer-1.0.0.jar')
if (args.third) deploy(args.third, 'Incision-Bridge-Third-1.0.0.jar')
if (args.adyeshach) artifacts.Adyeshach = { source: path.resolve(args.adyeshach), sha256: digest(args.adyeshach) }
fs.rmSync(path.join(serverDir, 'cache/taboolib'), { recursive: true, force: true })
// local-dev 版本号不变时服务端不会重新拉取，必须清掉旧副本
fs.rmSync(path.join(serverDir, 'libraries/io/izzel/taboolib'), { recursive: true, force: true })
fs.rmSync(path.join(pluginsDir, '.paper-remapped'), { recursive: true, force: true })
fs.writeFileSync(path.join(serverDir, 'ops.json'), JSON.stringify([
  { uuid: offlineUuid(username), name: username, level: 4, bypassesPlayerLimit: false },
], null, 2))

function offlineUuid(name) {
  // Bukkit 离线 UUID：md5("OfflinePlayer:" + name)，version 3
  const crypto = require('node:crypto')
  const h = crypto.createHash('md5').update('OfflinePlayer:' + name).digest()
  h[6] = (h[6] & 0x0f) | 0x30
  h[8] = (h[8] & 0x3f) | 0x80
  const x = h.toString('hex')
  return `${x.slice(0, 8)}-${x.slice(8, 12)}-${x.slice(12, 16)}-${x.slice(16, 20)}-${x.slice(20)}`
}

// 2. 启动服务端
const logFile = path.join(serverDir, `itest-${backend}.log`)
const log = fs.createWriteStream(logFile)
const server = spawn(java, [
  '-Xms512M', '-Xmx1536M', '-Dfile.encoding=UTF-8',
  `-Dtaboolib.incision.backend=${backend}`,
  ...(args.third ? ['-Dincision.test.third=true'] : []),
  ...(args.runtime ? ['-Xlog:class+load=info:file=loaded-classes.log'] : []),
  ...(jmhOnly || playerAll ? ['-Dincision.test.autoRun=false'] : []),
  ...(args.debug ? ['-Dtaboolib.debug=true'] : []),
  '-Djdk.attach.allowAttachSelf=true', '-XX:+EnableDynamicAgentLoading',
  '-Dpaper.disableChannelLimit=true',
  '-jar', paper[0], 'nogui',
], { cwd: serverDir })

const consoleLines = []
let onLine = () => {}
for (const input of [server.stdout, server.stderr]) {
  createInterface({ input, crlfDelay: Infinity }).on('line', raw => {
    const line = strip(raw)
    log.write(line + '\n')
    consoleLines.push(line)
    onLine(line)
  })
}
let stopped = false
let spawnError
server.on('error', error => { spawnError = error })
server.stdin.on('error', error => { if (error.code !== 'EPIPE') console.error(error) })
const closed = new Promise(resolve => server.once('close', (code, signal) => {
  stopped = true
  resolve(spawnError?.message ?? `exit=${code} signal=${signal}`)
}))

const waitFor = (pred, ms, label) => new Promise((resolve, reject) => {
  const hit = consoleLines.find(pred)
  if (hit) return resolve(hit)
  const timer = setTimeout(() => reject(new Error(`timeout waiting for ${label}`)), ms)
  closed.then(reason => { clearTimeout(timer); reject(new Error(`server closed while waiting for ${label}: ${reason}`)) })
  onLine = line => {
    if (pred(line)) { clearTimeout(timer); onLine = () => {}; resolve(line) }
  }
})
const resultPattern = /结果:\s*(\d+) pass\s*\/\s*(\d+) fail\s*\/\s*(\d+) not-applicable\s*\/\s*(\d+) total\s*$/

let exitCode = 0
const summary = []
function checkFull(line, source) {
  const [pass, fail, na, total] = line.match(resultPattern).slice(1).map(Number)
  if (total !== expected || pass + fail + na !== total) throw new Error(`invalid suite totals: ${line}; expected ${expected}`)
  summary.push(`[${source}] ${line.replace(/^.*?结果:/, '结果:')}`)
  if (fail || (args.adyeshach && na !== 0)) exitCode = 1
}
try {
  await waitFor(l => /Done \(\d/.test(l), timeoutMs, 'server Done')
  if (args.third) {
    const order = consoleLines.map(l => l.match(/Enabling (Incision-(?:Test|Bridge-Peer|Bridge-Third)) v/)?.[1]).filter(Boolean)
    const required = ['Incision-Bridge-Peer', 'Incision-Test']
    if (args.order === 'peer-first') required.push('Incision-Bridge-Third')
    else required.unshift('Incision-Bridge-Third')
    if (order.join() !== required.join()) throw new Error(`实际启用顺序 ${order}，预期 ${required}`)
    summary.push(`[order] ${order.join(' -> ')}`)
  }
  if (!playerAll && !jmhOnly) {
    const consoleResult = await waitFor(l => resultPattern.test(l) && /\[IncisionTest:full\]/.test(l), timeoutMs, 'console full-suite result')
    checkFull(consoleResult, 'console')
  } else {
    await waitFor(l => l.includes('auto-run disabled'), timeoutMs, 'isolated suite')
  }
  const consoleFails = consoleLines.filter(l => /\bFAIL\b/.test(l) && !/fail \//.test(l))

  if ((args.jmh === 'true' || jmhOnly) && !exitCode) {
    server.stdin.write('itest jmh\n')
    const end = await waitFor(l => /JMH-(END|FAILED) backend=/.test(l), timeoutMs, 'JMH')
    summary.push(end)
    if (!end.includes(`JMH-END backend=${backend} benchmarks=6 `)) throw new Error('JMH 没有完整执行 6 个基准')
    validateJmh(path.join(serverDir, 'plugins/Incision-Test/jmh', `${backend}.json`))
  }

  // 3. 模拟玩家：进服后以玩家身份执行指定用例
  if (playerCases.length) {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline' })
    const playerLines = []
    bot.on('messagestr', m => playerLines.push(strip(m)))
    bot.on('kicked', r => console.error('[bot] kicked:', r))
    bot.on('error', e => console.error('[bot] error:', e.message))
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('bot spawn timeout')), 60_000)
      bot.once('spawn', () => { clearTimeout(timer); resolve() })
    })
    summary.push(`[bot] ${username} 已进服`)
    await new Promise(r => setTimeout(r, 1500))
    for (const name of playerCases) {
      const before = playerLines.length
      bot.chat(playerAll ? '/itest all' : `/itest run ${name}`)
      const deadline = Date.now() + (playerAll ? timeoutMs : 30_000)
      while (Date.now() < deadline && !playerLines.slice(before).some(l => resultPattern.test(l))) {
        await new Promise(r => setTimeout(r, 200))
      }
      const out = playerLines.slice(before)
      const res = out.find(l => resultPattern.test(l))
      if (playerAll) {
        fs.writeFileSync(path.join(serverDir, 'player-full.log'), out.join('\n') + '\n')
        if (!res?.includes('[IncisionTest:full]')) throw new Error('缺少玩家全量结果')
        checkFull(res, 'bot')
        const statuses = out.map(l => l.match(/\b(PASS|FAIL|NOT_APPLICABLE)\s+(\S+)\s+\d+ms/)?.[1]).filter(Boolean)
        const counts = ['PASS', 'FAIL', 'NOT_APPLICABLE'].map(tag => statuses.filter(s => s === tag).length)
        if (counts.join() !== res.match(resultPattern).slice(1, 4).join()) throw new Error(`玩家逐项回执不完整: ${counts}`)
        out.filter(l => /FAIL/.test(l)).forEach(l => summary.push(l))
        continue
      }
      const status = out.map(l => l.match(/\b(PASS|FAIL|NOT_APPLICABLE)\s+(\S+)/)).find(m => m?.[2] === name)?.[1]
      summary.push(`[bot] ${name}: ${status ?? '无结果'} ${res ? '(' + res.replace(/^.*?结果:/, '').trim() + ')' : ''}`)
      if (status !== 'PASS' || res?.match(resultPattern)?.slice(1).join() !== '1,0,0,1') {
        exitCode = 1
        out.filter(l => /FAIL|exception/.test(l)).forEach(l => summary.push('    ' + l))
      }
    }
    bot.quit()
  }

  if (consoleFails.length) {
    summary.push('[console] 失败用例:')
    consoleFails.forEach(l => summary.push('    ' + l))
  }
} catch (e) {
  exitCode = 2
  summary.push(`[error] ${e.message}`)
  summary.push(...consoleLines.slice(-40).map(l => '    ' + l))
} finally {
  if (!stopped) server.stdin.end('stop\n')
  const timer = setTimeout(() => server.kill('SIGKILL'), 60_000)
  const reason = await closed
  clearTimeout(timer)
  if (reason !== 'exit=0 signal=null') { exitCode = 2; summary.push(`[error] ${reason}`) }
  await new Promise(resolve => log.end(resolve))
}

if (args.isolate) {
  const root = path.join(serverDir, 'libraries/io/izzel/taboolib/incision')
  const versions = fs.existsSync(root) ? fs.readdirSync(root).filter(v => fs.existsSync(path.join(root, v, `incision-${v}.jar`))) : []
  if (args.runtime && (versions.length !== 1 || versions[0] !== args.runtime)) {
    exitCode = 2
    summary.push(`[error] Incision 实际下载 ${versions}，预期 ${args.runtime}`)
  }
  if (args.runtime) {
    const trace = path.join(serverDir, 'loaded-classes.log')
    const origins = fs.existsSync(trace) ? fs.readFileSync(trace, 'utf8').split('\n')
      .filter(line => line.includes('.incision.runtime.TheatreDispatcher source:')) : []
    summary.push(...origins.map(line => `[class] ${line}`))
    if (!origins.length || !origins.every(line => line.includes(`incision-${args.runtime}`))) {
      exitCode = 2
      summary.push(`[error] 无法确认 TheatreDispatcher 唯一来自 ${args.runtime}，请核查 ${trace}`)
    }
  }
  const modules = versions.map(version => ({ version, sha256: digest(path.join(root, version, `incision-${version}.jar`)) }))
  fs.writeFileSync(path.join(serverDir, 'artifacts.json'), JSON.stringify({ backend, modules, artifacts, summary }, null, 2))
}

// 致命链接错误审计：伴生类 / 桥 / Gate 任何一处断链都会以这些异常出现
const fatal = consoleLines.filter(l => /ClassFormatError|VerifyError|LinkageError|NoClassDefFoundError|NoSuchMethodError|Duplicate method name/.test(l))
if (fatal.length) {
  exitCode = exitCode || 1
  summary.push('[audit] 致命链接错误:')
  fatal.slice(0, 20).forEach(l => summary.push('    ' + l))
}

console.log(`\n===== Incision-Test live (${backend}) =====`)
summary.forEach(l => console.log(l))
console.log(`log: ${logFile}`)
process.exit(exitCode)
