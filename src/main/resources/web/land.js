// The ground and the objects of a map, and everything that is done to them. A tile has the number that Tiles.kt gives it.

import { turnLamp } from './lamps.js';

/** The version of the game that this map maker is for. There is one for 667 and one for 634, for the server Void. */
export const REVISION = Number(document.documentElement.dataset.revision), VOID = REVISION === 634, NAME = REVISION === 667 ? 'Map maker' : 'Map maker ' + REVISION;
export const LEVELS = 4, STOREY = 30, STEPS = 16;
export const BLOCKED = 1, BRIDGE = 2;

/** The cache that this page shows, which is sent with all that it asks for */
export const page = { cache: null, id: Math.random().toString(36).slice(2) };

export async function call(path, body, raw) {
  const post = body !== undefined;
  const headers = { 'X-Page': page.id, ...(page.cache ? { 'X-Cache': page.cache } : {}) };
  const answer = await fetch('/api/' + path, post ? { method: 'POST', headers: { ...headers, 'X-Maps': '1' }, body: raw ? body : JSON.stringify(body) } : { headers });
  if (!answer.ok) throw Object.assign(new Error((await answer.json().catch(() => ({}))).error || 'The map maker did not answer'), { gone: answer.status === 409, answered: true });
  return answer;
}
export const json = async (path, body, raw) => (await call(path, body, raw)).json();
export const binary = async path => (await call(path)).arrayBuffer();

const isWall = shape => shape <= 3 || shape === 9;
/** What an object is to somebody who builds, by its shape */
export const kindOf = shape => isWall(shape) ? 'walls' : shape < 9 ? 'deco' : shape < 22 ? 'things' : 'low';

export class Land {
  constructor(data) {
    const [w, l, count] = new Uint32Array(data, 0, 3);
    this.w = w; this.l = l; this.area = w * l;
    const n = LEVELS * this.area;
    this.under = new Uint16Array(data, 12, n);
    this.over = new Uint16Array(data, 12 + n * 2, n);
    this.height = new Int16Array(data, 12 + n * 4, n);
    this.form = new Uint8Array(data, 12 + n * 6, n);
    this.flags = new Uint8Array(data, 12 + n * 7, n);
    this.objects = new Map();
    this.byTile = new Map();
    const list = new Int32Array(data.slice(12 + n * 8));
    for (let i = 0; i < count; i++) {
      const [number, id, shape, rot, level, x, y] = list.subarray(i * 7, i * 7 + 7);
      this.put({ n: number >>> 0, id, shape, rot, level, x, y });
    }
  }

  at(level, x, y) { return level * this.area + x * this.l + y; }
  has(x, y) { return x >= 0 && y >= 0 && x < this.w && y < this.l; }

  put(o) {
    this.objects.set(o.n, o);
    const at = this.at(o.level, o.x, o.y);
    if (!this.byTile.has(at)) this.byTile.set(at, new Set());
    this.byTile.get(at).add(o);
  }
  take(n) {
    const o = this.objects.get(n);
    if (!o) return;
    this.objects.delete(n);
    const at = this.at(o.level, o.x, o.y), here = this.byTile.get(at);
    here.delete(o);
    if (!here.size) this.byTile.delete(at);
    return o;
  }
  on(level, x, y) { return this.has(x, y) ? [...this.byTile.get(this.at(level, x, y)) || []] : []; }

  /** The height of a corner in steps, from the very bottom. Beside the map its edge goes on. */
  corner(level, x, y) {
    x = Math.max(0, Math.min(this.w - 1, x)); y = Math.max(0, Math.min(this.l - 1, y));
    let sum = 0;
    for (let i = 0, at = x * this.l + y; i <= level; i++, at += this.area) sum += this.height[at];
    return sum;
  }
  /** The height of any point in tiles */
  high(level, x, y) {
    const i = Math.floor(x), j = Math.floor(y), a = x - i, b = y - j;
    return ((this.corner(level, i, j) * (1 - a) + this.corner(level, i + 1, j) * a) * (1 - b) + (this.corner(level, i, j + 1) * (1 - a) + this.corner(level, i + 1, j + 1) * a) * b) / STEPS;
  }

  /** What cannot be walked on: 1 for the whole tile, and 2, 4, 8 and 16 for a wall in the west, north, east and south. 32 and 64 are walls
   * across it, from the south west and from the north west. With seen, without the walls that nobody can see. */
  walls(level, things, seen = false) {
    const out = new Uint8Array(this.area);
    const add = (x, y, bit) => { if (this.has(x, y)) out[x * this.l + y] |= bit; };
    const side = (x, y, rot) => { // a wall also blocks from the other side
      add(x, y, 2 << rot);
      const [i, j] = [[-1, 0], [0, 1], [1, 0], [0, -1]][rot];
      add(x + i, y + j, 2 << (rot + 2 & 3));
    };
    for (let x = 0; x < this.w; x++) for (let y = 0; y < this.l; y++) {
      const tile = x * this.l + y;
      // Under a bridge the level above counts
      const from = this.flags[this.area + tile] & BRIDGE ? level + 1 : level;
      if (from < LEVELS && this.flags[from * this.area + tile] & BLOCKED) out[tile] |= 1;
    }
    for (const o of this.objects.values()) {
      const thing = things.get(o.id);
      if (!thing?.solid || seen && thing.hidden) continue;
      const level2 = this.flags[this.at(1, o.x, o.y)] & BRIDGE ? o.level - 1 : o.level;
      if (level2 !== level) continue;
      if (o.shape === 9) add(o.x, o.y, o.rot & 1 ? 64 : 32);
      if (o.shape === 0) side(o.x, o.y, o.rot);
      else if (o.shape === 2) { side(o.x, o.y, o.rot); side(o.x, o.y, o.rot + 1 & 3); }
      else if (o.shape >= 9 && o.shape <= 11) {
        const [w, l] = size(thing, o.shape, o.rot);
        for (let i = 0; i < w; i++) for (let j = 0; j < l; j++) add(o.x + i, o.y + j, 1);
      }
    }
    return out;
  }
}

