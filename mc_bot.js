// Bot Bedrock (login pirata/offline) que desenha a visão em primeira pessoa.
// Fala com mc_screen.py: stdout = frames [tipo u8][tam u32le][dados] (1=json, 2=RGB); stdin = comandos JSON por linha.
'use strict'
const W = +process.env.MC_W || 256, H = +process.env.MC_H || 144
const HOST = process.env.MC_HOST, PORT = +process.env.MC_PORT || 19132
const USER = process.env.MC_USER || 'arthurdev.adm'
const EYE = 1.62, FOV = 80, MAXD = 80, MINY = -4 // MINY: índice do 1º subchunk (overworld)

// ---------- texturas procedurais 16x16 (sem baixar nada) ----------
const hash3 = (a, b, c) => {
  let h = Math.imul(a | 0, 374761393) ^ Math.imul(b | 0, 668265263) ^ Math.imul(c | 0, 1274126177)
  h = Math.imul(h ^ (h >>> 13), 1103515245)
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296
}
const nameSeed = n => { let h = 7; for (const ch of n) h = Math.imul(h ^ ch.charCodeAt(0), 16777619); return h }
const mul = (c, k) => [c[0] * k, c[1] * k, c[2] * k]
const mix = (a, b, t) => [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t]
function tex (fn) {
  const t = new Uint8ClampedArray(16 * 16 * 3)
  for (let y = 0; y < 16; y++) for (let x = 0; x < 16; x++) { const c = fn(x, y); const o = (y * 16 + x) * 3; t[o] = c[0]; t[o + 1] = c[1]; t[o + 2] = c[2] }
  return t
}
const COLORS = {
  grass_block: [105, 165, 55], dirt: [134, 96, 67], stone: [128, 128, 128], cobblestone: [122, 122, 122], sand: [221, 208, 158],
  sandstone: [216, 203, 155], gravel: [136, 130, 128], water: [48, 92, 210], flowing_water: [48, 92, 210], lava: [235, 110, 25],
  flowing_lava: [235, 110, 25], bedrock: [52, 52, 52], snow: [248, 252, 252], ice: [150, 185, 245], deepslate: [78, 78, 84],
  netherrack: [112, 52, 52], podzol: [112, 82, 42], mycelium: [112, 92, 112], clay: [160, 166, 182], terracotta: [152, 92, 66],
  oak_planks: [162, 130, 78], spruce_planks: [114, 84, 48], birch_planks: [196, 178, 122]
}
const ORES = { coal: [30, 30, 30], iron: [216, 175, 147], gold: [250, 238, 77], diamond: [92, 219, 213], redstone: [220, 20, 20], lapis: [30, 70, 190], copper: [205, 120, 80], emerald: [23, 221, 98] }
function colorOf (n) {
  if (COLORS[n]) return COLORS[n]
  if (/leaves/.test(n)) return [58, 130, 44]
  if (/log|wood|stem/.test(n)) return [104, 82, 50]
  if (/planks/.test(n)) return [162, 130, 78]
  if (/ore/.test(n)) return [128, 128, 128]
  const h = nameSeed(n)
  return [90 + (h & 127), 90 + ((h >> 8) & 127), 90 + ((h >> 16) & 127)]
}
function makeTextures (name, base) {
  const sd = nameSeed(name) & 0xffff
  const n1 = (x, y) => hash3(x, y, sd), n2 = (x, y) => hash3(x >> 1, y >> 1, sd + 9)
  const speckle = (c, amp) => tex((x, y) => mul(c, 1 + (n1(x, y) - 0.5) * amp + (n2(x, y) - 0.5) * amp * 0.6))
  let top, side, bottom
  if (name === 'grass_block') {
    const dirt = speckle(COLORS.dirt, 0.35)
    top = speckle(base, 0.38)
    side = tex((x, y) => y < 3 + Math.floor(n1(x, 0) * 3) ? mul(base, 0.85 + n1(x, y) * 0.3) : mul(COLORS.dirt, 0.85 + n1(x, y) * 0.3 + (n2(x, y) - 0.5) * 0.2))
    bottom = dirt
  } else if (/log|wood$|stem/.test(name)) {
    side = tex((x, y) => mul(base, 0.72 + 0.35 * hash3(x, 0, sd) + 0.08 * n1(x, y)))
    top = tex((x, y) => { const r = Math.floor(Math.max(Math.abs(x - 7.5), Math.abs(y - 7.5))); return mul(mix(base, [190, 160, 100], 0.55), r % 2 ? 0.8 : 1.0) })
    bottom = top
  } else if (/planks/.test(name)) {
    top = tex((x, y) => { const row = y >> 2, seam = (y & 3) === 3 || ((x + row * 5) & 15) === 0; return mul(base, (seam ? 0.7 : 1) * (0.92 + 0.1 * hash3(x >> 2, row, sd) + 0.06 * n1(x, y))) })
    side = bottom = top
  } else if (/cobble|brick/.test(name)) {
    top = tex((x, y) => { const row = y >> 2, seam = (y & 3) === 3 || ((x + (row & 1) * 4) & 7) === 0; return mul(base, (seam ? 0.6 : 1) * (0.85 + 0.25 * hash3(x >> 2, row, sd))) })
    side = bottom = top
  } else if (/leaves/.test(name)) {
    top = tex((x, y) => { const n = n1(x, y); return mul(base, n < 0.25 ? 0.55 : n > 0.75 ? 1.3 : 0.9 + n2(x, y) * 0.2) })
    side = bottom = top
  } else if (/ore$/.test(name)) {
    const stone = /deepslate/.test(name) ? COLORS.deepslate : COLORS.stone
    const ore = ORES[Object.keys(ORES).find(k => name.includes(k))] || [200, 200, 60]
    top = tex((x, y) => { const spot = hash3(x >> 1, y >> 1, sd) > 0.82; return spot ? mul(ore, 0.85 + n1(x, y) * 0.3) : mul(stone, 0.8 + n1(x, y) * 0.35) })
    side = bottom = top
  } else if (/^(water|flowing_water)$/.test(name)) {
    top = tex((x, y) => mul(base, 0.92 + 0.14 * hash3(x >> 1, y >> 2, sd))); side = bottom = top
  } else if (/lava/.test(name)) {
    top = tex((x, y) => mix([200, 60, 10], [255, 210, 80], hash3(x >> 1, y >> 1, sd))); side = bottom = top
  } else if (/stone|andesite|diorite|granite|deepslate|tuff|netherrack|end_stone|blackstone|basalt|bedrock/.test(name)) {
    top = tex((x, y) => { const c = mul(base, 0.8 + n1(x, y) * 0.3 + (n2(x, y) - 0.5) * 0.25); return hash3(x, y, sd + 3) > 0.93 ? mul(c, 0.7) : c }); side = bottom = top
  } else if (/snow|ice|sand|gravel|clay|dirt|podzol|mycelium/.test(name)) {
    top = speckle(base, /sand/.test(name) ? 0.14 : 0.3); side = bottom = top
  } else {
    top = tex((x, y) => mul(base, 0.9 + n1(x, y) * 0.2 - (x === 0 || y === 0 ? 0.08 : 0))); side = bottom = top
  }
  return { top, side, bottom }
}

