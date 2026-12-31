import {test} from 'node:test';
import assert from 'node:assert/strict';
import {requestsUsdCheck,localRule,originalCurrencyOption,requiredFields,evaluateExample,matchesRule} from '../src/utils/featureExamples.ts';

test('route status revisions only after a platform rule',()=>{
  for(const message of ['只看成功','只算成功订单','成功した出金のみ','Only successful withdrawals','status=1','order_state=1','state ＝ 0','只 看 成 功']){
    assert.equal(requestsUsdCheck(message,true),true);
    assert.equal(requestsUsdCheck(message,false),false);
    assert.equal(localRule(message),undefined);
  }
});

test('count only positive events within seven UTC buckets per user',()=>{
  for(const message of ['按用戶統計最近 7 天的交易次數','按用户统计最近七天的交易笔数','Count transactions per user over the last 7 days','直近7日間のユーザー別取引件数']){
    const rule=localRule(message);
    assert.deepEqual(rule,{days:7,metric:'COUNT',filter:''});
    assert.deepEqual(evaluateExample(rule).values,[['A',3],['B',1]]);
  }
});
test('three-day withdrawal maximum excludes deposits and old rows',()=>{
  for(const message of ['最近3天按用戶計算出金最大金額','近3天按用戶統計出金最大金額','最近三天按用户计算出金最大金额','我需要统计最近3天用户出金的最大金额','我需要統計最近3天用戶出金的最大金額','Maximum withdrawal amount per user over the last 3 days','直近3日間のユーザー別最大出金額']){
    const rule=localRule(message);
    assert.deepEqual(rule,{days:3,metric:'MAX',filter:'WITHDRAW'});
    assert.deepEqual(evaluateExample(rule).values,[['A',36],['B',7]]);
    assert.deepEqual(evaluateExample(rule).samples.map(r=>r.included),[true,true,false,true,false,false]);
  }
});
test('extra filters, arbitrary and ambiguous periods require correction',()=>{
  for(const message of ['我需要统计最近3天用户出金的最大金额只算USD','我需要统计最近3天用户成功出金的最大金额','我需要统计最近3天用户出金的最大金额，按人民币','按用戶統計交易次數','按用戶統計最近 7 天的成功交易次數','近3天按用戶統計出金最大金額，僅 USD','最近366天按用戶統計交易次數','最近1天按用戶統計交易次數','近2.5天按用戶統計交易次數','近7天按用戶統計交易次數，包含負數','最近7小時按用戶統計交易次數'])assert.equal(localRule(message),undefined);
});
test('incomplete source metadata and mismatched draft cannot be previewed as exact',()=>{
  const rule=localRule('近3天按用戶統計出金最大金額');
  const source={candidateDimensions:['user_id'],schemaMetadata:{fields:{user_id:'STRING',event_time:'BIGINT',amount:'STRING'}}};
  assert.deepEqual(requiredFields(rule,source),['amount','biz_type']);
  source.schemaMetadata.fields.amount='DECIMAL(18,2)';
  source.schemaMetadata.fields.biz_type='STRING';
  assert.deepEqual(requiredFields(rule,source),[]);
  const summary={metricType:'MAX',filterBizType:'WITHDRAW',windowType:'ROLLING',windowSizeSeconds:259200,amountField:'amount',dimensions:['user_id']};
  assert.ok(matchesRule(rule,summary));
  for(const patch of [{filterBizType:''},{metricType:'SUM'},{windowSizeSeconds:86400},{dimensions:['user_id','channel']},{hbaseLookups:['fx']}]){
    assert.equal(matchesRule(rule,{...summary,...patch}),false);
  }
});

test('UTC day boundary includes midnight but not the prior millisecond',()=>{
  const {samples}=evaluateExample(localRule('我需要统计最近3天用户出金的最大金额'),Date.parse('2026-12-30T08:15:00Z'));
  assert.equal(samples[1].time,Date.parse('2026-12-28T00:00:00Z'));
  assert.equal(samples[5].time,Date.parse('2026-12-27T23:59:59.999Z'));
  assert.deepEqual([samples[1].included,samples[4].included,samples[5].included],[true,false,false]);
});


test('only offer a local original-currency choice for a complete, unqualified withdrawal request',()=>{
  const old=userMessage=>({userMessage,status:'NEEDS_CLARIFICATION',validationIssues:['Model targetTable does not match the selected sink']});
  const correction=old('按照现有字段，纬度为userid，求amount的最大值');
  const clarify={...correction,validationIssues:[]};
  for(const message of ['我需要统计最近3天用户出金的最大金额','我需要統計最近3天用戶出金的最大金額','請統計近三天每位用戶出金的最大金額']){
    assert.equal(originalCurrencyOption([old(message),correction,clarify]),message);
    for(const extra of ['僅 USD','仅成功交易','按美元换算','，增加币种分组']){
      assert.equal(originalCurrencyOption([old(message+extra),correction]),undefined);
      assert.equal(originalCurrencyOption([old(message),old(extra),clarify]),undefined);
    }
    assert.equal(originalCurrencyOption([old(message),{...correction,validationIssues:['other']}]),undefined);
  }
});

test('USD corrections stay on the verified route without joining day digits',()=>{
  for(const message of ['修改為近30日','修改为近30日','改成近30日','改为过去7天','改成7天']){
    assert.equal(requestsUsdCheck(message,true),true);
    assert.equal(requestsUsdCheck(message,false),false);
  }
  for(const n of ['3 0','3\n0','３　０','3\t0'])assert.equal(localRule('近'+n+'天按用戶統計出金最大金額'),undefined);
  assert.equal(localRule('近 3 天按用戶統計出金最大金額')?.days,3);
  assert.equal(requestsUsdCheck('按用戶統計最近 7 天的交易次數',true),false);
});

test('a verified USD recomputation retains rate disclosures without trusting old or edited drafts',async()=>{
  const {fxReviewImpact}=await import('../src/utils/featureConfirmation.ts');
  const groovyScript='if (currency.isEmpty())';
  const pythonScript=`"fx_qualifier": "usd_rate" raise ValueError('FX_RATE_CONFLICT')`;
  const coreLogicSummary={providerId:'platform-rule',modelName:'usd-withdrawal-v1',generationMode:'AI_STRUCTURED_COMPILER',
    metricType:'MAX',filterBizType:'WITHDRAW',fxTable:'fx',fxQualifier:'usd_rate',amountField:'amount',dimensions:['user_id'],
    formulaDescription:'MAX(HBase[fx].usd_rate) [USD/USDT=1; missing non-USD FX rate=0]'};
  const draft={revision:2,coreLogicSummary,groovyScript,pythonScript,lookupDatasourceIds:[87],scriptOrigin:'COMPILER_TEMPLATE'};
  assert.equal(fxReviewImpact(draft,groovyScript,pythonScript),'metric');
  assert.equal(fxReviewImpact(draft,groovyScript+'//',pythonScript),'edited');
  assert.equal(fxReviewImpact({...draft,fxReviewRequired:true},groovyScript,pythonScript),'blocked');
  for(const fields of [{modelName:'legacy'},{providerId:'ollama'},{generationMode:'manual'}])
    assert.equal(fxReviewImpact({...draft,coreLogicSummary:{...coreLogicSummary,...fields}},groovyScript,pythonScript),'unverified');
});
