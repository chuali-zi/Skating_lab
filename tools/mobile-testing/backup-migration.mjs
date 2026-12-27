import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { artifactDir, workspace } from './mobile.mjs';
import { nativeUi, visibleRowOrder, enabledActionVisible } from './native-ui.mjs';

// A standalone test on a new CI emulator and a synthetic dev backend.
// Never point this test at a user's Android device or pre-existing installation.
assert.equal(process.env.GITHUB_ACTIONS, 'true');
assert.equal(process.env.RUNNER_OS, 'Linux');
assert.equal(process.env.ADB_SERIAL, 'emulator-5554');
assert.equal(process.env.MOBILE_DEVICE, 'skating_api36');
const [prior, candidate] = process.argv.slice(2);
assert(prior && candidate);
const sha = data => createHash('sha256').update(data).digest('hex');
const priorSha = sha(await readFile(prior));
const candidateSha = sha(await readFile(candidate));
assert.equal(priorSha,'cd44144752d0285be62e9683c29bbbeb484046bf21b0328e23d58df0b1247737');
assert.notEqual(priorSha,candidateSha,'Must test two distinct binary builds');
const ui=await nativeUi({artifactDir,sdk:process.env.ANDROID_HOME||path.join(workspace,'android/.tools/sdk'),
  serial:process.env.ADB_SERIAL,device:process.env.MOBILE_DEVICE});
