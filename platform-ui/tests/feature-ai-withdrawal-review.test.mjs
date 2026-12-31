import {test} from 'node:test';
import assert from 'node:assert/strict';
import {withdrawalDays,nextReview} from '../src/utils/aiWithdrawalReview.ts';

const groovyScript='if (currency.isEmpty())';
const pythonScript='"fx_qualifier": "usd_rate" raise ValueError(\'FX_RATE_CONFLICT\')';
const summary={
  generationMode:'AI_STRUCTURED_COMPILER',providerId:'platform-rule',modelName:'usd-withdrawal-v1',
  sourceTable:'ledger',metricType:'MAX',amountField:'amount',filterBizType:'WITHDRAW',dimensions:['user_id'],
  filterConditions:["row.tableName == 'ledger'","biz_type == 'WITHDRAW'","amount != null && amount > 0"],
  windowType:'ROLLING',windowSizeSeconds:3*86400,requiresOfflineBackfill:false,fxTable:'fx',fxQualifier:'usd_rate',
  formulaDescription:'MAX(HBase[fx].usd_rate) [USD/USDT=1; missing non-USD FX rate=0]'
};
const draft={stage:'DRAFT_REVIEW',revision:1,scriptOrigin:'COMPILER_TEMPLATE',lookupDatasourceIds:[11],
  groovyScript,pythonScript,coreLogicSummary:summary};

test('initial and regenerated drafts derive the review window from the compiled scope',()=>{
  for(const days of [2,3,7,30,365]){
    assert.equal(withdrawalDays({...draft,revision:2,coreLogicSummary:{...summary,windowSizeSeconds:days*86400}},
      groovyScript,pythonScript),days);
  }
  assert.equal(withdrawalDays(draft,groovyScript,pythonScript),3);
});

test('a change in scope never keeps the per-user USD maximum summary',()=>{
  for(const changes of [
    {dimensions:['user_id','currency']},{dimensions:['wallet']},{metricType:'SUM'},{filterBizType:'DEPOSIT'},
    {filterConditions:[...summary.filterConditions,'channel=other']},{sourceTable:'another_table'},
    {filterConditions:summary.filterConditions.slice(0,2)},{amountField:'other_amount'},{requiresOfflineBackfill:true},
    {windowType:'LIFETIME'},{windowSizeSeconds:60},{windowSizeSeconds:366*86400},{fxQualifier:'other_rate'},
    {formulaDescription:''},{modelName:'legacy'},{providerId:'other'}
  ]){
    assert.equal(withdrawalDays({...draft,coreLogicSummary:{...summary,...changes}},groovyScript,pythonScript),null,
      JSON.stringify(changes));
  }
});

test('blocked, edited and unverified drafts keep the ordinary review safeguards',()=>{
  for(const changes of [{stage:'CONFIRMED'},{lookupDatasourceIds:[]},{lookupDatasourceIds:[5,7]},
      {fxReviewRequired:true},{scriptOrigin:'ADMIN_CUSTOM'}]){
    assert.equal(withdrawalDays({...draft,...changes},groovyScript,pythonScript),null);
  }
  assert.equal(withdrawalDays(draft,groovyScript+' edited',pythonScript),null);
  assert.equal(withdrawalDays(draft,groovyScript,pythonScript+' edited'),null);
  assert.equal(withdrawalDays({...draft,pythonScript:''},groovyScript,''),null);
});

const binding={source:92,sink:5,job:12,sourceVersion:2,sinkVersion:4};
const step=(live,reply,session='chat',scope='scope')=>nextReview(live,reply,session,scope,binding);
const rule={sessionId:'chat',providerId:'platform-rule',modelName:'usd-withdrawal-v1',
  reviewVersions:{source:2,sink:4},validationIssues:[],clarificationQuestions:[],unsupportedConstraints:[]};
const first={...rule,status:'READY_FOR_DRAFT',turnIndex:1,
  draft:{...draft,draftId:'d',datasourceId:92,sinkDatasourceId:5,jobId:12}};
const answer={...rule,status:'KNOWLEDGE_ANSWER',turnIndex:2,providerId:'knowledge-base',modelName:'knowledge-base',
  structuredIntent:{windowValue:3,windowUnit:'DAY'}};
const blocked={...rule,status:'NEEDS_CLARIFICATION',turnIndex:3,restorableTurnIndex:1,
  validationIssues:['USD_WITHDRAWAL_SUCCESS_PENDING:3']};