/** How many tiles an object takes to the east and to the north */
export function size(thing, shape, rot) {
  if (!thing || shape < 9 || shape > 11 && shape !== 22) return [1, 1];
  return rot & 1 ? [thing.length, thing.width] : [thing.width, thing.length];
}

/** The numbers of objects that are on the map a second time: the same one, turned the same way, on the same tile. Nobody can see that there are two. */
export function doubles(land) {
  const seen = new Set(), more = [];
  for (const o of land.objects.values()) { const key = [o.id, o.shape, o.rot, o.level, o.x, o.y].join(); if (seen.has(key)) more.push(o.n); else seen.add(key); }
  return more;
}

/** Things that cannot be on the same tile together: a new wall takes the place of the old one */
export function place(shape) { return isWall(shape) ? 0 : shape <= 8 ? 1 : shape === 22 ? 3 : 2; }

/**
 * Does things to a map that is the owner's, remembers how it was before, and tells the program about it. What belongs together, such as one
 * stroke of a brush, is between begin and end.
 */
export class Editor {
  constructor(info, land, tell) {
    this.info = info; this.land = land; this.tell = tell;
    // Agents give the odd numbers to what they make
    this.next = info.highest + 2 & ~1;
    this.done = []; this.undone = [];
    this.stroke = null;
    this.waiting = { tiles: new Set(), add: new Set(), remove: new Set(), rest: new Set() };
    this.sending = null; this.failed = null; this.gone = false;
  }

  begin(name) { this.end(); this.stroke = { name, tiles: new Map(), objects: new Map(), rest: new Map() }; }

  end() {
    const s = this.stroke;
    this.stroke = null;
    if (!s || !s.tiles.size && !s.objects.size && !s.rest.size) return false;
    for (const [i, before] of s.tiles) s.tiles.set(i, [before, this.tile(i)]);
    for (const [n, before] of s.objects) s.objects.set(n, [before, this.land.objects.get(n) || null]);
    for (const [key, before] of s.rest) s.rest.set(key, [before, this.info[key]]);
    this.done.push(s);
    if (this.done.length > 300) this.done.shift();
    this.undone = [];
    this.tell('history');
    return true;
  }

  /** Everything in one go. @return whether that changed anything */
  once(name, what) { this.begin(name); let changed; try { what(); } finally { changed = this.end(); } return changed; }

  tile(i) { const l = this.land; return [l.under[i], l.over[i], l.form[i], l.flags[i], l.height[i]]; }

  set(i, under, over, form, flags, height) {
    const l = this.land;
    if (height !== undefined) { height = Math.max(0, Math.min(255, Math.round(height))); if (height === 1) height = 0; }
    const now = this.tile(i), to = [under ?? now[0], over ?? now[1], form ?? now[2], flags ?? now[3], height ?? now[4]];
    if (to.every((v, k) => v === now[k])) return false;
    if (this.stroke && !this.stroke.tiles.has(i)) this.stroke.tiles.set(i, now);
    [l.under[i], l.over[i], l.form[i], l.flags[i], l.height[i]] = to;
    this.waiting.tiles.add(i);
    this.tell('tile', i);
    this.send();
    return true;
  }

  /** Sets a corner to a height from the very bottom, in steps */
  raise(level, x, y, high) {
    const below = level ? this.land.corner(level - 1, x, y) : 0;
    return this.set(this.land.at(level, x, y), undefined, undefined, undefined, undefined, high - below);
  }

  add(o) {
    if (!this.land.has(o.x, o.y) || o.level < 0 || o.level > 3) return null;
    if (!o.n) { o = { ...o, n: this.next }; this.next += 2; }
    o = { ...o, rot: o.rot & 3 };
    if (!this.stroke.objects.has(o.n)) this.stroke.objects.set(o.n, this.land.objects.get(o.n) || null);
    this.change(o.n, o);
    return o;
  }
  remove(n) {
    const o = this.land.objects.get(n);
    if (!o) return;
    if (!this.stroke.objects.has(n)) this.stroke.objects.set(n, o);
    this.change(n, null);
    return o;
  }
  change(n, o) {
    this.land.take(n);
    if (o) this.land.put(o);
    this.waiting.add.delete(n); this.waiting.remove.delete(n);
    (o ? this.waiting.add : this.waiting.remove).add(n);
    this.tell('objects');
    this.send();
  }

  /** Changes the NPCs, the links, the sky, the start or the name */
  put(key, value) {
    if (this.stroke && !this.stroke.rest.has(key)) this.stroke.rest.set(key, this.info[key]);
    this.info[key] = value;
    this.waiting.rest.add(key);
    this.tell(key);
    this.send();
  }

