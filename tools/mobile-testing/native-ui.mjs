import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const decode = s => s.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi, (_, entity) => {
  if (entity.startsWith('#x')) return String.fromCodePoint(parseInt(entity.slice(2), 16));
  if (entity.startsWith('#')) return String.fromCodePoint(Number(entity.slice(1)));
  return ({ amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" })[entity] ?? '';
});

// UI Automator serializes the active Android accessibility window as XML.
// Read only node attributes; no selectors, screen coordinates or input from external pages.
export function parseUiDump(xml, packages = ['com.skatingcoach.android.aurora']) {
  const nodes = [];
  for (const match of xml.matchAll(/<node\s+([^>]+)>/g)) {
    const a = Object.fromEntries([...match[1].matchAll(/([\w-]+)="([^"]*)"/g)].map(([, key, value]) => [key, decode(value)]));
    const bounds = /^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$/.exec(a.bounds || '');
    if (!bounds || !packages.includes(a.package)) continue;
    const [x, y, right, bottom] = bounds.slice(1).map(Number);
    if (right <= x || bottom <= y) continue;
    nodes.push({ text: a.text || '', label: a['content-desc'] || '', type: a.class || '',
      enabled: a.enabled === 'true', clickable: a.clickable === 'true', focused: a.focused === 'true', coordinates: { x, y, width: right-x, height: bottom-y } });
  }
  return nodes;
}
// Scroll inside the actual accessibility viewport, not the dialog's footer padding.
export function dialogScrollGesture(nodes, titleText, confirmText, direction = 'down') {
  const title = nodes.find(n => n.text === titleText);
  const confirm = nodes.find(n => n.text === confirmText);
  if (!title || !confirm || !['down', 'up'].includes(direction)) return null;
  const views = nodes.filter(n => n.type === 'android.widget.ScrollView'
    && n.coordinates.y >= title.coordinates.y + title.coordinates.height
    && n.coordinates.y + n.coordinates.height <= confirm.coordinates.y
    && n.coordinates.height > 100 && n.coordinates.width > 50);
  if (views.length !== 1) return null;
  const {x, y, width, height} = views[0].coordinates;
  const mid = Math.round(x + width * 0.5);
  // Overlap successive viewports to avoid jumping over short chips.
  const top = Math.round(y + height * 0.18);
  const bottom = Math.round(y + height * 0.82);
  return [mid, direction === 'down' ? bottom : top, mid, direction === 'down' ? top : bottom];
}
// A text node may look enabled while its actual clickable Compose control is disabled.
export function enabledActionVisible(nodes, label) {
  return nodes.some(n => (n.text === label || n.label === label) && n.enabled &&
    nodes.some(parent => {
      if (!parent.clickable || !parent.enabled) return false;
      const c = n.coordinates, p = parent.coordinates;
      const x = c.x + c.width / 2, y = c.y + c.height / 2;
      return x >= p.x && x < p.x + p.width && y >= p.y && y < p.y + p.height;
    }));
}
// SAF button text may be uppercased by the native theme (observed API 36 SAVE).
// Match only the exact action name, ignoring case for the save button; keep filenames exact.
export function documentTarget(nodes, label, filenameFallback = false) {
  const isSave = label.toLowerCase() === 'save';
  const choices = nodes.filter(n => n.enabled && (isSave
    ? [n.text, n.label].some(value => value.toLowerCase() === 'save') &&
      (n.clickable || n.type.endsWith('Button') || enabledActionVisible(nodes, n.text || n.label))
    : n.text === label || n.label === label ||
      (filenameFallback && n.text === label.replace(/\.json$/, ''))));
  const clickable=choices.filter(n=>n.clickable);
  return choices.length === 1 ? choices[0] : clickable.length === 1 ? clickable[0] : null;
}
// UiAutomator occasionally returns a null root during a real dialog/keyboard
// transition. Retry only the read, never an input or assertion. Each attempt
// removes any prior dump, and an incomplete or stale tree cannot drive a gesture.
export async function readFreshUiDump(adb, packages, pause = sleep) {
  const file = '/data/local/tmp/skating-ui.xml';
  let lastError;
  for (let attempt = 0; attempt < 3; attempt++) {
    adb('shell', 'rm', '-f', file);
    try {
      adb('shell', 'uiautomator', 'dump', file);
      const xml = adb('shell', 'cat', file);
      assert(xml.includes('<hierarchy') && xml.includes('</hierarchy>') && /<node\s/.test(xml),
        'Missing actual Android UI tree');
      return parseUiDump(xml, packages);
    } catch (error) {
      const transient = error.code === 'ETIMEDOUT' ||
        /null root node|Missing actual Android UI tree|skating-ui\.xml: No such file or directory/i.test(
          [error.message,error.stderr].filter(Boolean).join(' '));
      if (!transient) throw error;
      lastError = error;
      if (attempt < 2) {
        console.warn('Transient UI dump failure; retrying fresh hierarchy:', error.message);
        await pause(650);
      }
    }
  }
  throw lastError;
}
export async function nativeUi({ artifactDir, sdk, serial, device }) {
  const adbPath = path.join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb');
  const adb = (...args) => execFileSync(adbPath, ['-s', serial, ...args], { encoding: 'utf8', windowsHide: true, timeout: 20000, maxBuffer: 8 * 1024 * 1024 });
  assert.equal(serial.startsWith('emulator-') ? adb('emu', 'avd', 'name').split(/\r?\n/)[0].trim() : serial, device);
  await mkdir(artifactDir, { recursive: true });
  const center = ({ x, y, width, height }) => [Math.round(x + width/2), Math.round(y + height/2)];
  const matches = (n, label) => n.text === label || n.label === label;
  async function read(packages) {
    return readFreshUiDump(adb, packages);
  }
  async function until(predicate, label, ms = 45000) {
    let lastError;
    const end = Date.now()+ms;
    do {
      try {
        const current = await read();
        const found = predicate(current);
        if (found) return found;
        lastError = undefined;
      } catch (e) { lastError = e.message; }
      await sleep(350);
    } while (Date.now()<end);
    throw new Error(`UI not ready: ${label}${lastError ? ': '+lastError : ''}`);
  }
  async function tapElement(node) {
    assert(node.enabled, 'Target disabled');
    adb('shell','input','tap', ...center(node.coordinates).map(String));
    await sleep(350);
  }
  async function find(label, { last = false, enabled = false } = {}) {
    return until(nodes => {
      const found = nodes.filter(n => matches(n,label) && (!enabled || n.enabled));
      return last ? found.at(-1) : found[0];
    }, label);
  }
  async function hideKeyboard() {
    if (/mInputShown=true/.test(adb('shell','dumpsys','input_method'))) {
      adb('shell','input','keyevent','4');
      await sleep(450);
    }
  }
  return {
    adb, read, find,
    // Android's AOSP/Google Storage Access Framework, explicitly separated from app nodes.
    // Rename only the actual prefilled filename in the system CreateDocument UI.
    // The app, not the harness, creates the JSON payload.
    async documentsRename(from, to) {
      assert(/^[a-z0-9-]+\.json$/.test(from) && /^[a-z0-9-]+\.json$/.test(to));
      const packages=['com.android.documentsui','com.google.android.documentsui'];
      async function waitField(predicate, message) {
        const deadline=Date.now()+30000;
        do {
          const nodes=await read(packages).catch(()=>[]);
          const edits=nodes.filter(n=>n.enabled && n.type.endsWith('EditText'));
          if(edits.length===1 && predicate(edits[0])) return edits[0];
          await sleep(350);
        } while(Date.now()<deadline);
        throw Error('SAF filename field not ready: '+message);
      }
      const field=await waitField(n=>n.text===from || n.text===from.slice(0,-5),'expected default name');
      const actualFrom=field.text;
      const actualTo=actualFrom.endsWith('.json') ? to : to.slice(0,-5);
      await tapElement(field);
      await waitField(n=>n.focused && n.text===actualFrom,'focus filename');
      adb('shell','input','keyevent','KEYCODE_MOVE_END',...Array(actualFrom.length).fill('KEYCODE_DEL'));
      await waitField(n=>n.focused && n.text==='','clear filename');
      adb('shell','input','text',actualTo);
      await waitField(n=>n.text===actualTo,'type distinct filename');
      await hideKeyboard();
      await waitField(n=>n.text===actualTo,'retained filename');
    },
    async documentsTap(label, filenameFallback = false, evidenceName = null) {
      const packages = ['com.android.documentsui','com.google.android.documentsui'];
      const readPicker = () => read(packages);
      const deadline=Date.now()+45000;
      let navigated=false;
      let lastNodes=[];
      async function capturePicker(nodes) {
        if (!evidenceName) return;
        assert(/^[a-z0-9_-]+$/i.test(evidenceName));
        await writeFile(path.join(artifactDir,evidenceName+'.png'),execFileSync(adbPath,['-s',serial,'exec-out','screencap','-p'],{timeout:20000,maxBuffer:16*1024*1024,windowsHide:true}));
        await writeFile(path.join(artifactDir,evidenceName+'.json'),JSON.stringify(nodes,null,2));
      }
      do {
        const nodes=await readPicker().catch(()=>[]);
        lastNodes=nodes;
        const target=documentTarget(nodes,label,filenameFallback);
        if (target) { await capturePicker(nodes); await tapElement(target); return; }
        if (filenameFallback && !navigated) {
          // File picker sometimes opens Recents instead of the previous save directory.
          const downloads=nodes.find(n=>n.text==='Downloads' && n.enabled);
          if (downloads) { await tapElement(downloads); navigated=true; }
          else {
            const drawer=nodes.find(n=>n.label==='Show roots' || n.label==='Open navigation drawer');
            if(drawer?.enabled) await tapElement(drawer);
          }
        }
        await sleep(500);
      } while(Date.now()<deadline);
      await capturePicker(lastNodes);
      if (!lastNodes.length) console.error('SAF foreground:', adb('shell','dumpsys','window').split(/\r?\n/).filter(l=>l.includes('mCurrentFocus') || l.includes('mFocusedApp')).join('\n'));
      console.error('SAF visible labels:', lastNodes.map(({text,label,type,enabled,clickable})=>({text,label,type,enabled,clickable})));
      throw new Error('Storage Access Framework target missing: '+label);
    },
    waitFor: (label, timeout) => until(nodes => nodes.some(n => n.text.includes(label) || n.label.includes(label)) && nodes, label, timeout),
    async tap(label, opts) { await tapElement(await find(label, { ...opts, enabled: true })); },
    async fill(index, count, value) {
      assert(/^[A-Za-z0-9+._:-]+$/.test(value), 'Synthetic ASCII test input only');
      const fieldAt = nodes => {
        const f = nodes.filter(n => n.type.endsWith('EditText') && n.enabled).sort((a,b)=>a.coordinates.y-b.coordinates.y);
        return f.length === count ? f[index] : undefined;
      };
      const field = await until(fieldAt, `expected ${count} editable field(s)`);
      await tapElement(field);
      const focused = await until(nodes => {
        const target = fieldAt(nodes);
        return target?.focused && target;
      }, `focus editable field ${index + 1}`, 15000);
      if (focused.text !== '') {
        // Ctrl+A can be dropped while the soft keyboard is appearing, which appends to the old value.
        // Move to the end and remove the visible value; send the replacement only after empty is observed.
        const count = [...focused.text].length;
        assert(count <= 128, 'Refusing to clear an unexpected long value in a synthetic test');
        adb('shell','input','keyevent','KEYCODE_MOVE_END', ...Array(count).fill('KEYCODE_DEL'));
        await until(nodes => {
          const target = fieldAt(nodes);
          return target?.focused && target.text === '';
        }, `clear editable field ${index + 1}`, 15000);
      }
      adb('shell','input','text',value);
      await until(nodes => fieldAt(nodes)?.text === value, `typed ${value}`);
      await hideKeyboard();
      await until(nodes => fieldAt(nodes)?.text === value, `retained ${value}`);
    },
    async scrollTo(label, direction='up') {
      for (let i=0;i<12;i++) {
        const found = (await read()).find(n => matches(n,label));
        if (found) return found;
        const size = /(?:Override|Physical) size: (\d+)x(\d+)/g;
        const dimensions=[...adb('shell','wm','size').matchAll(size)].at(-1);
        assert(dimensions,'Screen size not found');
        const [w,h]=dimensions.slice(1).map(Number);
        adb('shell','input','swipe',String(Math.round(w/2)),String(Math.round(h*(direction==='up'?0.72:0.25))),String(Math.round(w/2)),String(Math.round(h*(direction==='up'?0.25:0.72))),'400');
        await sleep(350);
      }
      throw new Error('Cannot scroll to '+label);
    },
    async drag(from, to) {
      const a = center((await find(from)).coordinates);
      const b = center((await find(to)).coordinates);
      adb('shell','input','swipe',...a.map(String),...b.map(String),'1000');
      await sleep(700);
    },
    async capture(name) {
      assert(/^[a-z0-9_-]+$/i.test(name));
      await writeFile(path.join(artifactDir,name+'.png'),execFileSync(adbPath,['-s',serial,'exec-out','screencap','-p'],{timeout:20000,maxBuffer:16*1024*1024,windowsHide:true}));
      await writeFile(path.join(artifactDir,name+'.json'),JSON.stringify(await read(),null,2));
    },
  };
}

// Return null rather than guessing when one target is missing or ambiguous.
export function visibleRowOrder(nodes, codes) {
  const rows = [];
  for (const code of codes) {
    const matches = nodes.filter(n => n.text === code && n.coordinates.width > 0 && n.coordinates.height > 0);
    if (matches.length !== 1) return null;
    const {y,height} = matches[0].coordinates;
    rows.push({code,y:y+height/2});
  }
  if (new Set(rows.map(row => row.y)).size !== rows.length) return null;
  return rows.sort((a,b) => a.y-b.y).map(row => row.code);
}
