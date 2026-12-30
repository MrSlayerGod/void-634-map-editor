// The start page, and the page around the map with its tools
import { bigMap, bringOver, caches, download, loader, splash } from './windows.js';
import { Editor, Land, MIXES, NAME, STEPS, VOID, mixed, page, binary, hills, json, lift, size, smooth, whole } from './land.js';
import { $, Portraits, ask, busy, call, check, choice, css, dialog, h, icon, keep, slider, toast } from './ui.js';
import { SmallMap, signImage } from './small.js';
import { worldMap } from './world.js';
import { clear } from './lamps.js';
import { SKY, View, sort } from './view.js';
import { about, guide, isNew } from './guide.js';
import { makeTools } from './tools.js';

const S = { level: 0, mouse: { x: 0, y: 0 }, keys: new Set(), changes: 0, area: null };
const RAIL = ['select', 'land', 'paint', 'objects', 'pieces', 'lamps', 'people', 'travel', 'blocked', 'sky', 'signs'];
let view, T;

// --------------------------------------------------------------------------------------------------------------------- start page

/** Whether the cache is the one of the server, or one that was loaded */
const ours = () => S.cache?.id === 'server', place = () => ours() ? 'game' : 'cache';

const ago = time => { const m = (Date.now() - time) / 60000; return m < 1 ? 'just now' : m < 60 ? `${m | 0} minute${m >= 2 ? 's' : ''} ago` : m < 1440 ? `${m / 60 | 0} hour${m >= 120 ? 's' : ''} ago` : new Date(time).toLocaleDateString(); };

const aboutButton = () => h('button' + (isNew() ? '.fresh' : ''), { title: 'The version, what is new, and how to report a problem', onclick: who }, 'About');

/** Opens a cache once more whose keys were not there */
async function again() { const bar = busy('Looking for the keys'); try { await json('load?cache=' + S.cache.id, {}); const { cache } = await json('start'); bar.done(cache.locked ? 'The keys are still not there' : 'The keys are there'); if (!cache.locked) location.reload(); } catch (e) { bar.fail(); toast(e.message, 'bad'); } }

async function home() {
  remember(null);
  document.title = NAME; $('#editor').hidden = true; $('#home').hidden = false;
  const { maps, server, cache } = await json('start'); S.cache = cache; page.cache = cache.id;
  $('#home').replaceChildren(h('header', {}, h('h1', {}, NAME), h('span.grow'), h('button', { title: 'Copy a map that you made with another cache', onclick: () => bringOver(S, home).catch(e => toast(e.message, 'bad')) }, 'Bring a map over'), h('button', { title: KINDS, onclick: choose }, icon('into', 17), 'Import a map'), h('button', { onclick: help }, icon('help', 18), 'How to use'), aboutButton()),
    cache.locked ? h('.notice.bad', {}, h('span.grow', {}, h('b', {}, 'The maps of this cache are locked. '), 'You see the ground, but no objects, because the keys are not here.'), h('button', { title: 'After you put the keys in their folder', onclick: () => once(again)() }, 'Look again'), h('button', { onclick: () => guide(S, 'Something is wrong') }, 'What to do')) : '',
    h('.notice', {}, h('span.grow', {}, 'You are building with ', h('b', {}, cache.name), h('br'), h('span.muted.path', {}, cache.path)), h('button', { onclick: () => caches(S).catch(e => toast(e.message, 'bad')) }, icon('world', 18), 'Load another cache')),
    h('.cards', {}, h('button.card.new', { onclick: newMap }, icon('plus', 34), 'New map'), maps.map(m => h('.card', {},
      h('button.open', { onclick: () => open(m.id), 'aria-label': 'Open ' + m.name }, h('img', { src: `/api/picture?id=${m.id}&t=${m.changed}`, alt: '', loading: 'lazy' }), h('.about', {}, h('b', {}, m.name), h('br'), h('span.muted', {}, `${m.w * 64} by ${m.h * 64} tiles, ${ago(m.changed)}`), h('br'), m.inGame || m.waiting ? h('span.badge' + (m.waiting ? '.wait' : ''), {}, !m.waiting ? `In the ${place()}` : m.inGame ? `Changes not in the ${place()} yet` : 'Leaves the game at the next start') : null)),
      h('.row', {}, h('button.grow', { onclick: () => open(m.id) }, 'Open'), h('button.quiet', { 'aria-label': 'More for ' + m.name, onclick: () => more(m) }, icon('more', 18)))))),
    server ? h('p.muted', { style: { marginTop: '22px' } }, 'Your server is running. Maps that you put in the game go in when it starts the next time.') : '');
}

const KINDS = 'A .map of this map maker, or .pack, .dat, .gz and .zip files, such as those of RSPSi. Choose the ground and the objects together. You can also drag files into this window';
const choose = () => { const file = h('input', { type: 'file', accept: '.map,.dat,.gz,.pack,.zip', multiple: true, onchange: () => openFiles([...file.files]) }); file.click(); };
/** Maps out of files: those that were saved here, or what other editors make */
async function openFiles(files) {
  if (!files.length) return;
  const bar = busy(files.length > 1 ? 'Importing the map' : `Importing ${files[0].name}`);
  try {
    const own = files.filter(f => /\.map$/i.test(f.name));
    if (own.length && files.length > 1) throw new Error('Open one .map file at a time');
    if (own.length) { const { id } = await json('import', await own[0].arrayBuffer(), true); await open(id); return bar.done('The map is open. It is a new one, and your other maps stay as they are'); }
    const text = f => new Promise((done, fail) => { const r = new FileReader(); r.onload = () => done(r.result.slice(r.result.indexOf(',') + 1)); r.onerror = () => fail(new Error(`${f.name} cannot be read`)); r.readAsDataURL(f); });
    const got = await json('open', await Promise.all(files.map(async f => ({ name: f.name, data: f.size ? await text(f) : '' })))); await open(got.id); bar.done('The map is open');
    const only = files.length === 1 && !/\.(pack|zip)$/i.test(files[0].name);
    const said = [only ? 'Only the ground was opened. The objects of such a map are in a second file: choose both files together to have them too.' : '', got.objects ? `${got.objects.toLocaleString('en')} objects were left out, because ${S.cache.name} does not have them.` : '', got.floors ? `The floor of ${got.floors.toLocaleString('en')} tiles was left out, because ${S.cache.name} does not have it.` : '', got.hills ? 'Some of the land has no height in the file. The game would make hills there from the place in the world, and the file does not say that place, so it is flat here.' : ''].filter(Boolean);
    dialog('The map is open', [...said.map(t => h('p', {}, t)), h('p.muted', {}, 'Such a file has only the numbers of its floors and objects. If it was made with another cache, those numbers can be other things in this one.')]);
  } catch (e) { bar.fail(); toast(e.message, 'bad'); }
}
/** A map as a file, for here or for another editor */
async function exporting(m) {
  try {
    if (S.back) S.back();
    const mine = () => S.info?.id === m.id; if (mine()) { await S.ed.settle(); if (S.ed.failed) throw new Error(S.ed.failed); }
    const { high } = await json('exportable?id=' + m.id);
    const make = async as => {
      close(); const bar = busy(`Exporting "${m.name}"`);
      try {
        const answer = await call(`export?id=${m.id}&as=${as}`), name = /filename="([^"]+)"/.exec(answer.headers.get('Content-Disposition'))[1], all = +answer.headers.get('Content-Length'), reader = answer.body.getReader(), parts = []; let got = 0;
        for (;;) { const { done, value } = await reader.read(); if (done) break; parts.push(value); got += value.length; bar.at(got / all); }
        download(new Blob(parts), name); bar.done(`${name} is in your Downloads folder`);
      } catch (e) { bar.fail(); toast(e.message, 'bad'); }
    };
    const kind = (as, name, text, main) => h('button.pickmap' + (main ? '.on' : ''), { onclick: () => make(as) }, icon('out', 22), h('span.grow', {}, h('b', {}, name), h('br'), h('span.muted', {}, text)));
    const close = dialog(`Export "${m.name}"`, [
      kind('map', 'Map file (.map)', 'Everything: ground, objects, NPCs, ways, lamps and sky. Import it here again, on this computer or that of a friend.', true),
      kind('pack', 'One file for other map editors (.pack)', 'As RSPSi saves it. The ground and the objects of the whole map, without NPCs, ways and the place where players arrive.'),
      kind('zip', 'Separate files (.dat in a .zip)', 'For each square of 64 by 64 one file with the ground (m) and one with the objects (l), just as the game has them. Without NPCs, ways and the place where players arrive.'),
      h('p.muted', {}, high ? 'This map has floors with high numbers, which only this map maker and your own game can read. Take the first kind, unless you know that the other program can read them.' : 'Another editor needs a cache with the same floors and objects, since the files have only their numbers.')]);
  } catch (e) { toast(e.message, 'bad'); }
}
/** Everything is saved by itself. This does it at once, and shows it. */
S.save = async () => {
  if (S.back) S.back(); if (!S.info || S.saving) return; S.saving = true;
  const { info, ed } = S, bar = busy(`Saving "${info.name}"`); let timer;
  try {
    await ed.settle(); if (ed.failed) throw new Error(ed.failed);
    timer = setInterval(async () => { try { const { part } = await json('saved?id=' + info.id); if (part) bar.at(part); } catch { /* the saving itself says it */ } }, 60);
    await json('save', {}); bar.done(`"${info.name}" is saved`); saved();
  } catch (e) { bar.fail(); toast(e.message, 'bad'); } finally { clearInterval(timer); S.saving = false; }
};
function more(m) {
  const act = async (what, close) => { try { await what(); close(); home(); } catch (e) { toast(e.message, 'bad'); } };
  const close = dialog(m.name, [h('button', { onclick: () => act(() => json('duplicate?id=' + m.id, {}), close) }, icon('copy', 17), 'Make a copy'), h('button', { onclick: () => { close(); exporting(m); } }, icon('out', 17), 'Export it to a file, to keep or to share'), h('button', { onclick: () => { close(); history(m); } }, icon('undo', 17), 'Go back to an older version'),
    m.inGame ? h('button', { onclick: () => { close(); inGame(m, false); } }, `Take it out of the ${place()}`) : h('button.danger', { onclick: async () => { close(); if (await ask('Delete this map?', `"${m.name}" will leave this list. Its file is kept in the folder data/${ours() ? 'custom-maps' : `map-caches/${S.cache.id}/maps`}/deleted.`, 'Delete it', true)) act(async () => { await json('delete?id=' + m.id, {}); forget(m.id); }, () => {}); } }, icon('trash', 17), 'Delete')]);
}
async function history(m) {
  const list = await json('history?id=' + m.id);
  const close = dialog('Older versions of ' + m.name, list.length ? h('.list', {}, list.map(t => h('.row', {}, h('img', { src: `/api/picture?id=${m.id}&time=${encodeURIComponent(t)}`, alt: '', loading: 'lazy', style: { width: '64px', height: '48px', objectFit: 'contain', imageRendering: 'pixelated' } }), h('span.grow', {}, t.replace(' ', ' at ').replaceAll('.', ':')), h('button', { onclick: async () => { try { await json(`restore?id=${m.id}&time=${encodeURIComponent(t)}`, {}); forget(m.id); close(); toast('The older version is back. What you had is the newest one in this list', 'good'); S.info ? open(m.id) : home(); } catch (e) { toast(e.message, 'bad'); } } }, 'Go back to this')))) : h('p.muted', {}, 'There are none yet. One is kept when you open a map that has changed, and every ten minutes while you work.'));
}