  undo() { this.end(); this.replay(this.done, this.undone, 0); }
  redo() { this.end(); this.replay(this.undone, this.done, 1); }
  replay(from, to, side) {
    const s = from.pop();
    if (!s) return;
    const { npcs, lamps } = this.info;
    for (const [i, both] of s.tiles) this.set(i, ...both[side]);
    for (const [n, both] of s.objects) this.change(n, both[side]);
    for (const [key, both] of s.rest) this.put(key, both[side]);
    to.push(s);
    this.tell('back', { npcs, lamps });
    this.tell('history', s.name);
  }

  /** Takes over what an agent did, as one step that can be undone. The program knows it already, and what is still on its way there is newer. */
  outside({ tiles = [], add = [], remove = [], ...rest }) {
    const mine = this.waiting, some = new Set([...mine.add, ...mine.remove]), { npcs, lamps } = this.info;
    this.begin('Agent');
    this.waiting = { tiles: new Set(), add: new Set(), remove: new Set(), rest: new Set() }; this.quiet = true;
    try {
      for (let i = 0; i < tiles.length; i += 6) if (!mine.tiles.has(tiles[i])) this.set(...tiles.slice(i, i + 6));
      for (const n of remove) if (!some.has(n)) this.remove(n);
      for (let i = 0; i < add.length; i += 7) { const [n, id, shape, rot, level, x, y] = add.slice(i, i + 7); if (!some.has(n)) this.add({ n, id, shape, rot, level, x, y }); }
      for (const [key, value] of Object.entries(rest)) if (!mine.rest.has(key)) this.put(key, value);
    } finally { this.waiting = mine; this.quiet = false; this.end(); }
    this.tell('back', { npcs, lamps });
    if (!this.sending) this.tell('sent');
  }

  /** Sends what has changed since the last time, one after the other */
  send() {
    if (this.sending || this.gone || this.quiet) return;
    this.sending = new Promise(done => setTimeout(done, 25)).then(async () => {
      const w = this.waiting, change = {};
      this.waiting = { tiles: new Set(), add: new Set(), remove: new Set(), rest: new Set() };
      if (w.tiles.size) { change.tiles = []; for (const i of w.tiles) change.tiles.push(i, ...this.tile(i)); }
      if (w.remove.size) change.remove = [...w.remove];
      if (w.add.size) { change.add = []; for (const n of w.add) { const o = this.land.objects.get(n); if (o) change.add.push(n, o.id, o.shape, o.rot, o.level, o.x, o.y); } }
      for (const key of w.rest) change[key] = this.info[key];
      try {
        this.tell('chunks', (await json('edit?id=' + this.info.id, change)).chunks);
        this.failed = null;
      } catch (e) {
        if (e.gone) { this.gone = true; this.failed = null; return this.tell('gone', e.message); }
        // It is tried again with the next change, and nothing is lost until then
        for (const key of ['tiles', 'add', 'remove', 'rest']) for (const one of w[key]) this.waiting[key].add(one);
        this.failed = e.message;
        this.tell('failed', e.message);
        await new Promise(done => setTimeout(done, 1500));
      }
    }).finally(() => {
      this.sending = null;
      const w = this.waiting;
      if (w.tiles.size || w.add.size || w.remove.size || w.rest.size) this.send();
      else this.tell('sent');
    });
  }
  /**
   * Goes on with the same map after it became larger or smaller. Everything lies that many tiles further to the east and north now. What was done
   * before can still be undone, except on tiles that are gone.
   */
  resized(land, dx, dy) {
    const old = this.land, on = o => land.has(o.x, o.y), by = o => ({ ...o, x: o.x + dx, y: o.y + dy }), here = this.info.id;
    const object = o => { const n = o && by(o); return n && on(n) ? n : null; };
    const rest = (key, v) => key === 'start' ? [v[0], Math.max(0, Math.min(land.w - 1, v[1] + dx)), Math.max(0, Math.min(land.l - 1, v[2] + dy))]
      : key === 'npcs' ? v.map(by).filter(on)
      : key === 'lamps' ? v.map(o => ({ ...o, x: o.x + dx * 128, y: o.y + dy * 128 })).filter(o => land.has(o.x >> 7, o.y >> 7))
      : key === 'links' ? v.map(o => o.map === here ? { ...by(o), toX: o.toX + dx, toY: o.toY + dy } : by(o)).filter(o => on(o) && (o.map !== here || land.has(o.toX, o.toY))) : v;
    const move = s => {
      const tiles = new Map(), objects = new Map();
      for (const [i, both] of s.tiles) { const x = (i % old.area / old.l | 0) + dx, y = i % old.l + dy; if (land.has(x, y)) tiles.set(land.at(i / old.area | 0, x, y), both); }
      for (const [n, both] of s.objects) { const moved = both.map(object); if (moved[0] || moved[1]) objects.set(n, moved); }
      return { name: s.name, tiles, objects, rest: new Map([...s.rest].map(([key, both]) => [key, both.map(v => rest(key, v))])) };
    };
    const some = s => s.tiles.size || s.objects.size || s.rest.size;
    this.done = this.done.map(move).filter(some); this.undone = this.undone.map(move).filter(some);
    this.land = land;
  }

  /** Waits until the program knows everything */
  async settle() { this.end(); while (this.sending) await this.sending; }
}

// ------------------------------------------------------------------------------------------------------------------------- floors

