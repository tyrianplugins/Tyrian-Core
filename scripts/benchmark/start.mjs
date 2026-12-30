// Usage: node start.mjs <tyrian.jar> <purpur.jar> <java 21 home> <java 25 home>
// How long a start takes and how much memory the whole process needs afterwards, with one player in the world.
import fs from 'node:fs'
import path from 'node:path'
import { spawn, execFileSync } from 'node:child_process'
import mineflayer from 'mineflayer'

const [tyrian, purpur, java21, java25] = process.argv.slice(2).map(file => path.resolve(file))
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const median = list => [...list].sort((a, b) => a - b)[Math.floor(list.length / 2)]
const AIKAR = '-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 -XX:SurvivorRatio=32 -XX:MaxTenuringThreshold=1 -XX:+PerfDisableSharedMem -XX:+UseStringDeduplication'.split(' ')
const LEAN = ['-XX:+UseG1GC', '-XX:MaxGCPauseMillis=100', '-XX:+UseStringDeduplication', '-XX:G1PeriodicGCInterval=60000', '-XX:MinHeapFreeRatio=10', '-XX:MaxHeapFreeRatio=25', '-XX:ReservedCodeCacheSize=160M']
const CDS = ['-XX:+AutoCreateSharedArchive', '-XX:SharedArchiveFile=.tyrian-start-cache.jsa']
const ARENAS = { MALLOC_ARENA_MAX: '2' }

const BASE = ['-Xms512M', '-Xmx3G', ...LEAN]
const COMPACT = '-XX:+UseCompactObjectHeaders'
const VARIANTS = [
  { name: 'Java 25, normal', jar: tyrian, java: java25, flags: [...BASE, COMPACT], env: ARENAS },
  { name: 'Java 25, start cache (CDS)', jar: tyrian, java: java25, flags: [...BASE, COMPACT], direct: true, env: ARENAS, train: CDS, use: CDS },
  { name: 'Java 25, start cache (AOT)', jar: tyrian, java: java25, flags: [...BASE, COMPACT], direct: true, env: ARENAS, train: ['-XX:AOTCacheOutput=start.aot'], use: ['-XX:AOTCache=start.aot'] },
  { name: 'Java 21, normal', jar: tyrian, java: java21, flags: BASE, env: ARENAS },
  { name: 'Java 21, start cache (CDS)', jar: tyrian, java: java21, flags: BASE, direct: true, env: ARENAS, train: CDS, use: CDS }
]

const inJar = (jar, file) => execFileSync('unzip', ['-p', jar, `META-INF/${file}`]).toString().trim()

function classpath (jar) {
  const files = (list, folder) => inJar(jar, list).split('\n').map(line => `${folder}/${line.split('\t')[2].trim()}`)
  return [...files('versions.list', 'versions'), ...files('libraries.list', 'libraries')].join(':')
}

async function run (variant, folder, deep) {
  const start = Date.now()
  const target = variant.direct ? ['-cp', classpath(variant.jar), inJar(variant.jar, 'main-class')] : ['-jar', variant.jar]
  const child = spawn(path.join(variant.java, 'bin/java'), [...variant.flags, '-Dcom.mojang.eula.agree=true', ...target, '--nogui'], { cwd: folder, env: { ...process.env, ...variant.env } })
  let output = ''
  const timeline = []
  const listen = data => { output += data; for (const line of data.toString().split('\n')) if (line.trim()) timeline.push(`${((Date.now() - start) / 1000).toFixed(1)} ${line.slice(0, 160)}`) }
  child.stdout.on('data', listen); child.stderr.on('data', listen)
  const exited = new Promise(resolve => child.on('exit', resolve))
  while (!output.includes('Done (')) {
    if (child.exitCode !== null || Date.now() - start > 300000) throw new Error(output.slice(-3000))
    await sleep(20)
  }
  const result = { seconds: (Date.now() - start) / 1000 }
  if (deep) {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25565, version: '1.21.11', auth: 'offline', username: 'Bench', physicsEnabled: false, viewDistance: 12 })
    bot.on('error', error => console.log(error.message))
    await sleep(90000)
    const rss = () => Number(fs.readFileSync(`/proc/${child.pid}/status`, 'utf8').match(/VmRSS:\s+(\d+)/)[1]) / 1024
    result.rss = rss()
    const jcmd = (...args) => execFileSync(path.join(variant.java, 'bin/jcmd'), [String(child.pid), ...args], { maxBuffer: 2 ** 28 }).toString()
    const histogram = jcmd('GC.class_histogram')
    result.live = Number(histogram.match(/Total\s+\d+\s+(\d+)/)[1]) / 1048576
    if (variant.detail) {
      console.log(histogram.split('\n').slice(0, 60).join('\n'))
      console.log(timeline.join('\n'))
    }
    bot.quit()
  }
  child.stdin.write('stop\n')
  const stop = Date.now()
  await exited
  result.stop = (Date.now() - stop) / 1000
  if (variant.direct && !deep) console.log(timeline.filter(line => /warn|error|exception/i.test(line)).slice(0, 8).join('\n'))
  return result
}

const lines = ['| Server | Start | Memory of the process | Live data | Stop |', '|---|---|---|---|---|']
for (const [index, variant] of VARIANTS.entries()) {
  const folder = path.resolve(`start-${index}`)
  fs.mkdirSync(folder, { recursive: true })
  fs.writeFileSync(path.join(folder, 'server.properties'), 'online-mode=false\nserver-ip=127.0.0.1\nlevel-seed=tyrian\nview-distance=10\nsimulation-distance=10\n')
  if (variant.jar === tyrian) fs.writeFileSync(path.join(folder, 'tyrian.yml'), 'antibot:\n  enabled: false\n')
  if (process.env.PLUGINS) fs.cpSync(process.env.PLUGINS, path.join(folder, 'plugins'), { recursive: true })
  try {
    const first = await run({ ...variant, direct: false }, folder) // unpacks everything and creates the world
    if (variant.train) {
      const trained = await run({ ...variant, flags: [...variant.flags, ...variant.train] }, folder)
      console.log(variant.name, 'training', JSON.stringify(trained), fs.readdirSync(folder).filter(file => /jsa|aot/.test(file)).map(file => `${file} ${fs.statSync(path.join(folder, file)).size / 1048576} MB`))
      variant.flags = [...variant.flags, ...variant.use]
    }
    const times = []
    for (let i = 0; i < 3; i++) times.push((await run(variant, folder)).seconds)
    const deep = await run(variant, folder, true)
    lines.push(`| ${variant.name} | ${median(times).toFixed(1)} s (first ${first.seconds.toFixed(0)} s) | ${deep.rss.toFixed(0)} MB | ${deep.live.toFixed(0)} MB | ${deep.stop.toFixed(1)} s |`)
  } catch (error) {
    console.log(error)
    lines.push(`| ${variant.name} | failed | | | |`)
  }
  console.log(lines.at(-1))
  fs.rmSync(folder, { recursive: true, force: true })
}
fs.writeFileSync('benchmark.md', lines.join('\n') + '\n')
console.log(lines.join('\n'))
