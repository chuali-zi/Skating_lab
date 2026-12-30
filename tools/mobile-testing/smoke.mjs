import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { artifactDir, workspace } from './mobile.mjs';
import { nativeUi, visibleRowOrder, dialogScrollGesture, enabledActionVisible } from './native-ui.mjs';

const apiBase = 'http://127.0.0.1:8080/api/v1';
const ui = await nativeUi({artifactDir, sdk:process.env.ANDROID_HOME || path.join(workspace,'android/.tools/sdk'), serial:process.env.ADB_SERIAL || 'emulator-5554', device:process.env.MOBILE_DEVICE || 'skating_api36'});
const testName = 'MCP-'+Date.now();
const report = { startedAt: new Date().toISOString(), testName, checks: [] };
let token, mainPlan, recoveryPlan, mergedPlan, preservedManual, continuationFixture, actualFixture, fatigueFixture, defaultFixtures;
const sleep = ms => new Promise(resolve => setTimeout(resolve,ms));
async function api(endpoint) {
  const response = await fetch(apiBase+endpoint,{headers:{Authorization:'Bearer '+token}});
  assert(response.ok,`${endpoint}: HTTP ${response.status}`);
  return response.json();
}
async function check(name, action) {
  try { await action(); report.checks.push({name,status:'passed'}); console.log('PASS '+name); }
  catch(error) { report.checks.push({name,status:'failed',error:error.message}); await ui.capture('failure').catch(()=>{}); throw error; }
}
async function awaitRenderedOrder(expected, phase) {
  let actual;
  // Poll only for rendering. The swipe is emitted exactly once by the caller.
  const deadline=Date.now()+7000;
  do {
    actual=visibleRowOrder(await ui.read(),expected);
    if(actual?.every((code,i)=>code===expected[i])) return;
    await sleep(200);
  } while(Date.now()<deadline);
  assert.deepEqual(actual,expected,phase+' before saving');
}
async function awaitPlan(predicate) {
  for(let i=0;i<25;i++) {
    const match=(await api('/plans')).find(predicate);
    if(match) return match;
    await sleep(500);
  }
  throw new Error('Expected saved plan not found in live backend');
}
const actionRows = plan => plan.body.elements.map(({id,type,jumps,plannedStartSeconds})=>({id,type,jumps,plannedStartSeconds}));
async function editRow(label,code,time,hadTime=true) {
  await ui.tap(label);
  await ui.waitFor('编辑第');
  await ui.fill(0,1,code);
  if (time == null) { await ui.tap('确认更新'); return; }
  const timeSection=hadTime ? '起跳时间' : '合乐排练（可选）';
  await ui.scrollTo(timeSection);
  await ui.tap(timeSection);
  // The seconds field may initially be just below the visible scroll area.
  await ui.scrollTo('合乐参考秒数').catch(()=>{});
  await ui.fill(1,2,String(time));
  await ui.tap('确认更新');
}
// The backend may commit before Android completes its post-save list refresh.
async function awaitSettledSave(label) {
  for (let i=0; i<30; i++) {
    const nodes=await ui.read();
    if (!nodes.some(n=>n.text==='正在保存方案') && enabledActionVisible(nodes,label)) return;
    await sleep(350);
  }
  throw new Error('Save did not settle in expected pane: '+label);
}
async function scrollDialogTo(label,direction="down"){
  for (const way of [direction,direction==='down'?'up':'down']) {
    let previous;
    for (let step=0; step<12; step++) {
      const nodes=await ui.read();
      const match=nodes.find(n=>n.text===label || n.label===label);
      if(match) return;
      const gesture=dialogScrollGesture(nodes,'按明确偏好试排','计算试排',way);
      assert(gesture,'Expected one actual dialog scroll viewport');
      // Accordion expansion may shift the scroll position. Reverse only at the end.
      const signature=JSON.stringify(nodes.filter(n=>n.text||n.label).map(n=>[n.text,n.label,n.coordinates]));
      if(signature===previous) break;
      previous=signature;
      ui.adb('shell','input','swipe',...gesture.map(String),'450');
      await sleep(350);
    }
  }
  throw new Error('Cannot scroll dialog to '+label);
}

