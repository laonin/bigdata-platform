import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir,readFile} from 'node:fs/promises';
import {createServer} from 'node:http';
const {chromium}=createRequire(import.meta.url)('playwright');
const permissions=['menu:features','tab:features:feature','features:feature:view','tab:features:ai','features:ai:view',
  'datasources:datasource:view','features:feature:draft','button:features:feature:draft','features:feature:confirm','button:features:feature:confirm','features:ai:dialogue','button:features:ai:dialogue'];

export async function startIsolatedUi(round,phase){
  assert.match(round,/^(?:r[0-9]+|dist)$/);
  const server=createServer(async(req,res)=>{
    const file=req.url==='/features'?'/index.html':req.url;
    const type=file==='/index.html'?'text/html':/^\/assets\/[\w.-]+\.(css|js)$/.test(file)?
      file.endsWith('.css')?'text/css':'text/javascript':null;
    if(!type||req.method!=='GET')return res.writeHead(404).end();
    try{
      const body=await readFile((round==='dist'?'dist':'dist-'+round)+file);
      res.writeHead(200,{'Content-Type':type}).end(body);
    }catch{res.writeHead(404).end()}
  });
  // Atomic exclusive bind, retry with an OS-assigned loopback port only on conflict.
  const bind=port=>new Promise((resolve,reject)=>{
    server.once('error',reject);
    server.listen({host:'127.0.0.1',port,exclusive:true},()=>{server.off('error',reject);resolve()});
  });
  if(round==='r102'||process.env.AI_TEST_EPHEMERAL==='1')await bind(0);
  else try{await bind(18182)}catch(e){if(e.code!=='EADDRINUSE')throw e;await bind(0)}
  const origin='http://127.0.0.1:'+server.address().port;
  console.error(round,phase,origin);
  return {origin,close(){server.close();server.closeAllConnections()}};
}

export async function isolated(round,phase,test,staticPort,views){
  if(staticPort!==undefined){
    assert.match(staticPort,/^[1-9][0-9]{0,4}$/);
    assert.ok(+staticPort<=65535 && +staticPort!==18080);
  }
  const out='../target/'+round+'/';
  await mkdir(out,{recursive:true});
  const site=staticPort
    ? {origin:'http://127.0.0.1:'+staticPort,close(){}}
    : await startIsolatedUi(process.env.AI_TEST_BUILD||round,phase);
  if(staticPort)console.error(round,phase,'attached',site.origin);
  const {origin}=site;
  let browser;
  try{
    browser=await chromium.launch({executablePath:process.env.R72_CHROME||'C:/Program Files/Google/Chrome/Application/chrome.exe',
      args:['--disable-background-networking','--disable-component-update','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    for(const [lang,width,height] of views??[['zh-TW',375,812],['en',1366,768],['zh-CN',375,812],['ja',320,568]]){
      const page=await browser.newPage({viewport:{width,height},hasTouch:width<=375,serviceWorkers:'block'});
      const errors=[];
      page.on('pageerror',e=>errors.push(e.message));
      page.setDefaultTimeout(4500);
      const get=id=>page.getByTestId(id);
      const shot=async name=>{
        await page.waitForTimeout(250);
        await page.screenshot({path:out+phase+'-'+lang+'-'+(views?width+'-':'')+name+'.png'});
      };
      async function open(api,source=11,sink=22,enabled=true,fixtures={}){
        const items=[{id:+source,datasourceCode:'kafka_fin_ledger_rt',datasourceType:'KAFKA',candidateDimensions:['user_id']},
          {id:9001,datasourceCode:'other',datasourceType:'KAFKA',candidateDimensions:['user_id']},
          {id:+sink,datasourceCode:'hbase_rt_feature_store',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}]
          .map(x=>({...x,status:'ACTIVE',physicalVerified:true}));
        await page.route('**/*',async route=>{
          const req=route.request(),url=new URL(req.url()),path=url.pathname.replace(/^\/api\/v1/,'');
          if(url.origin!==origin)return route.abort();
          if(req.method()==='GET'&&(url.pathname==='/features'||url.pathname.startsWith('/assets/')))return route.continue();
          const ok=data=>route.fulfill({json:{success:true,data}});
          if(fixtures.catalog && (path==='/features' || path.startsWith('/features/')))return fixtures.catalog({path,req,route,ok});
          if(fixtures.model && ['/ai/config','/ai/status','/ai/models','/ai/config/test'].includes(path))
            return fixtures.model({path,req,route,ok});
          if(path.startsWith('/ai/sessions'))return api({route,req,path,ok});
          if(req.method()!=='GET')return route.abort();
          return ok(({'/auth/me':{id:1,username:round,role:'ADMIN',permissions:fixtures.permissions?.(permissions)??permissions},'/environments':[{id:1,envCode:'default',envName:'QA',status:'ACTIVE'}],
            '/datasources':items,'/ai/status':{environmentId:1,enabled,reachable:enabled,modelAvailable:enabled,modelName:'fixture',localOnly:true,modelDestination:'LOCAL_ONLY'}})[path]??[]);
        });
        await page.addInitScript(l=>{
          // This fixture never touches the browser's storage, even on the baseline build.
          for(const key of ['localStorage','sessionStorage']){
            const values=new Map();
            Object.defineProperty(window,key,{value:{
              get length(){return values.size},
              key:index=>Array.from(values.keys())[index]??null,
              getItem:k=>values.get(k)??null,
              setItem:(k,v)=>values.set(k,String(v)),
              removeItem:k=>values.delete(k),
              clear:()=>values.clear(),
            }});
          }
          localStorage.setItem('bdp.console.locale',l);
        },lang);
        await page.goto(origin+'/features');
        await get('features-tab-ai')[width<=375?'tap':'click']();
      }
      try{
        await test({open,page,get,shot,lang,width,activate:locator=>width<=375?locator.tap():locator.click(),input:get('ai-input'),send:get('ai-send-btn')});
        assert.deepEqual(errors,[]);
        assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
        console.error(lang,width,'PASS');
      }catch(e){await shot('failure');console.error(errors,await page.locator('body').innerText().then(s=>s.slice(-450)));throw e}
      finally{await page.close()}
    }
  }finally{await browser?.close();site.close()}
}