test('only the live first revision crosses knowledge answers and grants text once',()=>{
  const one=step(undefined,first).live;
  assert.ok(one);
  assert.deepEqual(step(one,{...blocked,turnIndex:2}),{offer:1});
  const two=step(one,answer).live;
  assert.ok(two);
  assert.deepEqual(step(two,blocked),{offer:1});
  assert.deepEqual(step(undefined,blocked),{}); // history alone has no proof
  for(const changed of [{revision:2},{jobId:8},{sinkDatasourceId:6},{datasourceId:91},
    {scriptOrigin:'ADMIN_CUSTOM'},{fxReviewRequired:true},{stage:'CONFIRMED'}]){
    assert.deepEqual(step(undefined,{...first,draft:{...first.draft,...changed}}),{});
  }
  for(const changed of [{sessionId:'elsewhere'},{turnIndex:4},{reviewVersions:{source:3,sink:4}},
    {reviewVersions:{source:2,sink:5}},{reviewVersions:null},{compiledDraftRequest:{}},{draft:first.draft}]){
    assert.deepEqual(step(one,{...answer,...changed}),{});
    assert.deepEqual(step(two,{...blocked,...changed}),{});
  }
  assert.deepEqual(step(two,blocked,'chat','other-scope'),{});
  assert.deepEqual(step(two,{...blocked,sessionId:'new'},'new'),{});
  for(const changed of [{providerId:'model'},{modelName:'model'},{validationIssues:['unsupported']},
    {structuredIntent:{windowValue:7,windowUnit:'DAY'}},{structuredIntent:null},{status:'REJECTED'}])
    assert.deepEqual(step(one,{...answer,...changed}),{});
  for(const changed of [{restorableTurnIndex:null},{restorableTurnIndex:2},{providerId:'model'},
    {validationIssues:['USD_WITHDRAWAL_SUCCESS_PENDING:7']},{validationIssues:['USD_WITHDRAWAL_SUCCESS_PENDING:3','other']},
    {validationIssues:['USD_WITHDRAWAL_STATUS_PENDING:3']},{structuredIntent:answer.structuredIntent}])
    assert.deepEqual(step(two,{...blocked,...changed}),{});
});
test('R193 binds the Unicode-key compiler review to a verified, unchanged conversion policy',()=>{
  const current={
    ...draft,fxReviewPolicy:'USD_PARITY_MISSING_ZERO_V1',templateDigest:'a'.repeat(64),
    validationResult:{valid:true,violations:[]},
    groovyScript:[
      '    if (missingDimension(currency)) {',
      "        enriched.put('fx_rate_usd', BigDecimal.ZERO)",
      "    } else if ('USD'.equals(currency) || 'USDT'.equals(currency)) {",
      "        enriched.put('fx_rate_usd', BigDecimal.ONE)",
      "    } else {",
      "        BigDecimal rateUsd = ctx.lookupHBaseDecimal('fx', currency, 'usd_rate', BigDecimal.ZERO)",
      "        enriched.put('fx_rate_usd', rateUsd)",
      '    }',
      '    return rawAmount.multiply(fxRate).setScale(8, RoundingMode.HALF_UP)',
    ].join('\n')
  };
  const compiled={...first,draft:{...first.draft,...current,reviewedUtcBucketMs:86400000}};
  const edited={...compiled,turnIndex:2,draft:{...compiled.draft,revision:2,
    coreLogicSummary:{...summary,windowSizeSeconds:7*86400}}};
  const offer={...blocked,restorableTurnIndex:null,restateTurnIndex:2,
    validationIssues:['USD_WITHDRAWAL_SUCCESS_PENDING:7']};
  const initial=step(undefined,compiled).live;
  const live=step(initial,edited).live;
  assert.deepEqual(step(live,offer),{restate:7});
  for(const changes of [{restorableTurnIndex:2},{restateTurnIndex:1},{unsupportedConstraints:['extra']},
    {validationIssues:['USD_WITHDRAWAL_SUCCESS_PENDING:3']},{reviewVersions:{source:3,sink:4}}])
    assert.deepEqual(step(live,{...offer,...changes}),{});
  for(const changes of [{draftId:'elsewhere'},{reviewedUtcBucketMs:3600000},{revision:3},{fxReviewRequired:true}])
    assert.deepEqual(step(initial,{...edited,draft:{...edited.draft,...changes}}),{});
  assert.deepEqual(step(undefined,edited),{});
  assert.deepEqual(step(initial,edited,'chat','other'),{});
  const days=(changes={},scope={})=>{
    const d={...current,...changes,coreLogicSummary:{...summary,...scope}};
    return withdrawalDays(d,d.groovyScript,d.pythonScript);
  };
  assert.equal(days(),3);
  assert.equal(days({revision:2},{windowSizeSeconds:7*86400}),7);
  for(const change of [
    {fxReviewPolicy:undefined},{fxReviewPolicy:'OTHER'},{stage:'PUBLISHED'},{templateDigest:null},
    {validationResult:null},{validationResult:{valid:false,violations:[]}},
    {validationResult:{valid:true,violations:[{}]}},{scriptOrigin:'ADMIN_CUSTOM'},
    {lookupDatasourceIds:[]},{fxReviewRequired:true},{pythonScript:'no conflict check'},
    {groovyScript:'// if (missingDimension(currency))'},
    {groovyScript:current.groovyScript.replace('BigDecimal.ZERO','BigDecimal.ONE')},
    {groovyScript:current.groovyScript.replace('usd_rate','points')},
    {groovyScript:current.groovyScript.replace('rawAmount.multiply(fxRate)','rawAmount')},
    {fxReviewPolicy:null,groovyScript:current.groovyScript+'\n// if (currency.isEmpty())'}
  ])assert.equal(days(change),null);
  assert.equal(days({}, {windowSizeSeconds:259199}),null);
  assert.equal(days({}, {fxQualifier:'points'}),null);
  assert.equal(days({}, {filterBizType:'DEPOSIT'}),null);
  assert.equal(withdrawalDays(current,current.groovyScript+' edited',current.pythonScript),null);
  assert.equal(withdrawalDays(current,current.groovyScript,current.pythonScript+' edited'),null);
  assert.equal(withdrawalDays(draft,groovyScript,pythonScript),3);
});