const TEMPLATES = [['grass', 'Grass', ['#4d7a2a', '#4d7a2a']], ['hills', 'Hills', ['#5c8a35', '#3b5f22']], ['island', 'Island', ['#3f7f94', '#d0c074']], ['desert', 'Desert', ['#d8c68a', '#bfa765']], ['snow', 'Snow', ['#f2f5fa', '#c9d3e0']], ['cave', 'Cave', ['#2b2b2e', '#0c0c0e']], ['empty', 'Nothing', ['#14181d', '#14181d']], ['copy', 'A place in the game', ['#6d8f4a', '#8a7a5a']]];
async function newMap() {
  const names = (await json('start')).maps.map(m => m.name); let free = 'My map'; for (let i = 2; names.includes(free); i++) free = 'My map ' + i;
  let template = 'grass', w = 1, l = 1; const name = h('input', { type: 'text', placeholder: free, maxLength: 60, onkeydown: e => { if (e.key === 'Enter') template === 'copy' ? worldMap(S.catalog, [w, l], create, 'Copy this place') : create(); } }), row = h('.templates');
  const paint = () => row.replaceChildren(...TEMPLATES.map(([id, text, [a, b]]) => { const c = h('canvas', { width: 120, height: 62 }), g = c.getContext('2d'); g.fillStyle = a; g.fillRect(0, 0, 120, 62); g.fillStyle = b; if (id === 'island') { g.beginPath(); g.ellipse(60, 33, 36, 19, 0, 0, 7); g.fill(); g.fillStyle = '#4d7a2a'; g.beginPath(); g.ellipse(60, 32, 25, 12, 0, 0, 7); g.fill(); } else if (id === 'copy') { g.fillRect(52, 0, 14, 62); g.fillRect(0, 26, 120, 11); g.fillStyle = '#a34b33'; g.fillRect(16, 7, 24, 14); g.fillRect(78, 42, 26, 14); } else if (id !== 'grass' && id !== 'empty') { for (let x = 0; x < 120; x++) { const y = 34 + Math.sin(x / 17) * 9 + Math.sin(x / 7) * 3; g.fillRect(x, y, 1, 62); } } return h('button' + (id === template ? '.on' : ''), { onclick: () => { template = id; paint(); } }, c, text); }));
  const own = h('.row', { hidden: true }), sides = () => own.replaceChildren(h('.grow', {}, slider('From west to east', 1, 4, 1, w, v => { w = v; say(); }, squares)), h('.grow', {}, slider('From south to north', 1, 4, 1, l, v => { l = v; say(); }, squares))), squares = v => v + (v === 1 ? ' square' : ' squares');
  const sizes = choice([['1x1', 'Small', '64 by 64 tiles'], ['2x2', 'Medium', '128 by 128 tiles'], ['3x3', 'Large', '192 by 192 tiles'], ['4x4', 'Huge', '256 by 256 tiles'], ['own', 'Own size', 'Choose the width and the length']], '1x1', v => { own.hidden = v !== 'own'; if (v === 'own') sides(); else [w, l] = v.split('x').map(Number); say(); }), about = h('span.muted'), say = () => { about.textContent = `${w * 64} by ${l * 64} tiles` + (w * l === 1 ? ', about as much as one sees around a player' : ''); };
  let made = false;
  const create = async (x = 0, y = 0) => { if (made) return; made = true; try { close(); while (S.moving) await new Promise(done => setTimeout(done, 50)); toast('Making the map…'); const info = await json('new', { name: name.value.trim() || free, w, h: l, template: template === 'copy' ? 'copy' : 'empty', x, y }); await open(info.id, template); } catch (e) { toast(e.message, 'bad'); } };
  const close = dialog('New map', [h('label.group', {}, 'Name', name), h('.group', {}, 'Size', sizes, own, about), h('.group', {}, 'Start with', row), h('.row.end', {}, h('button.main', { onclick: () => template === 'copy' ? worldMap(S.catalog, [w, l], create, 'Copy this place') : create() }, 'Make the map'))]);
  paint(); say();
}

