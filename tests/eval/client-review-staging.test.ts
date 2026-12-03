// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { runStagingClientReview } from '../../scripts/eval/client-review';
import profile from '../../eval/fixtures/smoke-v1/profiles/08-shirttail-belt.json';

const service = vi.hoisted(() => ({ query:vi.fn(), launch:vi.fn(), upload:vi.fn(), focus:vi.fn() }));
vi.mock('@/lib/db', () => ({getDbPool:()=>({query:service.query}), closeDbPool:async()=>{}}));
vi.mock('playwright-core', () => ({chromium:{launch:service.launch}}));
let dir: string;
afterEach(async () => {
  vi.unstubAllEnvs();
  vi.clearAllMocks();
  document.body.replaceChildren();
  if (dir) await rm(dir,{recursive:true,force:true});
});

it.each(['live','demo','session-changed'])('checks staging evidence in %s mode', async mode => {
  dir = await mkdtemp(join(tmpdir(),'seamlens-review-check-'));
  const files = [join(dir,'shirt.jpg'),join(dir,'henley.jpg')];
  await Promise.all(files.map((file,i)=>writeFile(file,String(i))));
  vi.stubEnv('SEAMLENS_STAGING_URL','https://staging.example');
  vi.stubEnv('DATABASE_URL','test');
  service.query.mockResolvedValue({rows:[{
    vision_model:mode==='demo'?'demo':'gemini-3.5-flash-lite', embedding_model:'gemini-embedding-001',
  }]});
  document.body.innerHTML = '<div class="discovery-grid">'+['a','b','c','d'].map(id=>
    '<article class="pattern-match"><a class="pattern-outbound" href="/go/'+id+'?v=view-'+id+'">Go</a>'+
    '<div class="pattern-chips-matched"><li>Partial placket</li></div></article>').join('')+'</div>';
  const page = {close:vi.fn(), setDefaultTimeout:vi.fn(), locator:(selector:string)=>({
    evaluateAll:(fn:(nodes:Element[])=>unknown)=>fn([...document.querySelectorAll(selector)]),
  })};
  const browser = {newPage:vi.fn().mockResolvedValue(page),close:vi.fn()};
  service.launch.mockResolvedValue(browser);
  const results = ['a','b','c','d'].map(id=>({
    patternId:id,viewId:'view-'+id,makerName:'Maker',title:'Pattern '+id,viewLabel:'View '+id,
  }));
  const result = (id:string)=>({querySessionId:id,extractedProfile:profile,queryStatus:'ok',warnings:[],results});
  service.upload.mockImplementation(async(_page,_origin,image,focus)=>{
    expect(focus).toBe('full_silhouette');
    return {sessionId:image,result:result(image)};
  });
  const id = mode==='session-changed'?'other-session':files[1];
  service.focus.mockResolvedValue({sessionId:id,result:result(id),request:{focusRegion:'bodice_neckline',filters:{}}});
  const out = join(dir,'output');
  const exit = await runStagingClientReview(files,out,{uploadInBrowser:service.upload,focusHenleyBodice:service.focus});
  expect(exit).toBe(mode==='live'?0:1);
  expect(browser.newPage).toHaveBeenCalledTimes(2);
  expect(page.close).toHaveBeenCalledTimes(2);
  expect(browser.close).toHaveBeenCalledOnce();
  const [run] = await readdir(out);
  const report = await readFile(join(out,run,'review.md'),'utf8');
  if (mode==='demo') {
    expect(service.focus).not.toHaveBeenCalled();
    expect(report).toContain('live model provenance');
    expect(report).not.toContain('Pattern a');
  } else {
    expect(service.focus).toHaveBeenCalledOnce();
    expect(report).toContain('View c');
    expect(report).toContain('Partial placket');
    expect(report).not.toContain('Pattern d');
    if (mode==='session-changed') expect(report).toContain('changed the session');
  }
});