try {
  const health=await(await fetch(apiBase+'/health')).json();
  assert.equal(health.status,'UP');
  const login=await fetch(apiBase+'/dev/session',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
  assert(login.ok,'Local dev session required');
  token=(await login.json()).token;
  await check('solve a fixed layout and reproduce its BV without model or public lookup',async()=>{
    const selection={selectedSingles:['2A','3S','2Lo'],selectedCombinations:['3S+2T'],selectedSequences:[]};
    const ruleProfileId='isu-2026-27-senior-women-fs', secondHalfStartIndex=1;
    const request={ruleProfileId,slots:3,secondHalfStartIndex,selection,
      conditions:{requiredElements:['3S+2T'],forbiddenElements:['3S'],fixedPositions:{1:'2A'}}};
    const post=async (endpoint, payload, auth=true)=>fetch(apiBase+endpoint,{
      method:'POST', headers:{'Content-Type':'application/json', ...(auth?{Authorization:'Bearer '+token}:{})},
      body:JSON.stringify(payload),
    });
    assert.equal((await post('/scoring/solve-layout',request,false)).status,401);
    const response=await post('/scoring/solve-layout',request);
    assert(response.ok, 'Structured layout endpoint: '+response.status+' '+(response.ok?'':await response.text()));
    const result=await response.json();
    assert.equal(result.outcome,'FOUND');
    assert.equal(result.searchComplete,true);
    assert(result.candidates.length>0);
    for(const candidate of result.candidates) {
      const order=candidate.elements.map(e=>e.jumps.join('+'));
      assert.equal(order[0],'2A');
      assert(order.includes('3S+2T')&&!order.includes('3S'));
      assert(candidate.elements.every(e=>e.plannedStartSeconds==null));
      const rescore=await post('/scoring/evaluate',{elements:candidate.elements,ruleProfileId,secondHalfStartIndex,selection});
      assert(rescore.ok);
      assert.equal((await rescore.json()).evaluatedTotal,candidate.evaluation.evaluatedTotal);
    }
    const bannedPart=await post('/scoring/solve-layout',{...request,
      conditions:{...request.conditions,forbiddenJumpCodes:['3S']}});
    assert(bannedPart.ok);
    const bannedResult=await bannedPart.json();
    assert.equal(bannedResult.outcome,'INPUT_CONFLICT');
    assert.equal(bannedResult.issues[0].code,'REQUIRED_OR_FIXED_ACTION_FORBIDDEN');
    const globallyBanned=await post('/scoring/solve-layout',{...request,
      conditions:{fixedPositions:{1:'2A'},forbiddenJumpCodes:['3S']}});
    assert(globallyBanned.ok);
    const globallyBannedResult=await globallyBanned.json();
    assert.equal(globallyBannedResult.outcome,'FOUND');
    assert(globallyBannedResult.candidates.every(c=>c.elements.every(e=>!e.jumps.includes('3S'))));
    const positiveRequest={...request,slots:2,conditions:{fixedPositions:{1:'2A'}},
      preferences:{preferredActions:['2Lo']}};
    const positive=await post('/scoring/solve-layout',positiveRequest);
    assert(positive.ok);
    const positiveBest=(await positive.json()).candidates[0];
    assert.deepEqual(positiveBest.elements.map(e=>e.jumps.join('+')),['2A','2Lo']);
    assert.equal(positiveBest.preferenceFit.preferredActionCount,1);
    assert.equal(positiveBest.preferenceFit.preferredActionTotal,1);
    assert.deepEqual(positiveBest.preferenceDetails.preferredActions,[{position:2,action:'2Lo'}]);
    const positiveBanned=await post('/scoring/solve-layout',{...positiveRequest,
      conditions:{...positiveRequest.conditions,forbiddenJumpCodes:['2Lo']}});
    assert(positiveBanned.ok);
    const positiveBannedResult=await positiveBanned.json();
    assert.equal(positiveBannedResult.outcome,'FOUND');
    assert(positiveBannedResult.candidates.every(c=>c.preferenceFit.preferredActionCount===0&&
      c.preferenceFit.preferredActionTotal===1&&!c.elements.some(e=>e.jumps.includes('2Lo'))));
    // This preference must affect selection before a BV-only top-three cut.
    const pinnedOnly={...request,conditions:{fixedPositions:{1:'2A'}}};
    const baseline=await post('/scoring/solve-layout',pinnedOnly);
    assert(baseline.ok);
    const bvOnly=(await baseline.json()).candidates;
    assert.equal(bvOnly.length,3);
    const preferred=await post('/scoring/solve-layout',{...pinnedOnly,
      preferences:{lessStableActions:[],avoidInSecondHalf:['2A','3S','3S+2T']}});
    assert(preferred.ok);
    const fit=(await preferred.json()).candidates[0];
    assert.deepEqual(fit.elements.map(e=>e.jumps.join('+')),['2A','2Lo','2Lo']);
    assert.equal(fit.preferenceFit.avoidedActionInSecondHalfCount,0);
    assert(fit.evaluation.evaluatedTotal<bvOnly[0].evaluation.evaluatedTotal);
    assert(!bvOnly.some(c=>c.elements.map(e=>e.jumps.join('+')).join('/')==='2A/2Lo/2Lo'));
    assert(!Object.hasOwn(bvOnly[0],'preferenceDetails'));
    const explained=await post('/scoring/solve-layout',{...request,
      conditions:{fixedPositions:{1:'2A',2:'3S+2T',3:'2Lo'}},
      preferences:{lessStableActions:['3S','3S+2T'],avoidInSecondHalf:['2A','3S+2T']}});
    assert(explained.ok);
    const explainedCandidate=(await explained.json()).candidates[0];
    assert.deepEqual(explainedCandidate.preferenceDetails,{
      lessStableActions:[{position:2,action:'3S+2T'}],
      avoidedActionsInSecondHalf:[{position:2,action:'3S+2T'}],
    });
    assert(explainedCandidate.elements.every(e=>e.plannedStartSeconds==null));
    assert.deepEqual(explainedCandidate.elements.map(e=>e.jumps.join('+')),['2A','3S+2T','2Lo']);
    const outOfRange=await post('/scoring/solve-layout',{...request,
      conditions:{fixedPositions:{1:'2A',4:'2Lo'}}});
    assert.equal((await outOfRange.json()).issues[0].code,'FIXED_POSITION_OUT_OF_RANGE');
    const repeated=await post('/scoring/solve-layout',{...request,
      conditions:{fixedPositions:{1:'2A',2:'2A',3:'2A'}}});
    assert(repeated.ok);
    const repeatResult=await repeated.json();
    assert.equal(repeatResult.outcome,'NO_LEGAL_LAYOUT');
    assert.equal(repeatResult.searchComplete,true);
    assert.deepEqual(repeatResult.candidates,[]);
    const rejected=await post('/scoring/solve-layout',{...request,
      conditions:{...request.conditions,requiredElements:['4T']}});
    assert(rejected.ok);
    const conflict=await rejected.json();
    assert.equal(conflict.outcome,'INPUT_CONFLICT');
    assert.equal(conflict.issues[0].code,'REQUIRED_OR_FIXED_ACTION_NOT_SELECTED');
    assert.deepEqual(conflict.candidates,[]);

    const recoveryLayout = await post('/scoring/solve-layout', {
      ruleProfileId, slots: 2, secondHalfStartIndex,
      selection: {selectedSingles:['3S','2A'],selectedCombinations:['3S+2T','2A+2T'],selectedSequences:[]},
      conditions: {fixedPositions:{1:'3S+2T',2:'2A'}},
    });
    assert(recoveryLayout.ok);
    const fromSolver = (await recoveryLayout.json()).candidates[0].elements;
    const failure = {elements:fromSolver, ruleProfileId, secondHalfStartIndex, failureMode:'MISSED_COMBO',
      selection:{selectedSingles:['3S','2A'],selectedCombinations:['3S+2T','2A+2T'],selectedSequences:[]}};
    const free = await post('/scoring/solve-recovery', failure);
    assert.equal(free.status,200);
    assert.deepEqual((await free.json()).proposedElements[1].jumps,['2A','2T']);
    const pinned = await post('/scoring/solve-recovery',{...failure,fixedPositions:{1:'3S+2T',2:'2A'}});
    assert.equal(pinned.status,200);
    const kept = await pinned.json();
    assert.deepEqual(kept.completedPrefix[0].jumps,['3S']);
    assert.deepEqual(kept.proposedElements[1].jumps,['2A']);
    assert.deepEqual(kept.changedElementIds,[]);
    assert.equal(kept.recoveryDeltaBv,0);
    const inconsistent = await post('/scoring/solve-recovery',{...failure,fixedPositions:{2:'2A+2T'}});
    assert.equal(inconsistent.status,409);
    assert.equal((await inconsistent.json()).code,'FIXED_POSITION_CONFLICT');
  });
  await check('native login and live backend catalogue',async()=>{
    // A clean Actions install must actually reach the login button. A splash screen
    // or system window with zero app nodes is never evidence of an authenticated app.
    const initial=await ui.waitFor('Skating Lab',60000);
    if(process.env.GITHUB_ACTIONS==='true' || initial.some(n=>n.text==='连接服务')) {
      await ui.waitFor('离线草稿模式');
      await ui.waitFor('可用单跳');
      await ui.capture('welcome');
      await ui.tap('连接服务');
      // The test emulator uses the displayed default localhost address, and no credential.
      await ui.waitFor('连接 Skating Lab 服务');
      await ui.waitFor('访问凭据（本机练习可留空）');
      await ui.waitFor('http://127.0.0.1:8080');
      await ui.capture('login');
      await ui.tap('连接',{last:true});
    }
    await ui.waitFor('切换规则',60000);
    await ui.waitFor('Skating Lab');
    await ui.waitFor('可用单跳');
    await ui.capture('prepare');
    assert((await api('/catalog/jumps')).length>=20);
  });
  await check('native required and forbidden conditions prevent conflicts and constrain read-only trial layouts',async()=>{
    const before=await api('/plans');
    await ui.scrollTo('2周跳');
    await ui.tap('2周跳');
    await ui.scrollTo('2A');
    await ui.tap('2A');
    await ui.scrollTo('2Lo');
    await ui.tap('2Lo');
    await ui.scrollTo('2F');
    await ui.tap('2F');
    await ui.scrollTo('按明确偏好试排');
    await ui.tap('按明确偏好试排');
    await ui.waitFor('计算试排');
    await scrollDialogTo('2 跳');
    await ui.tap('2 跳');
    await scrollDialogTo('第 2 跳起');
    await ui.tap('第 2 跳起');
    await scrollDialogTo('设置固定跳位');
    await ui.tap('设置固定跳位');
    await scrollDialogTo('固定第 1 跳 2A');
    await ui.tap('固定第 1 跳 2A');
    await scrollDialogTo('设置必选与禁用');
    await ui.tap('设置必选与禁用');
    await scrollDialogTo('必选 2Lo');
    await ui.tap('必选 2Lo');
    await scrollDialogTo('禁用动作 2F');
    await ui.tap('禁用动作 2F');
    await scrollDialogTo('禁用跳种 2A');
    await ui.tap('禁用跳种 2A');
    await scrollDialogTo('必选或固定动作与禁用条件冲突：2A。');
    await ui.waitFor('必选或固定动作与禁用条件冲突：2A。');
    assert(!enabledActionVisible(await ui.read(),'计算试排'),'Conflict must disable solve');
    await ui.capture('structured-hard-conflict');
    await scrollDialogTo('禁用跳种 2A','up');
    await ui.tap('禁用跳种 2A');
    for(let retries=0; retries<15 && !enabledActionVisible(await ui.read(),'计算试排'); retries++) await sleep(200);
    assert(enabledActionVisible(await ui.read(),'计算试排'),'Removing conflict re-enables solve');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 5.17 BV');
    await ui.waitFor('候选 1 · 5.17 BV',60000);
    await scrollDialogTo('2A → 2Lo');
    await ui.waitFor('2A → 2Lo');
    await ui.capture('structured-hard-result');
    assert.deepEqual(await api('/plans'),before,'Hard constrained trial is read-only');
    await ui.tap('关闭试排');
  });
  await check('native positive soft preference covers exact actions without replacing the draft',async()=>{
    const before=await api('/plans');
    await ui.scrollTo('按明确偏好试排');
    await ui.tap('按明确偏好试排');
    await ui.waitFor('计算试排');
    await scrollDialogTo('2 跳');
    await ui.tap('2 跳');
    await scrollDialogTo('第 2 跳起');
    await ui.tap('第 2 跳起');
    await scrollDialogTo('设置固定跳位');
    await ui.tap('设置固定跳位');
    await scrollDialogTo('固定第 1 跳 2A');
    await ui.tap('固定第 1 跳 2A');
    await scrollDialogTo('设置优先动作');
    await ui.tap('设置优先动作');
    await scrollDialogTo('优先 2Lo');
    await ui.tap('优先 2Lo');
    await ui.capture('structured-priority-selected');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 5.17 BV');
    await ui.waitFor('候选 1 · 5.17 BV',60000);
    await scrollDialogTo('优先命中 1/1 个动作');
    await ui.waitFor('优先命中 1/1 个动作');
    await scrollDialogTo('第 2 跳 2Lo · 优先命中');
    await ui.capture('structured-priority-result');
    assert.deepEqual(await api('/plans'),before,'A positive soft preference is still a read-only trial');
    await ui.tap('关闭试排');
  });
  await check('native collapsed trial conditions summarize and reset without changing count split or plans',async()=>{
    const before=await api('/plans');
    await ui.scrollTo('按明确偏好试排');
    await ui.tap('按明确偏好试排');
    await ui.waitFor('计算试排');
    await scrollDialogTo('2 跳');
    await ui.tap('2 跳');
    await scrollDialogTo('第 2 跳起');
    await ui.tap('第 2 跳起');
    await scrollDialogTo('设置固定跳位');
    assert(!(await ui.read()).some(n=>n.text==='固定第 1 跳 2A'),'Fixed chips must start collapsed');
    await ui.tap('设置固定跳位');
    await scrollDialogTo('固定第 1 跳 2A');
    await ui.tap('固定第 1 跳 2A');
    await scrollDialogTo('设置必选与禁用');
    await ui.tap('设置必选与禁用');
    await scrollDialogTo('必选 2Lo');
    await ui.tap('必选 2Lo');
    await scrollDialogTo('禁用动作 2F');
    await ui.tap('禁用动作 2F');
    await scrollDialogTo('禁用跳种 1A');
    await ui.tap('禁用跳种 1A');
    await scrollDialogTo('设置优先动作');
    await ui.tap('设置优先动作');
    await scrollDialogTo('优先 2Lo');
    await ui.tap('优先 2Lo');
    await scrollDialogTo('设置稳定性偏好');
    await ui.tap('设置稳定性偏好');
    await scrollDialogTo('2A 不太稳');
    await ui.tap('2A 不太稳');
    await scrollDialogTo('设置后半程偏好');
    await ui.tap('设置后半程偏好');
    await scrollDialogTo('2Lo 后半程不宜');
    await ui.tap('2Lo 后半程不宜');
    await scrollDialogTo('收起后半程偏好','up');
    await ui.tap('收起后半程偏好');
    const hard='硬条件：固定：第 1 跳 2A · 必选：2Lo · 禁用完整动作：2F · 禁用跳种：1A';
    const soft='软偏好：不太稳：2A · 后半程不宜：2Lo · 优先：2Lo';
    await scrollDialogTo(hard,'up');
    await ui.waitFor(hard);
    await ui.waitFor(soft);
    await ui.capture('structured-compact-summary');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 5.17 BV');
    await ui.waitFor('候选 1 · 5.17 BV');
    await scrollDialogTo('清空试排条件','up');
    await ui.tap('清空试排条件');
    await ui.waitFor('本次试排：2 跳 · 第 2 跳起为后半程');
    await ui.waitFor('硬条件：无');
    await ui.waitFor('软偏好：无');
    const cleared=await ui.read();
    assert(!cleared.some(n=>n.text==='已完成本次有约束搜索' || n.text==='候选 1 · 5.17 BV' || n.text==='清空试排条件'),
      'Clearing conditions must invalidate the previous result and remove the reset action');
    await ui.capture('structured-compact-reset');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 6.93 BV');
    await scrollDialogTo('2A → 2A');
    await ui.waitFor('2A → 2A');
    await ui.capture('structured-compact-recomputed');
    assert.deepEqual(await api('/plans'),before,'Reset and recomputation must not save or change any plan');
    await ui.tap('关闭试排');
  });
  await check('native structured preference preview keeps multiple fixed jumps and only opens on request',async()=>{
    const before=await api('/plans');
    await ui.scrollTo('按明确偏好试排');
    await ui.tap('按明确偏好试排');
    await ui.waitFor('计算试排');
    await scrollDialogTo('2 跳');
    await ui.tap('2 跳');
    await scrollDialogTo('第 2 跳起');
    await ui.tap('第 2 跳起');
    await scrollDialogTo('设置固定跳位');
    await ui.tap('设置固定跳位');
    await scrollDialogTo('固定第 1 跳 2A');
    await ui.tap('固定第 1 跳 2A');
    await scrollDialogTo('跳位 2','up');
    await ui.tap('跳位 2');
    await scrollDialogTo('固定第 2 跳 2Lo');
    await ui.tap('固定第 2 跳 2Lo');
    // Collapse without clearing anything, then verify both pins before attempting a count change.
    await scrollDialogTo('收起固定跳位','up');
    await ui.tap('收起固定跳位');
    const bothPins='硬条件：固定：第 1 跳 2A、第 2 跳 2Lo';
    await scrollDialogTo(bothPins,'up');
    await ui.waitFor(bothPins);
    await scrollDialogTo('1 跳');
    assert(enabledActionVisible(await ui.read(),'1 跳'),'The reduce-count chip must be actually clickable');
    await ui.tap('1 跳');
    const pinnedWarning='请先解除第 2 跳的固定动作，再减少跳数。';
    await scrollDialogTo(pinnedWarning);
    await ui.waitFor(pinnedWarning);
    await ui.capture('structured-preview-pins-protected');
    await scrollDialogTo(bothPins,'up');
    await ui.waitFor(bothPins);
    await scrollDialogTo('本次试排：2 跳 · 第 2 跳起为后半程','up');
    await ui.waitFor('本次试排：2 跳 · 第 2 跳起为后半程');
    await scrollDialogTo('设置稳定性偏好');
    await ui.tap('设置稳定性偏好');
    await scrollDialogTo('2A 不太稳');
    await ui.tap('2A 不太稳');
    await scrollDialogTo('设置后半程偏好');
    await ui.tap('设置后半程偏好');
    await scrollDialogTo('2Lo 后半程不宜');
    await ui.tap('2Lo 后半程不宜');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 5.17 BV');
    await ui.waitFor('候选 1 ·',60000);
    await scrollDialogTo('第 1 跳 2A · 不太稳');
    await ui.waitFor('第 1 跳 2A · 不太稳');
    await scrollDialogTo('第 2 跳 2Lo · 后半程不宜');
    await ui.waitFor('第 2 跳 2Lo · 后半程不宜');
    await ui.capture('structured-preview-result');
    assert.deepEqual(await api('/plans'),before,'Preview must not create or mutate any cloud plan');
    await scrollDialogTo('打开候选 1 到编排');
    await ui.tap('打开候选 1 到编排');
    await ui.waitFor('试排候选 1');
    await awaitRenderedOrder(['2A','2Lo'],'Explicit adoption should show both pinned jumps');
    await ui.capture('structured-preview-adopted');
    assert.deepEqual(await api('/plans'),before,'Opening a candidate is a local edit, not a save');
  });
  await check('compare and save a trial copy without modifying source draft or its saved recovery',async()=>{
    await ui.tap('试排候选 1');
    await ui.waitFor('修改方案名称');
    await ui.fill(0,1,'CopySource');
    await ui.tap('确定');
    await ui.tap('保存方案');
    const source=await awaitPlan(p=>p.title==='CopySource');
    assert.deepEqual(source.body.elements.map(e=>e.jumps.join('+')),['2A','2Lo']);
    // A preexisting, synthetic recovery linked to A. Check the entire persisted object after copying.
    const priorResponse=await fetch(apiBase+'/plans/'+source.id+'/recovery',{
      method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({title:'CopySourceRecovery',expectedRevision:source.revision,
        completedPrefix:source.body.elements.slice(0,1),proposedElements:source.body.elements,
        ruleProfileId:source.body.ruleProfileId,ruleSet:source.body.ruleSet,
        selection:source.body.selection,secondHalfStartIndex:source.body.secondHalfStartIndex,
        failureDescription:'synthetic prior recovery'}),
    });
    assert(priorResponse.ok, 'Synthetic prior recovery: '+priorResponse.status);
    const prior=(await priorResponse.json()).plan;
    const before=await api('/plans');
    assert(before.some(p=>p.id===prior.id));
    await editRow('02','2F');
    await awaitRenderedOrder(['2A','2F'],'Unsaved source edit');
    await ui.tap('准备');
    await ui.scrollTo('按明确偏好试排');
    await ui.tap('按明确偏好试排');
    await ui.waitFor('计算试排');
    await scrollDialogTo('设置固定跳位');
    await ui.tap('设置固定跳位');
    await scrollDialogTo('固定第 1 跳 2A');
    await ui.tap('固定第 1 跳 2A');
    await scrollDialogTo('跳位 2','up');
    await ui.tap('跳位 2');
    await scrollDialogTo('固定第 2 跳 2Lo');
    await ui.tap('固定第 2 跳 2Lo');
    await ui.tap('计算试排');
    await ui.waitFor('已完成本次有约束搜索',60000);
    await scrollDialogTo('候选 1 · 5.17 BV');
    await ui.waitFor('候选 1 · 5.17 BV',60000);
    await scrollDialogTo('当前 BV 5.28','up');
    await ui.waitFor('当前 BV 5.28');
    await scrollDialogTo('同口径 BV 差值 -0.11');
    await ui.waitFor('同口径 BV 差值 -0.11');
    await ui.capture('structured-copy-comparison');
    assert.deepEqual(await api('/plans'),before,'Comparing must be read-only');
    await scrollDialogTo('另存候选 1 为新编排');
    await ui.tap('另存候选 1 为新编排');
    const copy=await awaitPlan(p=>p.title==='CopySource · 试排候选 1');
    await ui.waitFor('已另存为新编排：CopySource · 试排候选 1');
    assert.notEqual(copy.id,source.id);
    assert.equal(copy.kind,'MAIN');
    assert.deepEqual(copy.body.elements.map(e=>e.jumps.join('+')),['2A','2Lo']);
    assert.equal(copy.body.secondHalfStartIndex,1);
    assert(!copy.body.sourcePlanId && !copy.body.recoveryBaseline);
    assert.deepEqual((await api('/plans')).filter(p=>p.id!==copy.id),before,'Only the new MAIN may be added');
    await ui.capture('structured-copy-saved');
    await ui.tap('关闭试排');
    await ui.tap('编排');
    await awaitRenderedOrder(['2A','2F'],'Saving a trial copy must preserve the active draft');
    await ui.capture('structured-copy-source-kept');
    await ui.tap('准备');
    await ui.scrollTo(copy.title);
    await ui.tap(copy.title);
    await awaitRenderedOrder(['2A','2Lo'],'New copy opens independently');
    await ui.tap('准备');
    await ui.scrollTo(source.title);
    await ui.tap(source.title);
    await awaitRenderedOrder(['2A','2F'],'Reopening A restores its unsaved edit');
    assert.deepEqual((await api('/plans')).filter(p=>p.id!==copy.id),before,'A and its recovery remain unchanged after reopen');
    await ui.tap('准备');
    await ui.scrollTo('清空单跳','down');
    await ui.tap('清空单跳');
    await ui.scrollTo('切换规则','down');
  });
  await check('edit and persist two timed jump rows with identities',async()=>{
    await ui.tap('空白编写');
    await ui.waitFor('新的编排');
    await ui.capture('blank');
    await ui.tap('新的编排');
    await ui.waitFor('修改方案名称');
    await ui.fill(0,1,testName);
    await ui.tap('确定');
    await ui.tap('添跳');
    await editRow('01','3S+2T');
    await ui.tap('添跳');
    await editRow('02','2A');
    const untimedScreen=await ui.waitFor('2A');
    assert(!untimedScreen.some(n=>['调时间','起跳分布','时间未填'].includes(n.text)));
    const divider='后半程试算 ×1.1（2/3跳），按住可上下拖动';
    await ui.waitFor(divider);
    await ui.find('9.79');
    await ui.capture('untimed-program');
    await ui.drag(divider,'拖动调整第1跳顺序');
    await ui.waitFor('后半程试算 ×1.1（1/3跳）');
    await ui.find('9.23');
    await awaitRenderedOrder(['3S+2T','2A'],'Moving the divider must preserve the jump order');
    await ui.capture('divider-moved');
    await ui.tap('撤销');
    await ui.waitFor(divider);
    await ui.find('9.79');
    await ui.tap('保存方案');
    const untimedPlan=await awaitPlan(p=>p.title===testName);
    assert(untimedPlan.body.elements.every(e=>e.plannedStartSeconds==null));
    await editRow('01','3S+2T',20,false);
    await editRow('02','2A',150,false);
    await ui.tap('保存方案');
    mainPlan=await awaitPlan(p=>p.id===untimedPlan.id && p.revision>untimedPlan.revision);
    assert.deepEqual(mainPlan.body.elements.map(e=>e.type),['COMBINATION','SINGLE']);
    assert.deepEqual(mainPlan.body.elements.map(e=>e.jumps),[['3S','2T'],['2A']]);
    assert.deepEqual(mainPlan.body.elements.map(e=>e.plannedStartSeconds),[20,150]);
    assert.notEqual(mainPlan.body.elements[0].id,mainPlan.body.elements[1].id);
    const timedScore = await fetch(apiBase+'/scoring/evaluate', {
      method:'POST', headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({elements:mainPlan.body.elements, ruleProfileId:'isu-2026-27-senior-women-fs', secondHalfStartIndex:0}),
    });
    assert(timedScore.ok);
    assert.equal((await timedScore.json()).evaluatedTotal,9.23, 'Explicit 20s/150s override the draft divider');
  });
  await check('preview a saved program edit without overwriting it and reject stale drafts',async()=>{
    const beforeRows=actionRows(mainPlan);
    const endpoint=apiBase+'/plans/'+mainPlan.id+'/preview-edit';
    const invoke=(expectedRevision)=>fetch(endpoint,{
      method:'POST', headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({expectedRevision,action:'MOVE',elementId:beforeRows[1].id,toPosition:1}),
    });
    const response=await invoke(mainPlan.revision);
    assert(response.ok,'Plan edit preview HTTP '+response.status);
    const preview=await response.json();
    assert.equal(preview.sourceRevision,mainPlan.revision);
    assert.deepEqual(preview.proposedElements.map(e=>e.id),[beforeRows[1].id,beforeRows[0].id]);
    assert.deepEqual(preview.proposedElements.map(e=>e.plannedStartSeconds),[150,20]);
    assert(preview.after.hasViolations,'Moving exact timings out of order must be flagged');
    assert.equal(preview.bvDelta,null);
    const saved=await api('/plans/'+mainPlan.id);
    assert.deepEqual(actionRows(saved),beforeRows);
    assert.equal(saved.revision,mainPlan.revision);
    const stale=await invoke(mainPlan.revision-1);
    assert.equal(stale.status,409);
    assert.equal((await stale.json()).code,'STALE_VERSION');
    const pinOptions = {expectedRevision:mainPlan.revision,fixedPositions:{2:'2A'}};
    for(const command of [
      {action:'MOVE',elementId:beforeRows[0].id,toPosition:2},
      {action:'REPLACE',elementId:beforeRows[1].id,replacementType:'COMBINATION',replacementJumps:['2A','2T']},
    ]) {
      const conflict=await fetch(endpoint,{
        method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
        body:JSON.stringify({...pinOptions,...command}),
      });
      assert.equal(conflict.status,409);
      assert.equal((await conflict.json()).code,'FIXED_POSITION_CONFLICT');
    }
    assert.deepEqual(await api('/plans/'+mainPlan.id),saved);
  });
  await check('reorder and undo preserve persisted row identity and times',async()=>{
    const original=actionRows(mainPlan);
    const fixture=['3S+2T','2A'];
    await awaitRenderedOrder(fixture,'Initial row order');
    await ui.capture('reorder-before-gesture');
    await ui.drag('拖动调整第1跳顺序','拖动调整第2跳顺序');
    await awaitRenderedOrder([...fixture].reverse(),'Single drag did not reorder visible rows');
    await ui.capture('reorder-before-save');
    await ui.tap('保存方案');
    const reordered=await awaitPlan(p=>p.id===mainPlan.id && p.revision>mainPlan.revision);
    assert.deepEqual(actionRows(reordered),[original[1],original[0]],'Visible reorder reached save, but server stored a different row sequence');
    await ui.tap('撤销');
    await awaitRenderedOrder(fixture,'Undo did not restore visible rows');
    await ui.capture('reorder-undo-before-save');
    await ui.tap('保存方案');
    mainPlan=await awaitPlan(p=>p.id===mainPlan.id && p.revision>reordered.revision);
    assert.deepEqual(actionRows(mainPlan),original);
    const board=await ui.waitFor('9.23');
    for(const expected of ['3S+2T','2A','0:20','2:30','前半','后半','×1.1','9.23','两跳相隔 130 秒']) {
      assert(board.some(n=>n.text===expected),'Missing restored timeline label '+expected);
    }
    const densities=[...ui.adb('shell','wm','density').matchAll(/(?:Override|Physical) density: (\d+)/g)];
    const minPixels=Math.round(48 * Number(densities.at(-1)?.[1]) / 160);
    assert(minPixels>0,'Expected physical or overridden Android density');
    for(const label of ['拖动调整第1跳顺序','拖动调整第2跳顺序']) {
      const handle=board.find(n=>n.label===label);
      assert(handle && Math.min(handle.coordinates.width,handle.coordinates.height)>=minPixels,
          'Drag target smaller than 48dp: '+label);
    }
    await ui.capture('reorder-restored');
  });
  await check('drag the 2A clock across the fixed half, undo without reordering',async()=>{
    await ui.tap('调时间');
    const label='调节第2跳 2A时间';
    const clock=await ui.waitFor(label);
    assert(clock.some(n=>n.text==='2:00 起后半'),'Missing rule-based clock boundary');
    const {x,y,width,height}=clock.find(n=>n.label===label).coordinates;
    const mid=String(Math.round(y+height/2));
    // The track has half a control height of inset on either side. Aim for 100s.
    const at=t=>String(Math.round(x+height/2+(width-height)*t/240));
    ui.adb('shell','input','swipe',at(150),mid,at(100),mid,'900');
    const changed=await ui.waitFor('8.90 BV');
    assert(changed.some(n=>n.text==='0:20') && changed.some(n=>/^1:4[01]$|^1:39$/.test(n.text)),
        'Only the 2A should move to approximately 1:40');
    assert.equal(changed.filter(n=>n.text==='前半').length,2);
    const [,s]=changed.find(n=>/^1:4[01]$|^1:39$/.test(n.text)).text.split(':');
    assert(changed.some(n=>n.text===`两跳相隔 ${60+Number(s)-20} 秒`),'Spacing must reflect the released 2A time');
    await ui.capture('jump-clock');
    await ui.tap('撤销');
    const restored=await ui.waitFor('9.23 BV');
    assert(restored.some(n=>n.text==='2:30') && restored.some(n=>n.text==='0:20'));
    assert(restored.some(n=>n.text==='两跳相隔 130 秒'),'Undo must restore the full time gap');
    await ui.tap('完成');
    await ui.waitFor('拖动调整第2跳顺序');
    assert.deepEqual(actionRows(await api('/plans/'+mainPlan.id)),actionRows(mainPlan));
  });
  await check('create a recovery, preserve actual frozen prefix, save to backend',async()=>{
    // Trigger a new missed-combination exercise from the current main plan.
    await ui.tap('演练失误');
    await ui.waitFor('已完成锁定',60000);
    await ui.waitFor('保存预案');
    await ui.tap('保存预案');
    recoveryPlan=await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===mainPlan.id);
    assert.equal(recoveryPlan.body.sourcePlanRevision,mainPlan.revision);
    assert.deepEqual(recoveryPlan.body.completedPrefix[0].jumps,['3S']);
    assert.equal(recoveryPlan.body.completedPrefix[0].type,'SINGLE');
    assert.deepEqual(recoveryPlan.body.elements.slice(0,recoveryPlan.body.completedPrefix.length), recoveryPlan.body.completedPrefix);
    assert(recoveryPlan.body.recoveryBaseline,'Expected historical solver comparison baseline');
    assert.deepEqual(recoveryPlan.body.elements[1].jumps,['2A'],'Rehearsal timing must not grant a new combination');
    const frozenEdit=await fetch(apiBase+'/plans/'+recoveryPlan.id+'/preview-edit',{
      method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({expectedRevision:recoveryPlan.revision,action:'MOVE',
        elementId:recoveryPlan.body.elements[1].id,toPosition:1}),
    });
    assert.equal(frozenEdit.status,409);
    assert.equal((await frozenEdit.json()).code,'ACTUAL_PREFIX_LOCKED');
  });
  await check('reopen saved recovery with lock and historical BV labels',async()=>{
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(recoveryPlan.title);
    await ui.capture('history');
    await ui.tap(recoveryPlan.title);
    await ui.waitFor('已完成锁定');
    await ui.waitFor('保存预案');
    await ui.waitFor('原计划');
    await ui.waitFor('失误照旧');
    await ui.waitFor('预案补救');
    assert(!(await ui.read()).some(n=>n.label==='拖动调整第1跳顺序'),'Frozen row has no drag handle');
    await ui.capture('recovery-reopened');
  });
  await check('preview and save a new recovery without overwriting manual edits or the old plan',async()=>{
    assert(recoveryPlan.body.recoveryMergeBase, 'Saved recovery retains original solver suffix');
    const oldPrefix = recoveryPlan.body.completedPrefix;
    const oldRows = actionRows(recoveryPlan);
    assert.equal(oldRows[1].plannedStartSeconds,150,'Conflict fixture starts with the same 150-second solver time');
    await editRow('02','2A+2T',155);
    await ui.tap('保存预案');
    const conflictingManual = await awaitPlan(p=>p.id===recoveryPlan.id && p.revision>recoveryPlan.revision);
    assert.deepEqual(conflictingManual.body.elements[1].jumps,['2A','2T']);
    assert.equal(conflictingManual.body.elements[1].plannedStartSeconds,155);
    assert.deepEqual(conflictingManual.body.recoveryMergeBase,recoveryPlan.body.recoveryMergeBase);
    await awaitSettledSave('保存预案');
    await ui.tap('主编排');
    // Do not edit a row until actual mode switch has rendered.
    await awaitSettledSave('保存方案');
    await editRow('02','2A',160);
    await ui.tap('保存方案');
    mainPlan = await awaitPlan(p=>p.id===mainPlan.id && p.revision>mainPlan.revision);
    await awaitSettledSave('保存方案');
    await ui.tap('失误预案');
    await ui.waitFor('预览与最新主编排合并');
    await ui.tap('预览与最新主编排合并');
    await ui.waitFor('预案合并预览');
    await ui.waitFor('第 2 跳：双方都修改了时间');
    await ui.waitFor('手改 2A+2T · 155.0 秒');
    await ui.waitFor('新解 2A · 160.0 秒');
    await ui.waitFor('直接重新预览，不用保存旧案。');
    assert(!(await ui.read()).some(n=>n.text==='生成新预案'));
    await ui.capture('recovery-merge-conflict');
    await ui.tap('保留旧预案');
    const untouched = await api('/plans/'+conflictingManual.id);
    assert.equal(untouched.revision,conflictingManual.revision);
    assert.deepEqual(actionRows(untouched),actionRows(conflictingManual));
    assert.deepEqual(untouched.body.completedPrefix,oldPrefix);
    await editRow('02','2A+2T',150);
    // Stale saved recoveries may be edited locally for merge, not overwritten.
    const staged = await ui.waitFor('2:30');
    const saveLabel = staged.find(n=>n.text==='保存预案');
    assert(saveLabel,'The save control should remain visible');
    const {x,y} = saveLabel.coordinates;
    assert(staged.some(n=>{
      const c = n.coordinates;
      return n.clickable && !n.enabled && x >= c.x && x < c.x+c.width && y >= c.y && y < c.y+c.height;
    }),'A stale saved recovery cannot be overwritten before a new merge');
    const stillConflicting = await api('/plans/'+conflictingManual.id);
    assert.equal(stillConflicting.revision,conflictingManual.revision);
    assert.deepEqual(actionRows(stillConflicting),actionRows(conflictingManual));
    await ui.tap('预览与最新主编排合并');
    await ui.waitFor('预案合并预览');
    await ui.waitFor('合并试算：');
    await ui.waitFor('合并前后分差：');
    await ui.capture('recovery-merge-preview');
    await ui.tap('生成新预案');
    await ui.waitFor('已生成待保存的新预案');
    await ui.tap('保存预案');
    const merged = await awaitPlan(p=>p.kind==='RECOVERY' && p.id!==conflictingManual.id && p.body.sourcePlanId===mainPlan.id && p.body.sourcePlanRevision===mainPlan.revision);
    assert.deepEqual(merged.body.completedPrefix,oldPrefix);
    assert.deepEqual(merged.body.elements[1].jumps,['2A','2T']);
    assert.equal(merged.body.elements[1].plannedStartSeconds,160);
    assert.equal(merged.body.elements[1].id,oldRows[1].id);
    const stillSaved = await api('/plans/'+conflictingManual.id);
    assert.equal(stillSaved.revision,conflictingManual.revision);
    assert.equal(stillSaved.body.elements[1].plannedStartSeconds,155);
    mergedPlan = merged;
    preservedManual = conflictingManual;
    await ui.capture('recovery-merged');
  });
  await check('offline recovery survives process death, logout and exact save acknowledgement',async()=>{
    const app='com.skatingcoach.android';
    const pending='本机预案草稿 · 待同步';
    const openApp = async (entry = '连接服务') => {
      const pid = ui.adb('shell','pidof',app).trim();
      assert.match(pid,/^\d+$/);
      ui.adb('shell','am','force-stop',app);
      ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
      await ui.waitFor(entry);
      const next = ui.adb('shell','pidof',app).trim();
      assert.match(next,/^\d+$/);
      assert.notEqual(next,pid,'A new process must start');
    };
    const connect = async () => {
      await ui.tap('连接服务');
      await ui.waitFor('连接 Skating Lab 服务');
      await ui.tap('连接',{last:true});
      await ui.waitFor('切换规则');
      await ui.waitFor(pending);
    };
    const verifyOffline = async () => {
      const nodes = await ui.waitFor(pending);
      assert(nodes.some(n=>n.label==='已完成锁定'));
      assert(!nodes.some(n=>n.label==='拖动调整第1跳顺序'));
      assert(nodes.some(n=>n.text==='2:42'),'Restored timeline must show the edited 162s');
      assert(nodes.some(n=>n.text==='离线 · 待同步'),'Expected a persistent offline indicator in the action row');
      assert(nodes.some(n=>n.text==='原计划'));
      assert(nodes.some(n=>n.text==='失误照旧'));
      for(const value of [mergedPlan.body.recoveryBaseline.originalBv,mergedPlan.body.recoveryBaseline.unchangedFailureBv]) {
        assert(nodes.some(n=>n.text===value.toFixed(2)), 'Missing historical BV '+value);
      }
      await ui.capture('recovery-offline-reopened');
      await ui.tap(pending);
      const picker=await ui.waitFor('2:40 → 2:42');
      assert(picker.some(n=>n.text.includes('第 2 跳 · 2A+2T') && n.text.includes('2:40 → 2:42')),
          'Draft should identify the edited jump and compare saved and local times');
      assert(picker.some(n=>n.text==='删除本机草稿'));
      await ui.capture('recovery-offline-picker');
      await ui.tap('继续编辑');
      const resumed=await ui.waitFor(pending);
      assert(resumed.some(n=>n.text==='2:42') && resumed.some(n=>n.label==='已完成锁定'));
      await ui.tap('02');
      await ui.waitFor('编辑第');
      await ui.scrollTo('起跳时间');
      await ui.tap('起跳时间');
      await ui.scrollTo('合乐参考秒数');
      const fields=(await ui.read()).filter(n=>n.type.endsWith('EditText'));
      assert(fields.some(n=>n.text==='162'),'Expected actual 162s field after restart');
      await ui.capture('recovery-offline-time');
      ui.adb('shell','input','keyevent','KEYCODE_BACK');
      await ui.waitFor(pending);
    };
    assert((process.env.ADB_SERIAL || 'emulator-5554').startsWith('emulator-'),'Offline smoke requires the disposable emulator');
    const port = ui.adb('reverse','--list').match(/\btcp:8080\s+(tcp:\d+)\b/)?.[1];
    assert(port,'Expected a loopback service reverse mapping');
    ui.adb('reverse','--remove','tcp:8080');
    try {
      assert(!ui.adb('reverse','--list').includes('tcp:8080'));
      await ui.tap('档案');
      await ui.tap('离线编辑');
      await ui.waitFor('连接服务');
      await ui.waitFor('已完成锁定');
      await editRow('02','2A+2T',162);
      await ui.waitFor(pending);
      await openApp();
      await verifyOffline();
      const untouched=await api('/plans/'+mergedPlan.id);
      assert.equal(untouched.revision,mergedPlan.revision);
      assert.equal(untouched.body.elements[1].plannedStartSeconds,160);
      await ui.tap('档案');
      await ui.tap('退出账号');
      await ui.waitFor('连接服务');
      await ui.waitFor('离线草稿模式');
      await ui.waitFor('可用单跳');
      await openApp();
      const welcome=await ui.waitFor('离线草稿模式');
      assert(!welcome.some(n=>n.text.includes(testName) || n.text.includes('本机预案草稿')));
      const loggedOut=await ui.waitFor('可用单跳');
      assert(!loggedOut.some(n=>n.text.includes(testName) || n.text.includes('本机预案草稿')));
      await ui.tap('编排');
      const guest=await ui.waitFor('保存方案');
      assert(!guest.some(n=>n.text.includes('本机预案草稿') || n.label==='已完成锁定' || n.text.includes(testName)));
    } finally {
      ui.adb('reverse','tcp:8080',port);
    }
    await connect();
    await ui.tap('保存预案');
    const synced = await awaitPlan(p=>p.id===mergedPlan.id && p.revision>mergedPlan.revision);
    assert.equal(synced.revision,mergedPlan.revision+1);
    assert.deepEqual(actionRows(synced),actionRows(mergedPlan).map((e,i)=>i===1?{...e,plannedStartSeconds:162}:e));
    for (const field of ['completedPrefix','recoveryBaseline','recoveryMergeBase','sourcePlanId','sourcePlanRevision','secondHalfStartIndex']) {
      assert.deepEqual(synced.body[field],mergedPlan.body[field],field);
    }
    const original = await api('/plans/'+preservedManual.id);
    assert.equal(original.revision,preservedManual.revision);
    assert.deepEqual(actionRows(original),actionRows(preservedManual));
    // Only this acknowledged draft goes away. The local variant used to resolve the
    // earlier conflict is a different draft and must not be discarded as a side effect.
    const otherDraft = '本机预案草稿 · 1 份';
    const saved = await ui.waitFor(otherDraft);
    assert(!saved.some(n=>n.text===pending),'The acknowledged draft must no longer be active');
    await ui.tap(otherDraft);
    const kept = await ui.waitFor('2:35 → 2:30');
    assert.equal(kept.filter(n=>n.text==='继续编辑').length,1);
    assert(!kept.some(n=>n.text.includes('2:40 → 2:42')),'The acknowledged local changes must not remain in the picker');
    await ui.tap('关闭');
    await ui.capture('recovery-synced');
    await openApp();
    // This is the same account/source. Cold start intentionally reopens its
    // remaining draft, not the prepare screen and not the acknowledged draft.
    const restarted = await ui.waitFor(pending);
    assert(restarted.some(n=>n.text==='2:30' || n.label.includes('2:30')),
        'Cold start must reopen the unrelated local draft');
    assert(!restarted.some(n=>n.text==='2:42'),
        'The acknowledged 162-second draft must not be restored');
    await ui.tap(pending);
    const afterRestart = await ui.waitFor('2:35 → 2:30');
    assert.equal(afterRestart.filter(n=>n.text==='继续编辑').length,1);
    assert(!afterRestart.some(n=>n.text.includes('2:40 → 2:42')),
        'The acknowledged draft must stay cleared after process death');
    await ui.tap('关闭');
  });
  await check('open both seasons and replay historical solo repetition without mutating the stored plan',async()=>{
    const profiles = (await api('/rule-profiles')).items;
    const latest = profiles.find(p=>p.id==='isu-2026-27-senior-women-fs').ruleSet;
    const previous = profiles.find(p=>p.id==='isu-2025-26-senior-women-fs').ruleSet;
    assert.equal(latest.zayak.soloRepFactor,0.8);
    assert.equal(previous.zayak.soloRepFactor,0.7);
    const legacy = structuredClone(latest);
    assert(legacy.version.endsWith('-rep80-v2'));
    legacy.version=legacy.version.slice(0,-'-rep80-v2'.length);
    legacy.zayak.soloRepFactor=0.7;
    delete legacy.zayak.repetitionByExecution;
    for(const code of Object.keys(legacy.baseValues)) if(code.endsWith('<')) delete legacy.baseValues[code];
    const scenarios = [
      {tag:'2627',rules:latest,first:'3T',second:'3T<',value:'2.69'},
      {tag:'2526',rules:previous,first:'3T',second:'3T<',value:'2.35'},
      {tag:'historical',rules:legacy,first:'3Lz',second:'3Lz',value:'4.13'},
    ];
    for(const s of scenarios) {
      const elements=[s.first,s.second,'2A'].map((jump,i)=>({
        id:'row-'+i, type:'SINGLE', jumps:[jump], plannedStartSeconds:20+i*30,
      }));
      const body={elements,ruleProfileId:s.rules.id,ruleSet:s.rules,secondHalfStartIndex:0};
      const response=await fetch(apiBase+'/plans',{method:'POST',
        headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
        body:JSON.stringify({kind:'MAIN',title:'REP-'+s.tag+'-'+testName,body})});
      assert(response.ok,'Failed to seed isolated scoring fixture '+s.tag);
      s.plan=await response.json();
    }
    // Seed a separate source for the next check before refreshing the Android plan list.
    const continuation = await fetch(apiBase+'/plans',{method:'POST',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({kind:'MAIN',title:'P18-'+testName,body:{
        ruleProfileId:latest.id,ruleSet:latest,secondHalfStartIndex:1,
        selection:{selectedSingles:['3Lz','2A','2Lo'],selectedCombinations:['3Lz+2T','2A+2T'],
          selectedSequences:[],globallyExcludedJumps:[]},
        elements:[
          {id:'p18-lz',type:'COMBINATION',jumps:['3Lz','2T'],plannedStartSeconds:20},
          {id:'p18-axel',type:'COMBINATION',jumps:['2A','2T'],plannedStartSeconds:150},
          {id:'p18-loop',type:'SINGLE',jumps:['2Lo'],plannedStartSeconds:180}
        ]
      }})});
    assert(continuation.ok,'Failed to seed isolated second-failure fixture');
    continuationFixture=await continuation.json();
    const actual=await fetch(apiBase+'/plans',{method:'POST',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({kind:'MAIN',title:'P13-'+testName,body:{
        ruleProfileId:latest.id,ruleSet:latest,secondHalfStartIndex:1,
        selection:{selectedSingles:['3Lz','1A','2Lo'],selectedCombinations:[],selectedSequences:[],globallyExcludedJumps:[]},
        elements:[
          {id:'p13-lz',type:'SINGLE',jumps:['3Lz'],plannedStartSeconds:20},
          {id:'p13-axel',type:'SINGLE',jumps:['1A'],plannedStartSeconds:150},
          {id:'p13-loop',type:'SINGLE',jumps:['2Lo'],plannedStartSeconds:180}
        ]
      }})});
    assert(actual.ok,'Failed to seed isolated explicit actual fixture');
    actualFixture=await actual.json();
    const fatigue=await fetch(apiBase+'/plans',{method:'POST',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({kind:'MAIN',title:'P26-'+testName,body:{
        ruleProfileId:latest.id,ruleSet:latest,secondHalfStartIndex:1,
        selection:{selectedSingles:['3S','2A'],selectedCombinations:['3S+2T','2A+2T'],
          selectedSequences:[],globallyExcludedJumps:[]},
        elements:[
          {id:'p26-sal',type:'COMBINATION',jumps:['3S','2T'],plannedStartSeconds:20},
          {id:'p26-axel',type:'SINGLE',jumps:['2A'],plannedStartSeconds:150}
        ]
      }})});
    assert(fatigue.ok,'Failed to seed fatigue fixture');
    fatigueFixture=await fatigue.json();
    // Separate fixtures with no saved recovery. The timed winner receives the
    // second-half bonus; the tied untimed groups must select the earlier ID.
    defaultFixtures=[];
    for(const [suffix,split,rows] of [
      ['Highest',1,[['3S+2T',20],['3T+2T',150],['2A',180]]],
      ['Tie',3,[['3F+2T',null],['3Lo+2Lo',null],['2A',null]]],
      ['Singles',1,[['2A',null],['3F',null]]],
    ]) {
      const elements=rows.map(([key,seconds],i)=>({id:'p12-'+suffix.toLowerCase()+'-'+(i+1),
        type:key.includes('+')?'COMBINATION':'SINGLE',jumps:key.split('+'),plannedStartSeconds:seconds}));
      const response=await fetch(apiBase+'/plans',{method:'POST',
        headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
        body:JSON.stringify({kind:'MAIN',title:'P12-'+suffix+'-'+testName,body:{
          ruleProfileId:latest.id,ruleSet:latest,secondHalfStartIndex:split,
          selection:{selectedSingles:[...new Set(elements.flatMap(e=>e.jumps))],
            selectedCombinations:[...new Set(elements.filter(e=>e.jumps.length>1).map(e=>e.jumps.join('+')))],
            selectedSequences:[],globallyExcludedJumps:[]},
          elements
        }})});
      assert(response.ok,'P12 isolated fixture '+suffix);
      defaultFixtures.push(await response.json());
    }

    await ui.tap('连接服务');
    await ui.waitFor('连接 Skating Lab 服务');
    await ui.tap('连接',{last:true});
    await ui.waitFor('切换规则');
    for(const s of scenarios) {
      await ui.tap('准备');
      await ui.scrollTo('已保存方案');
      await ui.scrollTo(s.plan.title);
      await ui.tap(s.plan.title);
      await ui.waitFor('+REP');
      await ui.find(s.value);
      await ui.waitFor('按时间加成 0 跳');
      if(s.tag==='historical') await ui.waitFor('历史计分版本');
      await ui.capture('season-'+s.tag);
      assert.deepEqual(await api('/plans/'+s.plan.id),s.plan,'Opening a snapshot must not write it');
    }
  });
  await check('record a second missed combination without changing the first recovery or the next takeoff',async()=>{
    const source = continuationFixture;
    const open = async (title) => {
      await ui.tap('准备');
      await ui.scrollTo('已保存方案');
      await ui.scrollTo(title);
      await ui.tap(title);
    };
    await open(source.title);
    await ui.tap('演练失误');
    await ui.waitFor('已完成 1 项 · 查看情景记录');
    await ui.tap('保存预案');
    const first = await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===source.id
        && p.body.completedPrefix.length===1);
    assert.deepEqual(first.body.completedPrefix.map(x=>[x.id,x.jumps,x.plannedStartSeconds]),[['p18-lz',['3Lz'],20]]);
    assert.deepEqual(actionRows(first).slice(1),actionRows(source).slice(1),'First miss must not replace the later takeoffs');
    await ui.tap('再次失误');
    await ui.waitFor('记录再次失误');
    const choices=await ui.waitFor('2. 2A+2T');
    assert(choices.some(n=>n.text==='前 1 项已完成，保持锁定；仅选择后续跳跃。'));
    assert(!choices.some(n=>n.text==='1. 3Lz' || n.text==='1. 3Lz+2T'),'First actual action is not a selectable failure');
    await ui.tap('2. 2A+2T');
    await ui.tap('连跳漏接');
    await ui.waitFor('不更换起跳动作');
    await ui.capture('recovery-continuation-picker');
    await ui.tap('计算补救方案');
    await ui.waitFor('已完成 2 项 · 查看情景记录');
    await ui.waitFor('失误前方案');
    await ui.tap('保存预案');
    const second=await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===source.id
        && p.id!==first.id && p.body.completedPrefix.length===2);
    assert.equal(second.body.sourcePlanRevision,source.revision);
    assert.equal(second.body.recoveryBaseline.continuation,true);
    assert.deepEqual(second.body.completedPrefix[0],first.body.completedPrefix[0],'Earlier actual is copied exactly');
    assert.deepEqual(second.body.completedPrefix.map(x=>[x.id,x.jumps,x.plannedStartSeconds]),
        [['p18-lz',['3Lz'],20],['p18-axel',['2A'],150]]);
    assert.deepEqual(actionRows(second).slice(2),actionRows(first).slice(2),'Unchanged next takeoff and timing');
    assert.match(second.body.notes,/第 1 跳/);
    assert.match(second.body.notes,/第 2 跳/);
    assert.deepEqual(await api('/plans/'+first.id),first,'Saving continuation must not overwrite the first recovery');
    assert.deepEqual(await api('/plans/'+source.id),source,'Saving continuation must not overwrite the main program');
    await open(second.title);
    await ui.waitFor('失误前方案');
    await ui.tap('已完成 2 项 · 查看情景记录');
    await ui.waitFor('失误情景记录');
    await ui.waitFor('1. 3Lz');
    await ui.waitFor('2. 2A');
    await ui.capture('recovery-continuation-reopened');
    await ui.tap('关闭');

    // Opening either saved recovery from the same program must not reload
    // the server snapshot over an unsaved local main edit.
    await ui.tap('主编排');
    await ui.scrollTo('03');
    await editRow('03','2F');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2F'],'Unsaved main edit is present before visiting history');
    await open(first.title);
    await ui.waitFor('主编排存在未保存的动作或规则修改');
    await ui.waitFor('已完成 1 项 · 查看情景记录');
    await open(second.title);
    await ui.waitFor('主编排存在未保存的动作或规则修改');
    await ui.waitFor('已完成 2 项 · 查看情景记录');
    await ui.tap('主编排');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2F'],'Both history opens must preserve the local main edit');
    assert.deepEqual(await api('/plans/'+source.id),source,'History browsing must not save the local draft to the server');
    await ui.capture('recovery-history-kept-main-draft');
  });

  await check('recover a local main draft after visiting a different program recovery',async()=>{
    const a=continuationFixture;
    const b=await api('/plans/'+recoveryPlan.id);
    assert.notEqual(b.body.sourcePlanId,a.id);
    const bMain=await api('/plans/'+b.body.sourcePlanId);
    const open = async title => {
      await ui.tap('准备');
      await ui.scrollTo('已保存方案');
      await ui.scrollTo(title);
      await ui.tap(title);
    };
    await open(b.title);
    await ui.waitFor(`已完成 ${b.body.completedPrefix.length} 项 · 查看情景记录`);
    await ui.capture('recovery-cross-main-b');
    await open(a.title);
    await ui.waitFor('3Lz+2T');
    await ui.capture('recovery-cross-main-return');
    assert.deepEqual(await api('/plans/'+a.id),a,'Browsing must not save A to the server');
    assert.deepEqual(await api('/plans/'+b.id),b,'Browsing must not change the other recovery actuals');
    assert.deepEqual(await api('/plans/'+bMain.id),bMain,'Browsing must not modify the other main');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2F'],'Returning to A must restore its local unsaved 2F');

    await open(b.title);
    await ui.waitFor(`已完成 ${b.body.completedPrefix.length} 项 · 查看情景记录`);
    const remoteBody={...a.body,elements:a.body.elements.map((row,index)=>index===2?{...row,jumps:['2S']}:row)};
    const revised=await fetch(apiBase+'/plans/'+a.id,{method:'PATCH',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({expectedRevision:a.revision,kind:'MAIN',title:a.title,body:remoteBody})});
    assert(revised.ok,'Failed to emulate a save from another device: HTTP '+revised.status);
    const cloud=await revised.json();
    assert(cloud.revision>a.revision);
    await open(a.title);
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2F'],'Local edit survives the remote revision');
    await ui.tap('保存方案');
    await ui.waitFor('方案已在其他操作中更新');
    await ui.waitFor('云端编排已有新版，本机草稿仍保留。');
    await ui.capture('recovery-cross-main-conflict');
    assert.deepEqual(await api('/plans/'+a.id),cloud,'Stale local save cannot overwrite the remote revision');
    assert.deepEqual(await api('/plans/'+b.id),b,'Conflict must not change the other recovery');
    await ui.tap('关闭提示');
    await ui.tap('载入云端版本');
    await ui.waitFor('本机未保存的主编排修改会被替换');
    await ui.capture('recovery-cross-main-reload-confirm');
    await ui.tap('保留本机草稿');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2F'],'Canceling refresh preserves the working draft');
    await ui.tap('载入云端版本');
    await ui.tap('替换本机草稿');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2S'],'Confirmed refresh loads the newer remote revision');
    assert.deepEqual(await api('/plans/'+a.id),cloud,'Loading the newer version is read-only');
  });

  await check('airplane mode main draft survives process death and explicit reconnect save',async()=>{
    // Reuse the independently refreshed, saved P18 main program from the prior check.
    // The flight-mode test runs only against the disposable Android emulator.
    const app='com.skatingcoach.android';
    assert((process.env.ADB_SERIAL || 'emulator-5554').startsWith('emulator-'),
      'Flight-mode acceptance requires a disposable emulator');
    const source=await api('/plans/'+continuationFixture.id);
    assert.equal(source.kind,'MAIN');
    assert.deepEqual(source.body.elements.map(e=>e.jumps.join('+')),['3Lz+2T','2A+2T','2S']);
    const original=await api('/plans');
    await awaitRenderedOrder(['3Lz+2T','2A+2T','2S'],'Saved source opens before offline edit');
    const reversePort=ui.adb('reverse','--list').match(/\btcp:8080\s+(tcp:\d+)\b/)?.[1];
    assert(reversePort,'Expected disposable loopback service mapping');
    const networkState=() => ({
      airplaneMode:ui.adb('shell','settings','get','global','airplane_mode_on').trim(),
      wifi:ui.adb('shell','settings','get','global','wifi_on').trim(),
      mobileData:ui.adb('shell','settings','get','global','mobile_data').trim(),
      backendReverseMapped:/\btcp:8080\s+tcp:\d+\b/.test(ui.adb('reverse','--list')),
    });
    const before=networkState();
    const evidence={sourceRevision:source.revision,before};
    assert.equal(before.airplaneMode,'0','Baseline must be online');
    assert.equal(before.backendReverseMapped,true);
    const assertDisconnected=async phase=>{
      let observed;
      for(let n=0;n<12;n++){
        observed=networkState();
        if(observed.airplaneMode==='1' && observed.wifi==='0' && !observed.backendReverseMapped) break;
        await sleep(300);
      }
      assert.equal(observed.airplaneMode,'1','Actual emulator flight mode must be enabled');
      assert.equal(observed.wifi,'0','Wi-Fi must be explicitly disabled');
      assert.equal(observed.backendReverseMapped,false,'The app loopback path to the test service must be removed');
      evidence[phase]=observed;
    };
    const localOrder=['3Lz+2T','2A+2T','2Lo'];
    const ensureMainPane=async()=>{
      await ui.tap('编排');
      const nodes=await ui.waitFor('主编排');
      if(!nodes.some(n=>n.text==='保存方案')) await ui.tap('主编排');
      await ui.waitFor('保存方案');
    };
    const verifyLocalMain=async phase=>{
      await awaitRenderedOrder(localOrder,phase);
      const nodes=await ui.waitFor('仅本机草稿');
      assert(nodes.some(n=>n.text==='保存方案'));
      assert(!enabledActionVisible(nodes,'保存方案'),'Offline mode must not allow cloud save');
    };
    try {
      ui.adb('shell','cmd','connectivity','airplane-mode','enable');
      ui.adb('shell','svc','wifi','disable');
      ui.adb('shell','svc','data','disable');
      ui.adb('reverse','--remove','tcp:8080');
      await assertDisconnected('beforeOfflineEdit');
      await ui.tap('档案');
      await ui.tap('离线编辑');
      await ui.waitFor('连接服务');
      await ui.waitFor('仅本机草稿');
      await ui.scrollTo('03');
      await editRow('03','2Lo');
      await verifyLocalMain('Edited in airplane mode');
      await ui.capture('main-offline-edited');
      assert.deepEqual(await api('/plans/'+source.id),source,'Offline editing must not alter the hosted source');

      const oldPid=ui.adb('shell','pidof',app).trim();
      assert.match(oldPid,/^\d+$/);
      ui.adb('shell','am','force-stop',app);
      ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
      await ui.waitFor('连接服务');
      const newPid=ui.adb('shell','pidof',app).trim();
      assert.match(newPid,/^\d+$/);
      assert.notEqual(newPid,oldPid,'A new application process must launch');
      evidence.processRecreated=true;
      await assertDisconnected('afterProcessRestart');
      await ensureMainPane();
      await verifyLocalMain('Reopened local main in flight mode after force stop');
      await ui.capture('main-offline-reopened');
      // Read the actual editor field, not just a row label, to verify timing retention.
      await ui.scrollTo('03');
      await ui.tap('03');
      await ui.waitFor('编辑第');
      await ui.scrollTo('起跳时间');
      await ui.tap('起跳时间');
      await ui.scrollTo('合乐参考秒数');
      const fields=(await ui.read()).filter(n=>n.type.endsWith('EditText'));
      assert(fields.some(n=>n.text==='2Lo'),'The edited action must persist in its input field');
      assert(fields.some(n=>n.text==='180'),'The retained third jump time must be 180 seconds');
      await ui.capture('main-offline-reopened-fields');
      ui.adb('shell','input','keyevent','KEYCODE_BACK');
      await verifyLocalMain('Closing the row editor keeps the reopened main');
      assert.deepEqual(await api('/plans'),original,'No hosted plans changed while offline');
    } finally {
      // Restore only the disposable emulator's own recorded network settings.
      ui.adb('shell','cmd','connectivity','airplane-mode',before.airplaneMode==='1'?'enable':'disable');
      if(['0','1'].includes(before.wifi)) ui.adb('shell','svc','wifi',before.wifi==='1'?'enable':'disable');
      if(['0','1'].includes(before.mobileData)) ui.adb('shell','svc','data',before.mobileData==='1'?'enable':'disable');
      ui.adb('reverse','tcp:8080',reversePort);
      evidence.restored=networkState();
      await writeFile(path.join(artifactDir,'main-offline-network.json'),JSON.stringify(evidence,null,2));
    }
    assert.equal(evidence.restored.airplaneMode,'0');
    assert.equal(evidence.restored.backendReverseMapped,true);
    await ui.tap('连接服务');
    await ui.waitFor('连接 Skating Lab 服务');
    await ui.tap('连接',{last:true});
    await ui.waitFor('切换规则',60000);
    await ensureMainPane();
    await awaitRenderedOrder(localOrder,'Reconnection preserves the unsaved offline edit');
    await awaitSettledSave('保存方案');
    assert.deepEqual(await api('/plans'),original,'Reconnect is read-only until explicit save');
    await ui.capture('main-offline-reconnected');
    await ui.tap('保存方案');
    const synced=await awaitPlan(p=>p.id===source.id && p.revision>source.revision);
    assert.equal(synced.revision,source.revision+1,'One explicit save advances exactly one revision');
    assert.equal(synced.title,source.title);
    assert.deepEqual(actionRows(synced),actionRows(source).map((e,i)=>i===2?{...e,jumps:['2Lo']}:e));
    for(const field of ['ruleProfileId','ruleSet','secondHalfStartIndex'])
      assert.deepEqual(synced.body[field],source.body[field],field);
    // Availability is a set by contract; JSON array ordering is not an edit.
    for(const field of ['selectedSingles','selectedCombinations','selectedSequences','globallyExcludedJumps'])
      assert.deepEqual([...(synced.body.selection[field]??[])].sort(),[...(source.body.selection[field]??[])].sort(),field);
    const otherPlans=plans=>plans.filter(p=>p.id!==source.id).sort((a,b)=>a.id.localeCompare(b.id));
    assert.deepEqual(otherPlans(await api('/plans')),otherPlans(original),'Explicit save must not modify any other program or recovery');
    await awaitSettledSave('保存方案');
    await ui.capture('main-offline-synced');
    evidence.reconnectedWithoutSaving=true;
    evidence.explicitSaveRevision=synced.revision;
    evidence.offlineBeforeReconnectUnchanged=true;
    evidence.savedRowIdsPreserved=true;
    await writeFile(path.join(artifactDir,'main-offline-network.json'),JSON.stringify(evidence,null,2));
  });

  await check('explicit pop and fall preserve reported actuals rather than guessing from plan',async()=>{
    const original=actualFixture;
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(original.title);
    await ui.tap(original.title);
    await awaitRenderedOrder(['3Lz','1A','2Lo'],'Open actual fixture');
    await ui.tap('演练失误');
    await ui.waitFor('设定失误情景');
    await ui.tap('1. 3Lz');
    await ui.tap('跳空降周');
    const empty=await ui.waitFor('记录实际发生的单跳');
    assert(!enabledActionVisible(empty,'计算补救方案'),'Actual must be explicitly selected');
    await ui.tap('实际 2Lz');
    await ui.waitFor('实际单跳代码');
    const selected=await ui.read();
    assert(selected.some(n=>n.type.endsWith('EditText') && n.text==='2Lz'));
    assert(enabledActionVisible(selected,'计算补救方案'));
    await ui.capture('actual-pop-picker');
    await ui.tap('计算补救方案');
    await ui.waitFor('已完成 1 项 · 查看情景记录');
    await ui.waitFor('跳空成 2Lz');
    await ui.tap('保存预案');
    const first=await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===original.id && p.body.completedPrefix.length===1);
    assert.deepEqual(first.body.completedPrefix.map(x=>[x.id,x.jumps,x.plannedStartSeconds]),[['p13-lz',['2Lz'],20]]);
    assert.deepEqual(actionRows(first).slice(1),actionRows(original).slice(1));
    await awaitSettledSave('保存预案');
    await ui.tap('再次失误');
    await ui.waitFor('记录再次失误');
    await ui.tap('3. 2Lo');
    await ui.tap('摔倒中断');
    const blank=await ui.waitFor('记录实际发生的单跳');
    assert(!enabledActionVisible(blank,'计算补救方案'),'Fall actual cannot be guessed');
    await ui.tap('实际 2Lo');
    await ui.waitFor('实际单跳代码');
    await ui.capture('actual-fall-picker');
    await ui.tap('计算补救方案');
    await ui.waitFor('已完成 3 项 · 查看情景记录');
    await ui.waitFor('后续保持原安排');
    await ui.tap('保存预案');
    const second=await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===original.id && p.body.completedPrefix.length===3);
    assert.deepEqual(second.body.completedPrefix, first.body.elements);
    assert.deepEqual(actionRows(second),actionRows(first));
    assert.match(second.body.notes,/落冰失误/);
    assert.deepEqual(await api('/plans/'+original.id),original);
    assert.deepEqual(await api('/plans/'+first.id),first);
    await awaitSettledSave('保存预案');
    await ui.tap('已完成 3 项 · 查看情景记录');
    await ui.waitFor('失误情景记录');
    await ui.waitFor('1. 2Lz');
    await ui.waitFor('3. 2Lo');
    await ui.capture('actual-fall-frozen');
    await ui.tap('关闭');
  });

  await check('reported fatigue avoids extra recovery jumps without changing actual history',async()=>{
    const original=fatigueFixture;
    const controlResponse=await fetch(apiBase+'/scoring/solve-recovery',{method:'POST',
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:JSON.stringify({...original.body,failureElementId:'p26-sal',failureMode:'MISSED_COMBO'})});
    assert(controlResponse.ok);
    const control=await controlResponse.json();
    assert.deepEqual(control.proposedElements[1].jumps,['2A','2T']);
    assert.equal(control.recoveryDeltaBv,1.43);
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(original.title);
    await ui.tap(original.title);
    await awaitRenderedOrder(['3S+2T','2A'],'Open fatigue fixture');
    await ui.tap('演练失误');
    await ui.waitFor('已完成 1 项 · 查看情景记录');
    const normalNodes=await ui.waitFor('补接 +2T');
    const normalInstruction=normalNodes.find(n=>n.text.includes('补接 +2T') && n.text.includes('第 2 跳'));
    assert(normalInstruction?.text,'Normal recovery instruction should identify the actual proposal');
    await ui.capture('fatigue-normal-recovery');
    await ui.tap(normalInstruction.text);
    await ui.waitFor('设定失误情景');
    await ui.scrollTo('体力明显下降');
    await ui.tap('体力明显下降');
    await ui.find('体力明显下降（已选）');
    await ui.waitFor('本次补救不增加后续单组跳数');
    // Verify the selection is reversible before explicitly reselecting it.
    await ui.tap('体力明显下降（已选）');
    await ui.find('体力明显下降');
    assert(!(await ui.read()).some(n=>n.text.includes('本次补救不增加后续单组跳数')));
    await ui.tap('体力明显下降');
    await ui.find('体力明显下降（已选）');
    await ui.capture('fatigue-picker');
    await ui.tap('计算补救方案');
    await ui.waitFor('体力下降 · 求解时');
    await ui.waitFor('补救收益：无明显 BV 变化');
    const fatigueNodes=await ui.waitFor('后续保持原安排');
    const instruction=fatigueNodes.find(n=>n.text.includes('第 1 跳') && n.text.includes('后续保持原安排'));
    assert(instruction?.text.includes('未找到符合本次体力限制的原路线补接'),
      'Actionable instruction must explain the unchanged arrangement');
    assert(!fatigueNodes.some(n=>n.text.includes('当前体力下降：不增加后续单组跳数')),
      'Structured fatigue notice must not also repeat in the action strip');
    await awaitRenderedOrder(['3S','2A'],'Fatigue recovery preserves actual and future takeoff');
    await ui.capture('fatigue-constrained-recovery');
    await ui.tap('保存预案');
    const saved=await awaitPlan(p=>p.kind==='RECOVERY' && p.body.sourcePlanId===original.id
      && p.body.recoveryBaseline?.avoidAddedLoad===true);
    assert.deepEqual(saved.body.completedPrefix,control.completedPrefix);
    assert.deepEqual(saved.body.elements.slice(1),original.body.elements.slice(1));
    assert.equal(saved.body.recoveryBaseline.unchangedFailureBv,control.unchangedFailureBv);
    assert.match(saved.body.failureDescription,/体力下降/);
    assert.deepEqual(await api('/plans/'+original.id),original);
    await awaitSettledSave('保存预案');
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(saved.title);
    await ui.tap(saved.title);
    await ui.waitFor('体力下降 · 求解时');
    await ui.waitFor('补救收益：无明显 BV 变化');
    const reopenedNodes=await ui.waitFor('后续保持原安排');
    assert(reopenedNodes.some(n=>n.text===instruction.text), 'Saved scenario displays the same full action');
    assert(!reopenedNodes.some(n=>n.text.includes('当前体力下降：不增加后续单组跳数')));
    await ui.capture('fatigue-reopened');
    await ui.tap('已完成 1 项 · 查看情景记录');
    await ui.waitFor('失误情景记录');
    await ui.waitFor('当前体力下降：不增加后续单组跳数');
    await ui.capture('fatigue-history-full');
    await ui.tap('关闭');
    assert.deepEqual(await api('/plans/'+saved.id),saved);
    await writeFile(path.join(artifactDir,'fatigue-evidence.json'),JSON.stringify({
      normal:{delta:control.recoveryDeltaBv,rows:control.proposedElements},
      constrained:{delta:0,rows:saved.body.elements,baseline:saved.body.recoveryBaseline},
      savedSourceUnchanged:true,reopened:true,selectionReversible:true,
      instruction:instruction.text,fullHistoryRetained:true
    },null,2));
  });

  await check('portable main draft backup protects active edits and restores an independent local copy',async()=>{
    const fixture=actualFixture;
    const before=await api('/plans');
    // Registry vs PostgreSQL/projected plan: independently prove that only
    // Java Set paths can differ in representation; log each differing path.
    const live=(await api('/rule-profiles')).items.find(p=>p.id===fixture.body.ruleProfileId).ruleSet;
    const setPaths=new Set(['bonus.eligibleTypes','bonus.eligibleElementKeys','limits.requiredJumps',
      'zayak.shortProgramRequirements.axels','zayak.shortProgramRequirements.otherSolos']);
    const differences=[];
    const compare=(a,b,path='')=>{
      if(Array.isArray(a)&&Array.isArray(b)){
        if(JSON.stringify(a)===JSON.stringify(b))return;
        differences.push({path,source:a,registry:b});
        assert(setPaths.has(path) && a.every(x=>typeof x==='string') && b.every(x=>typeof x==='string'),
          'Non-set array mismatch at '+path);
        assert.equal(new Set(a).size,a.length);assert.equal(new Set(b).size,b.length);
        assert.deepEqual([...a].sort(),[...b].sort(),'Set contents changed at '+path);
      }else if(a&&b&&typeof a==='object'&&typeof b==='object'){
        assert.deepEqual(Object.keys(a).sort(),Object.keys(b).sort(),'Rule keys differ at '+path);
        for(const key of Object.keys(a))compare(a[key],b[key],path?path+'.'+key:key);
      }else assert.deepEqual(a,b,'Scoring rule changed at '+path);
    };
    compare(fixture.body.ruleSet,live);
    console.log('Backup: projected vs registry rule set order differences '+JSON.stringify(differences));
    await writeFile(path.join(artifactDir,'main-backup-rule-comparison.json'),JSON.stringify({
      ruleProfileId:fixture.body.ruleProfileId,ruleVersion:live.version,differences,allScoringValuesEqual:true,
    },null,2));
    await ui.tap('准备');
    await ui.scrollTo('已保存方案');
    await ui.scrollTo(fixture.title);
    await ui.tap(fixture.title);
    await awaitRenderedOrder(['3Lz','1A','2Lo'],'Open source for portable backup');
    await ui.scrollTo('03');
    await editRow('03','2F');
    await awaitRenderedOrder(['3Lz','1A','2F'],'Unsaved local edit');
    await ui.tap('本机草稿备份');
    const dialog=await ui.waitFor('主编排备份与恢复');
    assert(!enabledActionVisible(dialog,'选择备份文件'),'Existing active draft must block import');
    await ui.capture('main-backup-block-overwrite');
    await ui.tap('导出主编排');
    await ui.documentsTap('Save',false,'main-backup-system-save');
    await ui.waitFor('主编排备份已导出。');
    const app='com.skatingcoach.android';
    const locations=ui.adb('shell','find /sdcard/Download /sdcard/Documents -name skating-main-draft.json 2>/dev/null || true')
      .trim().split(/\r?\n/).filter(x=>/^\/sdcard\/(Download|Documents)\/skating-main-draft\.json$/.test(x));
    assert.equal(locations.length,1,'Expected exact user-exported JSON file in public Documents/Download');
    const file=JSON.parse(ui.adb('shell','cat',locations[0]));
    assert.equal(file.format,'skating-lab-main-draft');
    assert.equal(file.version,1);
    assert.equal(file.title,fixture.title);
    assert.match(file.scope,/^draft\.v2\.[a-f0-9]{64}$/);
    assert.equal(file.ruleProfileId,fixture.body.ruleProfileId);
    assert.equal(file.secondHalfStartIndex,fixture.body.secondHalfStartIndex);
    assert.deepEqual(file.rows,actionRows(fixture).map(({id,...row},i)=>i===2?{...row,jumps:['2F']}:row));
    assert(!('planId' in file) && !('planRevision' in file) && !('baseUrl' in file) && !('token' in file));
    assert(!file.rows.some(r=>'id' in r));
    assert.deepEqual(await api('/plans'),before,'Export must not write cloud plans');
    await ui.capture('main-backup-exported');
    // This is the final check on the CI-created, wiped disposable emulator only.
    // It tests a fresh install's empty storage; it is not a signature upgrade test.
    assert.equal(process.env.GITHUB_ACTIONS,'true','Never clear data outside isolated GitHub CI');
    assert.equal(process.env.ADB_SERIAL,'emulator-5554');
    assert.equal(ui.adb('emu','avd','name').split(/\r?\n/)[0].trim(),'skating_api36');
    assert.match(ui.adb('shell','pm','clear',app),/Success/);
    ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
    await ui.waitFor('连接服务');
    await ui.tap('连接服务');
    await ui.waitFor('连接 Skating Lab 服务');
    await ui.tap('连接',{last:true});
    await ui.waitFor('切换规则',60000);
    await ui.tap('编排');
    await ui.waitFor('主编排');
    await ui.tap('本机草稿备份');
    const blank=await ui.waitFor('主编排备份与恢复');
    assert(enabledActionVisible(blank,'选择备份文件'),'Fresh authenticated blank editor must allow import');
    await ui.tap('选择备份文件');
    await ui.documentsTap('skating-main-draft.json',true,'main-backup-system-open');
    await ui.waitFor('恢复独立本机草稿？');
    await ui.capture('main-backup-confirm');
    await ui.tap('确认恢复草稿');
    await ui.waitFor('已恢复为独立本机主编排');
    await awaitRenderedOrder(['3Lz','1A','2F'],'Restored independent main, not source cloud version');
    await ui.capture('main-backup-restored');
    await ui.scrollTo('03');
    await ui.tap('03');
    await ui.waitFor('编辑第');
    await ui.scrollTo('起跳时间');
    await ui.tap('起跳时间');
    await ui.scrollTo('合乐参考秒数');
    const fields=(await ui.read()).filter(n=>n.type.endsWith('EditText'));
    assert(fields.some(n=>n.text==='2F'));
    assert(fields.some(n=>n.text==='180'));
    await ui.capture('main-backup-restored-fields');
    ui.adb('shell','input','keyevent','KEYCODE_BACK');
    const localPrefs=ui.adb('shell','run-as',app,'cat','shared_prefs/local_draft.xml');
    // Verify the actual persisted local snapshot, without capturing the whole prefs.
    assert(localPrefs.includes('2F') && localPrefs.includes(fixture.title));
    assert(!localPrefs.includes(fixture.id),'Restored copy must not bind to original cloud plan');
    assert.deepEqual(await api('/plans'),before,'Restore must not create or change hosted plans');
    ui.adb('shell','am','force-stop',app);
    ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
    await ui.waitFor('连接服务');
    await ui.tap('编排');
    await awaitRenderedOrder(['3Lz','1A','2F'],'Restored copy survives process death');
    await ui.capture('main-backup-reopened');
    assert.deepEqual(await api('/plans'),before);
    // Save only synthetic file evidence, with the account-scope hash omitted from annotation.
    await writeFile(path.join(artifactDir,'main-backup-evidence.json'),JSON.stringify({
      format:file.format,version:file.version,ruleProfileId:file.ruleProfileId,ruleFingerprint:file.ruleFingerprint,
      title:file.title,rows:file.rows,secondHalfStartIndex:file.secondHalfStartIndex,
      blockedOverwrite:true,actualDocumentExport:true,freshLocalStorage:true,sameAccountReconnect:true,
      sourceCloudUnchanged:true,localCopyUnbound:true,processRecreated:true,
    },null,2));
  });

  await check('native single defaults exclusions group undo and combo search remain independent',async()=>{
    // This final check starts from a clean synthetic account view, after all other
    // checks; do not clear data on a developer or physical device.
    assert.equal(process.env.GITHUB_ACTIONS,'true');
    assert.equal(process.env.ADB_SERIAL,'emulator-5554');
    assert.equal(process.env.MOBILE_DEVICE || 'skating_api36','skating_api36');
    const app='com.skatingcoach.android';
    const before=await api('/plans');
    assert.match(ui.adb('shell','pm','clear',app),/Success/);
    ui.adb('shell','am','start','-W','-n',app+'/.MainActivity');
    await ui.waitFor('离线草稿模式');
    await ui.tap('连接服务');
    await ui.waitFor('访问凭据（本机练习可留空）');
    await ui.tap('连接',{last:true});
    await ui.waitFor('切换规则',60000);
    const catalogue=(await api('/catalog/jumps')).filter(x=>x.code!=='1Eu');
    const lower=catalogue.filter(x=>x.revolutions<3).map(x=>x.code).sort();
    assert(lower.includes('2A') && lower.includes('1A'));
    const snapshots={};
    const decode=s=>s.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi,(_,e)=>
      e.startsWith('#x')?String.fromCodePoint(parseInt(e.slice(2),16)):
      e.startsWith('#')?String.fromCodePoint(Number(e.slice(1))):
      ({amp:'&',lt:'<',gt:'>',quot:'"',apos:"'"}[e]));
    async function roster(name,predicate){
      for(let i=0;i<10;i++){
        const xml=ui.adb('shell','run-as',app,'cat','shared_prefs/local_draft.xml');
        const records=[...xml.matchAll(/<string name="(draft\.v2\.[a-f0-9]{64})">([\s\S]*?)<\/string>/g)];
        assert.equal(records.length,1,'Clean synthetic account should have one current main record');
        const d=JSON.parse(decode(records[0][2]));
        const actual={singles:[...(d.selectedSingles||[])].sort(),excluded:[...(d.excludedDefaults||[])].sort(),
          combos:[...(d.selectedCombinations||[])].sort(),comboExclusions:[...(d.excludedCombinationDefaults||[])].sort(),
          global:[...(d.globallyExcludedJumps||[])].sort()};
        if(predicate(actual)){snapshots[name]=actual;return actual;}
        await sleep(300);
      }
      assert.fail('Unexpected persisted roster: '+name);
    }
    const same=(a,b)=>JSON.stringify([...a].sort())===JSON.stringify([...b].sort());
    await ui.scrollTo('3S');
    await ui.tap('3S');
    await roster('tripleAutoLower',r=>same(r.singles,[...lower,'3S']));
    await ui.scrollTo('2周跳');
    await ui.tap('2周跳');
    await ui.scrollTo('2A');
    await ui.tap('2A');
    await ui.scrollTo('3周跳','down');
    await ui.tap('3周跳');
    await ui.scrollTo('3T');
    await ui.tap('3T');
    await roster('manualExclusionPreserved',r=>same(r.singles,[...lower.filter(x=>x!=='2A'),'3S','3T'])&&r.excluded.includes('2A'));
    await ui.capture('roster-excluded-default');
    await ui.scrollTo('自定义/校验');
    await ui.tap('自定义/校验');
    await ui.waitFor('拼装或校验连跳');
    await ui.fill(0,1,'3S');
    await ui.waitFor('匹配候选');
    await ui.scrollTo('选入匹配组合 3S+3T');
    await ui.capture('roster-search');
    await ui.tap('选入匹配组合 3S+3T');
    await roster('comboAutoLower',r=>same(r.combos,['3S+3T','3S+2T']));
    ui.adb('shell','input','keyevent','KEYCODE_BACK');
    await ui.waitFor('可用连跳与连续跳');
    await ui.scrollTo('移除 3S+2T');
    await ui.tap('移除 3S+2T');
    await roster('comboLowerCancelled',r=>same(r.combos,['3S+3T'])&&r.comboExclusions.includes('3S+2T'));
    await ui.scrollTo('3周跳','down');
    await ui.scrollTo('3T','up');
    await ui.tap('3T');
    await roster('singleAndComboIndependent',r=>!r.singles.includes('3T')&&same(r.combos,['3S+3T'])&&r.global.length===0);
    await ui.scrollTo('全选4周跳','down');
    await ui.tap('全选4周跳');
    await ui.scrollTo('2周跳');
    await ui.tap('2周跳');
    await ui.scrollTo('2A');
    await ui.tap('2A');
    const beforeRemoval=await roster('beforeGroupRemoval',r=>r.singles.includes('4T')&&r.singles.includes('2A')&&!r.singles.includes('3T')&&same(r.combos,['3S+3T']));
    await ui.scrollTo('取消2周及更高周单跳','down');
    await ui.tap('取消2周及更高周单跳');
    await roster('groupRemoval',r=>same(r.singles,lower.filter(x=>x.startsWith('1')))&&same(r.combos,['3S+3T']));
    await ui.scrollTo('撤销','down');
    await ui.capture('roster-group-removed');
    await ui.tap('撤销');
    await roster('groupUndo',r=>same(r.singles,beforeRemoval.singles)&&same(r.excluded,beforeRemoval.excluded)&&same(r.combos,beforeRemoval.combos)&&same(r.comboExclusions,beforeRemoval.comboExclusions)&&r.global.length===0);
    await ui.capture('roster-group-restored');
    assert.deepEqual(await api('/plans'),before,'Roster selection must not modify cloud plans');
    await writeFile(path.join(artifactDir,'roster-evidence.json'),JSON.stringify({snapshots,cloudPlansUnchanged:true},null,2));
  });

  await check('default recovery chooses scored highest and earliest tie but singles require manual actuals',async()=>{
    const before=await api('/plans');
    const records=[];
    async function post(endpoint,payload){
      const response=await fetch(apiBase+endpoint,{method:'POST',
        headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify(payload)});
      assert(response.ok,endpoint+' HTTP '+response.status);
      return response.json();
    }
    async function open(plan){
      await ui.tap('准备');
      await ui.scrollTo('已保存方案');
      await ui.scrollTo(plan.title);
      await ui.tap(plan.title);
      await awaitRenderedOrder(plan.body.elements.map(e=>e.jumps.join('+')),'P12 source');
      await ui.waitFor('主编排');
    }
    const decode=s=>s.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi,(_,e)=>
      e.startsWith('#x')?String.fromCodePoint(parseInt(e.slice(2),16)):
      e.startsWith('#')?String.fromCodePoint(Number(e.slice(1))):
      ({amp:'&',lt:'<',gt:'>',quot:'"',apos:"'"}[e]));
    const storedRecoveries=()=>[...ui.adb('shell','run-as','com.skatingcoach.android','cat','shared_prefs/local_draft.xml')
      .matchAll(/<string name="draft\.v2\.[a-f0-9]{64}\.recoveries\.v1\.[a-f0-9]{64}">([\s\S]*?)<\/string>/g)]
      .flatMap(m=>JSON.parse(decode(m[1])));
    async function localRecovery(plan,count,expected) {
      for(let i=0;i<12;i++){
        const entry=storedRecoveries().find(r=>r.body.sourcePlanId===plan.id);
        if(entry){
          const rows=entry.body.elements;
          assert.equal(entry.body.completedPrefix.length,count);
          assert.deepEqual(rows.map(e=>e.jumps.join('+')),expected);
          assert.deepEqual(rows.map(e=>e.id),plan.body.elements.map(e=>e.id));
          assert.deepEqual(rows.map(e=>e.plannedStartSeconds??null),plan.body.elements.map(e=>e.plannedStartSeconds??null));
          assert.deepEqual(entry.body.completedPrefix,rows.slice(0,count));
          assert(entry.saved==null,'Local preview must not be a cloud recovery');
          return {failureMode:entry.failureMode,rows,prefix:entry.body.completedPrefix};
        }
        await sleep(250);
      }
      assert.fail('Expected persisted local recovery '+plan.title);
    }
    for(const [i,position,expected] of [[0,2,['3S+2T','3T','2A']],[1,1,['3F','3Lo+2Lo','2A']]]){
      const plan=defaultFixtures[i];
      const score=await post('/scoring/evaluate',plan.body);
      const values=score.elements.slice(0,2).map(row=>row.evaluatedValue);
      assert(values.every(v=>typeof v==='number'));
      if(i===0) assert(values[1]>values[0],'Later bonus-adjusted group must score higher');
      else assert.equal(values[0],values[1],'Tie fixture must score equally');
      const solved=await post('/scoring/solve-recovery',{...plan.body,failureMode:'MISSED_COMBO'});
      assert.equal(solved.scenario.elementId,plan.body.elements[position-1].id);
      assert.deepEqual(solved.completedPrefix,[
        ...plan.body.elements.slice(0,position-1),
        {...plan.body.elements[position-1],type:'SINGLE',jumps:[plan.body.elements[position-1].jumps[0]]}
      ]);
      assert.deepEqual(solved.proposedElements.slice(position),plan.body.elements.slice(position),'No allowed same-takeoff append; suffix unchanged');
      await open(plan);
      await ui.tap(i===0?'失误预案':'演练失误');
      await ui.waitFor('已完成 '+position+' 项 · 查看情景记录');
      const original=plan.body.elements[position-1].jumps.join('+');
      await ui.waitFor('第 '+position+' 跳 '+original+' 漏接仅成');
      // Equal scored groups are distinct row identities; the actual frozen count must match.
      const local=await localRecovery(plan,position,expected);
      await ui.capture(i===0?'default-recovery-highest':'default-recovery-tie');
      records.push({scenario:solved.scenario,values,proposedElements:solved.proposedElements,local});
    }
    const singles=defaultFixtures[2];
    const absent=await post('/scoring/solve-recovery',{...singles.body,failureMode:'MISSED_COMBO'});
    assert.equal(absent.scenario??null,null);
    assert.deepEqual(absent.proposedElements,singles.body.elements);
    await open(singles);
    await ui.tap('失误预案');
    const empty=await ui.waitFor('当前编排没有连跳');
    assert(!empty.some(n=>n.text.includes('已完成')||n.text==='演练连跳漏接'||n.text.includes('正在求解补救预案')));
    assert(!storedRecoveries().some(r=>r.body.sourcePlanId===singles.id),'No automatic local recovery for singles');
    await ui.capture('default-recovery-singles');
    await ui.tap('自己选失误位置');
    const choice=await ui.waitFor('记录实际发生的单跳');
    assert(!enabledActionVisible(choice,'连跳漏接'),'Single cannot be a missed combination');
    assert(!enabledActionVisible(choice,'计算补救方案'),'No assumed actual action');
    await ui.capture('default-recovery-manual');
    await ui.tap('实际 1A');
    await ui.tap('计算补救方案');
    await ui.waitFor('已完成 1 项 · 查看情景记录');
    await ui.waitFor('跳空成 1A');
    // The existing non-missed-combination solver may construct a standard
    // Axel sequence from eligible selected singles. Unlike the default missed
    // combo case, a manually reported pop is allowed to change the suffix.
    const expectedSingle=await post('/scoring/solve-recovery',{...singles.body,
      failureElementId:singles.body.elements[0].id,failureMode:'POPPED_TO_SINGLE',customActualJumps:'1A'});
    assert.equal(expectedSingle.scenario.elementId,singles.body.elements[0].id);
    assert.deepEqual(expectedSingle.completedPrefix,[
      {...singles.body.elements[0],type:'SINGLE',jumps:['1A']}
    ]);
    assert.deepEqual(expectedSingle.proposedElements,[
      ...expectedSingle.completedPrefix,
      {...singles.body.elements[1],type:'SEQUENCE',jumps:['3F','2A']}
    ],'Explicit pop uses existing standard Axel sequence, not the automatic missed-combo policy');
    assert.equal(expectedSingle.recoveredBv,10.56);
    const actualSingle=await localRecovery(singles,1,['1A','3F+2A']);
    assert.equal(actualSingle.failureMode,'POPPED_TO_SINGLE');
    assert.deepEqual(actualSingle.rows.map(e=>e.type),['SINGLE','SEQUENCE']);
    assert.deepEqual(actualSingle.rows.map(e=>({...e,plannedStartSeconds:e.plannedStartSeconds??null})),
      expectedSingle.proposedElements.map(e=>({...e,plannedStartSeconds:e.plannedStartSeconds??null})));
    await ui.waitFor('3F+2A+SEQ');
    await ui.capture('default-recovery-single-explicit');
    assert.deepEqual(await api('/plans'),before,'Preview scenarios never modify the cloud plans');
    await writeFile(path.join(artifactDir,'default-recovery-evidence.json'),JSON.stringify({
      records,allSingles:absent,explicitManualActual:actualSingle,explicitManualSolver:expectedSingle,cloudPlansUnchanged:true
    },null,2));
  });

  await check('native materials distinguish retrieved text from incomplete or unreadable evidence',async()=>{
    const before=await api('/plans');
    const initialKnowledge=await api('/knowledge');
    const marker='RuleMemo'+Date.now();
    const title=marker+'Text';
    const freeText=marker+':3S+2T-review';
    await ui.tap('资料');
    await ui.tap('我的资料');
    await ui.waitFor('当前比赛：');
    await ui.tap('录入规则/笔记');
    await ui.waitFor('录入自定义规则或笔记');
    await ui.waitFor('不需要固定格式');
    await ui.fill(0,2,title);
    await ui.fill(1,2,freeText);
    await ui.tap('提交资料');
    await ui.waitFor('录入规则/笔记');
    await ui.scrollTo(title);
    async function waitSource(id, status){
      const deadline=Date.now()+60000;
      do{
        const detail=await api('/knowledge/'+id);
        if(detail.source.status===status)return detail;
        if(detail.source.status==='failed')assert.fail('Knowledge worker failed: '+detail.source.errorCode);
        await sleep(600);
      }while(Date.now()<deadline);
      assert.fail('Source not processed as '+status);
    }
    let textSource;
    for(let i=0;i<30&&!textSource;i++){
      textSource=(await api('/knowledge')).items.find(item=>item.title===title);
      if(!textSource)await sleep(300);
    }
    assert(textSource,'Free-form material was not stored by the app');
    const textDetail=await waitSource(textSource.id,'ready');
    assert.equal(textDetail.source.sourceKind,'private_rule');
    assert(textDetail.source.competitionKey);
    assert.equal(textDetail.blocks.map(b=>b.text).join(''),freeText);
    await ui.tap(title);
    await ui.waitFor('未自动替换计分规则');
    await ui.scrollTo(freeText);
    await ui.capture('knowledge-text-source');
    ui.adb('shell','input','keyevent','KEYCODE_BACK');
    await ui.waitFor('录入规则/笔记');
    // Seed real uploaded bytes via the isolated test backend, not fabricated states.
    // The worker's real text parser and visual deferral determine their statuses.
    async function upload(name,content,mime,filename){
      const form=new FormData();
      form.append('title',name);
      form.append('requestId',testName+'-'+name);
      form.append('file',new Blob([content],{type:mime}),filename);
      const response=await fetch(apiBase+'/knowledge/upload',{method:'POST',headers:{Authorization:'Bearer '+token},body:form});
      assert(response.ok,'Upload fixture HTTP '+response.status);
      return response.json();
    }
    const partialTitle=marker+'Partial', visualTitle=marker+'Image';
    const partialText=marker+'Fragment: event exception needs review';
    const fragment=await upload(partialTitle,partialText,'text/plain','fragment.txt');
    const image=await upload(visualTitle,Buffer.from('iVBORw0KGgoAAAANSUhEUgAAABgAAAAYCAIAAABvFaqvAAAAIklEQVR4nGP8//8/AzUAE1VMGTVo1KBRg0YNGjVo1CCKAAAZ0QMtxqFhfwAAAABJRU5ErkJggg==','base64'),'image/png','sample.png');
    const partial=await waitSource(fragment.id,'partial');
    const visual=await waitSource(image.id,'awaiting_visual');
    assert.equal(partial.source.errorCode,'LAYOUT_REVIEW_REQUIRED');
    assert(partial.blocks.some(b=>b.text.includes(partialText)));
    assert.equal(visual.source.errorCode,'VISUAL_PROVIDER_REQUIRED');
    assert.equal(visual.blocks.length,0);
    await ui.tap('刷新');
    await ui.waitFor(visualTitle);
    await ui.fill(0,1,marker+'Fragment');
    await ui.tap('搜索资料');
    await ui.waitFor('检索方式：关键词');
    await ui.waitFor('尚未配置 Embedding');
    await ui.waitFor(partialTitle);
    await ui.capture('knowledge-search-lexical');
    const result=await api('/knowledge/search?'+new URLSearchParams({q:marker+'Fragment',competitionKey:textSource.competitionKey}));
    assert.equal(result.mode,'lexical');
    assert(result.items.some(hit=>hit.sourceId===fragment.id&&hit.text.includes(partialText)));
    assert(!result.items.some(hit=>hit.sourceId===image.id));
    await ui.tap(partialTitle);
    await ui.waitFor('部分文字可检索');
    await ui.waitFor('仍需复核');
    await ui.scrollTo(partialText);
    await ui.capture('knowledge-partial-source');
    ui.adb('shell','input','keyevent','KEYCODE_BACK');
    await ui.waitFor('录入规则/笔记');
    await ui.scrollTo(visualTitle);
    await ui.tap(visualTitle);
    await ui.waitFor('待识别复核');
    await ui.waitFor('暂未提取到可靠文字');
    await ui.tap('刷新资料状态');
    await ui.waitFor('暂未提取到可靠文字');
    await ui.capture('knowledge-visual-source');
    ui.adb('shell','input','keyevent','KEYCODE_BACK');
    const currentKnowledge=await api('/knowledge');
    assert(currentKnowledge.items.some(s=>s.id===textSource.id&&s.status==='ready'));
    assert(currentKnowledge.items.some(s=>s.id===fragment.id&&s.status==='partial'));
    assert(currentKnowledge.items.some(s=>s.id===image.id&&s.status==='awaiting_visual'));
    assert(initialKnowledge.items.every(s=>currentKnowledge.items.some(c=>c.id===s.id)));
    assert.deepEqual(await api('/plans'),before,'Materials retrieval must not change saved layouts or rule snapshots');
    await writeFile(path.join(artifactDir,'knowledge-status-evidence.json'),JSON.stringify({textDetail,partial,visual,result,cloudPlansUnchanged:true},null,2));
  });

  await check('native material search isolates competition scopes and invalidates stale results',async()=>{
    const before=await api('/plans');
    await ui.scrollTo('录入规则/笔记','down');
    const current=(await ui.waitFor('当前比赛：')).find(n=>n.text.startsWith('当前比赛：')).text.slice('当前比赛：'.length);
    const profiles=(await api('/rule-profiles')).items;
    const a=profiles.find(p=>p.displayName===current);
    assert(a,'Current scope must be an actual rule profile');
    const b=profiles.find(p=>p.season!==a.season&&p.level===a.level&&p.discipline===a.discipline&&p.segment===a.segment);
    assert(b,'Independent alternate season fixture is required');
    const marker='ScopeMemo'+Date.now();
    async function add(suffix,scope) {
      const title=marker+'-'+suffix;
      const body=marker+' '+suffix+' source text';
      const response=await fetch(apiBase+'/knowledge/text',{method:'POST',
        headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
        body:JSON.stringify({title,text:body,competitionKey:scope,requestId:testName+'-'+title})});
      assert(response.ok,'Scope fixture HTTP '+response.status);
      const source=await response.json();
      assert.equal(source.competitionKey??null,scope);
      return {source,body};
    }
    const first=await add('Alpha',a.displayName);
    const second=await add('Bravo',b.displayName);
    const common=await add('Common',null);
    await ui.scrollTo('刷新');
    await ui.tap('刷新');
    await ui.scrollTo('搜索资料','down');
    async function setQuery(value) {
      await ui.scrollTo('搜索资料','down');
      const nodes=await ui.read();
      const field=nodes.find(n=>n.type.endsWith('EditText')&&n.enabled);
      assert(field,'Search field missing');
      if(field.text===value)return;
      if(nodes.some(n=>n.label==='清空检索词')) {
        await ui.tap('清空检索词');
        const cleared=await ui.waitFor('在已上传资料中检索条款…');
        assert(!cleared.some(n=>n.text.startsWith('检索方式：')||n.text.startsWith('本次命中：')||n.label==='清空检索词'));
      }
      await ui.fill(0,1,value);
      const actual=(await ui.read()).find(n=>n.type.endsWith('EditText')&&n.enabled);
      assert.equal(actual?.text,value);
    }
    async function requireFresh(phase) {
      await ui.scrollTo('搜索资料','down');
      const nodes=await ui.waitFor('请按当前比赛重新搜索。');
      assert(!nodes.some(n=>n.text.startsWith('检索方式：')||n.text.startsWith('本次命中：')),phase+' retains old search state');
      await ui.capture('knowledge-scope-'+phase);
    }
    async function search(scope,own,other,phase) {
      await ui.scrollTo('搜索资料','down');
      await setQuery(marker);
      await ui.tap('搜索资料');
      await ui.waitFor('本次命中：2 条');
      const result=await api('/knowledge/search?'+new URLSearchParams({q:marker,competitionKey:scope}));
      assert.equal(result.mode,'lexical');
      assert.deepEqual(result.items.map(hit=>hit.sourceId).sort(),[own.source.id,common.source.id].sort());
      assert(!result.items.some(hit=>hit.sourceId===other.source.id));
      // Only actual result cards show these bodies; the all-material list contains titles/status/scope, not body text.
      await ui.scrollTo(own.body);
      await ui.capture('knowledge-scope-'+phase+'-own');
      await ui.scrollTo('搜索资料','down');
      await ui.scrollTo(common.body);
      await ui.capture('knowledge-scope-'+phase+'-general');
      await ui.scrollTo('搜索资料','down');
      return result;
    }
    const resultA=await search(a.displayName,first,second,'a');
    await setQuery(marker+'Edited');
    await requireFresh('edited');
    await setQuery(marker);
    await requireFresh('query-return');
    // Search A again before switching so that a real result is actively displayed.
    await ui.tap('搜索资料');
    await ui.waitFor('本次命中：2 条');
    async function switchTo(p) {
      await ui.tap('切换规则');
      await ui.waitFor('选择赛季与比赛规则');
      await ui.tap(p.season);
      await ui.waitFor(p.displayName);
      await ui.tap('应用此规则');
      await ui.waitFor('当前比赛：'+p.displayName);
    }
    await switchTo(b);
    await requireFresh('switched');
    const resultB=await search(b.displayName,second,first,'b');
    await switchTo(a);
    await requireFresh('scope-return');
    const resultAReturn=await search(a.displayName,first,second,'a-return');
    await ui.scrollTo('刷新');
    await ui.tap('刷新');
    await requireFresh('refreshed');
    assert.deepEqual(await api('/plans'),before,'Scope and material search must not change cloud plans');
    await writeFile(path.join(artifactDir,'knowledge-scope-evidence.json'),JSON.stringify({
      scopes:[a.displayName,b.displayName],fixtures:[first,second,common],resultA,resultB,resultAReturn,
      queryEditAndReturnInvalidated:true,scopeSwitchAndReturnInvalidated:true,explicitRefreshInvalidated:true,cloudPlansUnchanged:true
    },null,2));
  });

} catch(error) { console.error(error.stack); process.exitCode=1; }
finally {
  report.finishedAt=new Date().toISOString();
  await writeFile(path.join(artifactDir,'smoke-report.json'),JSON.stringify(report,null,2));
}
