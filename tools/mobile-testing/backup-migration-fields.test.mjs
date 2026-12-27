import test from 'node:test';
import assert from 'node:assert/strict';
import {validatePersistedFields} from './backup-migration-fields.mjs';

const file={
  title:'CrossVersionMain',competition:'2026/27 ISU · 成年女单 · 自由滑',situation:'Synthetic main migration',
  ruleProfileId:'isu-2026-27-senior-women-fs',secondHalfStartIndex:1,
  singles:['1A','2Lo','3Lz'],excludedDefaults:['1F','2F'],combinations:[],excludedCombinationDefaults:[],
  sequences:[],excludedJumps:[],rows:[
    {type:'SINGLE',jumps:['3Lz'],plannedStartSeconds:20},
    {type:'SINGLE',jumps:['1A'],plannedStartSeconds:150},
    {type:'SINGLE',jumps:['2F'],plannedStartSeconds:180},
  ],
};
const draft={title:file.title,situation:file.situation,secondHalfStartIndex:1,
  selectedSingles:['2Lo','3Lz','1A'],excludedDefaults:['2F','1F'],elements:file.rows.map((r,i)=>({...r,id:'row-'+i}))};
test('recognizes actual documented omitted Kotlin defaults without copying from backup',()=>{
  assert.deepEqual(validatePersistedFields(draft,file),file);
  assert.throws(()=>validatePersistedFields(draft,{...file,competition:'Different competition'}),/competition/);
  assert.throws(()=>validatePersistedFields(draft,{...file,ruleProfileId:'isu-2025-26-senior-women-fs'}),/ruleProfileId/);
});
test('explicit null or wrong persisted value, missing nondefault fields, rows or selected actions fail',()=>{
  for(const [key,value] of [['competition',null],['ruleProfileId','different'],['title','wrong'],['secondHalfStartIndex',0],['selectedSingles',[]],['excludedDefaults',null]]) {
    assert.throws(()=>validatePersistedFields({...draft,[key]:value},file));
  }
  const missing={...draft}; delete missing.situation;
  assert.throws(()=>validatePersistedFields(missing,file),/situation/);
  assert.throws(()=>validatePersistedFields({...draft,elements:draft.elements.slice(0,2)},file));
  assert.throws(()=>validatePersistedFields({...draft,elements:draft.elements.map((r,i)=>i===2?{...r,plannedStartSeconds:181}:r)},file));
  assert.throws(()=>validatePersistedFields({...draft,elements:draft.elements.map((r,i)=>i===2?{...r,jumps:['2Lo']}:r)},file));
});