/** Cuts the corners off a floor, so that its edge is a slope and not a staircase. Shape 1 covers the south west half, and turns clockwise. */
export function smooth(ed, level, tiles, over) {
  const l = ed.land;
  const same = (x, y) => l.has(x, y) ? l.over[l.at(level, x, y)] === over : null;
  const seen = new Set();
  for (const [cx, cy] of tiles) for (const [x, y] of [[cx, cy], [cx - 1, cy], [cx + 1, cy], [cx, cy - 1], [cx, cy + 1]]) {
    const i = l.has(x, y) ? l.at(level, x, y) : -1;
    if (i < 0 || seen.has(i)) continue;
    seen.add(i);
    if (l.over[i] !== over || l.form[i] > 7) continue; // other shapes were chosen by somebody
    const w = same(x - 1, y) ?? true, n = same(x, y + 1) ?? true, e = same(x + 1, y) ?? true, s = same(x, y - 1) ?? true;
    const turn = w && s && !n && !e ? 0 : w && n && !s && !e ? 1 : n && e && !w && !s ? 2 : e && s && !w && !n ? 3 : -1;
    ed.set(i, l.under[i] || nearUnder(l, level, x, y), undefined, turn < 0 ? 0 : 4 + turn);
  }
}

/** A soft floor for a tile that has none: the most common beside it */
export function nearUnder(l, level, x, y) {
  const count = new Map();
  for (let i = x - 1; i <= x + 1; i++) for (let j = y - 1; j <= y + 1; j++) if (l.has(i, j)) { const u = l.under[l.at(level, i, j)]; if (u) count.set(u, (count.get(u) || 0) + 1); }
  return [...count].sort((a, b) => b[1] - a[1])[0]?.[0] ?? 0;
}

// ------------------------------------------------------------------------------------------------------------------------- pieces

/** The lamps on some tiles. Their places are in steps of 1/128 of a tile. */
export const within = (lamps, x, y, w, l) => lamps.filter(o => o.x >= x * 128 && o.y >= y * 128 && o.x < (x + w) * 128 && o.y < (y + l) * 128);

/** A copy of a piece of world, to be put down somewhere else. Its heights are over its lowest corner. */
export function lift(land, x, y, w, l, npcs = [], lamps = [], out = null) {
  const s = { w, l, tiles: [], high: [], objects: [], npcs: [], lamps: within(lamps, x, y, w, l).map(o => ({ ...o, x: o.x - x * 128, y: o.y - y * 128 })) };
  let low = Infinity;
  for (let i = 0; i <= w; i++) for (let j = 0; j <= l; j++) low = Math.min(low, land.corner(0, x + i, y + j));
  for (let level = 0; level < LEVELS; level++) {
    for (let i = 0; i < w; i++) for (let j = 0; j < l; j++) {
      const at = land.at(level, x + i, y + j);
      s.tiles.push(land.under[at], land.over[at], land.form[at], land.flags[at]);
      for (const o of land.byTile.get(at) || []) if (!out?.has(o.n)) s.objects.push({ id: o.id, shape: o.shape, rot: o.rot, level, x: i, y: j });
    }
    // One more corner to the north and east, since a turned piece needs those
    for (let i = 0; i <= w; i++) for (let j = 0; j <= l; j++) s.high.push(land.corner(level, x + i, y + j) - (level ? land.corner(level - 1, x + i, y + j) : low));
  }
  for (const n of npcs) if (n.x >= x && n.y >= y && n.x < x + w && n.y < y + l) s.npcs.push({ ...n, x: n.x - x, y: n.y - y });
  return s;
}

/** Turns a piece clockwise once */
export function turn(s, things) {
  const t = { w: s.l, l: s.w, tiles: [], high: [], objects: [], npcs: [], lamps: (s.lamps || []).map(o => turnLamp(o, s.w)) };
  for (let level = 0; level < LEVELS; level++) {
    for (let i = 0; i < t.w; i++) for (let j = 0; j < t.l; j++) {
      const at = (level * s.w * s.l + (s.w - 1 - j) * s.l + i) * 4, form = s.tiles[at + 2];
      t.tiles.push(s.tiles[at], s.tiles[at + 1], s.tiles[at + 1] ? form & ~3 | form + 1 & 3 : 0, s.tiles[at + 3]);
    }
    for (let i = 0; i <= t.w; i++) for (let j = 0; j <= t.l; j++) t.high.push(s.high[level * (s.w + 1) * (s.l + 1) + (s.w - j) * (s.l + 1) + i]);
  }
  for (const o of s.objects) t.objects.push({ ...o, rot: o.rot + 1 & 3, x: o.y, y: s.w - o.x - size(things.get(o.id), o.shape, o.rot)[0] });
  for (const n of s.npcs) t.npcs.push({ ...n, x: n.y, y: s.w - 1 - n.x, direction: n.direction + 2 & 7 });
  return t;
}

/** How far the land around a piece is changed to run up to it */
const AROUND = 5;

const isRoof = shape => shape > 11 && shape < 22;
/** The tiles that a wall has beside it, by its turn: west, north, east, south */
const BESIDE = [[-1, 0], [0, 1], [1, 0], [0, -1]];

/**
 * Looks for houses that an area cuts through. A house is what one roof covers, with the walls around it: walls alone do not count, since fences and
 * town walls join houses that have nothing to do with each other. If most of a house is inside, the area grows around all of it, and otherwise the
 * part of it that is inside is left out.
 *
 * @return the area, and the numbers of the objects that do not belong in it
 */
