// Bot Bedrock (login pirata/offline) que desenha a visão em primeira pessoa.
// Fala com mc_screen.py: stdout = frames [tipo u8][tam u32le][dados] (1=json, 2=RGB); stdin = comandos JSON por linha.
'use strict'
const W = +process.env.MC_W || 160, H = +process.env.MC_H || 90
const HOST = process.env.MC_HOST, PORT = +process.env.MC_PORT || 19132
const USER = process.env.MC_USER || 'arthurdev.adm'
const EYE = 1.62, FOV = 75, MAXD = 64, MINY = -4 // MINY: índice do 1º subchunk (overworld)

// ---------- tipos de bloco ----------
const TYPES = [{ pass: true, color: [0, 0, 0] }]
const typeByName = new Map([['air', 0]])
const PASS = /^(air|cave_air|void_air|short_grass|tall_grass|fern|large_fern|dead_bush|.*torch|.*flower|poppy|dandelion|.*tulip|.*sapling|vine|snow_layer|light_block.*|structure_void|seagrass|tall_seagrass|kelp|fire|redstone_wire|.*rail|ladder|.*sign|.*button|lever|.*pressure_plate|web|sweet_berry_bush|wheat|carrots|potatoes|beetroot)$/
const COLORS = {
  grass_block: [95, 159, 53], dirt: [134, 96, 67], stone: [125, 125, 125], cobblestone: [110, 110, 110], sand: [219, 207, 163],
  sandstone: [216, 203, 155], gravel: [131, 127, 126], water: [50, 90, 200], flowing_water: [50, 90, 200], lava: [230, 100, 20],
  flowing_lava: [230, 100, 20], bedrock: [40, 40, 40], snow: [245, 250, 250], ice: [150, 180, 240], deepslate: [80, 80, 85],
  netherrack: [110, 50, 50], podzol: [110, 80, 40], mycelium: [110, 90, 110], clay: [160, 165, 180], terracotta: [150, 90, 65]
}
function colorOf (n) {
  if (COLORS[n]) return COLORS[n]
  if (/leaves/.test(n)) return [50, 120, 40]
  if (/log|wood|stem/.test(n)) return [102, 81, 50]
  if (/planks/.test(n)) return [160, 130, 80]
  if (/ore/.test(n)) return [120, 120, 125]
  let h = 2166136261
  for (const ch of n) h = Math.imul(h ^ ch.charCodeAt(0), 16777619)
  return [90 + (h & 127), 90 + ((h >> 8) & 127), 90 + ((h >> 16) & 127)]
}
function internType (name) {
  name = name.replace(/^minecraft:/, '')
  let id = typeByName.get(name)
  if (id === undefined) { id = TYPES.length; TYPES.push({ pass: PASS.test(name), color: colorOf(name) }); typeByName.set(name, id) }
  return id
}

// ---------- mundo ----------
const chunks = new Map()
const ck = (cx, cz) => (cx + 32768) * 65536 + (cz + 32768)
function setSub (cx, cz, sy, blocks) {
  let c = chunks.get(ck(cx, cz))
  if (!c) chunks.set(ck(cx, cz), c = { subs: new Map() })
  if (blocks) c.subs.set(sy, blocks); else c.subs.delete(sy)
}
function typeAt (x, y, z) { // -1 = chunk não carregado
  const c = chunks.get(ck(x >> 4, z >> 4))
  if (!c) return -1
  const s = c.subs.get(y >> 4)
  return s ? s[((x & 15) << 8) | ((z & 15) << 4) | (y & 15)] : 0
}

// ---------- parser de subchunk (formato de rede, v8/v9) ----------
const varU = (b, st) => { let v = 0, sh = 0, x; do { x = b[st.o++]; v |= (x & 0x7f) << sh; sh += 7 } while (x & 0x80); return v >>> 0 }
const zig = (b, st) => { const v = varU(b, st); return (v >>> 1) ^ -(v & 1) }
function parseSubChunk (buf, st, resolve) {
  const ver = buf[st.o++]
  let y = null, layers = 1
  if (ver === 8 || ver === 9) { layers = buf[st.o++]; if (ver === 9) y = buf.readInt8(st.o++) } else if (ver !== 1) throw new Error('subchunk versão ' + ver)
  let blocks = null
  for (let l = 0; l < layers; l++) {
    const bits = buf[st.o++] >> 1
    let idx = null
    if (bits > 0) {
      const bpw = Math.floor(32 / bits), base = st.o, mask = (1 << bits) - 1
      st.o += Math.ceil(4096 / bpw) * 4
      idx = new Uint16Array(4096)
      for (let i = 0; i < 4096; i++) idx[i] = (buf.readUInt32LE(base + Math.floor(i / bpw) * 4) >>> ((i % bpw) * bits)) & mask
    }
    const n = bits === 0 ? 1 : zig(buf, st) // bits=0: só 1 runtime id, sem tamanho
    const pal = []
    for (let i = 0; i < n; i++) pal.push(resolve(zig(buf, st)))
    if (l === 0) { // camada 1 (água em blocos "waterlogged") é ignorada
      blocks = new Uint16Array(4096)
      if (idx) for (let i = 0; i < 4096; i++) blocks[i] = pal[idx[i]] || 0; else blocks.fill(pal[0])
    }
  }
  return { y, blocks }
}