/** What a new map begins with */
async function begin(template) {
  const { ed, land } = S, set = (x, y, soft, hard, high, flags) => ed.set(land.at(0, x, y), soft + 1, hard === undefined ? 0 : hard + 1, 0, flags || 0, high), seed = Math.random() * 1e6 | 0, fields = MIXES[0];
  const soft = { grass: 48, hills: 48, desert: 61, snow: 25, cave: 148 }[template];
  const plant = (ids, share, where = () => true) => { for (let x = 2; x < land.w - 4; x++) for (let y = 2; y < land.l - 4; y++) { const thick = hills(x + 500, y, seed) + 0.35; if (Math.random() > share * Math.max(0, thick) * 2 || !where(x, y)) continue; const id = ids[Math.random() * ids.length | 0], t = S.things.get(id); if (!t) continue; let free = true; for (let i = x - 3; i < x + t.width && free; i++) for (let j = y - 3; j < y + t.length && free; j++) for (const o of land.on(0, i, j)) { const [a, b] = size(S.things.get(o.id), o.shape, o.rot); if (i + a > x && j + b > y) free = false; } if (free) ed.add({ id, shape: 10, rot: Math.random() * 4 | 0, level: 0, x, y }); } };
  ed.begin('Start');
  if (template === 'grass') S.everyTile((x, y) => set(x, y, mixed(fields, x, y), undefined, 0));
  else if (soft && template !== 'cave') { S.everyTile((x, y) => { const n = hills(x, y, seed); set(x, y, template === 'hills' && hills(x + 900, y + 300, seed) > 0.32 ? 64 : template === 'hills' ? mixed(fields, x, y) : template === 'desert' ? mixed(MIXES.find(m => m.name === 'Desert'), x, y) : soft, undefined, template === 'hills' ? (n + 0.8) * 34 : (n + 0.8) * 16); }); plant(template === 'hills' ? [1276, 1278, 1281, 1124] : template === 'desert' ? [2670, 1396, 1405] : [1315, 1316, 1282], template === 'hills' ? 0.035 : 0.012); if (template === 'snow') ed.put('sky', { ...SKY, sunColour: 0xf2f6ff, ambient: 1.18, sun: 0.55, fogColour: 0xdfe8f2, fogRange: 900 }); }
  else if (template === 'island') {
    const inside = (x, y) => 1 - Math.hypot((x - land.w / 2) / (land.w * 0.40), (y - land.l / 2) / (land.l * 0.40)) + hills(x, y, seed) * 0.35, water = [];
    S.everyTile((x, y) => { const d = Math.min(inside(x, y), inside(x - 1, y), inside(x, y - 1), inside(x - 1, y - 1)); if (inside(x, y) < 0) { set(x, y, 61, 111, 0, 1); water.push([x, y]); } else set(x, y, d < 0.16 ? 61 : mixed(fields, x, y), undefined, d < 0.02 ? 0 : Math.min(60, 2 + d * 46 + Math.max(0, d - 0.3) * hills(x + 77, y, seed) * 60)); });
    smooth(ed, 0, water, 112);
    plant([2577, 10139, 10140, 1276], 0.03, (x, y) => inside(x, y) > 0.1 && inside(x + 2, y + 2) > 0.1);
  } else if (template === 'cave') {
    const open = (x, y) => 0.75 - Math.hypot((x - land.w / 2) / (land.w * 0.5), (y - land.l / 2) / (land.l * 0.5)) + hills(x * 1.6, y * 1.6, seed) * 0.5;
    S.everyTile((x, y) => { const d = Math.min(open(x, y), open(x - 1, y), open(x, y - 1), open(x - 1, y - 1)), rock = open(x, y) < 0; set(x, y, rock ? 145 : hills(x + 40, y, seed) > 0.2 ? 71 : 148, undefined, d < 0 ? Math.min(95, 40 - d * 220) : 4 + Math.abs(hills(x, y, seed + 5)) * 8, rock ? 1 : 0); });
    plant([542, 541, 23606, 49257], 0.02, (x, y) => open(x, y) > 0.08); ed.put('sky', { ...SKY, ambient: 0.9, sun: 0.4, shade: 0.9, fogColour: 0, fogRange: 900 });
  }
  if (template === 'cave' || template === 'island' || soft) { const l = land.walls(0, S.things); let best = null, least = 1e9; S.everyTile((x, y) => { const d = Math.hypot(x - land.w / 2, y - land.l / 2); if (d < least && !(l[x * land.l + y] & 1)) { least = d; best = [0, x, y]; } }); if (best) ed.put('start', best); }
  ed.end(); ed.done = []; await ed.settle(); top();
}

// --------------------------------------------------------------------------------------------------------------------- the editor

/** The maps that are open. The one that is worked on is the one of S.info, and the others are put aside as they are. */
const tabs = [];
async function aside() {
  if (S.back) S.back();
  if (!S.info) return;
  const t = tabs.find(t => t.info === S.info);
  S.use('select'); await S.ed.settle(); clearTimeout(S.asking);
  Object.assign(t, { land: S.land, ed: S.ed, level: S.level, view: view.park() }); S.info = S.land = null;
}
function bring(t) {
  $('#home').hidden = true; $('#editor').hidden = false; document.title = t.info.name + ' - ' + NAME; remember(t.id);
  S.info = t.info; S.land = t.land; S.ed = t.ed; S.area = null; S.changes++;
  view.unpark(t.view); t.view = null; view.sky = S.info.sky; view.lamps.set(S.info.lamps); view.brush = view.area = null; view.ghosts = []; view.setMarks([]);
  S.people2(); S.use('select'); S.setLevel(t.level); saved();
}
/** The map that comes back after F5 */
const remember = id => { if (id) sessionStorage.setItem('open', JSON.stringify([page.cache, id])); else sessionStorage.removeItem('open'); };
/** One thing at a time, or a double click would open a map twice */
const once = what => async (...a) => { if (S.moving) return; S.moving = true; try { return await what(...a); } catch (e) { toast(e.message, 'bad'); } finally { S.moving = false; } };
const change = once(async t => { if (t.info === S.info) return; await aside(); bring(t); });
const closeTab = once(async t => {
  const i = tabs.indexOf(t), here = t.info === S.info; if (here) { await aside(); await json('save', {}); }
  forget(t.id); if (!here) return showTabs();
  const next = tabs[i] || tabs[i - 1]; if (next) bring(next); else home();
});
/** Lets go of a map that is put aside, if it is open */
function forget(id) { const i = tabs.findIndex(t => t.id === id); if (i >= 0) { view.drop(tabs[i].view); tabs.splice(i, 1); } }
function showTabs() {
  $('#tabs').replaceChildren(...tabs.map(t => { const on = t.info === S.info; return h('.tab' + (on ? '.on' : ''), {}, h('button.name', { role: 'tab', 'aria-selected': on, title: t.info.name, onclick: () => change(t), onauxclick: e => e.button === 1 && closeTab(t) }, t.info.name), h('button.quiet', { title: 'Close this map. It stays saved', 'aria-label': 'Close ' + t.info.name, onclick: () => closeTab(t) }, '×')); }),
    h('button.quiet', { title: 'Open another map beside this one', 'aria-label': 'Open another map', onclick: another }, icon('plus', 17), tabs.length < 2 ? 'Another map' : null), h('.files', {},
    h('button', { 'aria-label': 'Save', title: 'Save this map now (Ctrl S). It is also saved by itself', onclick: () => S.save() }, icon('save', 16), 'Save'),
    h('button', { 'aria-label': 'Import', title: KINDS, onclick: choose }, icon('into', 16), 'Import'),
    h('button', { 'aria-label': 'Export', title: 'Save this map as a file, for here, for a friend, or for another map editor', onclick: () => S.info && exporting(S.info) }, icon('out', 16), 'Export')));
}
async function another() {
  const { maps } = await json('start'), rest = maps.filter(m => !tabs.some(t => t.id === m.id));
  const close = dialog('Open another map', [h('button.main', { onclick: () => { close(); newMap(); } }, icon('plus', 17), 'New map'), h('.list', {}, rest.map(m => h('button.pickmap', { onclick: () => { close(); open(m.id); } }, h('img', { src: `/api/picture?id=${m.id}&t=${m.changed}`, alt: '' }), h('span.grow', {}, m.name), h('span.muted', {}, `${m.w * 64} by ${m.h * 64}`)))), h('p.muted', {}, 'What you copy in one map can be put down in the other: copy it, change to the other map, and press Ctrl V.')]);
}

const open = once(async (id, template) => {
  await ready();
  const there = tabs.find(t => t.id === id); if (there) { if (there.info !== S.info) { await aside(); bring(there); } return; }
  // They are all saved, so the one that was opened first can go
  if (tabs.length >= 8) { const old = tabs.find(t => t.info !== S.info); if (old) { toast(`"${old.info.name}" is closed, to make room. It is saved.`); forget(old.id); } }
  const [info, data] = await Promise.all([json('map?id=' + id), binary('land?id=' + id)]);
  await aside();
  $('#home').hidden = true; $('#editor').hidden = false; document.title = info.name + ' - ' + NAME; remember(id); S.back = null; tabs.push({ id, info });
  S.info = info; S.land = new Land(data); S.area = null; S.changes++; S.ed = new Editor(info, S.land, hear);
  info.lamps ||= []; view.show(S.land, id); view.sky = info.sky; view.lamps.set(info.lamps); view.things = S.things; view.above = keep.get('above', true);
  Object.assign(view.camera, { x: S.land.w / 2, y: S.land.l / 2, yaw: 0.4, pitch: 0.8, far: Math.min(70, S.land.w * 0.8), wide: Math.min(150, S.land.l * 1.06) });
  S.level = 0; view.level = 0; view.brush = view.area = null; view.ghosts = []; T.select.chosen.clear(); $('#banner').hidden = true;
  S.people2(); S.use('select');
  if (template && template !== 'copy' && template !== 'empty') { await begin(template); view.sky = S.info.sky; S.panel(); }
  else if (template === 'copy') S.ed.once('Start', () => {});
});

