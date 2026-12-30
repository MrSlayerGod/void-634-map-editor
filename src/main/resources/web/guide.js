// How to use the map maker, what it is, and what to do when something is wrong
import { NAME, REVISION, VOID } from './land.js';
import { $, busy, call, check, dialog, h, icon, json, keep, toast } from './ui.js';
import { download } from './windows.js';

/** The newest first. The version of the first one is that of build.gradle.kts, which a test looks after. */
export const NEWS = [
  { version: '1.1', date: '27 December 2026', added: [
    'There is a map maker of its own for caches of 634, made for the server Void. It writes the files for the NPCs and the ladders of Void too.',
    'A map that was copied from a place in the game can go there again, in the place of the land that is there. That land comes back when you take the map out.',
    'Ladders and portals can lead from one of your maps to another one in the game. They did nothing before.',
  ], fixed: [
    'The cache of a RedRune server showed no objects when it was opened with the map maker that runs on its own. It finds the keys of that server now.',
    'Keys that were put in the folder while the map maker was open were not seen before it was started again. There is a button "Look again" now.',
    'While a change was being saved, the buttons at the top and the map jumped for a moment. That moved what you clicked on. Nothing moves now.',
    'Dragging an object with "Choose" moves it again, and R and Del work after it. NPCs can be dragged with "Choose" too.',
    'A click on a lamp in 3D no longer moves it.',
    'After undo, Del no longer removes another NPC or lamp than the one you had chosen.',
    'Two NPCs can no longer be put on one tile, and large ones no longer over the edge of the map.',
    'The colours to choose from under "Paths and water", and the pictures of your maps, are the colours that you see.',
    'A map that you import gets a name of its own when there is one with that name already.',
    'The ground under water is written so that every client of 667 can read it. Before, only the one of RedRune could.',
  ] },
  { version: '1.0.1', date: '27 December 2026', fixed: [
    'NPCs no longer jump to another tile when you click one to choose or remove it. A click now only chooses it; to move it, drag it.',
  ] },
  { version: '1.0', date: '27 December 2026', added: [
    'The first version for everybody: it runs on its own, without a server.',
    'This guide, and a report that says what went wrong.',
    'Save, Import and Export, with bars that show how far they are. Exports as a .map, as a .pack like RSPSi, or as separate .dat files.',
    'The + beside a place of the game can bring the real land that lies there.',
    'Caches of revision 667 with the longer numbers of later versions can be opened.',
    'It says so when the maps of a cache are locked and their keys are missing.',
  ], fixed: [
    'Pieces that you kept are in the list again when you come back.',
    'The world map of some caches was black.',
    'Floors with high numbers could be read wrongly from a file.',
    'In a small window, Export slid out of view.',
    'A folder with several caches in it opened the first one, which could be an old copy. Now it asks for the right one.',
  ] },
];

// What happened in the page, for the report
const troubles = [], note = text => { troubles.push(`${new Date().toLocaleTimeString('en-GB')} ${text}`); if (troubles.length > 60) troubles.shift(); };
addEventListener('error', e => note(e.message ? `${e.message} (${(e.filename || '').split('/').pop()}:${e.lineno})` : 'A file did not load'));
addEventListener('unhandledrejection', e => note(e.reason?.stack || String(e.reason)));
new MutationObserver(all => { for (const { addedNodes } of all) for (const n of addedNodes) if (n.classList?.contains('bad')) note('Shown: ' + n.textContent); }).observe($('#toasts'), { childList: true });

const KEYS = [['Right drag', 'Look around'], ['W A S D', 'Move'], ['Wheel', 'Closer and further away'], ['Middle drag', 'Push the map'], ['Q E', 'Turn'], ['1 to 9, and 0', 'The tools'], ['[ ]', 'Size of the brush'], ['R', 'Turn what you hold'], ['Ctrl Z, Ctrl Y', 'Undo, redo'], ['Ctrl C, X, V', 'Copy, cut and paste'], ['Ctrl S', 'Save now'], ['Del', 'Remove'], ['PgUp, PgDn', 'Next floor'], ['G', 'Lines between the tiles'], ['V', '3D, from above, or both'], ['H', 'High and low land in colours'], ['M', 'The whole map, as the game shows it'], ['Esc', 'Let go']];

