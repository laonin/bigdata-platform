import test from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';
import {readFileSync} from 'node:fs';
import ts from 'typescript';
import {createElement} from 'react';
import {renderToStaticMarkup} from 'react-dom/server';

test('examples require verified exact bucket size, a current unedited rolling draft and passed validation', async t=>{
  const hooks=registerHooks({
    resolve(specifier, context, next){
      if (specifier.endsWith('I18nContext'))return {shortCircuit:true,url:'data:text/javascript,export const useI18n=()=>({locale:%22en%22})'};
      return next(specifier.startsWith('../utils/')?specifier+'.ts':specifier,context);
    },
    load(url,context,next) {
      if(!url.endsWith('.tsx'))return next(url,context);
      const {outputText}=ts.transpileModule(readFileSync(new URL(url),'utf8'),{
        compilerOptions:{jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020}
      });
      return {format:'module',source:outputText,shortCircuit:true};
    }
  });
  t.after(()=>hooks.deregister());
  const {AiWindowExample}=await import('../src/components/AiWindowExample.tsx');
  const summary={generationMode:'AI_STRUCTURED_COMPILER',windowType:'ROLLING',windowSizeSeconds:900,requiresOfflineBackfill:false};
  const draft={stage:'DRAFT_REVIEW',scriptOrigin:'COMPILER_TEMPLATE',templateDigest:'fixture',
    reviewedUtcBucketMs:60000,validationResult:{valid:true,violations:[]},groovyScript:'g',pythonScript:'p'};
  const render=(d={},s={},groovy='g',python='p')=>renderToStaticMarkup(createElement(AiWindowExample,
    {draft:{...draft,...d,coreLogicSummary:{...summary,...s}},groovy,python}));
  assert.match(render(),/12:20:00 UTC/);
  assert.match(render({reviewedUtcBucketMs:3600000},{windowSizeSeconds:18*3600}),/2026-12-30 19:00:00 UTC/);
  for(const patch of [{stage:'CONFIRMED'},{scriptOrigin:'ADMIN_CUSTOM'},{fxReviewRequired:true},
    {validationResult:{valid:false}},{templateDigest:null},{reviewedUtcBucketMs:null},{reviewedUtcBucketMs:3600000}])
    assert.equal(render(patch),'');
  for(const patch of [{windowType:'SLIDING'},{windowType:'LIFETIME'},{windowSizeSeconds:5400},
    {requiresOfflineBackfill:true},{generationMode:'OTHER'}])assert.equal(render({},patch),'');
  assert.equal(render({}, {}, 'edited'),'');
  assert.equal(render({}, {}, 'g','edited'),'');
});
