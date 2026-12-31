import assert from 'node:assert/strict';
import { createServer, get } from 'node:http';
// Based on R83. OS-assigned loopback port and a synthetic cancel endpoint only.
import { once } from 'node:events';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { createHash } from 'node:crypto';

const { chromium } = createRequire(import.meta.url)('playwright');
const phase = process.argv[2];
const stage = process.argv[3];
const locale = process.argv[4] || 'zh-TW';
assert(['before','after','verify'].includes(stage));
assert(['zh-TW','zh-CN','en','ja'].includes(locale));
const host = '127.0.0.1';
const staticFile = path => ['/ops','/jobs','/datasources'].includes(path) ? 'index.html' :
  /^\/assets\/[\w.-]+\.(css|js)$/.test(path) ? path.slice(1) : undefined;
const mime = {html:'text/html', js:'text/javascript', css:'text/css'};
const environments = ['a', 'b'].map((envCode, i) => ({
  id:i+2, envCode, envName:'QA ' + envCode, status:'ACTIVE', defaultEnv:!i
}));
const grants = ['ops:components','jobs:job','datasources:datasource','admin:cluster','admin:environment']
  .flatMap(g => ['menu:' + g.split(':')[0], 'tab:' + g, g + ':view']);
function fixture(env, state) {
  const permissions = grants.filter(p=>!state.revoked || !p.includes('jobs'));
  if (!state.revoked && env==='a') permissions.push('jobs:job:cancel','button:jobs:job:cancel');
  const environmentId=env==='a'?2:3;
  const clusters=['KAFKA','HBASE','FLINK'].map((clusterType,i)=>({
    id:11+i,clusterType,clusterCode:clusterType+env,clusterName:clusterType+env,environmentId,environmentCode:env,
    healthStatus:'UP',status:'ACTIVE',configVersion:1,physicalClusterId:11+i,connectionConfig:{},deploymentMode:'SESSION_REST'
  }));
  const sources=['KAFKA','HBASE_SINK'].map((datasourceType,i)=>({
    id:71+i,clusterId:11+i,datasourceType,datasourceName:datasourceType+env,datasourceCode:datasourceType+env,
    physicalVerified:true,status:'ACTIVE',version:1,environmentId,tableName:'qa'+i,candidateDimensions:['user_id'],
    connectionConfig:{},schemaMetadata:{},storageBinding:{}
  }));
  return {
    '/auth/me': {id:83,username:'qa83',displayName:'QA',role:'OPERATOR',status:'ACTIVE',permissions},
    '/auth/csrf': {}, '/environments':environments, '/cluster-plugins':[],
    '/clusters':clusters, '/jobs':state.rows, '/datasources':sources, '/ops/providers':[],
    '/ops/components': [{instanceCode:env,displayName:'test-'+env,componentType:'KAFKA',
      checkedAt:'2026-09-01T00:02:00Z',status:'DOWN',message:'sample',metrics:{},latencyMs:5}]
  };
}
async function listen(server, port) {
  server.listen({host,port,exclusive:true});
  await once(server,'listening');
}
const stop = server=>new Promise(resolve=>server.close(resolve));
export async function lab(url, scenario) {
  assert(['cancel','overview','race'].includes(phase));
  const entry=readFileSync('dist/index.html','utf8').match(/assets\/index-[\w-]+\.js/)[0];
  const dir=new URL('evidence/'+stage+'/'+locale+'/',url);
  mkdirSync(dir,{recursive:true});
  const entryHash=createHash('sha256').update(readFileSync('dist/'+entry)).digest('hex');
  const report={phase,stage,locale,entry,entryHash,cases:[],errors:[]};
  const server=createServer((req,res)=>{
    const file=staticFile(req.url);
    if(!file || req.method!=='GET') return res.writeHead(404).end();
    res.setHeader('Content-Type',mime[file.split('.').at(-1)]);
    res.end(readFileSync('dist/'+file));
  });
  await listen(server,0);
  report.port=server.address().port;
  assert(![18080,18123].includes(report.port));
  const origin='http://'+host+':'+report.port;
  console.log(phase,origin);
  let browser;
  try {
    browser=await chromium.launch({channel:'chrome',headless:true,args:[
      '--disable-background-networking','--disable-component-update','--disable-sync','--disable-gpu',
      '--renderer-process-limit=1','--no-first-run','--disable-breakpad','--host-resolver-rules=MAP * ~NOTFOUND'
    ]});
    report.chrome=browser.version();
    for(const width of locale==='zh-TW'?[1366,375]:[320]) {
      const mobile=width<768;
      const ctx=await browser.newContext({offline:true,serviceWorkers:'block',locale,
        timezoneId:'Asia/Taipei',viewport:{width,height:width===320?568:mobile?812:768},isMobile:mobile,hasTouch:mobile});
      const page=await ctx.newPage();
      page.setDefaultTimeout(8500);
      const run={width,mobile,posts:[],reads:[],shots:[]};
      report.cases.push(run);
      const state={rows:[]};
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
          if(req.method()==='POST' && name==='/jobs/137/cancel' && state.post && env==='a'){
            const body={name,env,payload:req.postData()};
            run.posts.push(body);
            return state.post(route,body);
          }
          if(req.method()==='GET' && Object.hasOwn(data,name)){
            if(name==='/ops/components')run.probes=(run.probes||0)+1;
            if(name==='/jobs'){
              run.reads.push([env,state.fail?503:state.rows.length]);
              if(state.read)return state.read(route,env);
              if(state.fail)return route.fulfill({status:503,json:{success:false,message:'QA unavailable'}});
            }
            return route.fulfill({json:{success:true,data:data[name]}});
          }
        }
        report.errors.push([req.method(),u.pathname]);
        return route.abort();
      });
      await page.addInitScript(([m,lang])=>{
        localStorage.setItem('bdp.console.locale',lang);
        localStorage.setItem('bdp-theme',m?'dark':'light');
      },[mobile,locale]);
      const shot=async name=>{
        assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
        if(!['stale','updated','returnLost','pendingRetry','poll503','alreadyFinished'].includes(name))return;
        const file=phase+'-'+width+'-'+name+'.png';
        await page.screenshot({path:decodeURIComponent(new URL(file,dir).pathname).replace(/^\/(\w:)/,'$1'),animations:'disabled'});
        run.shots.push(file);
      };
      try{
        await scenario({page,run,state,shot,locale,after:stage!=='before',open:path=>page.goto(origin+path),
          click:l=>mobile?l.tap():l.click(),tid:id=>page.getByTestId(id),loc:s=>page.locator(s)});
        assert.deepEqual(report.errors,[]);
        run.passed=true;
        console.log(width,'OK');
      }catch(e){
        await page.screenshot({path:decodeURIComponent(new URL(phase+'-debug.png',dir).pathname).replace(/^\/(\w:)/,'$1')});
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