/** A name, its picture, and what it says: words, a list of steps, or [name, words] */
const chapters = S => {
  const ours = S.cache?.id === 'server', put = ours ? 'Put in game' : 'Put in cache';
  return [
    ['Start here', 'play', 'Your first map in five steps.', [
      'Press "New map" on the first page. Choose a size and what it starts with, such as grass, an island, or a place in the game.',
      'Look around: hold the right mouse button and drag. Move with W A S D, and use the wheel to come closer.',
      'Choose a tool on the left. What it can do is on the right, and the line at the bottom of the map says how to use it.',
      'Made a mistake? Ctrl Z takes back what you did, and Ctrl Y does it again.',
      `Press "Walk around" to see it as a player does. When you like it, press "${put}".`]],
    ['Look around', 'eye', 'The buttons at the top change what you see. They do not change your map.',
      ['3D, Both, From above', 'How you look at the map. V goes to the next one.'], ['Ground, 1, 2, 3', 'The floor that you build on. "Show above" also shows what is higher.'], ['Walls, Objects, Roofs, NPCs', 'Hide them for a moment, to see what is behind.'],
      ['The round map', 'The small map of the game. Click on it to go there, or press M for the whole map with its signs.']],
    ['Choose', 'select', 'Move, turn or remove what is there.',
      ['One object', 'Click on it, and drag it to another place. R turns it and Del removes it. Hold Shift to choose more.'], ['An area', 'Drag over the ground. Ctrl C copies all that is in it, and Ctrl V puts it down somewhere else.'], ['A tile', 'Click on the ground to see what is on that tile and whether players can walk there.']],
    ['Land', 'land', 'Hills, holes and ramps.',
      ['Raise and lower', 'Hold the mouse button over the land. With Shift it does the opposite. The keys [ and ] change the size.'], ['Exact height', 'Gives all land under the brush the same height. Alt click takes a height from the map.'], ['Ramp', 'Drag from its start to its end.'], ['The whole map', 'Random hills and mountains, or land out of a black and white picture.']],
    ['Floors', 'paint', 'Grass, paths, water and all other floors of the cache.',
      ['Paint', 'Choose a floor and drag over the map. Alt click takes a floor from the map.'], ['Ground like in the game', 'Mixes several kinds of ground, just as a place of the game does.'], ['Pins', 'Point at a floor and press its pin to keep it at the top.']],
    ['Objects', 'objects', 'Trees, walls, roofs, furniture and all other objects of the cache.',
      ['One at a time', 'Search for it by its name or its number, and click on the map. R turns it first, Ctrl click removes, and Alt click takes one from the map.'], ['Spray', 'Choose several, such as three kinds of trees, and drag.'], ['Room and line', 'Choose a wall, and drag a whole room or a line of walls.'], ['Lists', 'The star beside a name puts it in a list of your own.']],
    ['Pieces', 'pieces', 'Whole houses, streets or towns.',
      ['From the game', 'Press "Get a place from the game", go there, choose an area and take it with you. Click to put it down.'], ['Keep it', 'What you keep can be used again on every map.'], ['For a friend', '"Save as a file" makes a file that somebody else can open.']],
    ['Lamps and sky', 'lamps', 'Light, fog and the time of the day.',
      ['Lamps', 'Click to place one, and click on a lamp to change it. "Light all torches, fires and candles" gives everything that burns its own.'], ['Sky', 'Choose a day, a night or a cave, or make your own light and fog.'], ['In the game', 'Players see lamps with "Lighting detail" on, and the glow with "Bloom" on.']],
    ['NPCs and ways', 'people', 'People and animals, and how to come and go.',
      ['NPCs', 'Choose one on the right and click on the map. Drag an NPC to move it, and R turns it.'], ['Travel', 'Say where players arrive. To make a ladder work, click on it and then on the tile that it leads to.'], VOID ? ['For Void', 'The NPCs and ladders of your maps are put in the folder "for Void", beside the copy of your cache. Copy that whole folder into data\\area of your Void server.'] : ['For another server', 'The files beside the cache, npc-spawns, are made for RedRune. Another server needs them in its own way, and it has to know ladders by itself.']],
    ['Walkable', 'blocked', 'Where players can walk. Red is where they cannot.',
      ['Block', 'Paint over tiles to close or open them. Walls and objects do it by themselves.'], ['Roofs', 'On purple tiles everything above hides when a player stands there.'], ['Bridges', 'On blue tiles players walk on floor 1, so build the bridge there.']],
    ['Map signs', 'sign', 'The signs of the small map, such as the one of a bank. Choose one on the right and click where it belongs. The game has no names for them, so you can look where the game has each one.'],
    ['Larger or smaller', 'plus', 'A map can be 4 by 4 squares of 64 tiles. Press + at an edge of the map, or in the panel of "Choose".',
      ['A map of your own', 'Gets new ground that goes on from the edge.'], ['A place of the game', 'Asks what you want: the real land beside it, new ground, or another place.'], ['Smaller', 'The − takes a side off. How it was before is kept as an older version.']],
    ['Build with Claude', 'people', 'Claude can build on your maps while you watch.',
      ['Claude Code', `Keep the map maker open, and run this once: claude mcp add --transport http map-maker ${location.origin}/mcp`], ['What it does', 'It searches for objects, shapes the land, builds rooms, copies houses out of the game, and looks at the result. It cannot delete a map or put one into the game.'], ['While it works', 'An open map shows each step after a second, and you can go on building too. Ctrl Z takes back what it did.']],
    ['Save and share', 'save', 'Everything is saved by itself, a second after you do it.',
      ['Older versions', 'They are behind the three dots of each map on the first page.'], ['Export', 'Makes a file of your map. The .map has everything in it. The other two are for other map editors, such as RSPSi, and have the ground and the objects.'], ['Import', 'Opens such a file as a new map. You can also drag it into the window.']],
    [put, 'game', ours ? 'Puts your map into the cache of your server. The cache is checked afterwards, and nothing else in it changes.' : 'Your cache is only read. Your maps go into a copy of it.', ours ? [
      `Press "${put}". It says at which tile your map is.`, 'If the server runs, the map goes in when it starts the next time.', 'Start a client, and type ::map with the name of your map to go there. The window says the exact words.', 'After you changed the map, press the button again.'] : [
      `Press "${put}". It says at which tile your map is, and where the copy is.`, 'Close your server and your client.', VOID ? 'Copy the files of the copy into data\\cache of your Void server, and the folder "for Void", if there is one, into data\\area. Keep the old files somewhere.' : 'Use the files of the copy in the place of their cache. Keep the old files somewhere.', 'Start them again, and go to that tile with a command of your server.', 'After you changed the map, press the button again, and copy the files again.'],
      ['The client too', 'The client reads maps from a cache of its own. If it does not get them from your server, it needs the same files.']],
    ['Something is wrong', 'help', 'What it can be.',
      ['"This cache cannot be read"', `It is for caches of revision ${REVISION}. Others, such as OSRS, have other things in the same files. For ${VOID ? 'a cache of 667' : 'a cache of 634, as the server Void has,'} there is a map maker of its own.`], ['There is ground, but there are no objects', `The maps of that cache are locked with keys. Put them in ${S.cache?.keys ? 'the folder ' + S.cache.keys : 'a folder "keys" beside your maps'}: a text file for each square with four numbers, one on each line. The name is the number of the square, such as 12850.txt. Then press "Look again" on the first page.`],
      ['An object is black, or it has a hole', 'Many walls have only one side, also in the game. R turns it around.'], ['It is slow', 'Hide the NPCs, stop the animations with the button at the top, or make the window smaller.'], ['Anything else', h('button', { onclick: () => report(S) }, icon('help', 17), 'Report a problem')]],
    ['Keys', 'select', h('.keys', {}, KEYS.flatMap(([k, t]) => [h('div', {}, h('kbd', {}, k)), h('div', {}, t)]))],
  ];
};