export function whole(land, area, things, most = 128) {
  const tile = (x, y) => x * land.l + y, roofs = new Uint8Array(land.w * land.l), walls = new Map(), seen = new Map();
  for (const o of land.objects.values()) {
    const thing = things.get(o.id);
    if (isRoof(o.shape)) roofs[tile(o.x, o.y)] = 2;
    // Porches and towers have roofs of loose parts without a name, on the floors above
    else if (o.level && (o.shape === 10 || o.shape === 11) && thing && (!thing.name || thing.name === 'null')) { const [w, l] = size(thing, o.shape, o.rot); for (let i = 0; i < w; i++) for (let j = 0; j < l; j++) if (land.has(o.x + i, o.y + j)) roofs[tile(o.x + i, o.y + j)] ||= 1; }
    else if (isWall(o.shape)) { const t = tile(o.x, o.y); if (!walls.has(t)) walls.set(t, []); walls.get(t).push(o); }
  }
  const has = (a, x, y) => x >= a.x && y >= a.y && x < a.x + a.w && y < a.y + a.l;
  let houses = [];
  const house = (x, y) => {
    const h = { roof: [[x, y]], objects: new Set(), x, y, x2: x, y2: y }, wide = (i, j) => { h.x = Math.min(h.x, i); h.y = Math.min(h.y, j); h.x2 = Math.max(h.x2, i); h.y2 = Math.max(h.y2, j); };
    seen.set(tile(x, y), h);
    for (let k = 0; k < h.roof.length; k++) {
      const [i, j] = h.roof[k]; wide(i, j);
      for (const [a, b] of BESIDE) if (land.has(i + a, j + b) && roofs[tile(i + a, j + b)] && !seen.has(tile(i + a, j + b))) { seen.set(tile(i + a, j + b), h); h.roof.push([i + a, j + b]); }
      for (let level = 0; level < LEVELS; level++) for (const o of land.on(level, i, j)) h.objects.add(o.n);
      // A wall can stand on the tile beside the roof, with its face to the house
      for (let side = 0; side < 4; side++) {
        const [a, b] = BESIDE[side], t = tile(i + a, j + b);
        if (!land.has(i + a, j + b) || roofs[t]) continue;
        for (const o of walls.get(t) || []) { const faces = o.shape === 0 ? [o.rot + 2 & 3] : o.shape === 2 ? [o.rot + 2 & 3, o.rot + 3 & 3] : []; if (faces.includes(side)) { h.objects.add(o.n); wide(i + a, j + b); } }
      }
    }
    return h;
  };
  let a = { ...area }, grown = true;
  while (grown) {
    grown = false; houses = []; seen.clear();
    for (let x = a.x; x < a.x + a.w; x++) for (let y = a.y; y < a.y + a.l; y++) if (land.has(x, y) && roofs[tile(x, y)] && !seen.has(tile(x, y))) houses.push(house(x, y));
    // The walls of a house can be inside while its roof begins just beside the area
    for (let x = a.x - 1; x <= a.x + a.w; x++) for (let y = a.y - 1; y <= a.y + a.l; y++) if (land.has(x, y) && roofs[tile(x, y)] && !seen.has(tile(x, y))) houses.push(house(x, y));
    // Without a real roof it is a town wall or a tower, and a part of that is fine
    for (const h of houses = houses.filter(h => h.roof.some(([x, y]) => roofs[tile(x, y)] === 2))) {
      h.all = has(a, h.x, h.y) && has(a, h.x2, h.y2);
      if (h.all || h.roof.filter(([x, y]) => has(a, x, y)).length * 2 < h.roof.length) continue;
      const x = Math.min(a.x, h.x), y = Math.min(a.y, h.y), w = Math.max(a.x + a.w, h.x2 + 1) - x, l = Math.max(a.y + a.l, h.y2 + 1) - y;
      if (w <= most && l <= most) { a = { x, y, w, l }; grown = true; break; }
    }
  }
  const mine = new Set(houses.filter(h => h.all).flatMap(h => [...h.objects])), out = new Set();
  for (const h of houses) if (!h.all) for (const n of h.objects) { const o = land.objects.get(n); if (!mine.has(n) && has(a, o.x, o.y)) out.add(n); }
  return { area: a, out };
}

/** All that a piece can bring */
export const ALL = { over: true, under: true, heights: true, things: true, walls: true, deco: true, low: true, flags: true, above: true, lamps: true, people: true };

