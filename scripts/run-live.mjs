// Incision-Test 实机回归驱动（macOS / Linux）。
//
// 流程：复制两个插件 → 启动 Paper → 等待插件自动全量回归输出“结果:” →
// Mineflayer 模拟玩家进服、获取 OP、以玩家身份执行 /itest 命令（覆盖玩家线程触发路径）→
// 收集玩家侧收到的结果行 → 关服并输出汇总。退出码非 0 表示存在 FAIL 或流程失败。
//
// 用法：
//   node scripts/run-live.mjs --server <服务端目录> [--backend jvmti|instrumentation] [--player-cases a,b,c]
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const args = Object.fromEntries(process.argv.slice(2).reduce((acc, cur, i, arr) => {
  if (cur.startsWith('--')) acc.push([cur.slice(2), arr[i + 1]])
  return acc
}, []))

const projectRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const serverDir = path.resolve(args.server ?? '../test-service/incision-1.21.11')
const backend = args.backend ?? 'jvmti'
const java = args.java ?? process.env.JAVA_BIN ?? 'java'
const timeoutMs = Number(args.timeout ?? 8 * 60) * 1000
const playerCases = (args['player-cases'] ?? '').split(',').map(s => s.trim()).filter(Boolean)
const port = Number(readProp('server-port') ?? 25565)
const username = 'IncisionBot'

// mineflayer 安装在服务端目录，避免污染测试工程
const require = createRequire(path.join(serverDir, 'package.json'))
const mineflayer = require('mineflayer')

function readProp(key) {
  const file = path.join(serverDir, 'server.properties')
  if (!fs.existsSync(file)) return null
  const line = fs.readFileSync(file, 'utf8').split('\n').find(l => l.startsWith(key + '='))
  return line?.split('=')[1]?.trim()
}

const strip = s => s.replace(/\u001b\[[0-9;]*m/g, '').replace(/§./g, '')

// 1. 部署插件；清除共享运行时与 local-dev 模块缓存，保证使用本次构建产物
const pluginsDir = path.join(serverDir, 'plugins')
fs.mkdirSync(pluginsDir, { recursive: true })
fs.copyFileSync(path.join(projectRoot, 'build/libs/Incision-Test-1.0.0.jar'), path.join(pluginsDir, 'Incision-Test-1.0.0.jar'))
fs.copyFileSync(path.join(projectRoot, 'bridge-peer/build/libs/bridge-peer-1.0.0.jar'), path.join(pluginsDir, 'Incision-Bridge-Peer-1.0.0.jar'))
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
  ...(args.debug ? ['-Dtaboolib.debug=true'] : []),
  '-Djdk.attach.allowAttachSelf=true', '-XX:+EnableDynamicAgentLoading',
  '-Dpaper.disableChannelLimit=true',
  '-jar', fs.readdirSync(serverDir).find(f => /^paper-.*\.jar$/.test(f)), 'nogui',
], { cwd: serverDir })

const consoleLines = []
let onLine = () => {}
const feed = chunk => {
  for (const raw of chunk.toString().split('\n')) {
    if (!raw) continue
    const line = strip(raw)
    log.write(line + '\n')
    consoleLines.push(line)
    onLine(line)
  }
}
server.stdout.on('data', feed)
server.stderr.on('data', feed)

const waitFor = (pred, ms, label) => new Promise((resolve, reject) => {
  const hit = consoleLines.find(pred)
  if (hit) return resolve(hit)
  const timer = setTimeout(() => reject(new Error(`timeout waiting for ${label}`)), ms)
  const prev = onLine
  onLine = line => {
    prev(line)
    if (pred(line)) { clearTimeout(timer); onLine = prev; resolve(line) }
  }
})
const send = cmd => server.stdin.write(cmd + '\n')

let exitCode = 0
const summary = []
try {
  await waitFor(l => /Done \(\d/.test(l), timeoutMs, 'server Done')
  const consoleResult = await waitFor(l => /结果: \d+ pass/.test(l), timeoutMs, 'console full-suite result')
  summary.push(`[console] ${consoleResult.replace(/^.*?结果:/, '结果:')}`)
  const consoleFails = consoleLines.filter(l => /\bFAIL\b/.test(l) && !/fail \//.test(l))
  if (!/ 0 fail/.test(consoleResult)) exitCode = 1

  // 3. 模拟玩家：进服后以玩家身份执行指定用例
  if (playerCases.length) {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline' })
    const playerLines = []
    bot.on('messagestr', m => playerLines.push(strip(m)))
    bot.on('kicked', r => console.error('[bot] kicked:', r))
    bot.on('error', e => console.error('[bot] error:', e.message))
    await new Promise((resolve, reject) => {
      bot.once('spawn', resolve)
      setTimeout(() => reject(new Error('bot spawn timeout')), 60_000)
    })
    summary.push(`[bot] ${username} 已进服`)
    await new Promise(r => setTimeout(r, 1500))
    for (const name of playerCases) {
      const before = playerLines.length
      bot.chat(`/itest run ${name}`)
      const deadline = Date.now() + 30_000
      while (Date.now() < deadline && !playerLines.slice(before).some(l => /结果: \d+ pass/.test(l))) {
        await new Promise(r => setTimeout(r, 200))
      }
      const out = playerLines.slice(before)
      const res = out.find(l => /结果: \d+ pass/.test(l))
      const status = out.find(l => new RegExp(`(PASS|FAIL|NOT_APPLICABLE)\\s+${name}\\b`).test(l))
      summary.push(`[bot] ${name}: ${status ? status.split(/\s+/)[0] : '无结果'} ${res ? '(' + res.replace(/^.*?结果:/, '').trim() + ')' : ''}`)
      if (!res || !/ 0 fail/.test(res)) {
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
  send('stop')
  await new Promise(r => { server.once('exit', r); setTimeout(() => { server.kill('SIGKILL'); r() }, 60_000) })
  log.end()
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
