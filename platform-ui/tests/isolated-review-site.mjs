// Start, restart and close an isolated static build. No backend or dev proxy.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {readFileSync, mkdirSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';

const {chromium} = createRequire(import.meta.url)(process.env.BDP_PW || 'playwright');
export const before = process.argv.includes('--before');
export async function isolatedReview(round,entry,exercise,{ephemeral=process.argv.includes('--ephemeral')}={}) {
  const phase=before?'before':'after';
  // Explicit integration replay uses the caller's UI build and leaves tracked evidence intact.
  const integration = !before && process.argv[2] === 'after';
  const dist = new URL(integration ? '../dist/' : '../../target/'+round+'/'+phase+'/',import.meta.url);
  readFileSync(new URL('index.html',dist));
  const shots = fileURLToPath(new URL(integration && !process.argv.includes('--record')
    ? '../../target/'+round+'/replay/' : '../../docs/ux-review/'+round+'/', import.meta.url));
  mkdirSync(shots, {recursive:true});
  const errors = [];
  const server = createServer((req,res) => {
    const path = new URL(req.url,'http://127.0.0.1').pathname;
    const asset = /^\/assets\/[\w.-]+\.(js|css)$/.test(path);
    if (req.method !== 'GET' || (!asset && path!==entry)) {
      errors.push('Rejected HTTP '+path);
      return res.writeHead(404).end();
    }
    const type = !asset ? 'text/html' : path.endsWith('.css') ? 'text/css' : 'text/javascript';
    res.writeHead(200, {'Cache-Control':'no-store','Content-Type':type+'; charset=utf-8'});
    res.end(readFileSync(new URL(asset ? path.slice(1) : 'index.html',dist)));
  });
  function listen(port) {
    return new Promise((resolve,reject) => {
      server.once('error', reject);
      server.listen(port,'127.0.0.1', () => {
        server.off('error', reject);
        resolve(server.address().port);
      });
    });
  }
  function stop() {
    return new Promise(resolve => { server.close(resolve); server.closeAllConnections(); });
  }
  async function start(port) {
    try { return await listen(port); }
    catch (err) { if(!['EADDRINUSE','EACCES'].includes(err.code) || port===0) throw err; return listen(0); }
  }
  const first = await start(ephemeral?0:18184);
  await stop();
  const origin = 'http://127.0.0.1:'+await start(first);
  console.log('Restarted',origin,before?'baseline':'regression');
  let browser;
  try {
    browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking',
      '--disable-sync','--disable-component-update','--disable-gpu','--renderer-process-limit=1',
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    console.log('Edge',browser.version());
    async function visit(width,permissions,api,actions,locale='zh-TW',
      environments=[{id:1,envCode:'lab',envName:'Lab',defaultEnv:true,status:'ACTIVE'}],
      {theme='light',setup}={}) {
      const mobile=width<=375;
      const ctx=await browser.newContext({viewport:{width,height:width===320?568:mobile?812:850},
        isMobile:mobile,hasTouch:mobile,serviceWorkers:'block'});
      ctx.setDefaultTimeout(12000);
      await ctx.addInitScript(({lang,theme})=>{
        if(location.protocol==='http:'){
          localStorage.setItem('bdp.console.locale',lang);
          localStorage.setItem('bdp-theme',theme);
        }
      },{lang:locale,theme});
      await ctx.route('**/*',async route=>{
        const req=route.request(),url=new URL(req.url());
        if(url.origin!==origin) { errors.push('Blocked non-fixture site');return route.abort(); }
        if(!url.pathname.startsWith('/api/v1/')) return route.continue();
        const path=url.pathname.slice(7);
        const reply=(data,status=200)=>route.fulfill({status,json:status===200?
          {success:true,data}:{success:false,message:'Fixture unavailable',code:'QA_ERROR'}});
        if(req.method()==='GET') {
          if(path==='/auth/me')return reply({id:7,username:'synthetic',displayName:'QA',role:'DATA_DEVELOPER',status:'ACTIVE',permissions});
          if(path==='/auth/csrf')return reply({});
          if(path==='/environments')return reply(environments);
        }
        try {
          assert.ok(environments.some(e=>e.envCode===req.headers()['x-bdp-environment']));
          await api({path,req,url,reply});
        } catch(e) {
          errors.push(e.message);
          await route.abort().catch(()=>{});
        }
      });
      const p=await ctx.newPage();
      p.on('pageerror',e=>errors.push(e.message));
      const id=key=>p.getByTestId(key);
      const click=loc=>mobile?loc.tap():loc.click();
      const center=loc=>loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
      const shot=async(name,focus)=>{
        if(focus) await center(focus);
        await p.screenshot({path:shots+phase+'-'+width+'-'+name+'.png',animations:'disabled'});
        if(!before) assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'horizontal overflow');
      };
      try {
        if(setup) await setup(p);
        await p.goto(origin+entry);
        await actions({p,id,click,center,shot,mobile});
        assert.deepEqual(errors,[]);
      } catch(e) {
        console.log(errors,(await p.locator('body').innerText()).slice(0,590));
        throw e;
      } finally {await ctx.close();}
    }
    await exercise(visit);
    assert.deepEqual(errors,[]);
  } finally {await browser?.close();await stop();}
}

export function latch(){
  let release;
  const wait=new Promise(resolve=>{release=resolve;});
  return {wait,release};
}