/** A piece out of a file, if it is one. What this cache does not have is left out. @return the piece, and how many objects and floors were left out */
export function openPiece(text, has, soft, hard) {
  const wrong = () => { throw new Error('This is not a piece of a map'); };
  let p; try { p = JSON.parse(text); } catch { wrong(); }
  const whole = (v, low, high) => Number.isInteger(v) && v >= low && v <= high, list = v => v === undefined ? [] : Array.isArray(v) ? v : wrong();
  if (!p || !whole(p.w, 1, 256) || !whole(p.l, 1, 256) || list(p.tiles).length !== LEVELS * p.w * p.l * 4 || list(p.high).length !== LEVELS * (p.w + 1) * (p.l + 1) || !p.high.every(Number.isFinite)) wrong();
  const s = { w: p.w, l: p.l, tiles: [...p.tiles], high: [...p.high], objects: [], npcs: [], lamps: [] }; let objects = 0, floors = 0;
  if (p.only === 'objects') s.only = 'objects';
  for (let i = 0; i < s.tiles.length; i += 4) {
    const t = s.tiles; if (!whole(t[i], 0, 32767) || !whole(t[i + 1], 0, 32767) || !whole(t[i + 2], 0, 47) || !whole(t[i + 3], 0, 31)) wrong();
    if (t[i] && !soft.has(t[i] - 1)) { t[i] = 0; floors++; }
    if (t[i + 1] && !hard.has(t[i + 1] - 1)) { t[i + 1] = t[i + 2] = 0; floors++; }
  }
  const inside = o => o && whole(o.level, 0, LEVELS - 1) && whole(o.x, 0, p.w - 1) && whole(o.y, 0, p.l - 1) && whole(o.id, 0, 1e6);
  for (const o of list(p.objects)) { if (!inside(o) || !whole(o.shape, 0, 22) || !whole(o.rot, 0, 3)) wrong(); if (has(o.id)) s.objects.push({ id: o.id, shape: o.shape, rot: o.rot, level: o.level, x: o.x, y: o.y }); else objects++; }
  for (const n of list(p.npcs)) { if (!inside(n) || !whole(n.direction, 0, 7)) wrong(); s.npcs.push({ id: n.id, level: n.level, x: n.x, y: n.y, direction: n.direction }); }
  for (const o of list(p.lamps)) {
    if (!o || !whole(o.level, 0, 3) || !whole(o.x, 0, p.w * 128 - 1) || !whole(o.y, 0, p.l * 128 - 1) || !whole(o.high, 0, 65535) || !whole(o.reach, 0, 24) || !whole(o.colour, 0, 65535) || !whole(o.flicker ?? 0, 0, 31) || !whole(o.phase ?? 0, 0, 7) || o.rows && (list(o.rows).length !== o.reach * 2 + 1 || !o.rows.every(v => whole(v, 0, 65535)))) wrong();
    s.lamps.push({ ...o });
  }
  return { piece: s, objects, floors };
}

/** Puts a piece down with its south west corner on a tile. @param how what of it, see ALL, and clear for taking away what is there of the same */
export function drop(ed, s, x, y, how) {
  const land = ed.land;
  let base = Infinity;
  if (how.base !== undefined) base = how.base;
  else for (let i = 0; i <= s.w; i++) for (let j = 0; j <= s.l; j++) if (land.has(x + i, y + j)) base = Math.min(base, land.corner(0, x + i, y + j));
  const levels = how.above ? LEVELS : 1, brings = o => how[kindOf(o.shape)] && o.level < levels;
  for (let level = 0; level < levels; level++) for (let i = 0; i < s.w; i++) for (let j = 0; j < s.l; j++) {
    if (!land.has(x + i, y + j)) continue;
    const at = land.at(level, x + i, y + j), from = (level * s.w * s.l + i * s.l + j) * 4;
    const empty = !s.tiles[from] && !s.tiles[from + 1];
    if (how.clear) for (const o of land.on(level, x + i, y + j)) if (brings(o)) ed.remove(o.n);
    if (level > 0 || !empty) ed.set(at, how.under ? s.tiles[from] : undefined, how.over ? s.tiles[from + 1] : undefined, how.over ? s.tiles[from + 2] : undefined, how.flags ? s.tiles[from + 3] : undefined);
  }
  if (how.heights) {
    // With the corners on the far sides, or the last walls and roofs would hang down to the land beside them
    const high = (level, i, j) => s.high[level * (s.w + 1) * (s.l + 1) + i * (s.l + 1) + j] + (level ? 0 : base);
    for (let level = 0; level < levels; level++) for (let i = 0; i <= s.w; i++) for (let j = 0; j <= s.l; j++) if (land.has(x + i, y + j)) ed.set(land.at(level, x + i, y + j), undefined, undefined, undefined, undefined, high(level, i, j));
    // The land around it runs up to it, but not where something is built
    const built = (i, j) => [[0, 0], [-1, 0], [0, -1], [-1, -1]].some(([a, b]) => { for (let level = 0; level < LEVELS; level++) if (land.on(level, i + a, j + b).some(o => isWall(o.shape) || isRoof(o.shape))) return true; return false; });
    for (let i = -AROUND; i <= s.w + AROUND; i++) for (let j = -AROUND; j <= s.l + AROUND; j++) {
      const a = Math.max(0, Math.min(s.w, i)), b = Math.max(0, Math.min(s.l, j)), far = Math.hypot(i - a, j - b);
      if (!far || far > AROUND || !land.has(x + i, y + j) || built(x + i, y + j)) continue;
      const t = far / (AROUND + 1), k = t * t * (3 - 2 * t), now = land.corner(0, x + i, y + j);
      ed.raise(0, x + i, y + j, high(0, a, b) * (1 - k) + now * k);
    }
  }
  const made = [];
  for (const o of s.objects) if (brings(o)) { const one = ed.add({ ...o, x: x + o.x, y: y + o.y }); if (one) made.push(one); }
  if (how.people && s.npcs.length) ed.put('npcs', [...ed.info.npcs, ...s.npcs.filter(n => n.level < levels).map(n => ({ ...n, x: n.x + x, y: n.y + y })).filter(n => land.has(n.x, n.y))]);
  let lamps = ed.info.lamps || [];
  if (how.clear && how.lamps) { const gone = new Set(within(lamps, x, y, s.w, s.l).filter(o => o.level < levels)); lamps = lamps.filter(o => !gone.has(o)); }
  if (how.lamps && s.lamps) lamps = [...lamps, ...s.lamps.filter(o => o.level < levels).map(o => ({ ...o, x: o.x + x * 128, y: o.y + y * 128 })).filter(o => land.has(Math.floor(o.x / 128), Math.floor(o.y / 128)))];
  if (lamps.length !== (ed.info.lamps || []).length || how.lamps && s.lamps?.length) ed.put('lamps', lamps);
  return made;
}

