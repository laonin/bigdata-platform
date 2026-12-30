import {test} from 'node:test';
import assert from 'node:assert/strict';
import {withdrawalDays} from '../src/utils/aiWithdrawalReview.ts';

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
