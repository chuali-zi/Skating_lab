import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { artifactDir, workspace } from './mobile.mjs';
import { nativeUi, visibleRowOrder, enabledActionVisible } from './native-ui.mjs';
import { validatePersistedFields } from './backup-migration-fields.mjs';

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
function scopedRecords(scope) {
  assert.match(scope,/^draft\.v2\.[a-f0-9]{64}$/);
  const files=ui.adb('shell','run-as',app,'ls','shared_prefs').split(/\s+/);
  if(!files.includes('local_draft.xml')) return [];
  const xml=ui.adb('shell','run-as',app,'cat','shared_prefs/local_draft.xml');
  return [...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)]
    .filter(m=>m[1]===scope || m[1].startsWith(scope+'.'))
    .map(m=>[m[1],decode(m[2])]).sort((a,b)=>a[0].localeCompare(b[0]));
}
function persisted(scope){
  assert.match(scope,/^draft\.v2\.[a-f0-9]{64}$/);
  const xml=ui.adb('shell','run-as',app,'cat','shared_prefs/local_draft.xml');
  const strings=[...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)];
  const matches=strings.filter(m=>m[1]===scope);
  assert.equal(matches.length,1,'Expected exactly one authenticated main storage record');
  return JSON.parse(decode(matches[0][2]));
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
const historicalName='skating-historical-draft.json';
function findFile(name) {
  assert(/^[a-z0-9-]+\.json$/.test(name));
  const locations=ui.adb('shell','find /sdcard/Download /sdcard/Documents -name '+name+' 2>/dev/null || true')
    .trim().split(/\r?\n/).filter(s=>['/sdcard/Download/'+name,'/sdcard/Documents/'+name].includes(s));
  assert.equal(locations.length,1,'Expected unique actual exported file '+name);
  return locations[0];
}
async function confirmBytes(devicePath, bytes, name) {
  const dest=path.join(artifactDir,name+'.json');
  ui.adb('pull',devicePath,dest);
  assert.deepEqual(await readFile(dest),bytes);
}
let source, before, file, originalBytes, deviceFile, oldDraft, imported;
let historical, historicalFile, historicalBytes, historicalDeviceFile;
try {
  safeEmulator();
  const latest=(await api('/rule-profiles')).items.find(p=>p.id==='isu-2026-27-senior-women-fs').ruleSet;
  const legacy=structuredClone(latest);
  assert.equal(latest.zayak.soloRepFactor,0.8);
  assert(legacy.version.endsWith('-rep80-v2'));
  legacy.version=legacy.version.slice(0,-'-rep80-v2'.length);
  legacy.zayak.soloRepFactor=0.7;
  delete legacy.zayak.repetitionByExecution;
  for(const code of Object.keys(legacy.baseValues)) if(code.endsWith('<')) delete legacy.baseValues[code];
  historical=await api('/plans',{kind:'MAIN',title:'HistoricalMigrationMain',body:{
    ruleProfileId:latest.id,ruleSet:legacy,secondHalfStartIndex:1,notes:'Synthetic historical scoring migration',
    selection:{selectedSingles:['3Lz','1A','2Lo'],selectedCombinations:[],selectedSequences:[],globallyExcludedJumps:[]},
    elements:[
      {id:'historical-lz',type:'SINGLE',jumps:['3Lz'],plannedStartSeconds:20},
      {id:'historical-axel',type:'SINGLE',jumps:['1A'],plannedStartSeconds:150},
      {id:'historical-loop',type:'SINGLE',jumps:['2Lo'],plannedStartSeconds:180}
    ]
  }});
  const historicalStored=await api('/plans/'+historical.id);
  assert.equal(historicalStored.body.ruleProfileId,latest.id);
  assert.equal(historicalStored.body.ruleSet.version,legacy.version);
  assert.equal(historicalStored.body.ruleSet.zayak.soloRepFactor,0.7);
  report.ruleFixture={profileId:latest.id,legacyVersion:legacy.version,latestVersion:latest.version,
    legacySoloRepetition:0.7,latestSoloRepetition:0.8};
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
    await ui.scrollTo(historical.title);
    await ui.tap(historical.title);
    await order(['3Lz','1A','2Lo']);
    await ui.waitFor('历史计分版本');
    await ui.capture('old-historical-plan');
    await ui.tap('本机草稿备份');
    await ui.waitFor('主编排备份与恢复');
    await ui.tap('导出主编排');
    await ui.documentsRename('skating-main-draft.json',historicalName);
    await ui.documentsTap('Save',false,'old-historical-system-save');
    await ui.waitFor('主编排备份已导出。');
    historicalDeviceFile=findFile(historicalName);
    const historicalLocal=path.join(artifactDir,'old-historical-export.json');
    ui.adb('pull',historicalDeviceFile,historicalLocal);
    historicalBytes=await readFile(historicalLocal);
    assert(historicalBytes.length>0 && historicalBytes.length<=65536);
    historicalFile=JSON.parse(historicalBytes);
    assert.equal(historicalFile.title,historical.title);
    assert.equal(historicalFile.ruleProfileId,latest.id);
    assert.equal(historicalFile.format,'skating-lab-main-draft');
    assert.equal(historicalFile.version,1);
    const actualHistorical=persisted(historicalFile.scope);
    assert.equal(actualHistorical.planId,historical.id);
    assert.equal(actualHistorical.ruleSet.version,legacy.version);
    assert.equal(actualHistorical.ruleSet.zayak.soloRepFactor,0.7);
    validatePersistedFields(actualHistorical,historicalFile);
    report.historicalBackupSha=sha(historicalBytes);
    report.historicalFingerprint=historicalFile.ruleFingerprint;
    await ui.capture('old-historical-exported');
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
    deviceFile=findFile('skating-main-draft.json');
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
    validatePersistedFields(oldDraft,file);
    report.priorPersistedFieldNames=Object.keys(oldDraft).sort();
    assert.equal(oldDraft.planId,source.id);
    assert.equal(oldDraft.ruleSet.version,latest.version);
    assert.equal(oldDraft.ruleSet.zayak.soloRepFactor,0.8);
    assert.deepEqual(await api('/plans'),before);
    report.backupSha=sha(originalBytes);
    assert.equal(file.scope,historicalFile.scope);
    assert.equal(file.ruleProfileId,historicalFile.ruleProfileId);
    assert.match(file.ruleFingerprint,/^[a-f0-9]{64}$/);
    assert.match(historicalFile.ruleFingerprint,/^[a-f0-9]{64}$/);
    assert.notEqual(file.ruleFingerprint,historicalFile.ruleFingerprint);
    report.currentFingerprint=file.ruleFingerprint;
    await confirmBytes(historicalDeviceFile,historicalBytes,'old-historical-before-uninstall');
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
    await confirmBytes(historicalDeviceFile,historicalBytes,'historical-after-uninstall');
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
  await check('candidate rejects actual historical same-profile backup without writing',async()=>{
    const beforeRecords=scopedRecords(file.scope);
    await ui.tap('选择备份文件');
    await ui.documentsTap(historicalName,true,'candidate-historical-system-open');
    await ui.waitFor('恢复独立本机草稿？');
    await ui.capture('candidate-historical-confirm');
    await ui.tap('确认恢复草稿');
    const error='当前规则快照与备份不同，暂不恢复，避免改变计分依据。';
    await ui.waitFor(error);
    await ui.capture('candidate-historical-refused');
    const afterRecords=scopedRecords(file.scope);
    assert.deepEqual(afterRecords,beforeRecords,'Refusal changed scoped local records');
    report.localRecordsBeforeSha=sha(JSON.stringify(beforeRecords));
    report.localRecordsAfterSha=sha(JSON.stringify(afterRecords));
    await confirmBytes(historicalDeviceFile,historicalBytes,'historical-after-rejection');
    await confirmBytes(deviceFile,originalBytes,'current-after-rejection');
    assert.deepEqual(await api('/plans'),before,'Refusal changed cloud plans');
    await ui.tap('关闭提示');
    await ui.tap('本机草稿备份');
    const stillBlank=await ui.waitFor('主编排备份与恢复');
    assert(enabledActionVisible(stillBlank,'选择备份文件'));
    await ui.capture('candidate-historical-still-blank');
    report.historicalRefusal={message:error,sameScope:true,sameProfileId:true,differentFingerprint:true,
      scopedRecordsUnchanged:true,cloudPlansUnchanged:true,bothFilesUnchanged:true,blankRestoreAvailable:true};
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
    const verifiedFields=validatePersistedFields(imported,file);
    report.candidatePersistedFieldNames=Object.keys(imported).sort();
    assert(!imported.planId&&!imported.planRevision);
    assert.match(imported.localSourceId,/^[a-f0-9-]{36}$/);
    assert.notEqual(imported.localSourceId,oldDraft.localSourceId);
    const newIds=imported.elements.map(e=>e.id);
    assert.equal(new Set(newIds).size,3);
    assert(newIds.every(id=>!oldDraft.elements.some(e=>e.id===id)));
    assert.deepEqual(await api('/plans'),before);
    // Report actual persisted output fields from synthetic data, excluding account scope.
    report.restored={...verifiedFields,localSourceId:imported.localSourceId};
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
    await confirmBytes(historicalDeviceFile,historicalBytes,'historical-after-valid-restore');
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
