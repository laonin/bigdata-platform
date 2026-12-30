// node --test ui64.test.mjs  (Node 24). No browser, server or on-disk transpilation.
import {test, after} from 'node:test';
import assert from 'node:assert/strict';
import {createRequire, registerHooks} from 'node:module';
import {readFileSync,existsSync} from 'node:fs';
import {createHash} from 'node:crypto';

const ui=new URL('../../../platform-ui/',import.meta.url);
const require=createRequire(new URL('package.json',ui));
const {createElement:h}=require('react');
const {act,create}=require('react-test-renderer');
const ts=require('typescript');
const src=name=>new URL('src/'+name,ui);
for(const name of ['pages/FeatureStudioPage.tsx','utils/featureExamples.ts','pages/offline/RunLogs.tsx']){
  console.log(name,createHash('sha256').update(readFileSync(src(name))).digest('hex'));
}
const hooks=registerHooks({
  resolve(id,ctx,next){
    if(id.startsWith('.'))for(const ext of ['.ts','.tsx']){
      const file=new URL(id+ext,ctx.parentURL);
      if(existsSync(file))return next(file.href,ctx);
    }
    return next(id,ctx);
  },
  load(url,ctx,next){
    if(!url.endsWith('.tsx'))return next(url,ctx);
    const source=ts.transpileModule(readFileSync(new URL(url),'utf8'),{compilerOptions:{
      jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020
    }}).outputText;
    return {format:'module',shortCircuit:true,source};
  }
});
after(()=>hooks.deregister());
let unexpected=0;
globalThis.fetch=async()=>{unexpected++;throw Error('Network disabled');};
after(()=>assert.equal(unexpected,0));
const {requestsUsdCheck,localRule}=await import(src('utils/featureExamples.ts'));
const {I18nProvider}=await import(src('i18n/I18nContext.tsx'));
const {PermissionContext}=await import(src('security/PermissionGate.tsx'));
const {bdpApi}=await import(src('api/client.ts'));
const {offlineApi}=await import(src('api/offline.ts'));
const {FeatureStudioPage}=await import(src('pages/FeatureStudioPage.tsx'));
const {RunLogs}=await import(src('pages/offline/RunLogs.tsx'));
const view=(component,props,grants=[])=>h(I18nProvider,null,
  h(PermissionContext.Provider,{value:new Set(grants)},h(component,props)));