const app='com.skatingcoach.android';
const report={status:'running',priorSha,candidateSha,checks:[],startedAt:new Date().toISOString()};
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const apiBase='http://127.0.0.1:8080/api/v1';
const health=await(await fetch(apiBase+'/health')).json();
assert.equal(health.status,'UP');
assert.equal(health.modelConfigured,false);
const session=await fetch(apiBase+'/dev/session',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
assert(session.ok);
const token=(await session.json()).token;
async function api(endpoint,body) {
  const res=await fetch(apiBase+endpoint,{method:body?'POST':'GET',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},...(body?{body:JSON.stringify(body)}:{})});
  assert(res.ok,endpoint+' '+res.status);
  return res.json();
}
async function check(name,fn) {
  try { await fn(); report.checks.push({name,status:'passed'}); console.log('PASS '+name); }
  catch(e){ report.checks.push({name,status:'failed',error:e.message}); await ui.capture('failure').catch(()=>{}); throw e; }
}
async function login() {
  await ui.waitFor('离线草稿模式',60000);
  await ui.tap('连接服务');
  await ui.waitFor('连接 Skating Lab 服务');
  await ui.waitFor('http://127.0.0.1:8080');
  await ui.tap('连接',{last:true});
  await ui.waitFor('切换规则',60000);
}
async function order(expected) {
  const end=Date.now()+12000;
  let actual;
  do {
    actual=visibleRowOrder(await ui.read(),expected);
    if(actual?.every((code,i)=>code===expected[i])) return;
    await sleep(250);
  } while(Date.now()<end);
  assert.deepEqual(actual,expected);
}
const decode=s=>s.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi,(_,e)=>{
  if(e.startsWith('#x'))return String.fromCodePoint(parseInt(e.slice(2),16));
  if(e.startsWith('#'))return String.fromCodePoint(Number(e.slice(1)));
  return {amp:'&',lt:'<',gt:'>',quot:'"',apos:"'"}[e];
});
function persisted(scope){
  assert.match(scope,/^draft\.v2\.[a-f0-9]{64}$/);
  const xml=ui.adb('shell','run-as',app,'cat','shared_prefs/local_draft.xml');
  const strings=[...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)];
  const matches=strings.filter(m=>m[1]===scope);
  assert.equal(matches.length,1,'Expected exactly one authenticated main storage record');
  return JSON.parse(decode(matches[0][2]));
}
function assertDraft(d,file) {
  for(const field of ['title','competition','situation','ruleProfileId','secondHalfStartIndex'])
    assert.equal(d[field]??null,file[field],field);
  for(const [dst,src] of Object.entries({selectedSingles:'singles',excludedDefaults:'excludedDefaults',
    selectedCombinations:'combinations',excludedCombinationDefaults:'excludedCombinationDefaults',selectedSequences:'sequences',globallyExcludedJumps:'excludedJumps'}))
    assert.deepEqual([...(d[dst]??[])].sort(),file[src],dst);
  assert.deepEqual(d.elements.map(({type,jumps,plannedStartSeconds})=>({type,jumps,plannedStartSeconds:plannedStartSeconds??null})),file.rows);
}
function safeEmulator() {
  assert.equal(process.env.GITHUB_ACTIONS,'true');
  assert.equal(process.env.ADB_SERIAL,'emulator-5554');
  assert.equal(ui.adb('emu','avd','name').split(/\r?\n/)[0].trim(),'skating_api36');
  assert.equal(ui.adb('shell','getprop','ro.build.version.sdk').trim(),'36');
}
function assertInstalledBytes(expected) {
  const packagePath=ui.adb('shell','pm','path',app).trim().split(/\r?\n/);
  assert.equal(packagePath.length,1);
  assert.match(packagePath[0],/^package:\/data\/app\/[A-Za-z0-9_+=~.\/-]+\/base\.apk$/);
  const checksum=ui.adb('shell','sha256sum',packagePath[0].slice('package:'.length)).trim().split(/\s+/)[0];
  assert.equal(checksum,expected,'Actual installed APK bytes');
}
async function inspectTime(){
  await ui.scrollTo('03');
  await ui.tap('03');
  await ui.waitFor('编辑第');
  await ui.scrollTo('起跳时间');
  await ui.tap('起跳时间');
  await ui.scrollTo('合乐参考秒数');
  const fields=(await ui.read()).filter(n=>n.type.endsWith('EditText'));
  assert(fields.some(n=>n.text==='2F'));
  assert(fields.some(n=>n.text==='180'));
  await ui.capture('candidate-restored-fields');
  ui.adb('shell','input','keyevent','KEYCODE_BACK');
}
let source, before, file, originalBytes, deviceFile, oldDraft, imported;
try {
  safeEmulator();
  const latest=(await api('/rule-profiles')).items.find(p=>p.id==='isu-2026-27-senior-women-fs').ruleSet;
  source=await api('/plans',{kind:'MAIN',title:'CrossVersionMain',body:{
    ruleProfileId:latest.id,ruleSet:latest,secondHalfStartIndex:1,notes:'Synthetic main migration',
    selection:{selectedSingles:['3Lz','1A','2Lo'],selectedCombinations:[],selectedSequences:[],globallyExcludedJumps:[]},
    elements:[
      {id:'migration-lz',type:'SINGLE',jumps:['3Lz'],plannedStartSeconds:20},
      {id:'migration-axel',type:'SINGLE',jumps:['1A'],plannedStartSeconds:150},
      {id:'migration-loop',type:'SINGLE',jumps:['2Lo'],plannedStartSeconds:180}
    ]
  }});
  const recovery=(await api('/plans/'+source.id+'/recovery',{title:'CrossVersionPriorRecovery',expectedRevision:source.revision,
    completedPrefix:source.body.elements.slice(0,1),proposedElements:source.body.elements,
    ruleProfileId:source.body.ruleProfileId,ruleSet:source.body.ruleSet,selection:source.body.selection,
    secondHalfStartIndex:source.body.secondHalfStartIndex,failureDescription:'Synthetic prior recovery'})).plan;
  before=await api('/plans');
  assert(before.some(p=>p.id===source.id)&&before.some(p=>p.id===recovery.id));

  await check('old binary export',async()=>{
    assertInstalledBytes(priorSha);
    await login();
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(source.title);
    await ui.tap(source.title);
    await order(['3Lz','1A','2Lo']);
    await ui.scrollTo('03');
    await ui.tap('03');
    await ui.waitFor('编辑第');
    await ui.fill(0,1,'2F');
    await ui.tap('确认更新');
    await order(['3Lz','1A','2F']);
    await ui.tap('本机草稿备份');
    const dialog=await ui.waitFor('主编排备份与恢复');
    assert(!enabledActionVisible(dialog,'选择备份文件'));
    await ui.capture('old-nonempty-refusal');
    await ui.tap('导出主编排');
    await ui.documentsTap('Save',false,'old-system-save');
    await ui.waitFor('主编排备份已导出。');
    const locations=ui.adb('shell','find /sdcard/Download /sdcard/Documents -name skating-main-draft.json 2>/dev/null || true')
      .trim().split(/\r?\n/).filter(s=>/^\/sdcard\/(Download|Documents)\/skating-main-draft\.json$/.test(s));
    assert.equal(locations.length,1);
    deviceFile=locations[0];
    const local=path.join(artifactDir,'old-actual-export.json');
    ui.adb('pull',deviceFile,local);
    originalBytes=await readFile(local);
    assert(originalBytes.length>0&&originalBytes.length<=65536);
    file=JSON.parse(originalBytes);
    assert.equal(file.format,'skating-lab-main-draft');
    assert.equal(file.version,1);
    assert.equal(file.title,source.title);
    assert.equal(file.ruleProfileId,source.body.ruleProfileId);
    assert.equal(file.secondHalfStartIndex,1);
    assert.equal(file.situation,'Synthetic main migration');
    assert.deepEqual(file.rows,source.body.elements.map(({id,...row},i)=>i===2?{...row,jumps:['2F']}:row));
    assert(!('planId' in file)&&!('token' in file)&&!('baseUrl' in file)&&!('planRevision' in file)&&!file.rows.some(r=>'id' in r));
    oldDraft=persisted(file.scope);
    assertDraft(oldDraft,file);
    assert.equal(oldDraft.planId,source.id);
    assert.deepEqual(await api('/plans'),before);
    report.backupSha=sha(originalBytes);
    await ui.capture('old-exported');
  });
  await check('byte-identical file after clean candidate install',async()=>{
    safeEmulator();
    assert.deepEqual(await api('/plans'),before);
    // Remove ONLY the app installed in this fresh GitHub runner's exact AVD.
    // Shared Downloads is outside the app sandbox. No in-place upgrade attempted.
    assert.match(ui.adb('uninstall',app),/Success/);
    assert(!ui.adb('shell','pm','list','packages',app).includes(app));
    const after=path.join(artifactDir,'after-uninstall.json');
    ui.adb('pull',deviceFile,after);
    assert.deepEqual(await readFile(after),originalBytes);
    assert.match(ui.adb('install',candidate),/Success/);
    assertInstalledBytes(candidateSha);
    ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
    await login();
    await ui.tap('编排');
    await ui.waitFor('主编排');
    await ui.tap('本机草稿备份');
    const blank=await ui.waitFor('主编排备份与恢复');
    assert(enabledActionVisible(blank,'选择备份文件'));
    await ui.capture('candidate-clean');
    assert.deepEqual(await api('/plans'),before);
  });
  await check('candidate restore and independently persisted state',async()=>{
    await ui.tap('选择备份文件');
    await ui.documentsTap('skating-main-draft.json',true,'candidate-system-open');
    await ui.waitFor('恢复独立本机草稿？');
    await ui.capture('candidate-confirm');
    await ui.tap('确认恢复草稿');
    await ui.waitFor('已恢复为独立本机主编排');
    await order(['3Lz','1A','2F']);
    await ui.capture('candidate-restored');
    await inspectTime();
    imported=persisted(file.scope);
    assertDraft(imported,file);
    assert(!imported.planId&&!imported.planRevision);
    assert.match(imported.localSourceId,/^[a-f0-9-]{36}$/);
    assert.notEqual(imported.localSourceId,oldDraft.localSourceId);
    const newIds=imported.elements.map(e=>e.id);
    assert.equal(new Set(newIds).size,3);
    assert(newIds.every(id=>!oldDraft.elements.some(e=>e.id===id)));
    assert.deepEqual(await api('/plans'),before);
    // Report actual persisted output fields from synthetic data, excluding account scope.
    report.restored={title:imported.title,competition:imported.competition,situation:imported.situation,
      secondHalfStartIndex:imported.secondHalfStartIndex,rows:file.rows,selection:file.singles,localSourceId:imported.localSourceId};
  });
  await check('candidate nonempty refusal and process restart',async()=>{
    await ui.tap('本机草稿备份');
    const occupied=await ui.waitFor('主编排备份与恢复');
    assert(!enabledActionVisible(occupied,'选择备份文件'));
    await ui.capture('candidate-nonempty-refusal');
    // A new process must reopen the same independent draft with no implicit cloud save.
    const pid=ui.adb('shell','pidof',app).trim();
    assert(/^\d+$/.test(pid));
    ui.adb('shell','am','force-stop',app);
    ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
    await ui.waitFor('连接服务');
    await ui.tap('编排');
    await order(['3Lz','1A','2F']);
    assert.notEqual(ui.adb('shell','pidof',app).trim(),pid);
    assert.deepEqual(persisted(file.scope),imported);
    await ui.capture('candidate-reopened');
    const after=path.join(artifactDir,'after-restore.json');
    ui.adb('pull',deviceFile,after);
    assert.deepEqual(await readFile(after),originalBytes);
    assert.deepEqual(await api('/plans'),before);
  });
  report.status='passed';
  report.sourceAndRecoveryUnchanged=true;
  report.noInPlaceUpdate=true;
} catch(e) {
  report.status='failed'; report.error=e.message; console.error(e.stack); process.exitCode=1;
} finally {
  report.finishedAt=new Date().toISOString();
  await writeFile(path.join(artifactDir,'migration-report.json'),JSON.stringify(report,null,2));
}