/** @param first the name of what is shown */
export function guide(S, first = 'Start here') {
  const all = chapters(S), text = h('.text', { tabIndex: 0 }), list = h('nav', { 'aria-label': 'What it is about' });
  const show = i => {
    const [name, , ...parts] = all[i];
    for (const [j, b] of [...list.children].entries()) { b.classList.toggle('on', i === j); b.setAttribute('aria-current', i === j); }
    // A step is only words, and a thing to know has a name
    text.replaceChildren(h('h3', {}, name), ...parts.map(p => !Array.isArray(p) ? typeof p === 'string' ? h('p', {}, p) : p : p.length === 2 ? h('.know', {}, h('b', {}, p[0]), h('div', {}, p[1])) : h('ol', {}, p.map(step => h('li', {}, step)))),
      i + 1 < all.length ? h('.row.end', {}, h('button', { onclick: () => show(i + 1) }, 'Next: ' + all[i + 1][0])) : '');
    text.scrollTop = 0;
  };
  list.append(...all.map(([name, picture], i) => h('button.quiet', { onclick: () => show(i) }, icon(picture, 18), name)));
  dialog('How to use the map maker', h('.guide', {}, list, text), { wide: true }); show(Math.max(0, all.findIndex(c => c[0] === first)));
}

const news = () => NEWS.map(n => h('.news', {}, h('b', {}, `Version ${n.version}`), ' ', h('span.muted', {}, n.date), ...[['New', n.added], ['Fixed', n.fixed]].filter(([, list]) => list?.length).map(([name, list]) => [h('h3', {}, name), h('ul', {}, list.map(t => h('li', {}, t)))])));