// ---------- tipos de bloco ----------
const TYPES = [{ pass: true, water: false, color: [0, 0, 0], tex: null }]
const typeByName = new Map([['air', 0]])
const PASS = /^(air|cave_air|void_air|short_grass|tall_grass|fern|large_fern|dead_bush|.*torch|.*flower|poppy|dandelion|.*tulip|.*sapling|vine|snow_layer|light_block.*|structure_void|seagrass|tall_seagrass|kelp|fire|redstone_wire|.*rail|ladder|.*sign|.*button|lever|.*pressure_plate|web|sweet_berry_bush|wheat|carrots|potatoes|beetroot)$/
function internType (name) {
  name = name.replace(/^minecraft:/, '')
  let id = typeByName.get(name)
  if (id === undefined) {
    id = TYPES.length
    const color = colorOf(name)
    TYPES.push({ pass: PASS.test(name), water: /^(water|flowing_water)$/.test(name), color, tex: PASS.test(name) ? null : makeTextures(name, color) })
    typeByName.set(name, id)
  }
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
let lastK = -1, lastC = null
function typeAt (x, y, z) { // -1 = chunk não carregado
  const k = ck(x >> 4, z >> 4)
  if (k !== lastK) { lastK = k; lastC = chunks.get(k) || null }
  if (!lastC) return -1
  const s = lastC.subs.get(y >> 4)
  return s ? s[((x & 15) << 8) | ((z & 15) << 4) | (y & 15)] : 0
}
const opaque = (x, y, z) => { const t = typeAt(x, y, z); return t > 0 && !TYPES[t].pass && !TYPES[t].water }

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

// ---------- render por raycast (DDA) com textura, sombra, oclusão e névoa ----------
function cast (ox, oy, oz, dx, dy, dz, maxD, skipWater) {
  let x = Math.floor(ox), y = Math.floor(oy), z = Math.floor(oz)
  const sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1
  const tdx = dx ? Math.abs(1 / dx) : Infinity, tdy = dy ? Math.abs(1 / dy) : Infinity, tdz = dz ? Math.abs(1 / dz) : Infinity
  let tmx = dx ? (dx > 0 ? x + 1 - ox : ox - x) * tdx : Infinity
  let tmy = dy ? (dy > 0 ? y + 1 - oy : oy - y) * tdy : Infinity
  let tmz = dz ? (dz > 0 ? z + 1 - oz : oz - z) * tdz : Infinity
  let face = 1, t = 0
  for (let i = 0; i < 400; i++) {
    const ty = typeAt(x, y, z)
    if (ty < 0) return null
    if (ty > 0 && !TYPES[ty].pass && !(skipWater && TYPES[ty].water)) return { x, y, z, t, face, ty }
    if (tmx < tmy && tmx < tmz) { t = tmx; tmx += tdx; x += sx; face = sx > 0 ? 4 : 5 }
    else if (tmy < tmz) { t = tmy; tmy += tdy; y += sy; face = sy > 0 ? 0 : 1 }
    else { t = tmz; tmz += tdz; z += sz; face = sz > 0 ? 2 : 3 }
    if (t > maxD) return null
  }
  return null
}
const NRM = [[0, -1, 0], [0, 1, 0], [0, 0, -1], [0, 0, 1], [-1, 0, 0], [1, 0, 0]]
const SUN = (() => { const v = [0.45, 0.8, 0.35], l = Math.hypot(...v); return v.map(c => c / l) })()
const SKY_TOP = [78, 130, 225], SKY_HOR = [178, 210, 240]
function sky (dx, dy, dz) {
  const k = Math.pow(Math.min(Math.max(dy, 0), 1), 0.55)
  let c = mix(SKY_HOR, SKY_TOP, k)
  const s = dx * SUN[0] + dy * SUN[1] + dz * SUN[2]
  if (s > 0.9985) return [255, 250, 225]
  if (s > 0) c = mix(c, [255, 240, 200], Math.pow(s, 48) * 0.5)
  return c
}
function basis (yaw, pitch) {
  const y = yaw * Math.PI / 180, p = pitch * Math.PI / 180
  const f = [-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)]
  const r = [-Math.cos(y), 0, -Math.sin(y)]
  const u = [r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]]
  return { f, r, u }
}
// oclusão de canto: bloqueios ao redor da célula de ar à frente da face acertada
function aoAt (cx, cy, cz, face, a, b) {
  let t1, t2
  if (face < 2) { t1 = [1, 0, 0]; t2 = [0, 0, 1] } else if (face < 4) { t1 = [1, 0, 0]; t2 = [0, 1, 0] } else { t1 = [0, 0, 1]; t2 = [0, 1, 0] }
  const o = (i, j) => opaque(cx + t1[0] * i + t2[0] * j, cy + t1[1] * i + t2[1] * j, cz + t1[2] * i + t2[2] * j) ? 1 : 0
  const corner = (i, j) => { const s1 = o(i, 0), s2 = o(0, j); return s1 && s2 ? 0 : (3 - s1 - s2 - o(i, j)) / 3 }
  const lo = corner(-1, -1) * (1 - a) + corner(1, -1) * a, hi = corner(-1, 1) * (1 - a) + corner(1, 1) * a
  return lo * (1 - b) + hi * b
}
function shade (hit, ox, oy, oz, dx, dy, dz) { // cor [r,g,b] de uma superfície acertada
  const T = TYPES[hit.ty], f = hit.face, n = NRM[f]
  const px = ox + dx * hit.t, py = oy + dy * hit.t, pz = oz + dz * hit.t
  const fx = px - Math.floor(px), fy = py - Math.floor(py), fz = pz - Math.floor(pz)
  let u, v
  if (f < 2) { u = fx; v = fz } else if (f < 4) { u = fx; v = 1 - fy } else { u = fz; v = 1 - fy }
  const tx = Math.min(15, Math.max(0, (u * 16) | 0)), ty = Math.min(15, Math.max(0, (v * 16) | 0))
  const tt = f === 1 ? T.tex.top : f === 0 ? T.tex.bottom : T.tex.side
  const o = (ty * 16 + tx) * 3
  let sun = Math.max(0, n[0] * SUN[0] + n[1] * SUN[1] + n[2] * SUN[2])
  if (sun > 0 && cast(px + n[0] * 0.02, py + n[1] * 0.02, pz + n[2] * 0.02, SUN[0], SUN[1], SUN[2], 28, true)) sun *= 0.12 // sombra
  const a = f < 2 ? fx : f < 4 ? fx : fz, b = f < 2 ? fz : fy
  const ao = aoAt(hit.x + n[0], hit.y + n[1], hit.z + n[2], f, a, b)
  const light = (0.42 + 0.58 * sun) * (0.55 + 0.45 * ao) * (0.97 + 0.03 * hash3(hit.x, hit.y, hit.z))
  return [tt[o] * light, tt[o + 1] * light, tt[o + 2] * light]
}
function * renderGen (ex, ey, ez, yaw, pitch) { // gerador: cede o controle a cada linha para não travar o bot
  const out = new Uint8ClampedArray(W * H * 3)
  const { f, r, u } = basis(yaw, pitch)
  const tx = Math.tan(FOV * Math.PI / 360), ty = tx * H / W
  for (let py = 0; py < H; py++) {
    const ny = (1 - (py + 0.5) / H * 2) * ty
    for (let px = 0; px < W; px++) {
      const nx = ((px + 0.5) / W * 2 - 1) * tx
      let dx = f[0] + r[0] * nx + u[0] * ny, dy = f[1] + r[1] * nx + u[1] * ny, dz = f[2] + r[2] * nx + u[2] * ny
      const l = Math.hypot(dx, dy, dz); dx /= l; dy /= l; dz /= l
      const bg = sky(dx, dy, dz)
      let col = bg
      const hit = cast(ex, ey, ez, dx, dy, dz, MAXD, false)
      if (hit) {
        let t = hit.t
        if (TYPES[hit.ty].water) { // água translúcida: mostra o fundo tingido de azul
          const sf = shade(hit, ex, ey, ez, dx, dy, dz)
          const wx = ex + dx * (hit.t + 0.002), wy = ey + dy * (hit.t + 0.002), wz = ez + dz * (hit.t + 0.002) // saída da superfície
          const h2 = cast(wx, wy, wz, dx, dy, dz, MAXD, true)
          let under = bg, depth = 12
          if (h2) { under = shade(h2, wx, wy, wz, dx, dy, dz); depth = h2.t; t = hit.t + h2.t }
          const m = Math.min(0.88, 0.5 + depth * 0.08), fres = Math.pow(1 - Math.abs(dy), 3) * 0.4
          col = mix(mix(under, sf, m), bg, fres)
        } else col = shade(hit, ex, ey, ez, dx, dy, dz)
        const fog = 1 - Math.exp(-Math.pow(t / MAXD, 2) * 3.2)
        col = mix(col, mix(SKY_HOR, bg, 0.35), Math.min(fog, 1))
      }
      const o = (py * W + px) * 3
      out[o] = col[0]; out[o + 1] = col[1]; out[o + 2] = col[2]
    }
    yield
  }
  const cx = W >> 1, cy = H >> 1 // mira
  for (const [ax, ay] of [[0, 0], [1, 0], [2, 0], [-1, 0], [-2, 0], [0, 1], [0, 2], [0, -1], [0, -2]]) { const o = ((cy + ay) * W + cx + ax) * 3; out[o] = 255 - out[o]; out[o + 1] = 255 - out[o + 1]; out[o + 2] = 255 - out[o + 2] }
  return Buffer.from(out.buffer)
}
function render (...a) { const g = renderGen(...a); let r; while (!(r = g.next()).done); return r.value }

module.exports = { parseSubChunk, render, setSub, internType, typeAt, chunks, cast, TYPES }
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
const solid = (x, y, z) => { const t = typeAt(x, y, z); return t < 0 || (t > 0 && !TYPES[t].pass && !TYPES[t].water) } // não carregado = sólido; água não bloqueia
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
function frameLoop () { // desenha em fatias de ~10ms entre os ticks de rede
  if (!me.ready) return setTimeout(frameLoop, 200)
  const g = renderGen(me.x, me.y + EYE, me.z, me.yaw, me.pitch)
  const step = () => {
    const t0 = Date.now(); let r
    do r = g.next(); while (!r.done && Date.now() - t0 < 10)
    if (r.done) { send(2, r.value); setTimeout(frameLoop, 40) } else setImmediate(step)
  }
  step()
}
frameLoop()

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