/** Puts a row of squares at a side of the map, or takes one off */
S.resize = async (side, by) => {
  if (S.back || !S.info || S.asked) return;
  if (by < 0) return resize(side, by);
  const { info, land } = S; if ((side === 'west' || side === 'east' ? land.w : land.l) >= 256) return resize(side, by);
  let found; S.asked = true;
  const bar = S.known === info.id ? null : busy('Looking where this place is in the game');
  try { found = await json(`beside?id=${info.id}&side=${side}`); S.known = info.id; bar?.fail(); } catch (e) { bar?.fail(); return toast(e.message, 'bad'); } finally { S.asked = false; }
  // A map that was made here just gets more ground
  if (!found.from) return resize(side, by);
  const long = side === 'west' || side === 'east' ? [1, land.l / 64] : [land.w / 64, 1], pick = (act, name, text, main) => h('button.pickmap' + (main ? '.on' : ''), { onclick: () => { close(); act(); } }, h('span.grow', {}, h('b', {}, name), h('br'), h('span.muted', {}, text)));
  const close = dialog(`What comes to the ${side}?`, [
    found.at ? pick(() => resize(side, by, found.at), 'The real land of the game', 'What lies there in the game beside this place, with its houses, trees and lamps.', true) : h('p.muted', {}, `The game has no land to the ${side} of this place.`),
    pick(() => resize(side, by), 'New ground', 'Empty ground that goes on from the edge of your map, to build on.', !found.at),
    pick(() => worldMap(S.catalog, long, (x, y) => resize(side, by, [x, y]), 'Put this place there'), 'Another place of the game', 'Choose it on the world map.')]);
};
/** @param from the first square of the world that comes there, or nothing for new ground */
const resize = once(async (side, by, from) => {
  if (S.back || !S.info) return;
  const { info, ed, land } = S;
  if (by > 0 && (side === 'west' || side === 'east' ? land.w : land.l) >= 256) return toast('A map can be up to 256 tiles long at each side', 'bad');
  if (by < 0) {
    const [x, y, w, l] = { west: [0, 0, 64, land.l], east: [land.w - 64, 0, 64, land.l], south: [0, 0, land.w, 64], north: [0, land.l - 64, land.w, 64] }[side], on = (a, b) => a >= x && b >= y && a < x + w && b < y + l;
    const own = info.links.filter(k => on(k.x, k.y) || k.map === info.id && on(k.toX, k.toY)).length, count = (n, one, more) => n ? `${n.toLocaleString('en')} ${n === 1 ? one : more}` : null;
    const list = [count([...land.objects.values()].filter(o => on(o.x, o.y)).length, 'object', 'objects'), count(info.npcs.filter(n => on(n.x, n.y)).length, 'NPC', 'NPCs'), count(own, 'way', 'ways'), count(info.lamps.filter(o => on(o.x >> 7, o.y >> 7)).length, 'lamp', 'lamps'), on(info.start[1], info.start[2]) ? 'the tile where players arrive, which then moves to the new edge' : null].filter(Boolean);
    const what = list.length ? `On it: ${list.length > 1 ? list.slice(0, -1).join(', ') + ' and ' + list.at(-1) : list[0]}.` : 'There is nothing on it but its ground.';
    if (!await ask(`Take off the ${side} side?`, `This takes ${w} by ${l} tiles off your map. ${what} Ctrl Z does not bring this back, but the map as it is now stays under "Older versions".`, 'Take it off', true)) return;
  }
  ed.end(); await ed.settle(); if (ed.failed) return toast(ed.failed, 'bad');
  S.use('select');
  const next = await json(`resize?id=${info.id}&side=${side}&by=${by}` + (from ? `&x=${from[0]}&y=${from[1]}` : ''), {}), dx = side === 'west' ? 64 * by : 0, dy = side === 'south' ? 64 * by : 0;
  let data; try { data = await binary('land?id=' + info.id); } catch (e) { return gone(e.message); }
  S.land = new Land(data); ed.resized(S.land, dx, dy);
  // Without a place in the world it gets another one when it goes into the game
  const placed = info.place && [info.place[0] - dx / 64, info.place[1] - dy / 64];
  Object.assign(info, next, { lamps: next.lamps || [], place: next.place || null }); S.area = null; S.changes++;
  const v = view.camera, stay = [Math.max(0, Math.min(S.land.w, v.x + dx)), Math.max(0, Math.min(S.land.l, v.y + dy))];
  view.resized(S.land, dx, dy, side, next.place + '' !== placed + ''); [v.x, v.y] = stay; view.lamps.set(info.lamps); view.lamps.old = true; view.brush = view.area = null; view.ghosts = []; S.look = true;
  S.people2(); S.use('select'); clearTimeout(S.asking); saved();
  toast(by > 0 ? from ? `The land of the game is at the ${side} now` : `The map goes on to the ${side} now` : `The ${side} side is off`, 'good');
});

function hear(what, more) {
  if (what === 'tile' || what === 'objects') { S.changes++; view.sheetOld = true; }
  if (what === 'lamps') { view.lamps.set(S.info.lamps); if (S.tool === T.lamps && bulbs.length !== S.info.lamps.length) S.panel(); tags(); }
  if (what === 'tile' || what === 'objects') view.lamps.old = true;
  if (what === 'objects') { view.marksOld = true; if (S.tool === T.signs) tags(); }
  if (what === 'name') { showTabs(); document.title = S.info.name + ' - ' + NAME; }
  if (what === 'gone') return gone(more);
  if (what === 'chunks') { view.change(more); small.change(more); }
  if (what === 'sky') view.sky = S.info.sky;
  if (what === 'npcs') S.people2();
  if (what === 'npcs' || what === 'links' || what === 'start') tags();
  if (what === 'back') { T.people.again(more.npcs, S.info.npcs); T.lamps.again(more.lamps, S.info.lamps); }
  if (what === 'history') { top(); if (more) { T.select.mark(); hint(); S.panel(); } }
  if (what === 'failed') { mark('Not saved'); toast(more, 'bad'); }
  else if (what === 'tile' || what === 'objects' || what in S.info) mark('Saving…', 0.15);
  if (what === 'sent') { mark('Saving…', 0.45); clearTimeout(S.asking); S.asking = setTimeout(saved, 250); }
}
/** Shows what an agent does to the map that is open. It waits while something is being drawn or dragged. */
async function follow() {
  const { info, ed } = S; if (!info || S.back || S.moving || S.gone || ed.stroke) return;
  const { now, steps } = await json(`agent?id=${info.id}&since=${info.stepped}`);
  // Another map can be open by now, and the same one can be larger
  if (S.info !== info || S.back || S.moving || ed.stroke || now === info.stepped) return;
  if (!steps) { await ed.settle(); return location.reload(); }
  info.stepped = now;
  for (const { change, chunks } of steps) { ed.outside(change); hear('chunks', chunks); }
  T.select.mark();
}
/** Says how far the saving is: a change goes to the program first, and that writes it into the file of the map */
let marked = '';
function mark(text, part = 1) {
  const e = $('#saved'), now = text + part; if (!e || marked === now && e.textContent === text) return; marked = now;
  e.textContent = text; e.style.setProperty('--part', part); e.classList.toggle('saving', part < 1); e.classList.toggle('bad', !/^Sav/.test(text));
}
/** Nothing that is done here from now on would be kept */
function gone(why) {
  if (S.gone) return; S.gone = true; mark('Not saved');
  dialog('This window is not up to date', [h('p', {}, why + ' Until then, everything of this window was saved. Press the button to go on here.'), h('.row.end', {}, h('button.main', { onclick: () => location.reload() }, 'Go on here'))], { onclose: () => location.reload() });
}
async function saved() { if (!S.info) return; try { const r = await json('saved?id=' + S.info.id); if (!S.info || !$('#saved')) return; if (S.ed?.sending) return; if (r.saved) mark('Saved'); else { mark('Saving…', 0.55 + 0.4 * r.part); S.asking = setTimeout(saved, 200); } } catch { mark('Not saved'); } }

