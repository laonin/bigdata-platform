// Serve only the isolated build and read-only synthetic fixtures. Never forward API traffic.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync} from 'node:fs';

const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
export async function selectionSite(round,{preferredPort=0,touch=false,timezoneId}={}){
const shots=fileURLToPath(new URL('../../target/'+round+'-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const before=process.argv.includes('--before');
const statement="SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))";
const script='DELETE FROM qa.events WHERE id=9;\n'+statement+'\n; SELECT 2';
const source={id:640064,name:'QA synthetic',type:'MYSQL_SQL',availability:'MAPPED',database:'lab64',physicalClusterId:'qa'};
const task={id:8,code:'qa_counts',revision:9,publishedNo:0,state:'DRAFT',draft:{name:'每日事件彙總',type:source.type,folderId:0,
  datasourceId:source.id,owner:'synthetic',script,cron:'0 0 * * * ?',zone:'Asia/Taipei',priority:1,params:{},edges:[{upstreamId:77,cycleOffset:0,decision:'MANUAL_PINNED'}],tags:'',description:'',
  timeoutSeconds:60,retrySeconds:60,maxRetries:0,maxParallel:1,idempotent:false,confirmed:true}};
const doris={id:85,name:'QA Doris',database:'bdp_demo',cluster:'qa-doris',physicalClusterId:'qa-be',type:'DORIS_SQL',availability:'MAPPED'};
const queryTask={...task,id:9,code:'qa_doris',draft:{...task.draft,name:'Doris',type:doris.type,datasourceId:doris.id}};
const other={...doris,id:89,name:'QA East',cluster:'qa-east',physicalClusterId:'east'};
const ignored=[{...other,id:90,availability:'UNMAPPED'},{...other,id:91,availability:'UNVERIFIED'},
 {...other,id:92,database:'other'},{...other,id:5,type:'DORIS_SINK'},{...other,id:94,availability:'CONFLICT'}];
const capabilities=['scheduler:task:testrun','scheduler:task:create','scheduler:task:edit','explorer:doris:sql','scheduler:task:publish',
  'features:ai:dialogue','scheduler:lineage:view','scheduler:instance:log'];
const permissions=['menu:scheduler','menu:explorer','tab:explorer:doris','explorer:doris:view','datasources:datasource:view','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
  ...capabilities.flatMap(x=>[x,'button:'+x])];
const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Studio QA',role:'DATA_DEVELOPER',permissions};
const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
  '/offline-tasks':[task,queryTask],'/offline-tasks/sources':[source,doris],'/offline-tasks/runtime':{enabled:true}};
const writes=[],errors=[];
const server=createServer((req,res)=>{
  const path=new URL(req.url,'http://127.0.0.1').pathname;
  res.setHeader('Cache-Control','no-store');
  if(req.method!=='GET'){writes.push(path);res.writeHead(405);return res.end()}
  if(path.startsWith('/api/v1/')){
    res.setHeader('Content-Type','application/json');
    return res.end(JSON.stringify({success:true,data:data[path.slice(7)]??[]}));
  }
  if(/^\/assets\/[\w.-]+\.(js|css)$/.test(path)){
    res.setHeader('Content-Type',path.endsWith('.css')?'text/css':'text/javascript');
    return res.end(readFileSync(dist+path.slice(1)));
  }
  if(!['/','/offline-tasks','/jobs','/features','/datasources','/login'].includes(path)){res.writeHead(404);return res.end()}
  res.setHeader('Content-Type','text/html; charset=utf-8');return res.end(readFileSync(dist+'index.html'));
});
const serve=port=>new Promise((resolve,reject)=>{
  const fail=error=>reject(error);
  server.once('error',fail);
  server.listen({port,host:'127.0.0.1',exclusive:true},()=>{server.off('error',fail);resolve()});
});
const stop=()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections()});
try {await serve(preferredPort)}
catch(error){if(!preferredPort||error.code!=='EADDRINUSE')throw error;await serve(0)}
const port=server.address().port;
const origin='http://127.0.0.1:'+port;
const dest=origin+'/offline-tasks';
await stop();await serve(port);
const browser=await chromium.launch({channel:'msedge',headless:true});

async function screenshot(p,key){await p.bringToFront();await p.screenshot({path:shots+key+'.png',animations:'disabled',timeout:15000})}

async function setup(locale,width){
  const ctx=await browser.newContext({hasTouch:touch&&width===375,timezoneId,viewport:{width,height:width===375?812:width===390?844:768},serviceWorkers:'block'});
  await ctx.route('**/*',route=>new URL(route.request().url()).origin===origin?route.continue():route.abort());
  ctx.setDefaultTimeout(9000);
  ctx.on('page',p=>p.on('pageerror',error=>errors.push(error.message)));
  await ctx.addInitScript(([locale,width])=>{
    // The initial blank document has no storage origin in some Edge builds.
    if (location.protocol !== 'http:') return;
    if(!localStorage.getItem('bdp.console.locale'))localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme',width===375?'dark':'light');
  },[locale,width]);
  return ctx;
}
return {setup,before,data,actor,permissions,task,source,ignored,doris,other,statement,script,dest,screenshot,writes,errors,browser,stop,port,server,queryTask};
}
