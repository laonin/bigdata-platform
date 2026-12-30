import {test} from 'node:test';
import assert from 'node:assert/strict';
import {binaryKeyHex,visibleColumns} from '../src/pages/explorer/hbaseDisplay.ts';

test('literal keys never use the binary view, even if they look escaped',()=>{
  const key='a\\x00\\xFF';
  assert.equal(binaryKeyHex(key,false),undefined);
  assert.equal(binaryKeyHex(key,true),'61 00 FF');
});
test('all 256 octets in HBase 2.6.2 canonical display notation',()=>{
  const values=Array.from({length:256},(_,i)=>i);
  const hex=n=>n.toString(16).padStart(2,'0').toUpperCase();
  const display=values.map(v=>v>=32&&v<=126&&v!==92?String.fromCharCode(v):'\\x'+hex(v)).join('');
  assert.equal(binaryKeyHex(display,true),values.map(hex).join(' '));
});
test('ambiguous, lossy and truncated strings decline conversion',()=>{
  for(const value of ['', 'abc','\\x','\\x01\\x','\\x01\\x4f','\\x41','a\\x01�','\\x00…(truncated)','a\\xFF\n','庫','a\u0000']){
    assert.equal(binaryKeyHex(value,true),undefined);
  }
});
test('family filtering uses the exact prefix before the first colon',()=>{
  const fields=['f:','f:a:b','foo:a','feed:k'];
  assert.deepEqual(visibleColumns(fields,'f'),['f:','f:a:b']);
  assert.deepEqual(visibleColumns(fields,'absent'),[]);
  assert.deepEqual(visibleColumns(fields,''),fields);
});