// ------------------------------------------------------------------------------------------------------------------------- hills

/** Smooth random numbers from -1 to 1 */
export function noise(x, y, seed = 1) {
  const random = (i, j) => { let h = Math.imul(i, 374761393) + Math.imul(j, 668265263) + Math.imul(seed, 1274126177); h = Math.imul(h ^ h >>> 13, 1103515245); return ((h ^ h >>> 16) >>> 0) / 2147483648 - 1; };
  const i = Math.floor(x), j = Math.floor(y), ease = t => t * t * (3 - 2 * t), a = ease(x - i), b = ease(y - j);
  return (random(i, j) * (1 - a) + random(i + 1, j) * a) * (1 - b) + (random(i, j + 1) * (1 - a) + random(i + 1, j + 1) * a) * b;
}
export const hills = (x, y, seed) => noise(x / 24, y / 24, seed) * 0.6 + noise(x / 11, y / 11, seed + 1) * 0.3 + noise(x / 5, y / 5, seed + 2) * 0.1;

/**
 * What the open ground of a land has: its soft floors with how much of it has each out of 100, and how often a tile has the same one as the tile beside
 * it. What is within three tiles of paths, water and houses does not count, unless there is hardly anything else.
 */
export function groundOf(land) {
  const count = near => {
    const floors = new Map(); let all = 0, pairs = 0, same = 0;
    const open = (x, y) => { for (let i = x - near; i <= x + near; i++) for (let j = y - near; j <= y + near; j++) if (land.has(i, j)) { const t = land.at(0, i, j); if (land.over[t] || land.flags[t] & 4) return false; } return land.under[land.at(0, x, y)] > 0; };
    for (let y = 0; y < land.l; y++) for (let x = 0, before = false; x < land.w; x++) {
      const now = open(x, y); if (now) { const u = land.under[land.at(0, x, y)]; all++; floors.set(u - 1, (floors.get(u - 1) || 0) + 1); if (before) { pairs++; if (land.under[land.at(0, x - 1, y)] === u) same++; } } before = now;
    }
    return { all, same: pairs ? Math.round(same / pairs * 100) : 100, floors: [...floors].sort((a, b) => b[1] - a[1]).map(([id, n]) => [id, Math.round(n / all * 100)]).filter(([, n]) => n) };
  };
  const far = count(3); return far.all >= 100 ? far : count(0);
}

