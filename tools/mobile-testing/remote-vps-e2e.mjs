import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { artifactDir } from './mobile.mjs';
import { deviceUi } from './ui.mjs';

const origin = (process.env.REMOTE_ORIGIN || 'https://chuali.xyz').replace(/\/+$/, '');
const apiBase = `${origin}/api/v1`;
const token = (process.env.LIVE_API_TOKEN || '').trim();
assert(token.length >= 24, 'LIVE_API_TOKEN is required to test remote HTTPS VPS from Android Emulator');

const ui = await deviceUi();
const capture = name => ui.capture(name, { mcpScreenshot: false });
const tag = `VPS-${Date.now().toString().slice(-6)}`;
const mainTitle = `世青赛远端实测-${tag}`;
const report = { startedAt: new Date().toISOString(), origin, tag, checks: [] };

async function runStep(label, fn) {
  const t0 = Date.now();
  try {
    const details = await fn();
    const seconds = Number(((Date.now() - t0) / 1000).toFixed(2));
    report.checks.push({ name: label, status: 'passed', seconds, details });
    console.log(`PASS [${seconds}s] ${label}`);
  } catch (err) {
    const seconds = Number(((Date.now() - t0) / 1000).toFixed(2));
    report.checks.push({ name: label, status: 'failed', seconds, error: err.message });
    await capture('vps-e2e-failure').catch(() => {});
    console.error(`FAIL [${seconds}s] ${label}: ${err.message}`);
    throw err;
  }
}

async function waitAgentResult(stageName, screenshotPrefix) {
  await new Promise(resolve => setTimeout(resolve, 1200));
  const started = Date.now();
  const deadline = started + 240_000;
  let capturedProgress = false;
  const seenTraces = [];

  while (Date.now() < deadline) {
    const screen = await ui.read();
    if (screen.some(e => e.text === '关闭提示' || e.label === '关闭提示')) {
      const errTexts = screen.map(e => e.text).filter(Boolean).join(' | ');
      throw new Error(`Android error banner during ${stageName}: ${errTexts}`);
    }
    for (const el of screen) {
      if (el.text && (el.text.startsWith('正在') || el.text.includes('沙箱') || el.text.includes('检索') || el.text.includes('读取') || el.text.includes('核对'))) {
        if (!seenTraces.includes(el.text)) seenTraces.push(el.text);
        if (!capturedProgress && (el.text.includes('沙箱') || el.text.includes('检索') || el.text.includes('读取'))) {
          await capture(`${screenshotPrefix}-progress`);
          capturedProgress = true;
        }
      }
    }

    const onPlanScreen = screen.some(e =>
      e.text === '主编排与失误预案' || e.text === '保存主编排' || e.text === '保存失误预案' || e.text === '追加后续动作'
    );
    const busy = screen.some(e => e.text?.startsWith('正在'));
    if (onPlanScreen && !busy) {
      return { elapsedSeconds: Number(((Date.now() - started) / 1000).toFixed(2)), seenTraces };
    }
    if (!busy && !onPlanScreen) {
      await new Promise(resolve => setTimeout(resolve, 800));
      const recheck = await ui.read();
      if (recheck.some(e => e.text === '主编排与失误预案')) continue;
      if (recheck.some(e => e.text?.startsWith('正在'))) continue;
      const resumeBtn = recheck.find(e => e.text === '查看最近一次分析');
      if (resumeBtn) {
        await ui.tap('查看最近一次分析');
      }
    }
    await new Promise(resolve => setTimeout(resolve, 1200));
  }
  throw new Error(`Timed out waiting for ${stageName} coaching result from remote VPS`);
}

const headers = { Authorization: `Bearer ${token}` };