/** Whether there is something new that this user has not seen */
export const isNew = () => keep.get('seen', '') !== NEWS[0].version;

export async function about(S) {
  const { version, revision, files, own } = await json('about'); keep.set('seen', NEWS[0].version); $('.fresh')?.classList.remove('fresh');
  const row = (name, ...what) => [h('span.muted', {}, name), h('span.path', {}, ...what)];
  dialog('About', [h('.row.about-top', {}, h('.sign', { innerHTML: '<svg viewBox="0 0 32 32" width="64" height="64" aria-hidden="true"><rect width="32" height="32" rx="7" fill="#f5b83d"/><path d="M4 25l8-13 5 7 4-5 7 11z" fill="#241a03"/></svg>' }), h('div', {}, h('b.program', {}, NAME), h('br'), h('span.badge', {}, 'v' + version), ' ', h('span.badge', {}, 'Revision ' + revision))),
    h('.about-facts', {}, row('Made for', `RuneScape caches of revision ${revision}`), S.cache ? row('Open now', S.cache.name) : null, row(own ? 'Your maps' : 'Server', files)),
    h('.row.wrap', {}, h('button', { onclick: () => guide(S) }, icon('help', 17), 'How to use'), h('button', { onclick: () => json('files', {}).catch(e => toast(e.message, 'bad')) }, icon('world', 17), own ? 'Open the folder of your maps' : 'Open the folder'), h('button', { onclick: () => report(S) }, icon('out', 17), 'Report a problem')),
    ...news()]);
}

/** Makes a file about something that went wrong. Nothing is sent anywhere. */
export function report(S) {
  const words = h('textarea', { rows: 5, placeholder: 'What did you do, and what went wrong?', 'aria-label': 'What went wrong' }); let map = !!S.info;
  const make = async () => {
    const bar = busy('Making the report');
    try {
      if (S.info) await S.ed.settle();
      const gl = S.view?.gl, card = gl?.getExtension('WEBGL_debug_renderer_info');
      const page = [`Browser: ${navigator.userAgent}`, `Window: ${innerWidth} by ${innerHeight}, ${devicePixelRatio} dots`, `Picture: ${gl ? gl.getParameter(card ? card.UNMASKED_RENDERER_WEBGL : gl.RENDERER) : 'nothing drawn yet'}`, `Tool: ${S.tool?.name || 'none'}`, ...troubles];
      const answer = await call('report', { words: words.value, page, map: map && S.info ? S.info.id : null });
      download(await answer.blob(), 'map-maker-report.zip'); close(); bar.done('map-maker-report.zip is in your Downloads folder');
    } catch (e) { bar.fail(); toast(e.message, 'bad'); }
  };
  const close = dialog('Report a problem', [h('p', {}, 'This makes one file that you can send to who gave you the map maker. Nothing is sent by itself.'), words,
    S.info ? check(`Put the map "${S.info.name}" in it, so that they can see it`, map, v => { map = v; }) : null, h('p.muted', {}, 'In the file are your words, the version, what your computer has, and what the map maker wrote down. Your name and the files of your cache are not in it.'),
    h('.row.end', {}, h('button.main', { onclick: make }, icon('out', 17), 'Make the file'))]);
  words.focus();
}
