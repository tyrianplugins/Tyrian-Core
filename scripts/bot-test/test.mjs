// Usage: node test.mjs <console pipe> <server log>
// Real clients check what unit tests cannot: joining, fighting, building.
import fs from 'node:fs'
import mineflayer from 'mineflayer'
import protocol from 'minecraft-protocol'
import vec3 from 'vec3'

const { Vec3 } = vec3
const [pipe, log] = process.argv.slice(2)
const server = { host: '127.0.0.1', port: 25565, version: '1.21.11', auth: 'offline' }
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const command = async text => { fs.appendFileSync(pipe, text + '\n'); await sleep(400) }
const logged = text => fs.readFileSync(log, 'utf8').includes(text)
const failures = []

function check (name, ok, detail = '') {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail === '' ? '' : ` (${detail})`}`)
  if (!ok) failures.push(name)
}

async function until (condition, ms) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(100)) if (condition()) return true
  return condition()
}

/** Connects without any game logic. Resolves with the kick text, or with 'joined'. */
function knock (username, keep) {
  return new Promise(resolve => {
    const client = protocol.createClient({ ...server, username })
    client.on('error', error => resolve('error ' + error.message))
    client.on('disconnect', packet => resolve(JSON.stringify(packet.reason)))
    client.on('kick_disconnect', packet => resolve(JSON.stringify(packet.reason)))
    client.on('login', () => { if (keep) keep.client = client; resolve('joined'); if (!keep) client.end() })
    setTimeout(() => resolve('timeout'), 15000)
  })
}

async function player (username) {
  const first = await knock(username)
  check(`${username}: first join is sent back`, /join the server again/.test(first) && /Csatlakozz/.test(first), first.slice(0, 60))
  await sleep(2500)
  const bot = mineflayer.createBot({ ...server, username })
  bot.on('error', error => console.log(username, 'error', error.message))
  bot.on('kicked', reason => console.log(username, 'kicked', JSON.stringify(reason).slice(0, 200)))
  // Since 1.21.9 velocity arrives in blocks per tick, but mineflayer 4.39 still divides it by 8000.
  bot.pushes = []
  bot._client.prependListener('entity_velocity', packet => {
    const { x, y, z } = packet.velocity
    if (packet.entityId === bot.entity?.id) bot.pushes.push([x, y, z].map(part => Number(part.toFixed(3))))
    packet.velocity = { x: x * 8000, y: y * 8000, z: z * 8000 }
  })
  bot.texts = []
  bot.on('message', message => bot.texts.push(message.toString()))
  let spawned = false
  bot.once('spawn', () => { spawned = true })
  check(`${username}: second join gets in`, await until(() => spawned, 20000))
  check(`${username}: passes the movement check`, await until(() => logged(`${username} passed the movement check`), 15000), `pushes ${JSON.stringify(bot.pushes)}`)
  return bot
}

async function hit (attacker, victim) {
  const target = attacker.players[victim.username].entity
  await attacker.lookAt(target.position.offset(0, 1.5, 0), true)
  attacker.attack(target)
}

for (const rule of ['spawn_mobs', 'natural_health_regeneration']) await command(`gamerule ${rule} false`)
await command('kill @e[type=!player]')

const alice = await player('Alice')
const bob = await player('Bob')
bob.setSettings({ locale: 'hu_hu' })

// ---- 1.8 combat ----
const arena = async () => { await command('tp Alice 0.5 -60 0.5'); await command('tp Bob 0.5 -60 2.5 180 0'); await sleep(800) }
const heal = async () => { await command('effect give Bob minecraft:instant_health 1 5'); await until(() => bob.health === 20, 3000) }
await command('give Alice minecraft:diamond_sword')
await sleep(500)
alice.setQuickBarSlot(alice.inventory.items().find(item => item.name === 'diamond_sword').slot - 36)
await arena()
const ground = bob.entity.position.clone()
let top = ground.y
const watch = () => { top = Math.max(top, bob.entity.position.y) }
bob.on('move', watch)
await hit(alice, bob)
await until(() => bob.health < 20, 2000)
check('diamond sword does 8 damage', Math.abs(bob.health - 12) < 0.01, `health ${bob.health}`)
await sleep(1200)
check('victim is knocked back', bob.entity.position.z - ground.z > 1 && top - ground.y > 0.4, `${(bob.entity.position.z - ground.z).toFixed(2)} back, ${(top - ground.y).toFixed(2)} up, last push ${bob.pushes.at(-1)}`)
bob.off('move', watch)

await heal(); await arena()
await hit(alice, bob); await sleep(550); await command('tp Bob 0.5 -60 2.5 180 0')
await hit(alice, bob); await sleep(500)
check('second hit has full strength', Math.abs(bob.health - 4) < 0.01, `health ${bob.health}`)

await heal()
await command('give Bob minecraft:diamond_sword')
await sleep(700)
bob.setQuickBarSlot(bob.inventory.items().find(item => item.name === 'diamond_sword').slot - 36)
await arena()
bob.activateItem()
await sleep(500)
await hit(alice, bob)
await sleep(700)
check('sword blocking halves the hit', Math.abs(bob.health - 15.5) < 0.01, `health ${bob.health}`)
bob.deactivateItem()

// A value nobody could miss: it must only count while 1.8 knockback is on.
const push = async () => {
  await heal(); await arena()
  bob.pushes.length = 0
  await hit(alice, bob)
  await until(() => bob.pushes.length > 0, 2000)
  await sleep(700)
  return Math.max(...bob.pushes.map(([x, , z]) => Math.hypot(x, z)))
}
await command('tyrian kb horizontal 2')
await command('tyrian kb off')
const off = await push()
await command('tyrian kb on')
const on = await push()
await command('tyrian kb reset')

// Turned off, nothing of the 1.8 combat may be left that could get in the way of other plugins.
const state = async () => {
  const start = fs.readFileSync(log, 'utf8').length
  await command('attribute Alice minecraft:attack_speed get')
  await command('execute if items entity Bob weapon.mainhand *[minecraft:consumable]')
  await sleep(500)
  const text = fs.readFileSync(log, 'utf8').slice(start)
  await heal(); await arena(); await sleep(500)
  await hit(alice, bob); await sleep(700)
  return { speed: Number(text.match(/for entity Alice is ([\d.]+)/)?.[1]), marked: /Test passed/.test(text), unmarked: /Test failed/.test(text), health: bob.health }
}
await command('tyrian combat off')
const vanilla = await state()
check('/tyrian combat off is normal Minecraft', Math.abs(vanilla.speed - 1.6) < 0.01 && vanilla.unmarked && Math.abs(vanilla.health - 13) < 0.01, JSON.stringify(vanilla))
await command('tyrian combat on')
const legacy = await state()
check('/tyrian combat on brings 1.8 back', legacy.speed > 100 && legacy.marked && Math.abs(legacy.health - 12) < 0.01, JSON.stringify(legacy))
check('/tyrian kb off and on', off > 0.1 && off < 1 && on > 1.5, `off ${off.toFixed(2)}, on ${on.toFixed(2)}`)

// ---- quality of life ----
await command('tp Bob 20.5 -60 20.5'); await command('tp Alice 5.5 -60 3.5 180 0')
for (const [x, hinge] of [[5, 'left'], [6, 'right']]) {
  await command(`setblock ${x} -60 1 minecraft:oak_door[facing=north,half=lower,hinge=${hinge}]`)
  await command(`setblock ${x} -59 1 minecraft:oak_door[facing=north,half=upper,hinge=${hinge}]`)
}
await sleep(500)
const open = x => alice.blockAt(new Vec3(x, -60, 1)).getProperties().open
await alice.activateBlock(alice.blockAt(new Vec3(5, -60, 1)))
await sleep(800)
check('double doors open together', String(open(5)) === 'true' && String(open(6)) === 'true', `${open(5)} ${open(6)}`)

await command('item replace entity Alice hotbar.4 with minecraft:stone 1')
await command('item replace entity Alice inventory.0 with minecraft:stone 5')
alice.setQuickBarSlot(4)
await sleep(500)
await alice.placeBlock(alice.blockAt(new Vec3(5, -61, 5)), new Vec3(0, 1, 0))
await sleep(800)
check('hotbar refills', alice.heldItem?.name === 'stone' && alice.heldItem.count === 5, `${alice.heldItem?.count} ${alice.heldItem?.name}`)

// ---- fps ----
await command('tp Alice 40.5 -60 40.5')
fs.appendFileSync(pipe, Array.from({ length: 340 }, (_, i) => `summon item ${44 + (i % 20) * 0.4} -59 ${36 + Math.floor(i / 20) * 0.4} {Item:{id:"minecraft:wooden_sword",count:1},PickupDelay:32767}\n`).join(''))
await sleep(5000)
const items = () => Object.values(alice.entities).filter(entity => entity.name === 'item').length
const normal = items()
alice.chat('/fps max'); await sleep(2500)
const most = items()
alice.chat('/fps off'); await sleep(2500)
check('fps limits what a player sees', normal === 300 && most === 25 && items() === 300, `${normal} ${most} ${items()}`)
await command('kill @e[type=item]')
await command('tp Alice 5.5 -60 3.5 180 0')
await sleep(1500)

// ---- rollback ----
const spot = new Vec3(21, -61, 21)
const before = bob.blockAt(spot).name
await bob.dig(bob.blockAt(spot))
await sleep(500)
check('Bob can dig', bob.blockAt(spot).name === 'air', bob.blockAt(spot).name)
await command('tyrian rollback Bob 10')
await sleep(1500)
check('rollback restores the block', bob.blockAt(spot).name === before, bob.blockAt(spot).name)
await command('tyrian rollback Alice 10')
await sleep(1500)
check('rollback removes placed blocks', alice.blockAt(new Vec3(5, -60, 5)).name === 'air', alice.blockAt(new Vec3(5, -60, 5)).name)

// ---- dupe alert ----
await command('setblock 8 -60 5 minecraft:chest{Items:[{Slot:0b,id:"minecraft:diamond_block",count:64}]}')
await command('tp Bob 8.5 -60 7.5'); await sleep(1000)
const chest = await bob.openContainer(bob.blockAt(new Vec3(8, -60, 5)))
await chest.withdraw(bob.registry.itemsByName.diamond_block.id, null, 64)
await sleep(500)
chest.close()
await command('give Alice minecraft:diamond_block 64')
check('dupe alert: diamonds out of nowhere', await until(() => logged('Possible dupe: Alice got 576 diamond'), 12000))
check('dupe alert: a chest is fine', bob.inventory.count(bob.registry.itemsByName.diamond_block.id) === 64 && !logged('Possible dupe: Bob'))

// ---- staff log ----
await command('tyrian op approve Alice'); await sleep(1000); await command('op Alice')
alice.chat('/time query gametime'); alice.chat('/login secret123')
bob.chat('/tyrian status')
await sleep(6500)
const staff = fs.readFileSync('logs/tyrian-staff.log', 'utf8')
check('staff log', staff.includes('Alice: /time query gametime') && !staff.includes('secret123') && !staff.includes('Bob: '))
await command('tyrian op revoke Alice')

// ---- BuDly: honest players ----
const accused = name => fs.readFileSync(log, 'utf8').split('\n').filter(line => line.includes(`BuDly: ${name} failed`)).map(line => line.replace(/.*failed /, '').slice(0, 60))
await command('fill 40 -61 40 140 -61 80 minecraft:stone'); await command('fill 48 -60 60 50 -60 62 minecraft:stone'); await command('fill 60 -60 64 90 -60 64 minecraft:stone_slab')
await command('tp Alice 42.5 -60 45.5 -90 0'); await command('tp Bob 42.5 -60 55.5 -90 0'); await sleep(1500)
await alice.look(-Math.PI / 2, 0, true); await bob.look(-Math.PI / 2, 0, true)
for (const bot of [alice, bob]) for (const key of ['forward', 'sprint', 'jump']) bot.setControlState(key, true)
await sleep(9000)
for (const bot of [alice, bob]) bot.clearControlStates()
const travelled = alice.entity.position.x - 42.5
await command('effect give Alice minecraft:speed 20 1 true'); await alice.look(Math.PI / 2, 0, true)
for (const key of ['forward', 'sprint', 'jump']) alice.setControlState(key, true)
await sleep(7000); alice.clearControlStates()
await command('tp Bob 45.5 -30 45.5'); await sleep(3500) // a long fall
await command('effect give Bob minecraft:instant_health 1 5')
for (let i = 0; i < 160; i++) { // uneven clicks, about eight per second
  bob.swingArm()
  await sleep(Math.max(30, 125 + 32 * Math.sqrt(-2 * Math.log(1 - Math.random())) * Math.cos(2 * Math.PI * Math.random())))
}
check('BuDly leaves honest players alone', travelled > 30 && accused('Alice').length === 0 && accused('Bob').length === 0, `ran ${travelled.toFixed(0)} blocks ${accused('Alice')} ${accused('Bob')}`)

// ---- BuDly: a cheater ----
const mallory = await player('Mallory')
mallory.physicsEnabled = false
let everyTick = () => {}
const write = mallory._client.write
mallory._client.write = function (name, data) {
  if (name === 'tick_end') everyTick()
  return write.call(this, name, data)
}
const cheat = async (seconds, action) => { let i = 0; everyTick = () => action(i++); await sleep(seconds * 1000); everyTick = () => {} }
const place = async text => { await command(`tp Mallory ${text}`); await sleep(1800) }
const me = () => mallory.entity
const caught = what => until(() => accused('Mallory').some(line => line.startsWith(what)), 3000)
const report = () => [...new Set(accused('Mallory').map(line => line.split(' ')[0]))].join(' ')

for (let i = 0; i < 2; i++) {
  await place('60.5 -60 50.5')
  await cheat(2.5, tick => { me().onGround = false; me().position = me().position.offset(0, tick < 10 ? 0.3 : 0, 0) })
}
check('BuDly: fly', await caught('fly'), report())
await place('60.5 -60 50.5')
await cheat(5, tick => { me().onGround = true; me().position = me().position.offset(tick % 100 < 50 ? 0.7 : -0.7, 0, 0) })
check('BuDly: speed', await caught('speed'), report())
await place('60.5 -60 50.5')
await cheat(4, tick => { me().position = me().position.offset(0, tick % 20 === 0 ? 1 : tick % 20 === 1 ? -1 : 0, 0) })
check('BuDly: high jump', await caught('high-jump'), report())
for (let i = 0; i < 2; i++) {
  await place('60.5 -20 50.5')
  let speed = 0
  await cheat(1.6, () => { speed = (speed - 0.08) * 0.98; me().onGround = true; me().position = me().position.offset(0, me().position.y + speed > -60 ? speed : 0, 0) })
}
check('BuDly: no fall', await caught('no-fall'), report())
await place('60.5 -60 50.5')
await cheat(18, () => write.call(mallory._client, 'tick_end', {}))
check('BuDly: timer', await caught('timer'), report())
await sleep(1000)
await cheat(20, () => mallory.swingArm())
check('BuDly: auto clicker', await caught('auto-clicker'), report())

const hitWith = async (yaw, bob, alice) => {
  await command('effect give Bob minecraft:instant_health 1 5'); await command('effect give Alice minecraft:instant_health 1 5')
  await command(`tp Bob ${bob}`); await command(`tp Alice ${alice}`); await place(`60.5 -60 50.5 ${yaw} 0`)
  return [mallory.players.Bob.entity, mallory.players.Alice.entity]
}
await command('attribute Bob minecraft:knockback_resistance base set 1')
let weakest = 20
bob.on('health', () => { weakest = Math.min(weakest, bob.health) })
let [target] = await hitWith(0, '60.5 -60 55.3', '80.5 -60 50.5')
for (let i = 0; i < 4; i++) { await mallory.lookAt(target.position.offset(0, 1.5, 0), true); mallory.attack(target); await sleep(700) }
check('BuDly: reach', await caught('reach') && weakest < 20, `${weakest} ${report()}`)
await mallory.look(0, 0, true);
[target] = await hitWith(180, '60.5 -60 52.7', '80.5 -60 50.5')
for (let i = 0; i < 4; i++) { mallory.attack(target); await sleep(700) }
check('BuDly: aim', await caught('aim'), report())
const both = await hitWith(0, '60 -60 52.5', '61 -60 52.5')
await cheat(3, tick => { if (tick % 12 === 0) both.forEach(entity => mallory.attack(entity, false)) })
check('BuDly: multi hit', await caught('multi-hit'), report())
check('BuDly: no swing', await caught('no-swing'), report())

await command('budly stop')
await command('effect give Bob minecraft:instant_health 1 5');
[target] = await hitWith(0, '60.5 -60 55.3', '80.5 -60 50.5')
for (let i = 0; i < 6; i++) { await mallory.lookAt(target.position.offset(0, 1.5, 0), true); mallory.attack(target); await sleep(600) }
await until(() => bob.health === 20, 100)
await command('effect give Bob minecraft:instant_health 1 5'); await sleep(500)
const healthy = bob.health
mallory.attack(target); await sleep(600)
check('BuDly stop cancels hits', healthy === 20 && bob.health === 20, `${healthy} ${bob.health}`)
await command('budly Mallory'); await command('budly alert')
check('BuDly still leaves honest players alone', accused('Alice').length === 0 && accused('Bob').length === 0, `${accused('Alice')} ${accused('Bob')}`)
await command('attribute Bob minecraft:knockback_resistance base set 0')
everyTick = () => {}
mallory.quit()
await sleep(1000)

// ---- chat of new players ----
await until(() => alice.entity && bob.entity, 1000)
alice.chat('come to play.example.com'); await sleep(500)
check('new players cannot advertise', await until(() => alice.texts.some(text => /cannot send links/.test(text)), 3000) && !logged('<Alice> come to'), alice.texts.slice(-2).join(' | '))

// ---- languages ----
await command('kill Bob'); await command('kill Alice')
check('Hungarian text', await until(() => bob.texts.some(text => text.startsWith('Itt haltál meg')), 3000), bob.texts.slice(-2).join(' | '))
check('English text', await until(() => alice.texts.some(text => text.startsWith('You died at')), 3000), alice.texts.slice(-2).join(' | '))
await sleep(1500)

// ---- antibot ----
bob.quit()
await sleep(1500)
const again = {}
check('known players join directly', await knock('Bob', again) === 'joined')
again.client?.end()

await knock('Statue'); await sleep(2500)
const statue = {}
check('Statue gets in on the second join', await knock('Statue', statue) === 'joined')
check('a client without movement is kicked', await until(() => logged('Statue did not move like a real client'), 30000))

let answer = ''
for (let i = 0; i < 4; i++) answer = await knock(`Bot_${1234 + i}`)
check('similar names are refused', /name cannot join/.test(answer) && /Ezt a nevet/.test(answer), answer.slice(0, 60))

const letters = 'abcdefghijklmnopqrst'
const flood = await Promise.all([...letters].map(letter => knock(`Flood${letter}`)))
check('nobody from a flood gets in', flood.every(text => text !== 'joined'))
check('attack mode starts', await until(() => logged('Bot attack:'), 2000))
await sleep(2500)
check('without a server list refresh they stay out', /Refresh your server list/.test(await knock('Flooda')))
check('players stay online during an attack', alice.entity !== undefined && alice._client.state === 'play')
await command('tyrian antibot off')

alice.quit()
console.log(failures.length === 0 ? 'ALL BOT TESTS PASSED' : `FAILED: ${failures.join(', ')}`)
setTimeout(() => process.exit(failures.length === 0 ? 0 : 1), 500)
