import assert from 'node:assert/strict';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const outDir = path.join(root, 'tmp/agentic-live');
const base = process.env.LIVE_API_BASE || 'http://127.0.0.1:8085/api/v1';

await mkdir(outDir, { recursive: true });

let token = (process.env.LIVE_API_TOKEN || '').trim();
async function api(method, endpoint, body) {
  const res = await fetch(base + endpoint, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      'Content-Type': 'application/json',
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(45_000),
  });
  const text = await res.text();
  if (!res.ok) {
    throw new Error(`${method} ${endpoint} -> HTTP ${res.status}: ${text}`);
  }
  return text ? JSON.parse(text) : null;
}

const report = { startedAt: new Date().toISOString(), base, checks: [] };

async function runCheck(name, fn) {
  const t0 = Date.now();
  try {
    const details = await fn();
    const sec = ((Date.now() - t0) / 1000).toFixed(2);
    console.log(`PASS [${sec}s] ${name}`);
    report.checks.push({ name, status: 'passed', seconds: Number(sec), details });
  } catch (err) {
    const sec = ((Date.now() - t0) / 1000).toFixed(2);
    console.error(`FAIL [${sec}s] ${name}: ${err.message}`);
    report.checks.push({ name, status: 'failed', seconds: Number(sec), error: err.message });
    process.exitCode = 1;
  }
}