/** Ground of the game, counted with groundOf in one square of the 667 cache each. The game hardly has one floor only, and the client blends them. */
const LATER = [
  { name: 'Fields', tip: 'Green fields, as around Rimmington', same: 32, floors: [[162, 25], [48, 24], [160, 22], [159, 21], [62, 4], [65, 2], [163, 2]] },
  { name: 'Woods', tip: 'Darker green, as in the woods west of Lumbridge', same: 42, floors: [[162, 44], [160, 27], [48, 23], [159, 4], [102, 2], [9, 1]] },
  { name: 'Edgeville', tip: 'Rough grass with some earth, as in Edgeville', same: 27, floors: [[48, 24], [159, 21], [162, 20], [160, 20], [163, 6], [62, 5], [63, 4]] },
  { name: 'Seers', tip: "Warm and light, as south of Seers' Village", same: 49, floors: [[48, 34], [49, 26], [47, 23], [21, 11], [63, 6], [62, 1]] },
  { name: 'Ardougne', tip: 'Fresh green and earth, as north of Ardougne', same: 71, floors: [[49, 28], [47, 16], [62, 14], [92, 13], [48, 10], [63, 8], [65, 6], [21, 5]] },
  { name: 'Gnomes', tip: 'Bright green, as at the Gnome Stronghold', same: 60, floors: [[47, 37], [49, 19], [63, 17], [21, 13], [48, 11], [62, 3]] },
  { name: 'Elf land', tip: 'Deep green, as in Tirannwn', same: 84, floors: [[47, 63], [92, 37]] },
  { name: 'Feldip Hills', tip: 'Earth and warm grass, as in the Feldip Hills', same: 89, floors: [[62, 46], [63, 27], [48, 12], [49, 9], [47, 6]] },
  { name: 'Swamp', tip: 'Dark and wet, as south of Lumbridge', same: 69, floors: [[102, 42], [9, 19], [161, 19], [23, 13], [61, 5]] },
  { name: 'Mort Myre', tip: 'The sick green of Mort Myre', same: 53, floors: [[161, 42], [114, 32], [92, 11], [52, 7], [102, 7]] },
  { name: 'Jungle', tip: 'Large green patches, as on Karamja', same: 89, floors: [[49, 46], [99, 30], [98, 19], [54, 3], [56, 2]] },
  { name: 'Coast', tip: "Grass and sand, as at Mos Le'Harmless", same: 88, floors: [[47, 34], [48, 23], [67, 19], [61, 10], [49, 7], [128, 6], [27, 1]] },
  { name: 'Al Kharid', tip: 'Sand and dry grass, as on the way to Al Kharid', same: 55, floors: [[61, 29], [60, 26], [27, 10], [63, 8], [162, 7], [160, 7], [48, 6], [125, 3], [128, 2]] },
  { name: 'Desert', tip: 'Sand, as in the Kharidian Desert', same: 63, floors: [[61, 48], [60, 45], [125, 6], [27, 1]] },
  { name: 'Rellekka', tip: 'Cold grass and earth, as in Rellekka', same: 52, floors: [[96, 21], [93, 21], [49, 19], [95, 13], [160, 12], [159, 8], [63, 3], [62, 1]] },
  { name: 'Snow', tip: 'Snow only, as north of the Wilderness', same: 99, floors: [[25, 93], [57, 7]] },
  { name: 'Snow and earth', tip: 'Snow and bare earth, as at Trollheim', same: 90, floors: [[57, 63], [13, 20], [15, 9], [12, 3], [25, 3], [136, 3]] },
  { name: 'Wilderness', tip: 'Grey and brown, as just north of Edgeville', same: 62, floors: [[144, 32], [62, 25], [145, 25], [63, 10], [49, 4], [146, 4], [48, 1]] },
  { name: 'Ashes', tip: 'Nearly black, as deep in the Wilderness', same: 88, floors: [[149, 32], [147, 18], [148, 16], [71, 11], [63, 9], [144, 8], [146, 3], [56, 3]] },
  { name: 'Lava land', tip: 'Grey and black, as around the lava in the Wilderness', same: 73, floors: [[56, 29], [148, 29], [149, 28], [55, 10], [71, 3], [147, 2]] },
];
/** Those that are others in 634, counted in the same squares of its cache. Some floors of 667 are not there yet. */
const EARLIER = {
  Fields: { same: 84, floors: [[47, 49], [48, 28], [49, 12], [62, 9], [65, 2]] },
  Woods: { same: 63, floors: [[48, 36], [49, 28], [47, 20], [21, 8], [92, 3], [62, 3], [52, 1]] },
  Edgeville: { same: 83, floors: [[22, 32], [48, 17], [63, 15], [49, 12], [62, 12], [47, 9], [145, 3], [21, 1]] },
  Swamp: { same: 70, floors: [[48, 24], [92, 23], [23, 17], [63, 9], [49, 6], [47, 6], [61, 5], [21, 4], [53, 4], [62, 1], [60, 1]] },
  'Mort Myre': { same: 53, floors: [[53, 42], [114, 32], [47, 11], [52, 7], [49, 7]] },
  'Al Kharid': { same: 63, floors: [[61, 29], [60, 26], [92, 15], [27, 10], [63, 8], [23, 6], [125, 3], [128, 2]] },
  Rellekka: { same: 73, floors: [[96, 35], [95, 21], [93, 21], [49, 13], [63, 6], [62, 4]] },
  Snow: { same: 100, floors: [[25, 100]] },
  'Snow and earth': { same: 97, floors: [[57, 66], [25, 14], [15, 10], [91, 8], [93, 2]] },
  Wilderness: { same: 63, floors: [[144, 30], [62, 28], [145, 22], [63, 11], [49, 4], [146, 4], [48, 1]] },
};
export const MIXES = REVISION === 634 ? LATER.map(m => ({ ...m, ...EARLIER[m.name] })) : LATER;
/** From fine to large patches: how large they are, and how often a tile then has the same floor as the one beside it is worked out from the floors */
const PATCHES = [[9, 3.2, 0.4], [9, 3.2, 0.12], [10, 4, 0], [14, 7, 0], [22, 11, 0], [40, 22, 0]], steps = [], ranks = new Map();
const uneven = (x, y, [large, small, fine]) => noise(x / large, y / large, 41) * 0.55 + noise(x / small, y / small, 42) * 0.4 + noise(x, y, 43) * fine;
const stepsOf = k => { if (!steps[k]) { const s = steps[k] = []; for (let i = 0; i < 128; i++) for (let j = 0; j < 128; j++) s.push(uneven(i, j, PATCHES[k])); s.sort((a, b) => a - b); } return steps[k]; };
/** Where each floor of a mix ends, for patches of a size */
const endsOf = (mix, k) => { const s = stepsOf(k), all = mix.floors.reduce((n, [, share]) => n + share, 0); let sum = 0; return mix.floors.map(([, share]) => { sum += share; return s[Math.min(s.length - 1, Math.floor(sum / all * s.length))]; }); };
const pick = (mix, ends, v) => { for (let i = 0; i < ends.length - 1; i++) if (v < ends[i]) return mix.floors[i][0]; return mix.floors.at(-1)[0]; };
/** The floor of a mix for a tile. It is always the same one there, so that painting over it again changes nothing. */
export function mixed(mix, x, y) {
  const key = JSON.stringify([mix.floors, mix.same]); let rank = ranks.get(key);
  if (!rank) {
    let best = 1e9;
    for (let k = 0; k < PATCHES.length; k++) {
      const ends = endsOf(mix, k); let same = 0; for (let i = 0; i < 64; i++) for (let j = 0; j < 64; j++) if (pick(mix, ends, uneven(i, j, PATCHES[k])) === pick(mix, ends, uneven(i + 1, j, PATCHES[k]))) same++;
      const off = Math.abs(same / 40.96 - mix.same); if (off < best) { best = off; rank = { k, ends }; }
    }
    ranks.set(key, rank);
  }
  return pick(mix, rank.ends, uneven(x, y, PATCHES[rank.k]));
}