function top() {
  const { ed, info } = S, floors = h('.levels', { role: 'radiogroup', 'aria-label': 'Floor' }, ['Ground', '1', '2', '3'].map((n, i) => h('button' + (S.level === i ? '.on' : ''), { role: 'radio', 'aria-checked': S.level === i, title: i ? `Floor ${i}` : 'The ground', onclick: () => S.setLevel(i) }, n)));
  $('#split').hidden = view.mode !== 'both' || view.single; $('#top').replaceChildren(h('button.quiet', { title: 'All maps', 'aria-label': 'All maps', onclick: leave }, icon('back')), h('input.name', { type: 'text', value: info.name, maxLength: 60, 'aria-label': 'Name of the map', onchange: e => { if (e.target.value.trim()) S.ed.once('Name', () => S.ed.put('name', e.target.value.trim())); else e.target.value = S.info.name; e.target.blur(); } }), $('#saved') || h('span', { id: 'saved', role: 'status' }, 'Saved'),
    h('button.quiet', { title: 'Undo (Ctrl Z)', 'aria-label': 'Undo', disabled: !ed.done.length, onclick: () => ed.undo() }, icon('undo')), h('button.quiet', { title: 'Redo (Ctrl Y)', 'aria-label': 'Redo', disabled: !ed.undone.length, onclick: () => ed.redo() }, icon('redo')),
    h('span.grow'), choice([['space', '3D', 'The map in 3D (V)'], ['both', 'Both', '3D, and straight from above beside it (V)'], ['flat', 'From above', 'A flat map, for walls and paths (V)']], S.tool === T.walk ? '' : view.mode, S.look2), h('span', { style: { width: '6px' } }), h('span.muted.wide', {}, 'Floor'), floors, h('button' + (view.above ? '.on' : ''), { title: view.mode === 'flat' ? 'Only in 3D: from above you see the floor that you work on' : 'Show the floors above the one you work on', disabled: view.mode === 'flat', onclick: () => { view.above = !view.above; keep.set('above', view.above); top(); } }, 'Show above'), h('.sorts', { role: 'group', 'aria-label': 'Show or hide' }, QUICK.map(([what, name, all]) => { const off = view.hidden.has(what); return h('button' + (off ? '.off' : ''), { 'data-sort': what, 'aria-pressed': !off, title: `${off ? 'Show' : 'Hide'} ${all}. Only here: nothing leaves the map`, onclick: () => S.show(what, view.hidden.has(what)) }, name); })), h('button' + (view.hidden.size ? '.on' : ''), { id: 'eye', title: 'Show or hide walls, plants and more', 'aria-label': 'Show or hide', onclick: seeing }, icon('eye', 18)), h('button' + (view.tall ? '.on' : ''), { title: 'High and low land in colours (H)', 'aria-label': 'Heights in colours', onclick: tall }, icon('high', 18)), h('button' + (view.grid ? '.on' : ''), { title: 'Lines between the tiles (G)', 'aria-label': 'Lines', onclick: lines }, icon('grid', 18)), h('button' + (view.moves ? '.on' : ''), { title: 'Play the animations of objects and NPCs', 'aria-label': 'Animations', onclick: () => { view.moves = !view.moves; keep.set('moves', view.moves); top(); } }, icon('play', 18)), h('button', { title: 'Save a picture of what you see', 'aria-label': 'Picture', onclick: photo }, icon('camera', 18)),
    h('span.grow'), h('button.quiet', { title: 'How to use', 'aria-label': 'How to use', onclick: help }, icon('help')), h('button', { onclick: () => S.use('walk') }, icon('walk', 18), h('span.wide', {}, 'Walk around')), h('button.main', { onclick: () => inGame(info, true) }, icon('game', 18), `Put in ${place()}`));
}
/** Without what only helps with building, such as lines */
function photo() {
  const old = { tall: view.tall, single: view.single, grid: view.grid, brush: view.brush, area: view.area, ghosts: view.ghosts, hover: view.hover };
  Object.assign(view, { tall: false, single: view.mode === 'both', grid: 0, brush: null, area: null, ghosts: [], hover: 0 }); view.frame();
  view.canvas.toBlob(picture => { const a = h('a', { href: URL.createObjectURL(picture), download: S.info.name + '.png' }); a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 5000); toast('The picture is in your Downloads folder', 'good'); });
  Object.assign(view, old);
}
const tall = () => { view.tall = !view.tall; view.sheetOld = true; top(); S.panel(); };
S.tall = () => tall();
const SORTS = [['walls', 'Walls'], ['deco', 'On the walls'], ['roofs', 'Roofs'], ['things', 'Objects, such as trees and tables'], ['plants', 'Small plants on the ground'], ['people', 'NPCs']];
/** The four that are hidden most have their own button */
const QUICK = [['walls', 'Walls', 'the walls'], ['things', 'Objects', 'objects, such as trees and tables'], ['roofs', 'Roofs', 'the roofs'], ['people', 'NPCs', 'the NPCs']];
S.show = (what, on) => { if (on) view.hidden.delete(what); else view.hidden.add(what); view.marksOld = true; top(); };
/** Objects that are placed while their sort is hidden would not be seen */
S.reveal = shape => { const what = sort(shape); if (view.hidden.has(what)) { S.show(what, true); toast('Shown again: ' + SORTS.find(s => s[0] === what)[1].toLowerCase()); } };
/** A small window under its button, to choose what is to be seen */
function seeing() {
  if ($('.pop')) return $('.pop').remove();
  const b = $('#eye').getBoundingClientRect(), box = h('.pop', { style: { top: b.bottom + 6 + 'px', left: Math.max(8, b.left - 100) + 'px' } }), away = e => { if (!box.contains(e.target) && !$('#eye')?.contains(e.target)) { box.remove(); removeEventListener('pointerdown', away, true); } };
  const fill = () => box.replaceChildren(h('b', {}, 'Show'), ...SORTS.map(([what, name]) => check(name, !view.hidden.has(what), v => S.show(what, v))), h('button', { onclick: () => { for (const [what] of SORTS) S.show(what, true); fill(); } }, 'Show everything'), check('Shadows of the sun', view.shaded, v => { view.shaded = v; keep.set('shaded', v); }), h('p.muted', {}, 'This changes only what you see here. Nothing leaves the map.'));
  fill(); document.body.append(box); addEventListener('pointerdown', away, true);
}
const lines = () => { view.grid = view.grid ? 0 : 0.6; keep.set('grid', view.grid); top(); };
const leave = once(async () => { if (S.back) return S.back(); await aside(); await json('save', {}); await home(); });

/** Whether a map goes to the place that it was copied from, or undefined if nobody chose. One that was made here has only one way to go. */
async function whereTo(m) {
  if (!(await json(`beside?id=${m.id}&side=NORTH`)).from) return false;
  return new Promise(done => {
    let chosen;
    const pick = v => () => { chosen = v; close(); }, close = dialog('Where does it go?', [h('p', {}, `"${m.name}" was copied from a place in the game.`),
      h('.row.end', {}, h('button' + (m.replaces ? '' : '.main'), { onclick: pick(false) }, 'Somewhere empty'), h('button' + (m.replaces ? '.main' : ''), { onclick: pick(true) }, 'In the place of the land there')),
      h('p.muted', {}, 'In its own place it joins the land around it. What the game had there is hidden, and comes back when you take the map out. Somewhere empty is far from everything, and hides nothing.')], { onclose: () => done(chosen) });
  });
}

