import test from 'node:test';
import assert from 'node:assert/strict';
import { parseUiDump, readFreshUiDump, visibleRowOrder, dialogScrollGesture, enabledActionVisible, documentTarget } from './native-ui.mjs';
test('parses active app accessibility nodes and escaped text, excluding non-app/empty bounds',()=>{
  const xml='<hierarchy><node text="A&amp;B" content-desc="编辑&#x32;" class="android.widget.EditText" enabled="true" clickable="true" focused="true" package="com.skatingcoach.android.aurora" bounds="[10,20][110,120]"/><node text="system" package="com.android.systemui" bounds="[0,0][100,100]"/><node text="hidden" package="com.skatingcoach.android.aurora" bounds="[0,0][0,0]"/></hierarchy>';
  assert.deepEqual(parseUiDump(xml),[{text:'A&B',label:'编辑2',type:'android.widget.EditText',enabled:true,clickable:true,focused:true,coordinates:{x:10,y:20,width:100,height:100}}]);
});

test('identifies one visual order, rejecting ambiguous and zero-size evidence',()=>{
  const n=(text,y,width=20)=>({text,coordinates:{x:0,y,width,height:15}});
  const codes=['3S+2T','2A'];
  assert.deepEqual(visibleRowOrder([n('3S+2T',55),n('2A',10),n('2A',5,0)],codes),['2A','3S+2T']);
  assert.equal(visibleRowOrder([n('3S+2T',55)],codes),null);
  assert.equal(visibleRowOrder([n('3S+2T',55),n('2A',10),n('2A',30)],codes),null);
  assert.equal(visibleRowOrder([n('3S+2T',55),n('2A',55)],codes),null);
});

test('dialog scroll stays inside the observed viewport despite footer padding', () => {
  // API 36 failure hierarchy from 51224338296.
  const nodes = [
    {text:'按明确偏好试排', type:'android.widget.TextView', coordinates:{x:183,y:199,width:329,height:69}},
    {text:'', type:'android.widget.ScrollView', coordinates:{x:183,y:310,width:714,height:1712}},
    {text:'计算试排', type:'android.widget.TextView', coordinates:{x:729,y:2124,width:136,height:49}},
  ];
  const down = dialogScrollGesture(nodes,'按明确偏好试排','计算试排');
  assert.deepEqual(down,[540,1714,540,618]);
  assert.deepEqual(dialogScrollGesture(nodes,'按明确偏好试排','计算试排','up'),[540,618,540,1714]);
  assert.equal(dialogScrollGesture(nodes.filter(n=>n.type!=='android.widget.ScrollView'),'按明确偏好试排','计算试排'),null);
  assert.equal(dialogScrollGesture([...nodes,nodes[1]],'按明确偏好试排','计算试排'),null);
});

test('write acknowledgement requires enabled actual control, not merely visible text', () => {
  const text = {text:'保存预案', enabled:true, clickable:false, coordinates:{x:50,y:90,width:80,height:40}};
  const parent = {text:'', enabled:false, clickable:true, coordinates:{x:30,y:80,width:150,height:60}};
  assert.equal(enabledActionVisible([text,parent],'保存预案'),false);
  assert.equal(enabledActionVisible([text,{...parent,enabled:true}],'保存预案'),true);
  assert.equal(enabledActionVisible([text],'保存预案'),false);
  assert.equal(enabledActionVisible([text,{...parent,enabled:true,coordinates:{x:200,y:80,width:150,height:60}}],'保存预案'),false);
});


test('document picker parsing allows only explicitly named system package',()=>{
  const xml='<hierarchy><node text="Save" package="com.android.documentsui" bounds="[1,1][10,10]"/><node text="Save" package="other" bounds="[1,1][10,10]"/></hierarchy>';
  assert.equal(parseUiDump(xml).length,0);
  const nodes=parseUiDump(xml,['com.android.documentsui']);
  assert.equal(nodes.length,1);
  assert.equal(nodes[0].text,'Save');
});


test('SAF Save matches exact uppercased API 36 button rather than arbitrary text',()=>{
  const xml='<hierarchy><node text="SAVE" package="com.android.documentsui" class="android.widget.Button" enabled="true" clickable="true" bounds="[812,2163][1043,2259]"/><node text="Save as" package="com.android.documentsui" class="android.widget.Button" enabled="true" clickable="true" bounds="[0,1][10,10]"/></hierarchy>';
  const nodes=parseUiDump(xml,['com.android.documentsui']);
  assert.equal(documentTarget(nodes,'Save').text,'SAVE');
  assert.equal(documentTarget([{...nodes[0],enabled:false}],'Save'),null);
  assert.equal(documentTarget([{...nodes[0],text:'Save as'}],'Save'),null);
  assert.equal(documentTarget([{...nodes[0],text:'skating-main-draft'}],'skating-main-draft.json',true).text,'skating-main-draft');
});

test('recovers transient null-root missing file with a fresh hierarchy, never stale data',async()=>{
  const actions=[];
  const xml='<hierarchy><node text="verified" package="com.skatingcoach.android.aurora" bounds="[10,20][110,120]"/></hierarchy>';
  let attempt=0;
  const adb=(...args)=>{
    actions.push(args);
    if(args[1]==='rm'){attempt++;return '';}
    if(args[1]==='uiautomator')return '';
    assert.equal(args[1],'cat');
    if(attempt===1)throw new Error('cat: /data/local/tmp/skating-ui.xml: No such file or directory');
    if(attempt===2)return '<hierarchy>';
    return xml;
  };
  const result=await readFreshUiDump(adb,undefined,async()=>{});
  assert.equal(result[0].text,'verified');
  assert.deepEqual(actions.map(a=>a[1]),['rm','uiautomator','cat','rm','uiautomator','cat','rm','uiautomator','cat']);
});
test('fails closed after three missing trees and does not retry unrelated errors',async()=>{
  let copies=0;
  const adb=(...args)=>{
    if(args[1]==='rm')copies++;
    if(args[1]==='cat')return '<hierarchy></hierarchy>';
    return '';
  };
  await assert.rejects(readFreshUiDump(adb,undefined,async()=>{}), /Missing actual Android UI tree/);
  assert.equal(copies,3);
  copies=0;
  await assert.rejects(readFreshUiDump((...args)=>{
    if(args[1]==='rm'){copies++;return '';}
    throw new Error('device unauthorized');
  },undefined,async()=>{}), /device unauthorized/);
  assert.equal(copies,1);
});
