import {test} from 'node:test';
import assert from 'node:assert/strict';
import {bdpApi,isAbortError} from '../src/api/client.ts';

const response=(version,status=200)=>Response.json(status===200
  ? {success:true,data:version?[{version}]:[]}
  : {success:false,code:'SYNTHETIC',message:'Unavailable'},{status});

test('an earlier feature read cannot restore stale data over newer success, empty, denied or failed results',async t=>{
  const reads=[];
  t.mock.method(globalThis,'fetch',async url=>{
    assert.equal(url,'/api/v1/features');
    return new Promise(resolve=>reads.push(resolve));
  });
  for(const [version,status] of [[9,200],[null,200],[null,403],[null,503]]){
    const older=bdpApi.listFeatures();
    const newer=bdpApi.listFeatures();
    const [first,last]=reads.splice(0);
    last(response(version,status));
    if(status===200)assert.deepEqual(await newer,version?[{version}]:[]);
    else await assert.rejects(newer,e=>e.status===status);
    first(response(8));
    await assert.rejects(older,isAbortError);
  }
});

test('an old error cannot hide a fresh list, and filtered reads are independent',async t=>{
  const first=Promise.withResolvers(),second=Promise.withResolvers();
  let count=0;
  t.mock.method(globalThis,'fetch',async url=>{
    if(url==='/api/v1/features?status=0')return response(7);
    assert.equal(url,'/api/v1/features');
    return ++count===1?first.promise:second.promise;
  });
  const older=bdpApi.listFeatures(),newer=bdpApi.listFeatures();
  assert.deepEqual(await bdpApi.listFeatures(0),[{version:7}]);
  second.resolve(response(10));
  assert.deepEqual(await newer,[{version:10}]);
  first.resolve(response(null,503));
  await assert.rejects(older,isAbortError);
});
