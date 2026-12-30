import assert from 'node:assert/strict';
import {before,isolatedReview} from './isolated-review-site.mjs';

const permissions=['menu:explorer','tab:explorer:kafka','explorer:kafka:view'];
const part=(partition,earliestOffset,latestOffset,leader=1)=>({
  partition,earliestOffset,latestOffset,leader,replicas:[1],isr:leader<0?[]:[1],messageCount:latestOffset-earliestOffset
});
const topics=['events','offline','missing','empty'].map(name=>({
  name,partitionCount:name==='empty'?1:2,replicationFactor:1,messageCount:name==='empty'?0:8,internal:false,
}));
const decoded=text=>({text,format:text===null?'NULL':'TEXT',truncated:false,originalBytes:text?.length??0});
const pageText='查無符合條件的消息';

await isolatedReview('r97','/explorer',async visit=>{
  for(const width of [1366,375]) {
    let floor=12,removed=false,fail=false;
    const queries=[];
    const api=async({req,path,url,reply})=>{
      assert.equal(req.method(),'GET');
      if(path==='/explorer/clusters')return reply({hbase:[],doris:[],kafka:[{id:'stub',name:'Stub',bootstrapServers:'fixture.invalid:1'}]});
      const base='/explorer/kafka/stub';
      if(path===base+'/overview')return reply({brokers:[],totalPartitions:7,totalTopics:4});
      if(path===base+'/topics')return reply(topics);
      const name=path.split('/')[5],summary=topics.find(item=>item.name===name);
      assert.ok(summary);
      const partitions=name==='missing'?[]:name==='empty'?[part(0,42,42)]:
        removed?[part(0,floor,16)]:[part(0,floor,16),part(1,30,34,name==='offline'?-1:1)];
      if(path===base+'/topics/'+name){
        if(fail)return reply(null,503);
        return reply({...summary,partitions,configs:[],consumerGroups:[]});
      }
      assert.equal(path,base+'/topics/'+name+'/messages');
      const {partition,seek,offset,keyword}=Object.fromEntries(url.searchParams);
      queries.push([name,partition,seek,offset]);
      const chosen=partitions.filter(x=>partition==='-1'||x.partition===Number(partition));
      if(!chosen.length||chosen.some(x=>x.leader<0))return reply(null,400);
      const messages=[];
      for(const x of chosen){
        // Mirror the current stateless scan: clamp old offsets to the retained start.
        for(let i=Math.max(x.earliestOffset,Number(offset??0));i<x.latestOffset;i++){
          if(keyword) continue;
          const value=x.partition===0?['',null,'null','ok'][i-12]:'ok';
          messages.push({topic:name,partition:x.partition,offset:i,timestamp:1700000000000+i,timestampType:'CREATE_TIME',
            key:decoded('K'+i),value:decoded(value),headers:{trace:'old'},headerEntries:[
              {key:'trace',value:'alpha'},{key:'trace',value:'beta'},{key:'blank',value:null}]});
        }
      }
      return reply({topic:name,seek,partition:Number(partition),messages,elapsedMs:3,
        scannedCount:keyword?4:messages.length,truncated:keyword==='partial'});
    };
    await visit(width,permissions,api,async({p,id,click,shot})=>{
      const get=key=>id('kafka-'+key),list=get('messages-list'),fetch=get('fetch-messages-btn');
      const partition=p.locator('select').filter({has:p.locator('option[value="-1"]')});
      const seek=p.locator('select').filter({has:p.locator('option[value="OFFSET"]')});
      const offset=p.getByLabel('Offset',{exact:true});
      const row=n=>list.locator('button').filter({hasText:'P0@'+n});
      const warning=get('partition-warning'),range=get('offset-warning');
      await row(12).waitFor();
      if(before)assert.match(await row(12).innerText(),/TEXT[\s\S]*null/);
      else {
        assert.match(await row(12).innerText(),/0 B/);
        assert.match(await row(13).innerText(),/NULL/);
        assert.match(await row(14).innerText(),/TEXT[\s\S]*null/);
      }
      await click(row(12));
      assert.match(await list.innerText(),/K12[\s\S]*alpha[\s\S]*beta[\s\S]*blank[\s\S]*null/);
      await shot('record',row(12).locator('..'));
      await partition.selectOption('0');
      await seek.selectOption('OFFSET');
      await offset.fill('4');
      if(before){
        await click(fetch);
        await row(12).waitFor();
        assert.equal(await range.count(),0);
        assert.deepEqual(queries.at(-1),['events','0','OFFSET','4']);
        await shot('expired',fetch);
      }else{
        await range.waitFor();
        assert.match(await range.innerText(),/P0[\s\S]*12[\s\S]*16/);
        assert.ok(await fetch.isDisabled());
        await shot('expired',range);
        await click(get('jump-first-0'));
        assert.equal(await offset.inputValue(),'12');
        await click(fetch);
        await row(12).waitFor();
        assert.deepEqual(queries.at(-1),['events','0','OFFSET','12']);
      }
      if(!before){
        const count=queries.length;
        for(const bad of ['-1','1.5','9007199254740993']){
          await offset.fill(bad);
          assert.ok(await fetch.isDisabled());
        }
        await offset.fill('16');
        assert.match(await range.innerText(),/末端/);
        await click(get('jump-last-0'));
        assert.equal(await offset.inputValue(),'15');
        assert.equal(queries.length,count);
        await click(fetch);
        await row(15).waitFor();
        assert.equal(await list.locator('button').count(),1);
        // Retention moves after the first detail response.
        floor=14;
        await offset.fill('12');
        await click(fetch);
        await range.filter({hasText:'[14, 16)'}).waitFor();
        assert.equal(queries.length,count+1);
        await partition.selectOption('-1');
        await get('jump-first-1').waitFor();
        await click(get('jump-first-1'));
        assert.equal(await partition.inputValue(),'1');
        assert.equal(await offset.inputValue(),'30');
        await click(fetch);
        await list.getByText('P1@30').waitFor();
        removed=true;
        await click(fetch);
        await warning.filter({hasText:'P1'}).waitFor();
        assert.equal(await partition.inputValue(),'1');
        assert.ok(await fetch.isDisabled());
        assert.equal(await list.count(),0);
        await shot('removed',warning);
        removed=false;
        await click(warning.locator('button'));
        await list.getByText('P1@30').waitFor();
        fail=true;
        await click(fetch);
        await p.getByText(/無法讀取 Topic 詳情/).waitFor();
        assert.equal(await list.count(),0);
        fail=false;
        await click(p.locator('.explorer-warning button').first());
        await list.getByText('P1@30').waitFor();
      }
      await seek.selectOption('LATEST');
      await click(get('topic-offline'));
      if(before)await p.getByText(/讀取訊息失敗/).waitFor();
      else await warning.waitFor();
      await shot('unavailable',before?fetch:warning);
      if(!before){
        assert.match(await warning.innerText(),/Leader.*P1/);
        assert.ok(await fetch.isDisabled());
        await partition.selectOption('0');
        await click(fetch);
        await row(14).waitFor();
      }
      await click(get('topic-missing'));
      if(before)await p.getByText(/讀取訊息失敗/).waitFor();
      else await warning.filter({hasText:/缺少/}).waitFor();
      assert.equal(await warning.count(),before?0:1);
      await click(get('topic-empty'));
      const empty=before?p.getByText(pageText):get('empty-page');
      await empty.waitFor();
      await shot('empty',empty);
      if(!before){
        assert.match(await empty.innerText(),/區間/);
        assert.equal(await list.count(),0);
        await seek.selectOption('OFFSET');
        await offset.fill('42');
        assert.match(await range.innerText(),/沒有可讀區間/);
        assert.equal(await get('jump-last-0').count(),0);
        await seek.selectOption('LATEST');
        await click(get('topic-events'));
        await row(14).waitFor();
        const filter=p.getByPlaceholder('user_id / event...');
        for(const [word,hint] of [['none',/未找到符合條件/],['partial',/取樣未完成/]]){
          await filter.fill(word);
          await filter.press('Enter');
          await empty.waitFor();
          assert.match(await empty.innerText(),hint);
        }
      }
      console.log(width,before?'reproduced empty as null, silent clamp, generic failures':'regression passed',queries.length,'reads');
    });
  }
});
