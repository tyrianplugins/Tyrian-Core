// Usage: node engine-test.mjs <console pipe> <server log>
// BuDly with its engine and the neural network, against honest clients and a cheater. The players are known from test.mjs.
import fs from 'node:fs'
import mineflayer from 'mineflayer'
import vec3 from 'vec3'

const { Vec3 } = vec3
const [pipe, log] = process.argv.slice(2)
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const command = async text => { fs.appendFileSync(pipe, text + '\n'); await sleep(400) }
const failures = []
const check = (name, ok, detail = '') => { console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail === '' ? '' : ` (${detail})`}`); if (!ok) failures.push(name) }
const until = async (condition, ms) => { for (const end = Date.now() + ms; Date.now() < end; await sleep(100)) if (condition()) return true; return condition() }

const accused = name => fs.readFileSync(log, 'utf8').split('\n').filter(line => line.includes(`BuDly: ${name} failed`)).map(line => line.replace(/.*failed /, '').slice(0, 90))
const details = name => { // every single failure, also those below the alert limit
  const count = {}
  if (fs.existsSync('logs/tyrian-budly.log')) for (const line of fs.readFileSync('logs/tyrian-budly.log', 'utf8').split('\n').slice(skipped)) {
    const match = line.match(/^\S+ (\S+) (\S+) #(\d+): (\S+)/)
    if (match && match[1] === name) count[`${match[2]}/${match[4]}`] = Math.max(count[`${match[2]}/${match[4]}`] ?? 0, Number(match[3]))
  }
  return JSON.stringify(count)
}
const skipped = fs.existsSync('logs/tyrian-budly.log') ? fs.readFileSync('logs/tyrian-budly.log', 'utf8').split('\n').length - 1 : 0
const caught = (what, ms = 4000) => until(() => accused('Mallory').some(line => line.startsWith(what)), ms)

async function join (username) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25565, version: '1.21.11', auth: 'offline', username })
  bot.on('error', error => console.log(username, 'error', error.message))
  bot.on('kicked', reason => console.log(username, 'kicked', JSON.stringify(reason).slice(0, 300)))
  bot._client.prependListener('entity_velocity', packet => { const { x, y, z } = packet.velocity; packet.velocity = { x: x * 8000, y: y * 8000, z: z * 8000 } })
  let spawned = false
  bot.once('spawn', () => { spawned = true })
  // Real clients tell which keys are pressed, mineflayer only does so for sneaking.
  const pressed = () => { const c = bot.controlState; return { forward: c.forward, backward: c.back, left: c.left, right: c.right, jump: c.jump, shift: c.sneak, sprint: c.sprint } }
  let sent = JSON.stringify({ forward: false, backward: false, left: false, right: false, jump: false, shift: false, sprint: false })
  const write = bot._client.write
  bot._client.write = function (name, data) {
    if (['position', 'position_look', 'look', 'flying', 'tick_end'].includes(name) && bot.controlState && JSON.stringify(pressed()) !== sent) {
      sent = JSON.stringify(pressed())
      write.call(this, 'player_input', { inputs: pressed() })
    }
    return write.call(this, name, data)
  }
  check(`${username} is in`, await until(() => spawned, 20000))
  return bot
}

await command('budly alert')
await command('fill 40 -61 40 140 -61 80 minecraft:stone')
await command('fill 40 -60 40 140 -50 80 minecraft:air')
const alice = await join('Alice')
const bob = await join('Bob')
const mallory = await join('Mallory')
await command('gamemode survival @a')
await command('effect clear @a')

// ---- honest ----
await command('tp Alice 42.5 -60 45.5 -90 0'); await command('tp Bob 42.5 -60 55.5 -90 0'); await command('tp Mallory 100.5 -60 75.5'); await sleep(3000)
for (const bot of [alice, bob]) { await bot.look(-Math.PI / 2, 0, true); bot.setControlState('forward', true) }
await sleep(4000)
for (const bot of [alice, bob]) { bot.setControlState('sprint', true); bot.setControlState('jump', true) }
await sleep(6000)
for (const bot of [alice, bob]) bot.clearControlStates()
await sleep(1000)
console.log(fs.readFileSync('logs/tyrian-budly.log', 'utf8').split('\n').slice(skipped).filter(line => / (Alice|Bob) /.test(line)).slice(0, 14).join('\n'))
console.log('honest walking', alice.entity.position.x.toFixed(1), details('Alice'), details('Bob'))
check('honest walking: no alert', alice.entity.position.x > 70 && accused('Alice').length === 0 && accused('Bob').length === 0, `${accused('Alice')} ${accused('Bob')}`)

// ---- honest, in a 1.8 fight: knockback, and blocking with the sword ----
await command('give Alice minecraft:diamond_sword'); await command('tp Alice 60.5 -60 50.5 0 0'); await command('tp Bob 60.5 -60 52.5 180 0'); await sleep(1500)
await alice.equip(alice.inventory.items().find(item => item.name === 'diamond_sword'), 'hand')
for (let i = 0; i < 16; i++) {
  if (i === 8) alice.activateItem()
  const target = bob.players.Alice.entity
  if (target.position.distanceTo(bob.entity.position) > 2.6) { await command('tp Alice 60.5 -60 50.5 0 0'); await sleep(900) } // an honest player cannot hit further either
  await bob.lookAt(target.position.offset(0, 1.2, 0), true); bob.attack(target)
  await sleep(900)
  if (i % 4 === 3) await command('effect give Alice minecraft:instant_health 1 5')
}
alice.deactivateItem()
await command('budly Alice')
console.log('honest fight', details('Alice'), details('Bob'))
check('honest fight: no alert', accused('Alice').length === 0 && accused('Bob').length === 0, `${accused('Alice')} ${accused('Bob')}`)

// ---- cheats, only reported ----
mallory.physicsEnabled = false
let everyTick = () => {}
const write = mallory._client.write
mallory._client.write = function (name, data) { if (name === 'tick_end') everyTick(); return write.call(this, name, data) }
const cheat = async (seconds, action) => { let i = 0; everyTick = () => action(i++); await sleep(seconds * 1000); everyTick = () => {} }
const place = async text => { await command(`tp Mallory ${text}`); await sleep(1500) }
const me = () => mallory.entity

for (let i = 0; i < 4; i++) {
  await place('60.5 -60 50.5')
  await cheat(2.5, tick => { me().onGround = false; me().position = me().position.offset(0, tick < 10 ? 0.3 : 0, 0) })
}
check('engine: fly', await caught('movement'), details('Mallory'))
await place('60.5 -60 50.5')
await cheat(4, tick => { me().onGround = true; me().position = me().position.offset(tick % 80 < 40 ? 0.32 : -0.32, 0, 0) })
console.log('engine: slightly too fast', details('Mallory'))

await command('give Mallory minecraft:diamond_sword'); await place('60.5 -60 50.5'); await sleep(500)
await mallory.equip(mallory.inventory.items().find(item => item.name === 'diamond_sword'), 'hand')
mallory.physicsEnabled = true; await mallory.look(-Math.PI / 2, 0, true); mallory.setControlState('forward', true); await sleep(500)
mallory.activateItem(); await sleep(4000); mallory.deactivateItem(); mallory.clearControlStates(); mallory.physicsEnabled = false
check('engine: walks at full speed while blocking', /NoSlow/.test(details('Mallory')), details('Mallory'))

await command('tp Bob 60.5 -60 53.9 180 0'); await place('60.5 -60 50.5 0 0'); await command('attribute Bob minecraft:knockback_resistance base set 1')
for (let i = 0; i < 6; i++) {
  await mallory.lookAt(mallory.players.Bob.entity.position.offset(0, 1.5, 0), true); mallory.attack(mallory.players.Bob.entity); await sleep(600)
}
check('engine: reach of 3.1 blocks', await caught('reach') || /reach|hitbox/.test(details('Mallory')), details('Mallory'))

await place('60.5 -60 50.5 0 0'); await command('tp Alice 60.5 -60 52.5 180 0'); await sleep(1500)
await command('effect give Mallory minecraft:resistance 30 4 true'); await command('clear Alice')
for (let i = 0; i < 8; i++) { // Mallory takes no knockback, because the physics are off
  await alice.lookAt(alice.players.Mallory.entity.position.offset(0, 1.2, 0), true); alice.attack(alice.players.Mallory.entity); await sleep(700)
}
check('engine: no knockback', await caught('knockback'), details('Mallory'))

// ---- the network: a perfect aim at somebody who runs in circles ----
await command('effect give @a minecraft:resistance 60 4 true')
await command('tp Bob 80.5 -60 62.5'); await place('80.5 -60 60.5')
bob.setControlState('forward', true); bob.setControlState('sprint', true)
let turn = 0
const circling = setInterval(() => { turn += 0.16 + 0.1 * Math.sin(turn * 3); bob.look(turn, 0, true) }, 50)
await cheat(24, tick => {
  const target = mallory.players.Bob?.entity
  if (!target) return
  const from = me().position
  const gap = target.position.minus(from)
  const flat = Math.hypot(gap.x, gap.z)
  if (flat > 2.6) me().position = from.offset(gap.x / flat * 0.2, 0, gap.z / flat * 0.2)
  const want = Math.atan2(-gap.x, -gap.z)
  me().yaw += (((want - me().yaw + Math.PI) % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI) - Math.PI
  me().pitch += (Math.atan2(target.position.y + 0.9 - from.y - 1.62, flat) - me().pitch)
  mallory.look(me().yaw, me().pitch, true)
  if (tick % 11 === 0) mallory.attack(target)
})
clearInterval(circling); bob.clearControlStates()
await command('budly Mallory')
check('network: aimbot', await caught('ai-aim'), `${fs.readFileSync(log, 'utf8').split('\n').filter(line => / AI: /.test(line)).pop()?.slice(0, 160)}`)

// ---- cheats, stopped ----
await command('budly stop')
await place('60.5 -60 50.5')
await cheat(3, tick => { me().onGround = false; me().position = me().position.offset(0, 0.3, 0) })
await sleep(500)
const height = alice.players.Mallory?.entity?.position.y
check('stop: a flying cheater is pulled back', height !== undefined && height < -57, `${height}`)
await command('budly')
console.log('honest at the end', details('Alice'), details('Bob'))
check('honest players: no alert', accused('Alice').length === 0 && accused('Bob').length === 0, `${accused('Alice')} ${accused('Bob')}`)

for (const bot of [alice, bob, mallory]) bot.quit()
console.log(failures.length ? `FAILED: ${failures.join(', ')}` : 'ALL ENGINE TESTS PASSED')
process.exit(failures.length ? 1 : 0)