function fixture(t){
  globalThis.window={localStorage:{getItem:()=> 'en',setItem(){}},
    sessionStorage:{getItem:()=>null,setItem(){}},addEventListener(){},removeEventListener(){},
    setTimeout,clearTimeout,setInterval,clearInterval};
  globalThis.document={documentElement:{},getElementById:()=>null,querySelector:()=>null};
  globalThis.requestAnimationFrame=()=>1;
  globalThis.cancelAnimationFrame=()=>{};
  let root;
  t.after(()=>{act(()=>root?.unmount()); delete globalThis.window;delete globalThis.document;});
  return async element=>{await act(async()=>{root=create(element)});return root};
}
const first='最近3天按用戶統計出金最大折 U 金額';
const edits=['修改為近30日','修改为近30日','改成近30日'];
test('F1/F3 routing and ambiguous numbers',()=>{
  for(const edit of edits){
    assert.equal(requestsUsdCheck(edit,true),true);
    assert.equal(requestsUsdCheck(edit,false),false);
  }
  const native=n=>'近'+n+'天按用戶統計出金最大金額';
  for(const n of ['3 0','3\n0','３　０','3\t0','三 0','3\u00a00','3\u202f0']){
    assert.equal(localRule(native(n)),undefined,n);
    // Ambiguous conversion edits need validation, never an original-currency preview.
    assert.equal(requestsUsdCheck('修改為近'+n+'日',true),true);
  }
  assert.equal(localRule(native(' 3 ')).days,3);
  assert.equal(requestsUsdCheck('按用戶統計最近 7 天的交易次數',true),false);
});
async function studio(t){
  const mount=fixture(t);
  let created=0;
  const sends=[];
  t.mock.method(bdpApi,'getAiStatus',async()=>({enabled:false,reachable:false,modelAvailable:false,installedModels:[],availableProviders:[]}));
  t.mock.method(bdpApi,'listAiSessions',async()=>[]);
  t.mock.method(bdpApi,'createAiSession',async()=>({sessionId:'s'+(++created),maxTurns:12}));
  t.mock.method(bdpApi,'sendAiTurn',async(sid,p)=>{
    sends.push([sid,p.message,p.rulesOnly,p.datasourceId,p.sinkDatasourceId]);
    return {status:'READY_FOR_DRAFT',turnIndex:sends.length,assistantReply:'QA',providerId:'platform-rule',
      draft:{draftId:64,revision:1,scriptOrigin:'COMPILER_TEMPLATE',datasourceId:1,sinkDatasourceId:2,
        lookupDatasourceIds:[3],groovyScript:'QA',pythonScript:'QA',coreLogicSummary:{
          generationMode:'AI_STRUCTURED_COMPILER',providerId:'platform-rule',featureName:'QA',
          sourceDatasourceCode:'qa0',targetTable:'qa1',fxTable:'fx',fxQualifier:'usd_rate',amountField:'amount',
          metricType:'MAX',windowType:'ROLLING',windowSizeSeconds:259200,dimensions:['user_id'],filterBizType:'WITHDRAW'}}};
  });
  const datasources=['KAFKA','DORIS_SINK'].map((datasourceType,i)=>({datasourceType,id:i+1,
    datasourceCode:'qa'+i,status:'ACTIVE',physicalVerified:true,tableName:'qa'+i,
    connectionConfig:{},schemaMetadata:{},candidateDimensions:['user_id']}));
  const root=await mount(view(FeatureStudioPage,{datasources,jobs:[],features:[],jobRead:'ready',
    initialized:true,onRefreshFeatures:async()=>{},onNotify(){}},['tab:features:ai','features:ai:view',
    'features:ai:dialogue','button:features:ai:dialogue','features:feature:draft','button:features:feature:draft']));
  const el=id=>root.root.findByProps({'data-testid':id}).props;
  const scopes=()=>root.root.findAllByProps({'data-testid':'usd-scope'}).length;
  const send=async value=>{
    await act(async()=>el('ai-input').onChange({target:{value}}));
    assert.equal(el('ai-send-btn').disabled,false);
    const click=el('ai-send-btn').onClick;
    await act(async()=>{click();click()});
  };
  await act(async()=>el('features-tab-ai').onClick());
  await send(first);
  assert.deepEqual(sends,[['s1',first,true,1,2]]);
  assert.equal(scopes(),1);
  return {send,el,sends,scopes,created:()=>created};
}
test('F1 no model: one turn per double click, same session and bindings',async t=>{
  const s=await studio(t);
  for(const edit of edits)await s.send(edit);
  assert.deepEqual(s.sends,[first,...edits].map(text=>['s1',text,true,1,2]));
  assert.equal(s.created(),1);
});
test('F2 new chat clears review and next full turn uses new session',async t=>{
  const s=await studio(t);
  assert.equal(s.el('ai-new-chat-btn').disabled,false);
  await act(async()=>s.el('ai-new-chat-btn').onClick());
  assert.equal(s.created(),2);
  assert.equal(s.scopes(),0);
  assert.equal(s.sends.length,1);
  await s.send(first);
  assert.deepEqual(s.sends,[['s1',first,true,1,2],['s2',first,true,1,2]]);
});
test('S1 logs must stay pinned while attempt metadata lags',async t=>{
  const mount=fixture(t);
  let tick,latest=1;
  window.setTimeout=fn=>{tick=fn;return 1};
  window.clearTimeout=()=>{tick=undefined};
  const rows={1:['A1 seq1'],2:['A2 seq1','A2 seq2']},calls=[];
  t.mock.method(offlineApi,'logs',async(id,after,attempt)=>{
    const n=attempt||latest; // RunStore.logs resolves attempt 0 at request time.
    calls.push({id,after,attempt,n});
    return rows[n].map((message,i)=>({message,seq:i+1})).filter(x=>x.seq>after);
  });
  const run=n=>view(RunLogs,{run:{id:64,state:'RUNNING',attemptNo:n,versionNo:1}});
  const root=await mount(run(1));
  const snap=()=>[root.root.findByType('summary').children.join(''),root.root.findByType('pre').children.join('')];
  const before=snap();
  latest=2;
  await act(async()=>{await tick()});
  const lag=snap();
  await act(async()=>{root.update(run(2))});
  const refreshed=snap();
  console.log(JSON.stringify({before,lag,refreshed,calls}));
  assert.equal(before[1],'A1 seq1');
  assert.equal(refreshed[1],'A2 seq1\nA2 seq2');
  assert.deepEqual(lag,before,'attempt 2 leaked into attempt 1 before parent refresh');
});