// ---------- render por raycast (DDA) ----------
function cast (ox, oy, oz, dx, dy, dz, maxD) {
  let x = Math.floor(ox), y = Math.floor(oy), z = Math.floor(oz)
  const sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1
  const tdx = dx ? Math.abs(1 / dx) : Infinity, tdy = dy ? Math.abs(1 / dy) : Infinity, tdz = dz ? Math.abs(1 / dz) : Infinity
  let tmx = dx ? (dx > 0 ? x + 1 - ox : ox - x) * tdx : Infinity
  let tmy = dy ? (dy > 0 ? y + 1 - oy : oy - y) * tdy : Infinity
  let tmz = dz ? (dz > 0 ? z + 1 - oz : oz - z) * tdz : Infinity
  let face = 1, t = 0
  for (let i = 0; i < 300; i++) {
    const ty = typeAt(x, y, z)
    if (ty < 0) return null
    if (ty > 0 && !TYPES[ty].pass) return { x, y, z, t, face, ty }
    if (tmx < tmy && tmx < tmz) { t = tmx; tmx += tdx; x += sx; face = sx > 0 ? 4 : 5 }
    else if (tmy < tmz) { t = tmy; tmy += tdy; y += sy; face = sy > 0 ? 0 : 1 }
    else { t = tmz; tmz += tdz; z += sz; face = sz > 0 ? 2 : 3 }
    if (t > maxD) return null
  }
  return null
}
const SHADE = [0.5, 1, 0.75, 0.75, 0.85, 0.85] // baixo, cima, z, z, x, x
function basis (yaw, pitch) {
  const y = yaw * Math.PI / 180, p = pitch * Math.PI / 180
  const f = [-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)]
  const r = [-Math.cos(y), 0, -Math.sin(y)]
  const u = [r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]]
  return { f, r, u }
}
function render (ex, ey, ez, yaw, pitch) {
  const out = Buffer.alloc(W * H * 3)
  const { f, r, u } = basis(yaw, pitch)
  const tx = Math.tan(FOV * Math.PI / 360), ty = tx * H / W
  for (let py = 0; py < H; py++) {
    const ny = (1 - (py + 0.5) / H * 2) * ty
    for (let px = 0; px < W; px++) {
      const nx = ((px + 0.5) / W * 2 - 1) * tx
      let dx = f[0] + r[0] * nx + u[0] * ny, dy = f[1] + r[1] * nx + u[1] * ny, dz = f[2] + r[2] * nx + u[2] * ny
      const l = Math.hypot(dx, dy, dz); dx /= l; dy /= l; dz /= l
      const hit = cast(ex, ey, ez, dx, dy, dz, MAXD)
      const o = (py * W + px) * 3
      const k = Math.min(Math.max(dy, 0), 1)
      let R = 170 - 80 * k, G = 205 - 65 * k, B = 235 - 15 * k // céu
      if (hit) {
        const c = TYPES[hit.ty].color
        const s = SHADE[hit.face] * (0.94 + 0.02 * ((hit.x * 7 + hit.y * 13 + hit.z * 17) & 3))
        const fog = Math.min(hit.t / MAXD, 1) ** 2
        R = c[0] * s * (1 - fog) + R * fog; G = c[1] * s * (1 - fog) + G * fog; B = c[2] * s * (1 - fog) + B * fog
      }
      out[o] = R; out[o + 1] = G; out[o + 2] = B
    }
  }
  const cx = W >> 1, cy = H >> 1 // mira
  for (const [ax, ay] of [[0, 0], [1, 0], [-1, 0], [0, 1], [0, -1]]) { const o = ((cy + ay) * W + cx + ax) * 3; out[o] = out[o + 1] = out[o + 2] = 255 }
  return out
}

module.exports = { parseSubChunk, render, setSub, internType, typeAt, chunks }
if (require.main !== module) return

