import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { z } from 'zod';
import { FocusRegionSchema } from '../../src/modules/taxonomy/construction-profile';

const gallerySchema = z.array(z.object({
  slug: z.string().min(1),
  defaultFocusRegion: FocusRegionSchema,
}));

// Keep only the public ranking evidence that two devices can compare.
const resultSchema = z.object({
  querySessionId: z.string().min(1),
  queryStatus: z.string(),
  results: z.array(z.object({
    patternId: z.string(),
    viewId: z.string(),
    matchedSizeBandId: z.string(),
    title: z.string(),
    viewLabel: z.string(),
  })),
});

export async function captureReference(
  baseUrl: string,
  slug?: string,
  request: (url: URL, init?: RequestInit) => Promise<Response> = fetch,
) {
  const base = new URL(baseUrl);
  const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname);
  if (base.username || base.password || base.search || base.hash || base.pathname !== '/' ||
      !(base.protocol === 'https:' || (loopback && base.protocol === 'http:'))) {
    throw new Error('Specify the HTTPS origin of the deployment or a local loopback HTTP origin.');
  }

  async function call(path: string, body?: object) {
    const init: RequestInit = { signal: AbortSignal.timeout(45_000) };
    if (body) {
      init.method = 'POST';
      init.headers = { 'Content-Type': 'application/json' };
      init.body = JSON.stringify(body);
    }
    const response = await request(new URL(path, base), init);
    const data = await response.json().catch(() => undefined);
    if (!response.ok) {
      const code = typeof data?.code === 'string' ? ' ' + data.code : '';
      throw new Error(path + ' returned HTTP ' + response.status + code);
    }
    return data;
  }

  const gallery = gallerySchema.parse(await call('/api/v1/archetypes'));
  if (!gallery.length) throw new Error('No active samples are available on this deployment.');
  const selected = slug ? gallery.find(sample => sample.slug === slug) : gallery[0];
  if (!selected) throw new Error('Sample is unavailable: ' + slug);
  const initial = resultSchema.parse(await call('/api/v1/search/analyze', {
    archetypeSlug: selected.slug, focusRegion: selected.defaultFocusRegion, filters: {},
  }));
  const focus = selected.defaultFocusRegion === 'bodice_neckline' ? 'sleeves_armscye' : 'bodice_neckline';
  const refinement = resultSchema.parse(await call('/api/v1/search/query', {
    querySessionId: initial.querySessionId, focusRegion: focus, filters: {},
  }));
  if (refinement.querySessionId !== initial.querySessionId) {
    throw new Error('The session changed during refinement.');
  }
  if (!initial.results.length || !refinement.results.length) {
    throw new Error('The sample must yield ranked views before and after refinement for device comparison.');
  }
  return {
    origin: base.origin, capturedAt: new Date().toISOString(), sample: selected.slug,
    initial: { focus: selected.defaultFocusRegion, status: initial.queryStatus, views: initial.results },
    refinement: { focus, status: refinement.queryStatus, views: refinement.results },
  };
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const [base, slug] = process.argv.slice(2);
  if (!base) {
    console.error('Usage: bun run eval:mobile-reference BASE_URL [SAMPLE_SLUG]');
    process.exitCode = 1;
  } else {
    captureReference(base, slug)
      .then(report => console.log(JSON.stringify(report, null, 2)))
      .catch(error => { console.error(error.message); process.exitCode = 1; });
  }
}