try {
  const health = await api('GET', '/health');
  assert.equal(health.status, 'UP');
  assert.equal(health.modelConfigured, true, 'Cloud LLM must be configured');

  if (!token) {
    const dev = await api('POST', '/dev/session', {});
    token = dev.token;
  } else {
    const me = await api('GET', '/me');
    assert.ok(me.athleteId, 'Remote API token must authenticate');
  }

  await runCheck('1. Agent-Native Competition Encyclopedia search, champions & executable RuleSet', async () => {
    const all = await api('GET', '/competitions?limit=25');
    assert(all.matchedCount >= 20, `Expected >=20 competitions, got ${all.matchedCount}`);
    const worlds = await api('GET', `/competitions?q=${encodeURIComponent('世锦赛女单自由滑')}`);
    assert(worlds.items.length > 0, 'Worlds Women FS must match');
    const detail = await api('GET', `/competitions/${encodeURIComponent(worlds.items[0].key)}`);
    assert(detail.historicalEditions.length > 0, 'Must include historical editions & champions');
    assert(detail.referenceLayouts.length > 0, 'Must include benchmark reference layouts');
    assert(detail.executableRuleSet, 'Must build executable RuleSet');
    return {
      totalCompetitions: all.matchedCount,
      topMatch: detail.name,
      sampleChampion: worlds.items[0].championPreview,
      referenceLayouts: detail.referenceLayouts.length,
    };
  });

  await runCheck('2. Agent-Native Coaching Library hybrid BGE + tag search & drill-down', async () => {
    const lib = await api('GET', `/knowledge/library?q=${encodeURIComponent('3S+3T 后半程疲劳 漏接')}&jumpTag=${encodeURIComponent('3S+3T')}&limit=8`);
    assert(lib.totalAvailableEntries >= 150, `Expected >=150 library entries, got ${lib.totalAvailableEntries}`);
    assert(lib.items.length >= 3, 'Expected rich matching library entries');
    const full = await api('GET', `/knowledge/library/${encodeURIComponent(lib.items[0].id)}`);
    assert(full.content && full.content.length > 50, 'Full coaching article content should be readable');
    return {
      totalEntries: lib.totalAvailableEntries,
      mode: lib.mode,
      topHit: `${full.id}: ${full.title}`,
    };
  });

  let savedMainPlan = null;
  const session = await api('POST', '/sessions', {});

  await runCheck('3. Multi-turn Coaching Agent loop produces tailored, rule-scored layout with live progress', async () => {
    const selection = {
      selectedSingles: ['1A', '2A', '2T', '2S', '2Lo', '2F', '2Lz', '3S', '3T'],
      selectedCombinations: ['3S+3T', '3S+2T', '2A+2T', '2Lz+2T'],
      selectedSequences: ['2A+1Eu+2S'],
      globallyExcludedJumps: ['3Lz', '3F', '4T'],
    };
    const prompt = '我准备参加成年女单自由滑测试赛。开场前60秒腿脚很有劲，3S+3T成功率高；但120秒进入后半程后小腿容易酸沉，连跳如果放太晚容易漏接。我希望明年能练出3A，现在还不会。请结合赛事规则和教练经验，帮我定制2套各6组跳跃的自由滑编排（标注计划秒数），并解释体能与加成的取舍。';
    let run = await api('POST', '/recommendations', {
      requestId: `agentic-main-${Date.now()}`,
      sessionId: session.id,
      prompt,
      competitionKey: '世界花样滑冰锦标赛 · 成年女单自由滑',
      selection,
    });

    const observedStages = new Set();
    const tStart = Date.now();
    while (['QUEUED', 'RUNNING'].includes(run.status) && Date.now() - tStart < 300_000) {
      if (run.progress?.stageLabel) observedStages.add(run.progress.stageLabel);
      await new Promise(r => setTimeout(r, 1000));
      run = await api('GET', `/recommendations/${run.id}`);
    }
    await writeFile(path.join(outDir, 'main-recommendation.json'), JSON.stringify(run, null, 2));
    assert.equal(run.status, 'SUCCEEDED', `Expected SUCCEEDED, got ${run.status} (${run.errorCode})`);
    assert(run.result.candidates.length >= 1, 'Must produce at least 1 valid candidate');

    for (const cand of run.result.candidates) {
      assert(!cand.evaluation.hasViolations, `Candidate ${cand.title} has violations`);
      const allJumps = cand.body.elements.flatMap(e => e.jumps);
      assert(!allJumps.includes('3A'), 'Goal jump 3A must never be scheduled as mastered');
      assert(!allJumps.includes('3Lz'), 'Excluded jump 3Lz must not appear');
    }

    const chosen = run.result.candidates[0];
    savedMainPlan = await api('POST', '/plans', {
      title: `Agent定制-${Date.now()}`,
      kind: 'MAIN',
      body: chosen.body,
    });

    return {
      model: run.result.model,
      elapsedMs: run.result.agentSummary?.totalDurationMs,
      llmTurns: run.result.agentSummary?.llmTurns,
      toolCalls: run.result.agentSummary?.toolCallCount,
      observedStages: [...observedStages],
      candidateTitles: run.result.candidates.map(c => `${c.title} (BV=${c.evaluation?.evaluatedTotal ?? c.evaluation?.knownSubtotal})`),
    };
  });

  await runCheck('4. Agentic Plan-B Recovery preserves frozen prefix and relocates missed combo', async () => {
    assert(savedMainPlan, 'Main plan required');
    const firstEl = savedMainPlan.body.elements[0];
    const prefix = [{
      id: firstEl.id,
      type: 'SINGLE',
      jumps: [firstEl.jumps[0]],
      plannedStartSeconds: firstEl.plannedStartSeconds ?? 20,
    }];
    const selection = savedMainPlan.body.selection;
    let recRun = await api('POST', '/recommendations', {
      requestId: `agentic-rec-${Date.now()}`,
      sessionId: session.id,
      planId: savedMainPlan.id,
      competitionKey: '世界花样滑冰锦标赛 · 成年女单自由滑',
      completedPrefix: prefix,
      selection,
      prompt: `第一组原计划 ${firstEl.jumps.join('+')} 落冰重心略前倾，只完成了单跳 ${firstEl.jumps[0]}，没有接上第二跳。请保持第1组已发生动作不变，结合体能为我定制后续补救预案。`,
    });

    const tStart = Date.now();
    while (['QUEUED', 'RUNNING'].includes(recRun.status) && Date.now() - tStart < 300_000) {
      await new Promise(r => setTimeout(r, 1000));
      recRun = await api('GET', `/recommendations/${recRun.id}`);
    }
    await writeFile(path.join(outDir, 'recovery-recommendation.json'), JSON.stringify(recRun, null, 2));
    assert.equal(recRun.status, 'SUCCEEDED', `Recovery failed: ${recRun.errorCode}`);
    const recCand = recRun.result.candidates[0];
    assert.equal(recCand.kind, 'RECOVERY');
    assert.deepEqual(recCand.body.elements[0].jumps, prefix[0].jumps, 'Frozen prefix jumps preserved');
    assert(!recCand.evaluation.hasViolations, 'Recovery plan passes server evaluation');
    return {
      recoveryTitle: recCand.title,
      elements: recCand.body.elements.map(e => `${e.jumps.join('+')}@${e.plannedStartSeconds ?? '?'}s`),
      evaluatedTotal: recCand.evaluation.evaluatedTotal ?? recCand.evaluation.knownSubtotal,
    };
  });
} finally {
  report.finishedAt = new Date().toISOString();
  await writeFile(path.join(outDir, 'agentic-report.json'), JSON.stringify(report, null, 2));
}