async function inGame(m, on) {
  if (S.putting) return;
  if (on) {
    let there; try { there = await whereTo(m); } catch (e) { return toast(e.message, 'bad'); }
    if (there === undefined) return;
    if (there !== !!m.replaces) S.ed.once('Where it goes', () => S.ed.put('replaces', there));
  }
  S.putting = true;
  const bar = busy(on ? `Putting "${m.name}" in the ${place()}` : `Taking "${m.name}" out of the ${place()}`); let timer;
  try {
    if (S.info) { await S.ed.settle(); if (S.ed.failed) throw new Error(S.ed.failed); }
    timer = setInterval(async () => { try { const { doing } = await json('progress'); if (doing) bar.at(doing.part, doing.text); } catch { /* the work itself says it */ } }, 150);
    const r = await json(`game?id=${m.id}&on=${on}`, {});
    clearInterval(timer); bar.done(r.state !== 'done' ? 'Ready for the next start of the server' : on ? `"${m.name}" is in the ${place()}` : `"${m.name}" is out of the ${place()}`);
    const open = tabs.find(t => t.id === m.id)?.info; if (open) { Object.assign(open, { inGame: r.inGame, place: r.place }); if (open === S.info) S.panel(); }
    const word = m.id;
    if (!on) { if (r.state !== 'done') toast('It leaves the game when the server starts the next time', 'good'); return home(); }
    const too = r.others?.length ? h('p', {}, `The changes of ${r.others.map(n => `"${n}"`).join(' and ')} went in with it.`) : null;
    const start = r.place && [r.place[0] * 64 + r.start[1], r.place[1] * 64 + r.start[2]];
    if (!ours()) return dialog('Your map is in the cache', [h('p', {}, 'There is a copy of the cache with your map in it. The one that you loaded is as it was.'), h('.big', {}, h('code', {}, S.cache.copy)), h('button.main', { onclick: () => json('reveal', {}).catch(e => toast(e.message, 'bad')) }, 'Open this folder'), start ? h('p', {}, `The map is at tile ${start[0]}, ${start[1]}${r.start[0] ? ', floor ' + r.start[0] : ''}.`) : null, too, VOID ? h('ol', {}, ['Close your Void server and your client.', 'Copy all files of this folder into the folder data\\cache of your Void server.', 'If your maps have NPCs or ladders, there is a folder "for Void" beside this one. Copy that whole folder into the folder data\\area of your Void server.', 'Start the server again.', ...(start ? [`Go there as an admin with the command "tele ${start[0]} ${start[1]}${r.start[0] ? ' ' + r.start[0] : ''}".`] : [])].map(t => h('li', {}, t))) : h('p.muted', {}, 'To play with it, close your server and clients, and use these files in the place of their cache. The NPCs of your maps are beside it, in the folder npc-spawns.'), h('p.muted', {}, 'When you change the map later, press "Put in cache" again, and copy the files again.')]);
    dialog(r.state === 'done' ? 'Your map is in the game' : 'Your map is ready for the game', [r.state === 'done' ? h('p', {}, 'Start the server and a client as always.') : h('p', {}, 'Your server is running, and it holds the files of the game. Close the server and all clients, and start them as always. The map goes in by itself.'), h('p', {}, 'Then type this in the game to go there:'), h('.big', {}, h('code', {}, '::map ' + word)), start ? h('p.muted', {}, `It is at tile ${start[0]}, ${start[1]}${r.start[0] ? ', floor ' + r.start[0] : ''}${m.replaces ? '' : ', far away from everything else in the world'}.`) : null, too, h('p.muted', {}, 'When you change the map later, press "Put in game" again.')]);
  } catch (e) { bar.fail(); toast(e.message, 'bad'); } finally { clearInterval(timer); S.putting = false; }
}

const help = () => guide(S), who = () => about(S).catch(e => toast(e.message, 'bad'));

// ----- what the tools need

Object.assign(S, {
  everyTile(what) { for (let x = 0; x < S.land.w; x++) for (let y = 0; y < S.land.l; y++) what(x, y); },
  isWater: over => over > 0 && S.floors.hard.get(over - 1)?.water === true,
  colour(under, over) { const o = S.floors.hard.get(over - 1), u = S.floors.soft.get(under - 1); return o && o.rgb > 0 ? o.rgb : u ? u.rgb : -1; },
  colourName(rgb) { if (rgb < 0) return ''; const r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255, hi = Math.max(r, g, b), lo = Math.min(r, g, b); if (hi < 62) return 'Dark'; if (hi - lo < 26) return hi > 185 ? 'White' : 'Grey'; if (b === hi) return 'Blue'; if (g === hi || g > r * 0.96) return 'Green'; if (g > r * 0.8) return 'Yellow'; return g < r * 0.5 ? 'Red' : 'Brown'; },
  ghost(o, x, y) { const [w, l] = size(S.things.get(o.id), o.shape, o.rot); return { id: o.id, shape: o.shape, rot: o.rot, x, y, h: S.land.high(o.level, x + w / 2, y + l / 2) }; },
  person(n) { const s = S.people.get(n.id)?.size || 1; return { id: n.id, kind: 'npc', x: n.x + s / 2, y: n.y + s / 2, h: S.land.high(n.level, n.x + s / 2, n.y + s / 2), yaw: Math.PI + n.direction * Math.PI / 4, level: n.level }; },
  tags: () => tags(),
  /** Where a point of the map is on the picture, or null if it is behind the eye */
  onScreen(x, y, high, pane) { pane ||= view.shown?.find(p => p.flat === view.paneAt(S.mouse.x).flat) || view.shown?.[0]; if (!pane) return null; const m = pane.matrix, p = [x, high, -y, 1], q = [0, 1, 3].map(r => m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r]); const at = (q[0] / q[2] + 1) / 2 * pane.wide; return q[2] > 0 && at >= 0 && at <= pane.wide ? [pane.left + at, (1 - q[1] / q[2]) / 2 * view.canvas.clientHeight] : null; },
  look2(mode) { if (S.tool === T.walk) S.use('select'); view.mode = mode; keep.set('mode', mode); view.sheetOld = true; S.look = true; top(); },
  /** Pictures that turn: a canvas with the object on it, see turner in ui.js */
  turning: [],
  people2(more = []) { view.stand = [...S.info.npcs.map((n, i) => ({ ...S.person(n), own: 0x80000000 + i })), ...more]; },
  panel() { if (!S.tool) return; const p = $('#panel'), at = p.scrollTop, focus = document.activeElement?.type === 'search'; p.replaceChildren(...(S.back ? S.visiting() : S.tool.panel()).flat(9).filter(Boolean)); p.scrollTop = at; if (focus) p.querySelector('input[type=search]')?.focus(); hint(); },
  use(name) {
    if (S.back && name !== 'select') return;
    S.tool?.stop?.(); S.ed?.end(); S.tool = T[name]; view.brush = null; view.ghosts = []; view.hover = 0;
    view.walk = !!S.tool.walk; view.sheetOld = true; S.tool.start?.();
    showTabs(); $('#split').hidden = view.mode !== 'both' || view.single; tags(); $('#rail').replaceChildren(...RAIL.map((id, i) => h('button' + (T[id] === S.tool ? '.on' : ''), { title: i < 10 ? `${T[id].name} (${(i + 1) % 10})` : T[id].name, 'aria-pressed': T[id] === S.tool, onclick: () => S.use(id) }, icon(T[id].icon, 22), T[id].name)));
    $('#panel').scrollTop = 0; S.panel(); top();
  },
  setLevel(level) { S.level = view.level = Math.max(0, Math.min(3, level)); view.sheetOld = true; top(); S.panel(); },
  moved() { hover(S.event); },
  /** Looks at the world of the game, to take something from it */
  async visit(x, y, spot) {
    S.seek = null;
    try {
      const x0 = Math.max(0, x - 1), y0 = Math.max(0, y - 1), [data, sky, lamps] = await Promise.all([binary(`land?x=${x0}&y=${y0}&w=3&h=3`), json(`sky?x=${x}&y=${y}`), json(`lamps?x=${x0}&y=${y0}&w=3&h=3`)]), mine = { land: S.land, info: S.info, view: view.park(), sky: view.sky, ed: S.ed, tool: S.tool === T.signs ? 'signs' : 'pieces' };
      S.use('select'); S.area = view.area = null; S.land = new Land(data); S.info = { ...mine.info, npcs: [], lamps, links: [], start: [0, 0, 0] };
      // Whatever happens here, nothing of it is for the map of the owner
      S.ed = Object.assign(new Editor(S.info, S.land, () => {}), { send() {} });
      view.show(S.land, 'world', x0 * 4, y0 * 4); view.sky = sky; view.lamps.set(lamps); view.stand = []; S.world = [x0, y0]; S.setLevel(3); view.above = true; Object.assign(view.camera, { x: spot ? spot.x - x0 * 64 + 0.5 : (x - x0) * 64 + 32, y: spot ? spot.y - y0 * 64 + 0.5 : (y - y0) * 64 + 32, far: 55, pitch: 0.85 }); if (spot?.sign != null) S.seek = { sign: spot.sign, level: 0, x: spot.x - x0 * 64, y: spot.y - y0 * 64 };
      const back = (then) => { S.back = S.world = null; S.land = mine.land; S.info = mine.info; S.ed = mine.ed; S.area = null; view.unpark(mine.view); view.sky = mine.sky; view.above = keep.get('above', true); view.lamps.set(mine.info.lamps); view.area = null; $('#banner').hidden = true; S.setLevel(mine.view.level); S.people2(); S.use(mine.tool); then?.(); };
      const take = h('button', { onclick: () => { const a = S.area; if (!a) return toast('Drag over what you want first'); if (a.w > 128 || a.l > 128) return toast('That is too large. Take up to 128 by 128 tiles', 'bad'); const { area: b, out } = keep.get('whole', true) ? whole(S.land, a, S.things) : { area: a, out: null }, p = lift(S.land, b.x, b.y, b.w, b.l, [], S.info.lamps, out); back(() => { T.pieces.hold(p); if (b.w !== a.w || b.l !== a.l) toast(`Made it ${b.w} by ${b.l} tiles, to take whole houses`); if (out?.size) toast('Left out houses that you only took a part of'); }); } }, 'Take it');
      $('#banner').replaceChildren('Drag over what you want to take', take, h('button', { onclick: () => back(() => T.pieces.fromGame()) }, 'Another place'), h('button', { onclick: () => back() }, 'Back to my map')); $('#banner').hidden = false;
      S.visiting = () => [h('h2', {}, 'The world of the game'), h('p.muted', {}, 'Nothing can be broken here. Drag over a house or a street to choose it, and press "Take it".'), S.area ? h('p', {}, `Chosen: ${S.area.w} by ${S.area.l} tiles`) : null, check('Only whole houses', keep.get('whole', true), v => keep.set('whole', v)), h('button', { onclick: () => bigMap(S) }, icon('flat', 17), 'Show it as a map'), h('p.muted', {}, 'Floors above are taken too. With the buttons at the top you can hide them, to see the ground.')];
      S.back = back; tags(); S.panel(); top();
    } catch (e) { toast(e.message, 'bad'); }
  },
});

