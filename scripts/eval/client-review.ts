import { access, mkdir, mkdtemp, writeFile } from 'node:fs/promises';
import { basename, join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { chromium, type Browser, type Page } from 'playwright-core';
import { closeDbPool, getDbPool } from '@/lib/db';
import { getGeminiConfig } from '@/lib/env';
import type { SearchExecutionResult } from '@/modules/search/hybrid-ranker';
import { focusHenleyBodice, uploadInBrowser } from './browser';

const labels = {shirtdress:'Shirtdress', henley:'Henley'} as const;
type Garment = keyof typeof labels;
type Focus = 'full_silhouette' | 'bodice_neckline';
type Card = {patternId:string; viewId:string; maker:string; pattern:string; view:string; matched:string[]; differences:string[]};
export type ReviewObservation = {
  sessionId:string; visionModel:string; embeddingModel:string;
  status:SearchExecutionResult['queryStatus']; warnings:string[];
  profile:SearchExecutionResult['extractedProfile']; cards:Card[];
};
type Measure = (garment:Garment, image:string, record:(focus:Focus, data:ReviewObservation)=>void) => Promise<void>;
type Column = {label:string; focus:Focus; photo:string; data?:ReviewObservation; error?:string};
const cell = (value:string) => value.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
  .replaceAll('|','&#124;').replace(/[\r\n]+/g,' ');

function render(columns:Column[], generated:string) {
  const row = (cells:string[]) => '| '+cells.join(' | ')+' |';
  const lines = ['# Shirtdress and Henley staging review', '', generated,
    '', 'Filters cleared. Steph’s views and grades are pending. A completed observation can have zero matches.', '',
    row(['Result',...columns.map(c=>c.label)]),row(['---', ...columns.map(() => '---')])];
  lines.push(row(['Photo', ...columns.map(c => cell(c.photo))]));
  lines.push(row(['Observation',...columns.map(c=>cell(c.error ?? c.data?.status ?? 'Pending'))]));
  for (const rank of [0,1,2]) {
    lines.push(row([String(rank+1), ...columns.map(({data})=>{
      const card = data?.cards[rank];
      if (!card) return !data ? 'Pending' : !data.cards.length && rank===0 ? 'No results' : '—';
      return [cell(card.maker+' · '+card.pattern+' · '+card.view),
        'Matched: '+cell(card.matched.join(', ') || '—'),
        'Differences: '+cell(card.differences.join(', ') || '—')].join('<br>');
    })]));
  }
  for (const {label,focus,data} of columns) {
    if (!data) continue;
    lines.push('', '## '+label,'', 'Session '+data.sessionId+' · '+data.visionModel+' · '+data.embeddingModel,
      '', 'Warnings: '+(data.warnings.map(cell).join(', ') || 'None'),
      '', 'Winning pattern and view IDs in rank order:', ...data.cards.map(c=>'- '+c.patternId+' / '+c.viewId));
    if (focus === 'full_silhouette') {
      lines.push('', 'Extracted construction profile', '', '~~~json', JSON.stringify(data.profile,null,2), '~~~');
    }
  }
  return lines.join('\n')+'\n';
}

export async function runClientReview(files:string[], out:string, measure:Measure) {
  const columns:Column[] = [];
  for (const [i,garment] of (['shirtdress','henley'] as const).entries()) {
    const focuses:Focus[] = garment==='henley' ? ['full_silhouette','bodice_neckline'] : ['full_silhouette'];
    const pending = new Map(focuses.map(focus=>{
      const column:Column = {focus, photo:basename(files[i]), label:labels[garment]+' · '+(focus==='full_silhouette'?'full silhouette':'Bodice & neckline')};
      columns.push(column);
      return [focus,column] as const;
    }));
    try {
      await access(files[i]).catch(()=>{ throw Error('Missing photo: '+basename(files[i])); });
      await measure(garment, resolve(files[i]), (focus,data)=>{ pending.get(focus)!.data=data; });
    } catch (error) {
      for (const column of pending.values()) if (!column.data) column.error = error instanceof Error ? error.message : String(error);
    }
  }
  const date = new Date().toISOString();
  await mkdir(out,{recursive:true});
  const dir = await mkdtemp(join(out,'client-review-'+date.slice(0,10)+'-'));
  const file = join(dir,'review.md');
  await writeFile(file,render(columns,date));
  return {file, complete:columns.every(c=>c.data)};
}

async function readCards(page:Page, result:SearchExecutionResult):Promise<Card[]> {
  const displayed = await page.locator('.discovery-grid .pattern-match').evaluateAll(nodes=>nodes.slice(0,3).map(node=>{
    const link = new URL(node.querySelector('a.pattern-outbound')!.getAttribute('href')!,location.href);
    const chips = (selector:string)=>Array.from(node.querySelectorAll(selector),el=>el.textContent ?? '');
    return {patternId:link.pathname.slice('/go/'.length), viewId:link.searchParams.get('v'),
      matched:chips('.pattern-chips-matched li'), differences:chips('.pattern-chips-diff li')};
  }));
  return result.results.slice(0,3).map((card,i)=>{
    const shown = displayed[i];
    if (shown?.patternId!==card.patternId || shown.viewId!==card.viewId) throw Error('Displayed pattern or view differs from search response');
    return {patternId:card.patternId,viewId:card.viewId,maker:card.makerName,pattern:card.title,view:card.viewLabel,
      matched:shown.matched,differences:shown.differences};
  });
}

export async function runStagingClientReview(args:string[], out='eval/reports', actions = {uploadInBrowser, focusHenleyBodice}) {
  if (args.length!==2) throw Error('Usage: bun run eval:client-review SHIRTDRESS_PHOTO HENLEY_PHOTO');
  if (!process.env.SEAMLENS_STAGING_URL || !process.env.DATABASE_URL) {
    throw Error('Set SEAMLENS_STAGING_URL and DATABASE_URL for the same staging deployment.');
  }
  const url = new URL(process.env.SEAMLENS_STAGING_URL);
  if (url.protocol!=='https:' && !(url.protocol==='http:' && ['127.0.0.1','localhost','[::1]'].includes(url.hostname))) {
    throw Error('Use HTTPS for a remote staging deployment.');
  }
  const models = getGeminiConfig();
  let browser:Browser | undefined;
  try {
    const report = await runClientReview(args,out,async(garment,image,record)=>{
      browser ??= await chromium.launch(process.env.SEAMLENS_CHROME_PATH ?
        {executablePath:process.env.SEAMLENS_CHROME_PATH} : {channel:'chrome'});
      const page = await browser.newPage();
      page.setDefaultTimeout(30_000);
      try {
        const full = await actions.uploadInBrowser(page,url.origin,image,'full_silhouette');
        const {rows:[session]} = await getDbPool().query(
          'SELECT vision_model, embedding_model FROM query_sessions WHERE id=$1',[full.sessionId]);
        if (session?.vision_model!==models.visionModel || session?.embedding_model!==models.embeddingModel) {
          throw Error('Session lacks the configured live model provenance in the staging database.');
        }
        const capture = async(focus:Focus, result:SearchExecutionResult) => record(focus,{
          sessionId:result.querySessionId, visionModel:models.visionModel, embeddingModel:models.embeddingModel,
          profile:result.extractedProfile, status:result.queryStatus, warnings:result.warnings,
          cards:await readCards(page,result),
        });
        await capture('full_silhouette',full.result);
        if (garment==='henley') {
          const bodice = await actions.focusHenleyBodice(page);
          if (bodice.sessionId!==full.sessionId || bodice.request.focusRegion!=='bodice_neckline' ||
              Object.values(bodice.request.filters ?? {}).some(v=>Array.isArray(v) ? v.length>0 : v!=null)) {
            throw Error('Henley refinement changed the session, focus or filters.');
          }
          await capture('bodice_neckline',bodice.result);
        }
      } finally { await page.close(); }
    });
    console.log('Review sheet: '+resolve(report.file));
    return report.complete ? 0 : 1;
  } finally {
    try { await browser?.close(); } finally { await closeDbPool(); }
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href===import.meta.url) {
  runStagingClientReview(process.argv.slice(2)).then(code=>{process.exitCode=code;}).catch(error=>{
    console.error(error.message); process.exitCode=1;
  });
}
