import assert from 'node:assert/strict';
import { createServer, get } from 'node:http';
import { once } from 'node:events';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';

const { chromium } = createRequire(import.meta.url)(process.env.BDP_PW);
const phase = process.argv[2];
const host = '127.0.0.1';
const staticFile = path => ['/admin','/jobs'].includes(path) ? 'index.html' :
  /^\/assets\/[\w.-]+\.(css|js)$/.test(path) ? path.slice(1) : undefined;
const mime = {html:'text/html', js:'text/javascript', css:'text/css'};
const environments = ['a', 'b'].map((envCode, i) => ({
  id:i+2, envCode, envName:'QA ' + envCode, status:'ACTIVE', defaultEnv:!i
}));
const grants = ['ops:components','jobs:job','datasources:datasource','admin:cluster','admin:environment']
  .flatMap(g => ['menu:' + g.split(':')[0], 'tab:' + g, g + ':view']);
function fixture(env, state) {
  const permissions = grants.filter(p=>!state.hidden || !p.includes('jobs'));
  if(!state.readonly && env==='a') for(const action of state.manageOnly?['manage']:['manage','test']){
    const p='admin:cluster:'+action;
    permissions.push(p,'button:'+p);
  }
  const environmentId=env==='a'?2:3;
  const cluster={id:11,clusterType:'KAFKA',clusterCode:'qa-k',clusterName:'QA Kafka',environmentId,environmentCode:env,
    healthStatus:'UP',status:state.status||'ACTIVE',configVersion:3,optVersion:7,physicalClusterId:'mock-id',
    defaultCluster:false,secretKeys:[],secretConfig:{},connectionConfig:{bootstrapServers:'alpha.invalid:9092'}};
  if(state.sink)Object.assign(cluster,{clusterType:'DORIS',clusterCode:'qa-d',clusterName:'QA Doris',
    connectionConfig:{host:'example.invalid'}});
  Object.assign(cluster,state.current);
  return {
    '/clusters/11':state.gone?null:cluster,
    '/auth/me':{id:107,username:'qa107',displayName:'QA',role:'OPERATOR',status:'ACTIVE',permissions},
    '/auth/csrf':{},'/environments':environments,'/clusters':[cluster],
    '/cluster-plugins':state.sink?[{typeCode:'DORIS',displayName:'Doris',capabilities:[],supportedDeploymentModes:[],
      connectionSchema:{type:'object',properties:{host:{type:'string',title:'Host'}}},secretSchema:{properties:{}}}]:[{typeCode:'KAFKA',displayName:'Kafka',category:'STREAM',experimental:false,
      supportedDeploymentModes:[],capabilities:[],connectionSchema:{type:'object',required:['bootstrapServers'],
        properties:{bootstrapServers:{type:'string',title:'Bootstrap servers'}}},secretSchema:{properties:{}}}],
    '/jobs':state.jobs??(state.sink?(state.mixed?[2,3]:[2]).map(id=>({id:80+id,jobCode:'demo'+id,jobName:'Demo '+id,environmentId:id,
      datasourceIds:[5],sinkIds:state.incomplete?undefined:[73],status:'STOPPED'})):[]),
    '/datasources':state.sources??[2,3].map(id=>({id:71+id,clusterId:11,datasourceType:state.sink?'DORIS_SINK':'KAFKA',
      datasourceName:'QA source '+id,datasourceCode:'source'+id,status:'ACTIVE',version:1,environmentId:id,
      connectionConfig:{},schemaMetadata:{},storageBinding:{}})),
    '/ops/providers':[], '/ops/components':[]
  };
}
async function listen(server, port) {
  server.listen({host,port,exclusive:true});
  await once(server,'listening');
}
const stop = server=>new Promise(resolve=>server.close(resolve));
export async function lab(url, scenario) {
  assert(['before','after'].includes(phase));
  const dir=new URL('evidence/',url);
  mkdirSync(dir,{recursive:true});
  const report={phase,cases:[],errors:[]};
  const server=createServer((req,res)=>{
    const file=staticFile(req.url);
    if(!file || req.method!=='GET') return res.writeHead(404).end();
    res.setHeader('Content-Type',mime[file.split('.').at(-1)]);
    res.end(readFileSync('dist/'+file));
  });
  await listen(server,0);
  report.port=server.address().port;
  assert.notEqual(report.port,18080);
  const origin='http://'+host+':'+report.port;
  console.log(phase,origin);
  let browser;
  try {
    browser=await chromium.launch({channel:'chrome',headless:true,args:[
      '--disable-background-networking','--disable-component-update','--disable-sync','--disable-gpu',
      '--renderer-process-limit=1','--no-first-run','--disable-breakpad','--host-resolver-rules=MAP * ~NOTFOUND'
    ]});
    report.chrome=browser.version();
    for(const width of [1366,375]) {
      const mobile=width===375;
      const ctx=await browser.newContext({offline:true,serviceWorkers:'block',locale:'zh-TW',
        timezoneId:'Asia/Taipei',viewport:{width,height:mobile?812:768},isMobile:mobile,hasTouch:mobile});
      const page=await ctx.newPage();
      page.setDefaultTimeout(15000);
      const run={width,mobile,posts:[],reads:[],shots:[]};
      report.cases.push(run);
      const state={};
      page.on('pageerror',e=>report.errors.push(e.message));
      await ctx.route('**/*',async route=>{
        const req=route.request(), u=new URL(req.url());
        const env=req.headers()['x-bdp-environment']||'a';
        const name=u.pathname.slice(7);
        const data=fixture(env,state);
        if(u.origin===origin && req.method()==='GET' && staticFile(u.pathname)) {
          return route.fulfill(await new Promise((resolve,reject)=>{
            get(origin+u.pathname,{agent:false},res=>{
              const chunks=[];
              res.on('data',chunk=>chunks.push(chunk));
              res.on('end',()=>resolve({body:Buffer.concat(chunks),contentType:res.headers['content-type']}));
              res.on('error',reject);
            }).on('error',reject);
          }));
        }
        if(u.origin===origin && u.pathname.startsWith('/api/v1/')) {
          if(!['/auth/me','/auth/csrf','/environments'].includes(name) && env!=='a'){
            report.errors.push('wrong scope');return route.abort();
          }
          const probe=name==='/clusters/test-connection' && req.method()==='POST';
          const save=(name==='/clusters' && req.method()==='POST') || (name==='/clusters/11' && req.method()==='PUT');
          if((probe||save) && env==='a'){
            const body=req.postDataJSON();
            const {environmentCode,clusterCode,verifyNow,status,optVersion,defaultCluster}=body;
            run.posts.push({name,environmentCode,clusterCode,verifyNow,status,optVersion,defaultCluster});
            const reply=await (probe?state.test:state.save)(body,data['/clusters'][0]);
            return route.fulfill(reply);
          }
          if(req.method()==='GET' && Object.hasOwn(data,name)){
            run.reads.push(name);
            if(name==='/clusters/11' && state.gone)return route.fulfill({status:404,json:{success:false,message:'QA_INTERNAL'}});
            if(state.read){
              const reply=await state.read(name,data[name]);
              if(reply)return route.fulfill(reply);
            }
            if(name==='/datasources' && state.fail)return route.fulfill({status:503,json:{success:false,message:'QA unavailable'}});
            return route.fulfill({json:{success:true,data:data[name]}});
          }
        }
        report.errors.push([req.method(),u.pathname]);
        return route.abort();
      });
      await page.addInitScript(m=>{
        if(!localStorage.getItem('bdp.console.locale'))localStorage.setItem('bdp.console.locale','zh-TW');
        localStorage.setItem('bdp-theme',m?'dark':'light');
      },mobile);
      const shot=async name=>{
        const file=phase+'-'+width+'-'+name+'.png';
        await page.screenshot({path:decodeURIComponent(new URL(file,dir).pathname).replace(/^\/(\w:)/,'$1'),animations:'disabled'});
        run.shots.push(file);
        assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
      };
      try{
        await scenario({page,run,state,shot,after:phase==='after',open:path=>page.goto(origin+path),
          click:l=>mobile?l.tap():l.click(),tid:id=>page.getByTestId(id),loc:s=>page.locator(s)});
        assert.deepEqual(report.errors,[]);
        run.passed=true;
        console.log(width,'OK');
      }catch(e){
        console.log((await page.locator('body').innerText()).slice(-800),report.errors);
        throw e;
      }finally{await ctx.close()}
    }
  }finally{
    await browser?.close();
    await stop(server);
    report.stopped=!server.listening;
    writeFileSync(new URL(phase+'.json',dir),JSON.stringify(report,null,2)+'\n');
  }
}
