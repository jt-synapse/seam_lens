import { expect, it, afterEach } from 'vitest';
import { ConstructionProfileV1Schema } from '@/modules/taxonomy/construction-profile';
import { mkdtemp, readFile, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { runClientReview, type ReviewObservation } from '../../scripts/eval/client-review';
import profile from '../../eval/fixtures/smoke-v1/profiles/08-shirttail-belt.json';

const dirs: string[] = [];
afterEach(async () => {
  await Promise.all(dirs.splice(0).map(dir => rm(dir, {recursive:true, force:true})));
});

async function inputs() {
  const dir = await mkdtemp(join(tmpdir(), 'seamlens-review-'));
  dirs.push(dir);
  const files = [join(dir, 'shirt.jpg'), join(dir, 'henley.jpg')];
  await Promise.all(files.map((file, i) => writeFile(file, String(i))));
  return {dir, files};
}
const observation: ReviewObservation = {
  sessionId:'s1', visionModel:'gemini-test', embeddingModel:'embedding-test',
  status:'ok', warnings:[], profile:ConstructionProfileV1Schema.parse(profile), cards:[{patternId:'p1', viewId:'v1', maker:'Maker',
    pattern:'Pattern', view:'View B', matched:['Shirt collar'], differences:['Sleeve length']}],
};

it('writes a comparison for both garments and the Henley refinement, including the profile, view and card reasons', async()=>{
  const {dir,files} = await inputs();
  const path = await runClientReview(files, dir, async (garment, file, record)=>{
    expect(file).toBe(files[garment === 'shirtdress' ? 0 : 1]);
    record('full_silhouette', observation);
    if (garment === 'henley') record('bodice_neckline', {...observation,cards:[]});
  });
  const report = await readFile(path.file,'utf8');
  expect(path.complete).toBe(true);
  for (const part of ['Shirtdress','Henley','Bodice','View B','Shirt collar','Sleeve length',
    'primary_closure','No results','gemini-test']) expect(report).toContain(part);
});

it('preserves earlier evidence if a refinement fails and records missing inputs independently',async()=>{
  const {dir,files} = await inputs();
  const outcome = await runClientReview([join(dir,'missing.jpg'),files[1]],dir,async(garment,_file,record)=>{
    expect(garment).toBe('henley');
    record('full_silhouette',observation);
    throw new Error('Bodice unavailable');
  });
  expect(outcome.complete).toBe(false);
  const report = await readFile(outcome.file,'utf8');
  for (const part of ['missing.jpg','Bodice unavailable','View B']) expect(report).toContain(part);
});

it('includes the public extraction error in a rejected search', async()=>{
  const { uploadInBrowser } = await import('../../scripts/eval/browser');
  const origin = 'https://staging.example';
  const control = {setInputFiles:async()=>{}, selectOption:async()=>{}, evaluate:async()=>{}, click:async()=>{}};
  const page = {
    goto:async()=>{}, url:()=>origin, getByLabel:()=>control, getByRole:()=>control,
    waitForResponse:async()=>({ok:()=>false, status:()=>422,
      json:async()=>({code:'NO_GARMENT_DETECTED',message:'Choose an image with visible garment construction.'})}),
  };
  await expect(uploadInBrowser(page as unknown as import('playwright-core').Page,origin,'photo.jpg','full_silhouette'))
    .rejects.toThrow(/422.*NO_GARMENT_DETECTED.*visible garment construction/);
});