try {
  // Ensure zero localhost port forwarding is active
  ui.adb('reverse', '--remove-all');

  await runStep('1. Connect Android 16 Emulator to Beijing VPS over public HTTPS (https://chuali.xyz)', async () => {
    const initial = await ui.read().catch(() => []);
    if (initial.some(e => e.text === 'Wait')) {
      await ui.tap('Wait').catch(() => {});
      await new Promise(resolve => setTimeout(resolve, 1500));
    }
    await ui.call('mobile_terminate_app', { packageName: 'com.skatingcoach.android' });
    await ui.call('mobile_launch_app', { packageName: 'com.skatingcoach.android' });
    ui.adb('shell', 'am', 'start', '-n', 'com.skatingcoach.android/.MainActivity');
    await ui.waitFor('连接服务', 20_000);
    await ui.tap('连接服务', { last: true });
    await ui.fill('服务地址', origin);
    await ui.fill('访问凭据', token);
    await ui.tap('连接');
    await ui.waitFor('已连接', 20_000);
    await capture('vps-e2e-1-connected');
    return { connectedTo: origin };
  });

  await runStep('2. Select ISU World Junior Women FS competition chip & generate tailored Main Plan via Beijing GLM-5.3 Agent', async () => {
    await ui.find('说说你的状态与想法');
    await ui.fill(
      '说说你的状态与想法',
      `${tag} 备战世青赛女单自由滑：目前2A、3Lz、3F、3Lo、3S、2T稳定，连跳3Lz+2T与3S+2T稳定；右脚踝刚恢复不想连跳接3Lo，110秒后体能下降明显。请给出两套取舍不同的跳跃编排。`
    );
    const compChip = '世界青年花样滑冰锦标赛 · 青年女单自由滑';
    await ui.find(compChip);
    await ui.tap(compChip);
    await new Promise(resolve => setTimeout(resolve, 1200));

    await ui.find('结合我的情况生成编排');
    await ui.tap('结合我的情况生成编排');

    const res = await waitAgentResult('main', 'vps-e2e-2-main');
    await ui.find('建议依据', 'down', 15);
    await capture('vps-e2e-3-main-result');

    await ui.find('使用这份方案', 'up', 15);
    const screen = await ui.read();
    const bvBadges = screen.map(e => e.text).filter(t => t && /^BV \d+\.\d{2}$/.test(t));
    assert(bvBadges.length >= 1, `Expected deterministic BV badge on candidate card, screen texts: ${screen.map(e => e.text).filter(Boolean).join(' / ')}`);
    await capture('vps-e2e-3b-main-candidates');
    return { ...res, bvBadges };
  });

  await runStep('3. Apply candidate, edit title, and save Main Plan to Beijing PostgreSQL', async () => {
    await ui.find('使用这份方案', 'up', 15);
    await ui.tap('使用这份方案');
    await ui.find('方案名称', 'down', 35);
    await ui.fill('方案名称', mainTitle);
    await ui.find('保存主编排', 'up', 45);
    await ui.tap('保存主编排');
    await ui.waitFor('方案已保存', 20_000);
    await capture('vps-e2e-4-main-saved');

    const plans = await (await fetch(`${apiBase}/plans`, { headers })).json();
    const saved = plans.find(p => p.title === mainTitle && p.kind === 'MAIN');
    assert(saved, 'Saved main plan must exist on remote Beijing VPS database');
    assert(saved.body.elements.length >= 5, `Expected full program elements, got ${saved.body.elements.length}`);
    return { planId: saved.id, elementCount: saved.body.elements.length, title: saved.title };
  });

  await runStep('4. Trigger default combo failure -> run Agentic Plan-B Recovery -> save Recovery Plan to Beijing VPS', async () => {
    await ui.find('准备失误预案', 'up', 35);
    await ui.tap('准备失误预案');
    await new Promise(resolve => setTimeout(resolve, 1500));

    // If ScenarioDialog popped up (in case default-failure needed manual confirm), confirm it
    const screen1 = await ui.read();
    if (screen1.some(e => e.text === '建立预案')) {
      await ui.tap('建立预案');
      await new Promise(resolve => setTimeout(resolve, 1000));
    }

    await ui.find('分析后续安排', 'up', 40);
    await ui.tap('分析后续安排');
    const recRes = await waitAgentResult('recovery', 'vps-e2e-5-recovery');

    await ui.find('使用这份预案', 'down', 30).catch(() => ui.find('使用这份预案', 'up', 30));
    await capture('vps-e2e-5b-recovery-candidates');
    await ui.tap('使用这份预案');

    await ui.find('已完成 · 固定', 'down', 35).catch(() => ui.find('已完成 · 固定', 'up', 25));
    await capture('vps-e2e-5c-recovery-frozen');

    await ui.find('保存失误预案', 'up', 45);
    await ui.tap('保存失误预案');
    await ui.waitFor('方案已保存', 20_000);
    await capture('vps-e2e-6-recovery-saved');

    const plans = await (await fetch(`${apiBase}/plans`, { headers })).json();
    const savedRec = plans.find(p => p.title === `${mainTitle} · 失误预案` && p.kind === 'RECOVERY');
    assert(savedRec, 'Saved recovery plan must exist on remote Beijing VPS database');
    assert(savedRec.body.completedPrefix.length >= 1, 'Completed prefix must be preserved');
    return { ...recRes, recoveryPlanId: savedRec.id, frozenCount: savedRec.body.completedPrefix.length };
  });

  await runStep('5. Verify Knowledge Tab & Extracted Athlete Memory Tab synced from Beijing VPS', async () => {
    await ui.tap('档案');
    await ui.waitFor('系统记住了什么', 10_000);
    await new Promise(resolve => setTimeout(resolve, 800));
    await capture('vps-e2e-7-memory');

    const memEnv = await (await fetch(`${apiBase}/memory`, { headers })).json();
    assert(memEnv.items.length >= 1, 'Athlete memory items must be persisted on Beijing VPS');

    await ui.tap('资料');
    await ui.waitFor('比赛与训练资料', 10_000);
    await ui.find('从资料里查找', 'up', 20);
    await ui.fill('从资料里查找', '后半程体能');
    await ui.tap('搜索资料');
    await new Promise(resolve => setTimeout(resolve, 2500));
    await capture('vps-e2e-8-knowledge');
    return { memoryCount: memEnv.items.length };
  });

  report.completedAt = new Date().toISOString();
  await writeFile(path.join(artifactDir, 'remote-vps-e2e-report.json'), JSON.stringify(report, null, 2));
  console.log('ALL REMOTE VPS EMULATOR CHECKS PASSED');
} finally {
  await ui.close();
}
