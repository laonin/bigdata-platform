import assert from 'node:assert/strict';
import {before, isolatedReview, latch} from './isolated-review-site.mjs';

const read=['menu:explorer','tab:explorer:kafka','explorer:kafka:view'];
const write=[...read,'explorer:kafka:create','button:explorer:kafka:create','explorer:kafka:produce','button:explorer:kafka:produce'];
const topics=['deposits','withdrawals'].map(name=>({name,partitionCount:2,replicationFactor:1,messageCount:0,internal:false}));
const base='/explorer/kafka/';
const denied={'zh-TW':'無權','zh-CN':'无权',en:'access denied',ja:'権限'};
await isolatedReview('r158','/explorer',async visit=>{
  for (const width of [375,1366]) for (const [lang,reason] of Object.entries(denied)) {
    if (before && lang!=='zh-TW') continue;
    let inventory=200, groups=403, reject=true;
    const posts=[], sent=latch(), complete=latch();
    const api=async({path,req,url,reply})=>{
      if (path==='/explorer/clusters')return reply({hbase:[],doris:[],kafka:['east','west'].map(id=>({
        name:id.toUpperCase(),id,bootstrapServers:id+'.invalid:1',source:'fixture'
      }))},inventory);
      assert.ok(path.startsWith(base));
      if (req.method()==='POST'){
        const body=req.postDataJSON();
        posts.push({path,body});
        assert.ok(path.endsWith('/messages'));
        if (reject) return reply(null,403);
        sent.release();
        await complete.wait;
        return reply({topic:path.split('/')[5],partition:body.partition,offset:0,timestamp:1});
      }
      assert.equal(req.method(),'GET');
      if (path.endsWith('/consumer-groups'))return reply([],groups);
      if (path.endsWith('/overview'))return reply({brokers:[],totalTopics:2,totalPartitions:4});
      if (path.endsWith('/topics'))return reply(topics);
      const item=topics.find(t=>t.name===path.split('/')[5]);
      assert.ok(item);
      if (path.endsWith('/messages'))return reply({topic:item.name,partition:Number(url.searchParams.get('partition')),
        seek:url.searchParams.get('seek'),messages:[],elapsedMs:1,scannedCount:0,truncated:false});
      return reply({...item,configs:[],consumerGroups:[],partitions:[0,1].map(partition=>({
        partition,leader:1,earliestOffset:0,latestOffset:0,messageCount:0,replicas:[1],isr:[1]
      }))});
    };
    await visit(width,write,api,async({p,id,click,shot,mobile})=>{
      const activate=async el=>{if(mobile)await click(el);else {await el.focus();await el.press('Enter');}};
      const get=key=>id('kafka-'+key);
      const shoot=async(name,el)=>{if(lang==='zh-TW')await shot(name,el);};
      await get('empty-page').waitFor();
      await activate(get('sub-groups'));
      const failure=get('failure');
      await failure.waitFor();
      const deniedText=await failure.innerText();
      if(!before)assert.ok(deniedText.includes(reason));
      await shoot('groups',failure);
      groups=503;
      const again=failure.getByRole('button');
      await activate(again);
      await failure.waitFor();
      assert.equal((await failure.innerText())===deniedText,before);
      groups=200;
      await activate(again);
      await get('loading').waitFor({state:'detached'});
      assert.equal(await failure.count(),0);
      await activate(get('sub-topics'));
      await activate(get('create-topic-btn'));
      const dialog=p.getByRole('dialog');
      await dialog.waitFor();
      if(!before)assert.match(await dialog.innerText(),/lab.*EAST.*east/);
      await shoot('create',dialog);
      await p.keyboard.press('Escape');
      await dialog.waitFor({state:'detached'});
      const form=get('produce-form'), value=get('produce-value'), submit=get('produce-submit');
      const key=get('produce-key'), headers=form.locator('input').last(), part=form.locator('input[type=number]');
      const fields=[key,value,part,headers];
      const east=['ledger-key','only-for-deposits-E','1','{"trace":"ledger"}'];
      const check=async expected=>assert.deepEqual(await Promise.all(fields.map(field=>field.inputValue())),expected);
      const blank=['','','',''];
      const writeTab=()=>activate(get('detail-tab-produce'));
      const choose=topic=>activate(get('topic-'+topic));
      await writeTab();
      for(const [index,field] of fields.entries()) await field.fill(east[index]);
      await choose('withdrawals');
      await shoot('switch',form);
      await check(before?east:blank);
      if(before){
        await activate(submit);
        assert.equal(posts[0].path,base+'east/topics/withdrawals/messages');
        assert.equal(posts[0].body.value,east[1]);
        return;
      }
      assert.ok(await submit.isDisabled());
      assert.match(await get('destination').innerText(),/lab.*east.*withdrawals/);
      await value.fill('only-for-withdrawals');
      await choose('deposits');
      await check(east);
      await shoot('return',form);
      const cluster=id('explorer-kafka-cluster-select');
      await cluster.selectOption('west');
      await get('empty-page').waitFor();
      await writeTab();
      await check(blank);
      await value.fill('west-value');
      await cluster.selectOption('east');
      await get('empty-page').waitFor();
      await writeTab();
      await check(east);
      await part.fill('12');
      assert.ok(await submit.isDisabled());
      await part.fill('1');
      assert.equal(posts.length,0);
      const deniedResponse=p.waitForResponse(r=>r.request().method()==='POST' && r.status()===403);
      await activate(submit);
      await deniedResponse;
      await check(east);
      assert.equal(posts.length,1);
      reject=false;
      await activate(submit);
      await sent.wait;
      assert.ok(await submit.isDisabled());
      await choose('withdrawals');
      assert.equal(await value.inputValue(),'only-for-withdrawals');
      const done=p.waitForResponse(r=>r.request().method()==='POST' && r.status()===200);
      complete.release();
      await done;
      await choose('deposits');
      await p.waitForFunction(()=>document.querySelector('[data-testid=kafka-produce-value]')?.value==='');
      await check(blank);
      assert.equal(posts.length,2);
      for(const {path,body} of posts) {
        assert.equal(path,base+'east/topics/deposits/messages');
        assert.deepEqual(body,{key:east[0],value:east[1],partition:1,headers:{trace:'ledger'}});
      }
      const warning=p.locator('.explorer-warning');
      for(const status of [403,503]){
        inventory=status;
        await activate(id('reload-clusters'));
        await warning.waitFor();
        assert.equal((await warning.innerText()).includes(reason),status===403);
        assert.equal(await id('explorer-setup').count(),0);
        await shoot('inventory-'+status,warning);
      }
      await p.reload();
      await p.route('**/api/v1/auth/me*',route=>route.fulfill({json:{success:true,data:{
        id:7,username:'synthetic',displayName:'QA',role:'VIEWER',status:'ACTIVE',permissions:read
      }}}));
      inventory=200;
      await p.reload();
      await get('empty-page').waitFor();
      assert.equal(await get('detail-tab-produce').count(),0);
      assert.equal(await get('create-topic-btn').count(),0);
      console.log(width,lang,'destination, recovery, rejection, delayed acknowledgement and read-only policy passed');
    },lang);
  }
},{ephemeral:true});