function hint() { const list = S.back ? [['Drag', 'choose what to take'], ['Right drag', 'look around'], ['W A S D', 'move']] : [...S.tool.hint(), ['Right drag', 'look around']]; $('#hint').replaceChildren(...list.flatMap(([k, t], i) => [i ? '  ·  ' : '', h('b', {}, k), ' ' + t])); }

// ----- the small map in the corner, and the names on the map

let small;
let signs = [], bulbs = [], edges = [];
/** Where the button to go on at each side is: beside the map, near to what one looks at */
const EDGES = { west: (l, x, y) => [-3, y], east: (l, x, y) => [l.w + 3, y], south: (l, x) => [x, -3], north: (l, x) => [x, l.l + 3] };
function tags() {
  if (!S.info || !S.land) return;
  signs = S.back ? S.seek ? [S.seek] : [] : [{ text: 'Players arrive here', level: S.info.start[0], x: S.info.start[1], y: S.info.start[2] }, ...S.info.links.flatMap((l, i) => [{ text: `Way ${i + 1}`, level: l.level, x: l.x, y: l.y }, ...(l.map === 'world' ? [] : [{ text: `Way ${i + 1} ends`, level: l.toLevel, x: l.toX, y: l.toY }])])];
  // Signs of the small map lie on the ground where nobody sees them
  if (S.tool === T.signs) for (const o of T.signs.all()) signs.push({ sign: S.signs.get(o.id), level: o.level, x: o.x, y: o.y });
  bulbs = S.tool === T.lamps ? S.info.lamps.map((l, i) => ({ l, e: h('.bulb' + (i === T.lamps.chosen ? '.on' : ''), { style: { color: T.lamps.all ? css(T.lamps.all.palette[clear(l.colour)]) : '#fff' } }) })) : [];
  edges = S.tool === T.select && !S.back ? Object.keys(EDGES).filter(side => (side === 'west' || side === 'east' ? S.land.w : S.land.l) < 256).map(side => ({ side, e: [0, 1].map(() => h('button.edge', { hidden: true, title: `Make the map larger: 64 more tiles to the ${side}`, 'aria-label': `Make the map larger to the ${side}`, onclick: () => S.resize(side, 1) }, icon('plus', 18))) })) : [];
  // One for each of the two parts that the picture can have
  for (const s of signs) s.e = [0, 1].map(() => h('.tag' + (s.sign == null ? '' : '.sign'), { hidden: true }, s.sign == null ? s.text : signImage(s.sign)));
  for (const b of bulbs) b.e = [b.e, b.e.cloneNode()];
  $('#tags').replaceChildren(...[...signs, ...bulbs, ...edges].flatMap(s => s.e));
}
function placeTags() {
  const round = $('#mini');
  const show = S.tool === T.travel, move = (e, p, high) => { e.hidden = !p; if (p) e.style.transform = `translate(${p[0]}px, ${p[1]}px) translate(-50%, -${high}%)`; };
  for (let k = 0; k < 2; k++) {
    const pane = view.shown?.[k];
    for (const s of signs) move(s.e[k], pane && (s.sign == null ? show : view.above || s.level <= S.level) && S.onScreen(s.x + 0.5, s.y + 0.5, S.land.high(s.level, s.x + 0.5, s.y + 0.5) + 1.6, pane), 100);
    for (const { side, e } of edges) {
      const { x, y } = view.camera, { land } = S, [a, b] = EDGES[side](land, Math.max(5, Math.min(land.w - 5, x)), Math.max(5, Math.min(land.l - 5, y)));
      const p = pane && S.onScreen(a, b, land.high(0, a, b), pane);
      // Not under the round map
      if (p && p[0] > round.offsetLeft - 30 && p[1] < round.offsetTop + round.offsetHeight + 24 && round.offsetWidth) p[1] = round.offsetTop + round.offsetHeight + 24;
      move(e[k], p, 50);
    }
    for (const { l, e } of bulbs) move(e[k], pane && (view.above || l.level <= S.level) && S.onScreen(l.x / 128, l.y / 128, T.lamps.high(l), pane), 50);
  }
}

// ----- the mouse and the keys

