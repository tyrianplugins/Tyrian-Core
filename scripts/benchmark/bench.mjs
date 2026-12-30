// Usage: node bench.mjs <tyrian.jar> <purpur.jar> <java 21 home> <java 25 home>
// With PROFILE=1 it runs only Tyrian and prints where the main thread spends its time.
// Same world and seed, same four players, same 1200 mobs. Prints a Markdown table.
import fs from 'node:fs'
import path from 'node:path'
import { spawn, execFileSync } from 'node:child_process'
import mineflayer from 'mineflayer'

const [tyrian, purpur, java21, java25] = process.argv.slice(2).map(file => path.resolve(file))
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const PLAYERS = [[0, 0], [320, 0], [0, 320], [320, 320]]
const MOBS_PER_PLAYER = 300

const SCRIPT = '-Xms512M -Xmx4G -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=25 -XX:G1PeriodicGCInterval=60000 -XX:+UseG1GC -XX:MaxGCPauseMillis=100 -XX:+UseStringDeduplication -XX:ReservedCodeCacheSize=160M'.split(' ')

const quiet = (extra = '') => `antibot:\n  enabled: false\n${extra}`
const with_ = (...flags) => ['-Xmx4G', '-XX:+UseG1GC', '-XX:ReservedCodeCacheSize=160M', '-XX:+UseStringDeduplication', '-XX:G1PeriodicGCInterval=60000', ...flags]
const T = { jar: tyrian, java: java21, config: quiet(), script: true }
const VARIANTS = [
  { ...T, name: 'Reference, 4 GB at once', script: false },
  { ...T, name: 'A: free 40-70 (Java default)', only: with_('-Xms512M') },
  { ...T, name: 'B: free 25-50', only: with_('-Xms512M', '-XX:MinHeapFreeRatio=25', '-XX:MaxHeapFreeRatio=50') },
  { ...T, name: 'C: free 40-60, young at least 15%', only: with_('-Xms512M', '-XX:MinHeapFreeRatio=40', '-XX:MaxHeapFreeRatio=60', '-XX:+UnlockExperimentalVMOptions', '-XX:G1NewSizePercent=15') },
  { ...T, name: 'D: free 10-25, young at least 20%', only: with_('-Xms512M', '-XX:MinHeapFreeRatio=10', '-XX:MaxHeapFreeRatio=25', '-XX:+UnlockExperimentalVMOptions', '-XX:G1NewSizePercent=20') },
  { ...T, name: 'Reference again', script: false }
]

if (process.env.PROFILE) {
  VARIANTS.splice(0, VARIANTS.length, { name: 'Tyrian, default settings', jar: tyrian, java: java21, config: quiet(), flags: ['-XX:StartFlightRecording=settings=profile,filename=../profile.jfr,dumponexit=true'] })
}

/** The same "random" numbers in every run. */
function random (seed) {
  return () => {
    seed = (seed * 1664525 + 1013904223) >>> 0
    return seed / 2 ** 32
  }
}

class Server {
  constructor (variant, folder) {
    this.output = ''
    this.process = spawn(path.join(variant.java, 'bin/java'), [...(variant.only ?? (variant.script ? SCRIPT : ['-Xms4G', '-Xmx4G', '-XX:+UseG1GC'])), ...(variant.flags ?? []), '-Dcom.mojang.eula.agree=true', '-jar', variant.jar, '--nogui'], { cwd: folder, env: { ...process.env, ...(variant.script ? { MALLOC_ARENA_MAX: '2' } : {}) } })
    this.process.stdout.on('data', data => { this.output += data })
    this.process.stderr.on('data', data => { this.output += data })
    this.exited = new Promise(resolve => this.process.on('exit', resolve))
  }

  send (line) { this.process.stdin.write(line + '\n') }

  async wait (pattern, ms = 300000) {
    for (const end = Date.now() + ms; Date.now() < end; await sleep(250)) {
      const match = this.output.match(pattern)
      if (match) return match
      if (this.process.exitCode !== null) break
    }
    throw new Error(`No ${pattern} in:\n${this.output.slice(-3000)}`)
  }

  async ask (line, pattern) {
    this.output = ''
    this.send(line)
    return this.wait(pattern, 15000)
  }

  async stop () { this.send('stop'); await this.exited }
}