// ---------- bot ----------
// bedrock-protocol exige o raknet-native só para o ping; sem ele (Termux) usamos um stub e o transporte jsp-raknet
const Module = require('module'), origLoad = Module._load
Module._load = function (req, ...a) {
  if (req !== 'raknet-native') return origLoad.call(this, req, ...a)
  try { return origLoad.call(this, req, ...a) } catch { return { Client: class {}, Server: class {}, PacketPriority: {}, PacketReliability: {} } }
}
const bedrock = require('bedrock-protocol')
const send = (type, data) => { const h = Buffer.alloc(5); h[0] = type; h.writeUInt32LE(data.length, 1); process.stdout.write(Buffer.concat([h, data])) }
const say = (text, extra) => send(1, Buffer.from(JSON.stringify({ text, ...extra })))
process.on('uncaughtException', e => { say('erro: ' + e.message); process.exit(1) })

const me = { x: 0, y: 0, z: 0, yaw: 0, pitch: 0, vx: 0, vy: 0, vz: 0, ground: false, rid: 0n, ready: false }
const keys = { f: 0, b: 0, l: 0, r: 0 }
let jump = false, tickN = 0n, registry = null, startGame = null, pendingClick = false
const rt = new Map()
const resolve = id => {
  let t = rt.get(id)
  if (t === undefined) {
    const b = registry && (registry.blocksByRuntimeId[id] || registry.blocksByRuntimeId[id >>> 0])
    t = internType(b ? b.name : 'unknown'); rt.set(id, t)
  }
  return t
}

const version = process.env.MC_VERSION || require('bedrock-protocol/src/options').CURRENT_VERSION
const opts = { host: HOST, port: PORT, username: USER, offline: true, raknetBackend: 'jsp-raknet', skipPing: true, version }
say('conectando a ' + HOST + ':' + PORT + ' como ' + USER + ' (offline)...')
const client = bedrock.createClient(opts)
client.on('error', e => say('erro: ' + (e.message || e)))
client.on('play_status', p => { if (/login_failed|failed/.test(p.status)) say('servidor recusou: ' + p.status + ' (versão do protocolo diferente? tente MC_VERSION=1.26.60 ou npm i bedrock-protocol@latest)') })
client.on('kick', p => say('expulso: ' + (p.message || JSON.stringify(p))))
client.on('close', () => { say('conexão fechada'); process.exit(0) })
client.on('disconnect', p => say('desconectado: ' + (p.message || '')))

client.on('start_game', p => {
  startGame = p
  const ver = client.options.version || process.env.MC_VERSION
  registry = require('prismarine-registry')('bedrock_' + ver)
  registry.handleStartGame(p)
  me.x = p.player_position.x; me.y = p.player_position.y - EYE; me.z = p.player_position.z
  me.pitch = p.rotation.x; me.yaw = p.rotation.z; me.rid = BigInt(p.runtime_entity_id)
  say('mundo carregando (versão ' + ver + ')')
})
client.on('spawn', () => {
  client.queue('set_local_player_as_initialized', { runtime_entity_id: me.rid })
  me.ready = true
  say('entrou no servidor')
})
client.on('text', p => say((p.source_name ? '<' + p.source_name + '> ' : '') + p.message, { chat: true }))
client.on('move_player', p => { if (BigInt(p.runtime_id) === me.rid) { me.x = p.position.x; me.y = p.position.y - EYE; me.z = p.position.z; me.vy = 0 } })
client.on('correct_player_move_prediction', p => { me.x = p.position.x; me.y = p.position.y - EYE; me.z = p.position.z; me.vy = 0 })

function askSubs (cx, cz, n) {
  n = Math.min(n > 0 ? n : 24, 24)
  client.queue('subchunk_request', { dimension: 0, origin: { x: cx, y: MINY, z: cz }, requests: Array.from({ length: n }, (_, i) => ({ x: 0, y: i, z: 0 })) })
}
client.on('level_chunk', p => {
  try {
    if (p.sub_chunk_count >= 0xfffffff0) return askSubs(p.x, p.z, p.highest_subchunk_count) // -1/-2: cliente pede os subchunks
    if (p.cache_enabled) return
    const st = { o: 0 }
    for (let i = 0; i < p.sub_chunk_count; i++) { const s = parseSubChunk(p.payload, st, resolve); setSub(p.x, p.z, s.y ?? MINY + i, s.blocks) }
  } catch (e) { say('chunk ' + p.x + ',' + p.z + ': ' + e.message) }
})
client.on('subchunk', p => {
  for (const e of p.entries) {
    try {
      const sy = p.origin.y + e.dy, cx = p.origin.x + e.dx, cz = p.origin.z + e.dz
      if (e.result === 'success' && e.payload) setSub(cx, cz, sy, parseSubChunk(e.payload, { o: 0 }, resolve).blocks)
      else if (e.result === 'success_all_air') setSub(cx, cz, sy, null)
    } catch (err) { say('subchunk: ' + err.message) }
  }
})