let hold = null;
function hover(e) {
  if (!S.land || !view.eye || !S.tool) return;
  const at = view.ground(S.mouse.x, S.mouse.y); S.at = at;
  $('#where').textContent = at?.inside ? `${at.x + (S.world?.[0] || 0) * 64}, ${at.y + (S.world?.[1] || 0) * 64}  ·  height ${S.land.corner(S.level, Math.round(at.fx), Math.round(at.fy))}` : '';
  if (hold === 'tool') S.tool.move(at);
  if (S.tool.hover) S.tool.hover(at, e);
  else if (S.tool.pick && hold !== 'tool') { view.hover = view.pick(S.mouse.x, S.mouse.y); view.canvas.style.cursor = view.hover ? 'pointer' : ''; }
}
function listen() {
  const c = view.canvas, spot = e => { const b = c.getBoundingClientRect(); S.mouse = { x: e.clientX - b.left, y: e.clientY - b.top }; view.mouse = S.mouse.x; S.event = { ctrlKey: e.ctrlKey, altKey: e.altKey, shiftKey: e.shiftKey }; };
  c.addEventListener('contextmenu', e => e.preventDefault());
  c.addEventListener('pointerdown', e => {
    c.focus(); c.setPointerCapture(e.pointerId); spot(e); const { flat } = view.paneAt(S.mouse.x); view.lock = flat;
    if (e.button === 2) hold = flat ? 'push' : 'look'; else if (e.button === 1 || S.keys.has(' ')) { hold = 'push'; e.preventDefault(); }
    else if (e.button === 0) { hold = 'tool'; S.at = view.ground(S.mouse.x, S.mouse.y); S.tool.down(e, S.at); hint(); }
  });
  c.addEventListener('pointermove', e => {
    spot(e); const v = view.camera;
    if (hold === 'look') { v.yaw += e.movementX * 0.006; v.pitch = Math.max(0.06, Math.min(1.55, v.pitch + e.movementY * 0.005)); }
    else if (hold === 'push') { const { flat } = view.paneAt(S.mouse.x), k = flat ? v.wide / c.clientHeight : v.far * 0.0011; push(-e.movementX * k, e.movementY * k, flat ? 0 : v.yaw); }
    S.look = true;
  });
  const up = e => { if (hold === 'tool') { if (e.type === 'pointerup') { spot(e); hover(S.event); } hold = null; S.tool.up(e, S.at); hint(); } hold = null; view.lock = null; S.look = true; };
  c.addEventListener('pointerup', up); c.addEventListener('pointercancel', up);
  c.addEventListener('pointerleave', () => { if (!hold) { view.brush = null; view.hover = 0; if (S.tool !== T.select) view.ghosts = []; } });
  c.addEventListener('wheel', e => { e.preventDefault(); if (e.shiftKey && S.tool.brush) return grow(e.deltaY + e.deltaX < 0 ? 1 : -1); const pane = view.paneAt(S.mouse.x);
    if (pane.flat) { // what is under the mouse stays there
      const v = view.camera, old = v.wide, k = 1 / c.clientHeight; v.wide = Math.max(8, Math.min(420, old * Math.exp(e.deltaY * 0.0011)));
      push((S.mouse.x - pane.left - pane.wide / 2) * (old - v.wide) * k, -(S.mouse.y - c.clientHeight / 2) * (old - v.wide) * k, 0); S.look = true; return;
    }
    view.camera.far = Math.max(2.5, Math.min(260, view.camera.far * Math.exp(e.deltaY * 0.0011))); S.look = true; }, { passive: false });
  $('#mini').append(h('button.open', { title: 'The whole map with its signs (M)', 'aria-label': 'The whole map', onclick: () => bigMap(S) }, icon('search', 16)));
  small = S.small = new SmallMap($('#mini'), S, (x, y) => { if (S.tool === T.walk) return T.walk.to(Math.floor(x), Math.floor(y)); view.camera.x = x; view.camera.y = y; S.look = true; });
  addEventListener('blur', () => S.keys.clear());
  addEventListener('keyup', e => S.keys.delete(e.key.toLowerCase()));
  addEventListener('keydown', e => {
    if (!S.info || $('.shade') || /^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName) && !['range', 'checkbox'].includes(e.target.type)) return;
    const k = e.key.toLowerCase(), ctrl = e.ctrlKey || e.metaKey;
    if (S.back) { if (k === 'escape') S.back(); else if (k === 'm') bigMap(S); else if (!ctrl) S.keys.add(k); return; }
    if (ctrl && k === 'z') { e.preventDefault(); return e.shiftKey ? S.ed.redo() : S.ed.undo(); }
    if (ctrl && k === 'y') { e.preventDefault(); return S.ed.redo(); }
    if (ctrl && k === 'v') { if (T.pieces.held) S.use('pieces'); return; }
    if (ctrl && k === 's') { e.preventDefault(); return S.save(); }
    if (hold === 'tool') return;
    if (S.tool.key?.(e)) { e.preventDefault(); return; }
    if (ctrl) return;
    if (k >= '0' && k <= '9') return S.use(RAIL[(+k + 9) % 10]);
    if (k === 'm') return bigMap(S); if (k === 'g') return lines(); if (k === 'h') return tall();
    if (k === 'v' && S.tool !== T.walk) return S.look2({ space: 'both', both: 'flat', flat: 'space' }[view.mode]);
    if (k === 'pageup' || k === 'pagedown') { e.preventDefault(); return S.setLevel(S.level + (k === 'pageup' ? 1 : -1)); }
    if (k === '[' || k === ']') return grow(k === ']' ? 1 : -1);
    if (k === 'escape') return S.use('select');
    if (k === ' ' || k.startsWith('arrow')) e.preventDefault();
    S.keys.add(k);
  });
  addEventListener('beforeunload', e => { if (S.ed?.sending || S.ed?.failed) e.preventDefault(); });
}
function grow(by) { if (!S.tool.across) return; S.tool.across = Math.max(1, Math.min(40, S.tool.across + by * (S.tool.across >= 10 ? 2 : 1))); S.panel(); S.look = true; }
function push(right, ahead, yaw = view.camera.yaw) { const v = view.camera, s = Math.sin(yaw), c = Math.cos(yaw); v.x = Math.max(-10, Math.min(S.land.w + 10, v.x + right * c + ahead * s)); v.y = Math.max(-10, Math.min(S.land.l + 10, v.y - right * s + ahead * c)); }

let before = performance.now();
function loop(now) { requestAnimationFrame(loop); frame(now); }
function frame(now) {
  const dt = Math.min(0.1, (now - before) / 1000); before = now;
  if (!S.info || !S.land || !view.land) return;
  const k = S.keys, v = view.camera, { flat } = view.paneAt(view.mouse || 0), fast = (flat ? v.wide * 0.7 : v.far) * (k.has('shift') ? 2.4 : 1.1) * dt, on = (...a) => a.some(x => k.has(x)) ? 1 : 0;
  if (S.tool !== T.walk) { const r = on('d', 'arrowright') - on('a', 'arrowleft'), f = on('w', 'arrowup') - on('s', 'arrowdown'); if (r || f) { push(r * fast, f * fast, flat ? 0 : v.yaw); S.look = true; } v.h += (S.land.high(0, v.x, v.y) - v.h) * Math.min(1, dt * 8); }
  const q = on('q') - on('e'); if (q) { v.yaw += q * dt * 1.8; S.look = true; }
  view.place();
  if (S.look && hold !== 'look' && hold !== 'push') { S.look = false; hover(S.event); }
  if (hold === 'tool' && S.tool.tick) S.tool.tick(dt, S.at, S.event?.shiftKey);
  S.tool.always?.(dt);
  // These are drawn on the large picture first, so it has to come after them
  S.turning = S.turning.filter(t => t.draw(view, dt)); view.frame(); small.draw(); placeTags();
  const left = view.left, all = view.chunks.size; $('#loading').style.width = left ? (1 - left / all) * 100 + '%' : '0';
}

// ----- beginning

// Files can be dragged in from a folder. The land maker takes pictures by itself.
addEventListener('dragover', e => { if ([...e.dataTransfer.types].includes('Files')) e.preventDefault(); });
addEventListener('drop', e => { if (e.defaultPrevented || !e.dataTransfer.files.length) return; e.preventDefault(); if (S.cache && !$('.shade')) openFiles([...e.dataTransfer.files]); });

let loading;
function ready() {
  return loading ||= (async () => {
    S.catalog ||= await json('things'); S.lists = await json('lists');
    S.things = new Map(S.catalog.things.map(t => [t.id, t])); S.people = new Map(S.catalog.people.map(t => [t.id, t])); S.signs = new Map(S.catalog.carriers);
    S.floors = { soft: new Map(S.catalog.underlays.map(f => [f.id, f])), hard: new Map(S.catalog.overlays.map(f => [f.id, f])) };
    $('#editor').hidden = false; view = S.view = new View($('#view')); S.portraits = new Portraits(view, S.things); T = S.tools = makeTools(S);
    view.fog = keep.get('fog', false); view.grid = keep.get('grid', 0.6); view.bloom = keep.get('bloom', true); view.moves = keep.get('moves', true); view.shaded = keep.get('shaded', true); view.mode = keep.get('mode', 'space');
    listen(); requestAnimationFrame(loop); S.frame = frame;
  })();
}

(async () => {
  try {
    $('#home').hidden = false;
    // Nothing is loaded before someone says what
    if (!(await json('start')).cache) $('#home').replaceChildren(h('header', {}, h('h1', {}, NAME), h('span.grow'), h('button', { onclick: help }, icon('help', 18), 'How to use'), aboutButton()), h('.loader', {}, ...await loader(S)));
    else {
    const bar = h('div', { style: { width: '0', height: '4px', background: 'var(--gold)', borderRadius: '2px', transition: 'width .3s' } });
    $('#home').replaceChildren(h('h1', {}, NAME), h('p.muted', { style: { margin: '18px 0 10px' } }, 'Looking through the game for everything you can build with. This only takes long the first time.'), bar);
    const watch = setInterval(async () => { try { bar.style.width = (await json('progress')).progress * 100 + '%'; } catch { /* it comes again */ } }, 300);
    S.catalog = await json('things').finally(() => clearInterval(watch));
    const last = JSON.parse(sessionStorage.getItem('open') || 'null'); let done = null;
    if (sessionStorage.getItem('splash')) { S.cache = (await json('start')).cache; done = splash(S); }
    try { await ready(); await home(); } finally { done?.(); }
    if (last?.[0] === page.cache && (await json('start')).maps.some(m => m.id === last[1])) await open(last[1]);
    }
  } catch (e) { $('#home').replaceChildren(h('h1', {}, NAME), h('p', { style: { marginTop: '18px' } }, e.message)); }
  let closed = false, asking = false;
  setInterval(async () => { if (asking) return; asking = true; try { await follow(); } catch { /* the ping below says what is wrong */ } finally { asking = false; } }, 1000);
  setInterval(() => json('ping').then(() => { if (closed) { closed = false; saved(); } }).catch(e => {
    if (e.gone) return gone(e.message);
    if (!e.answered) { closed = true; if (S.info) mark('The map maker is closed. Open it again'); }
  }), 20000);
})();
window.S = S;