async function measure (variant, index) {
  const folder = path.resolve(`bench-${index}`)
  fs.mkdirSync(folder, { recursive: true })
  fs.writeFileSync(path.join(folder, 'server.properties'), 'online-mode=false\nserver-ip=127.0.0.1\nlevel-seed=tyrian\nspawn-protection=0\nview-distance=10\nsimulation-distance=10\n')
  if (variant.config) fs.writeFileSync(path.join(folder, 'tyrian.yml'), variant.config)

  let server = new Server(variant, folder)
  await server.wait(/Done \(/)
  if (variant.optimize) {
    console.log((await server.ask('tyrian optimize apply', /\d+ settings changed/))[0])
    await server.stop()
    server = new Server(variant, folder)
    await server.wait(/Done \(/)
  }
  for (const line of ['gamerule spawn_mobs false', 'gamerule advance_time false', 'gamerule advance_weather false', 'time set midnight', 'kill @e[type=!player]']) server.send(line)

  const bots = []
  for (const [i, [x, z]] of PLAYERS.entries()) {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25565, version: '1.21.11', auth: 'offline', username: `Bench${i}`, physicsEnabled: false, viewDistance: 12 })
    bot.on('error', error => console.log(error.message))
    bot.on('kicked', reason => console.log('kicked', JSON.stringify(reason)))
    await new Promise((resolve, reject) => { bot.once('spawn', resolve); setTimeout(() => reject(new Error('no spawn')), 60000) })
    server.send(`gamemode creative Bench${i}`)
    server.send(`tp Bench${i} ${x} 120 ${z}`)
    bots.push(bot)
  }
  await sleep(60000) // chunks
  PLAYERS.forEach(([x, z], i) => server.send(`execute positioned ${x} 0 ${z} positioned over motion_blocking run tp Bench${i} ~ ~1 ~`))
  const next = random(42)
  const kinds = ['zombie', 'zombie', 'cow', 'sheep', 'villager']
  for (const [x, z] of PLAYERS) {
    for (let i = 0; i < MOBS_PER_PLAYER; i++) {
      const angle = next() * Math.PI * 2
      const distance = 3 + next() * 45
      server.send(`execute positioned ${(x + Math.cos(angle) * distance).toFixed(1)} 0 ${(z + Math.sin(angle) * distance).toFixed(1)} positioned over motion_blocking run summon ${kinds[Math.floor(next() * kinds.length)]} ~ ~ ~ {PersistenceRequired:1b}`)
    }
    await sleep(2000)
  }
  await sleep(100000) // settle, then a full minute that contains nothing but normal ticks

  const times = await server.ask('mspt', /1m:[\s\S]*?([\d.]+)\/[\d.]+\/[\d.]+[^\d]+([\d.]+)\/[\d.]+\/[\d.]+[^\d]+([\d.]+)\/([\d.]+)\/([\d.]+)/)
  const jcmd = path.join(variant.java, 'bin/jcmd')
  const pid = String(server.process.pid)
  const rss = Number(fs.readFileSync(`/proc/${pid}/status`, 'utf8').match(/VmRSS:\s+(\d+)/)[1]) / 1024
  execFileSync(jcmd, [pid, 'GC.run']); await sleep(3000); execFileSync(jcmd, [pid, 'GC.run'])
  const heap = execFileSync(jcmd, [pid, 'GC.heap_info']).toString()
  const seen = bots.map(bot => Object.keys(bot.entities).length).reduce((a, b) => a + b, 0) / bots.length
  const chunks = bots.map(bot => bot.world.getColumns().length).reduce((a, b) => a + b, 0) / bots.length
  const level = variant.jar === tyrian ? (await server.ask('tyrian status', /Load level: (\w+)/))[1] : '-'
  bots.forEach(bot => bot.quit())
  await server.stop()
  fs.rmSync(folder, { recursive: true, force: true })
  return { name: variant.name, mspt: Number(times[3]), worst: Number(times[5]), rss, heap: Number(heap.match(/used (\d+)K/)[1]) / 1024, seen, chunks, level }
}

const lines = ['| Server | Tick time (1 min average) | Slowest tick | Memory of the process | Live data | Entities a player sees | Chunks a player gets | Load level |', '|---|---|---|---|---|---|---|---|']
let failed = false
for (const [index, variant] of VARIANTS.entries()) {
  try {
    const r = await measure(variant, index)
    lines.push(`| ${r.name} | ${r.mspt.toFixed(1)} ms | ${r.worst.toFixed(0)} ms | ${r.rss.toFixed(0)} MB | ${r.heap.toFixed(0)} MB | ${r.seen.toFixed(0)} | ${r.chunks.toFixed(0)} | ${r.level} |`)
  } catch (error) {
    failed = true
    lines.push(`| ${variant.name} | failed | | | | | |`)
    console.log(error)
  }
  console.log(lines.at(-1))
}
if (process.env.PROFILE) {
  const text = execFileSync(path.join(java21, 'bin/jfr'), ['print', '--events', 'jdk.ExecutionSample', '--stack-depth', '64', 'profile.jfr'], { maxBuffer: 2 ** 31 - 1 }).toString()
  const inside = new Map(); const self = new Map(); let samples = 0
  for (const event of text.split('jdk.ExecutionSample {')) {
    if (!event.includes('sampledThread = "Server thread"')) continue
    const frames = (event.split('stackTrace = [')[1] ?? '').split('\n').map(line => line.trim().replace(/\(.*$/, '')).filter(line => /^[a-z].*\.\w+/.test(line))
    if (!frames.some(frame => frame.endsWith('.tickServer'))) continue // waiting between ticks
    samples++
    self.set(frames[0], (self.get(frames[0]) ?? 0) + 1)
    for (const frame of new Set(frames)) inside.set(frame, (inside.get(frame) ?? 0) + 1)
  }
  const table = (title, counts, rows) => lines.push('', `**${title}** (${samples} samples)`, '', '| Share | Method |', '|---|---|',
    ...[...counts].sort((a, b) => b[1] - a[1]).slice(0, rows).map(([name, count]) => `| ${(count * 100 / samples).toFixed(1)}% | \`${name}\` |`))
  table('Including everything it calls', inside, 90)
  table('The method itself', self, 35)
}
fs.writeFileSync('benchmark.md', lines.join('\n') + '\n')
console.log(lines.join('\n'))
process.exit(failed ? 1 : 0)