// ---------- física simples + envio de movimento ----------
const solid = (x, y, z) => { const t = typeAt(x, y, z); return t < 0 || (t > 0 && !TYPES[t].pass) } // não carregado = sólido
function box (x, y, z) {
  for (let bx = Math.floor(x - 0.3); bx <= Math.floor(x + 0.3); bx++) for (let bz = Math.floor(z - 0.3); bz <= Math.floor(z + 0.3); bz++) for (let by = Math.floor(y); by <= Math.floor(y + 1.79); by++) if (solid(bx, by, bz)) return true
  return false
}
function tick () {
  if (!me.ready) return
  const f = keys.f - keys.b, s = keys.r - keys.l, yr = me.yaw * Math.PI / 180
  let dx = -Math.sin(yr) * f - Math.cos(yr) * s, dz = Math.cos(yr) * f - Math.sin(yr) * s
  const n = Math.hypot(dx, dz) || 1
  dx = dx / n * 0.216 * (f || s ? 1 : 0); dz = dz / n * 0.216 * (f || s ? 1 : 0)
  if (jump && me.ground) me.vy = 0.42
  jump = false
  if (!box(me.x + dx, me.y, me.z)) me.x += dx
  if (!box(me.x, me.y, me.z + dz)) me.z += dz
  const ny = me.y + me.vy
  if (box(me.x, ny, me.z)) { me.ground = me.vy < 0; me.vy = 0 } else { me.y = ny; me.ground = false }
  me.vy = (me.vy - 0.08) * 0.98
  const flags = []
  if (f > 0) flags.push('up'); if (f < 0) flags.push('down'); if (s < 0) flags.push('left'); if (s > 0) flags.push('right')
  if (!me.ground) flags.push('jumping')
  if (pendingClick) flags.push('block_action')
  const rq = basis(me.yaw, me.pitch).f
  const pkt = {
    pitch: me.pitch, yaw: me.yaw, position: { x: me.x, y: me.y + EYE, z: me.z }, move_vector: { x: s, z: f }, head_yaw: me.yaw,
    input_data: flags, input_mode: 'mouse', play_mode: 'normal', interaction_model: 'classic', interact_rotation: { x: me.pitch, z: me.yaw },
    tick: tickN++, delta: { x: dx, y: me.vy, z: dz }, analogue_move_vector: { x: s, z: f }, camera_orientation: { x: rq[0], y: rq[1], z: rq[2] }, raw_move_vector: { x: s, z: f }
  }
  if (pendingClick) { // quebrar o bloco na mira (não verificado em todos os servidores)
    const h = cast(me.x, me.y + EYE, me.z, rq[0], rq[1], rq[2], 5)
    if (h) { const pos = { x: h.x, y: h.y, z: h.z }; pkt.block_action = [{ action: 'start_break', position: pos, face: h.face }, { action: 'predict_break', position: pos, face: h.face }] }
    pendingClick = false
  }
  client.queue('player_auth_input', pkt)
}
setInterval(() => { try { tick() } catch (e) { say('tick: ' + e.message) } }, 50)
setInterval(() => { if (me.ready) send(2, render(me.x, me.y + EYE, me.z, me.yaw, me.pitch)) }, 200)

// ---------- comandos vindos do Python ----------
require('readline').createInterface({ input: process.stdin }).on('line', line => {
  try {
    const c = JSON.parse(line)
    if (c.t === 'move') keys[{ f: 'f', b: 'b', l: 'l', r: 'r' }[c.dir]] = c.on ? 1 : 0
    else if (c.t === 'jump') jump = true
    else if (c.t === 'look') { me.yaw = (me.yaw + c.dyaw) % 360; me.pitch = Math.max(-89, Math.min(89, me.pitch + c.dpitch)) }
    else if (c.t === 'click') pendingClick = true
    else if (c.t === 'chat') {
      if (c.text.startsWith('/')) client.queue('command_request', { command: c.text, origin: { type: 'player', uuid: '00000000-0000-0000-0000-000000000000', request_id: '', player_entity_id: 0n }, internal: false, version: '52' })
      else client.queue('text', { needs_translation: false, category: 'authored', type: 'chat', source_name: USER, message: c.text, xuid: '', platform_chat_id: '', has_filtered_message: false })
    }
  } catch (e) { say('comando: ' + e.message) }
})
