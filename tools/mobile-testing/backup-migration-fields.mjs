import assert from 'node:assert/strict';

// LocalDraft is serialized with Kotlin Json's default encodeDefaults=false and
// explicitNulls=false. This fixed map is the schema from the two tested builds,
// not values copied from the backup under test. Only absent documented defaults
// may be filled. An explicit wrong value (including null) must still fail.
const defaults={
  title:'我的编排',competition:'2026/27 ISU · 成年女单 · 自由滑',situation:'',
  ruleProfileId:'isu-2026-27-senior-women-fs',secondHalfStartIndex:null,
  selectedSingles:[],excludedDefaults:[],selectedCombinations:[],excludedCombinationDefaults:[],
  selectedSequences:[],globallyExcludedJumps:[],
};
const stored=(draft,key)=>Object.hasOwn(draft,key)?draft[key]:defaults[key];
export function validatePersistedFields(draft,file) {
  const fields={};
  for(const field of ['title','competition','situation','ruleProfileId','secondHalfStartIndex']) {
    fields[field]=stored(draft,field);
    assert.equal(fields[field],file[field],field);
  }
  for(const [dst,src] of Object.entries({selectedSingles:'singles',excludedDefaults:'excludedDefaults',
    selectedCombinations:'combinations',excludedCombinationDefaults:'excludedCombinationDefaults',
    selectedSequences:'sequences',globallyExcludedJumps:'excludedJumps'})) {
    const value=stored(draft,dst);
    assert(Array.isArray(value),dst+' must be a list');
    fields[src]=[...value].sort();
    assert.deepEqual(fields[src],file[src],dst);
  }
  assert(Array.isArray(draft.elements),'Missing actual persisted rows');
  fields.rows=draft.elements.map(({type,jumps,plannedStartSeconds})=>({type,jumps,plannedStartSeconds:plannedStartSeconds??null}));
  assert.deepEqual(fields.rows,file.rows);
  return fields;
}
