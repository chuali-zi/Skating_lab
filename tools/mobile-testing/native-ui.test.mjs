import test from 'node:test';
import assert from 'node:assert/strict';
import { parseUiDump } from './native-ui.mjs';
test('parses active app accessibility nodes and escaped text, excluding non-app/empty bounds',()=>{
  const xml='<hierarchy><node text="A&amp;B" content-desc="编辑&#x32;" class="android.widget.EditText" enabled="true" clickable="true" focused="true" package="com.skatingcoach.android" bounds="[10,20][110,120]"/><node text="system" package="com.android.systemui" bounds="[0,0][100,100]"/><node text="hidden" package="com.skatingcoach.android" bounds="[0,0][0,0]"/></hierarchy>';
  assert.deepEqual(parseUiDump(xml),[{text:'A&B',label:'编辑2',type:'android.widget.EditText',enabled:true,clickable:true,focused:true,coordinates:{x:10,y:20,width:100,height:100}}]);
});
