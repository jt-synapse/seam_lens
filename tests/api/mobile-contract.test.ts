import { readFile, readdir } from 'node:fs/promises';
import { PGlite } from '@electric-sql/pglite';
import { vector } from '@electric-sql/pglite/vector';
import { afterAll, afterEach, beforeAll, beforeEach, expect, it, vi } from 'vitest';
import { GET as gallery } from '@/app/api/v1/archetypes/route';
import { POST as analyze } from '@/app/api/v1/search/analyze/route';
import { POST as query } from '@/app/api/v1/search/query/route';
import * as database from '@/lib/db';
import { seedSyntheticCatalog } from '../../supabase/seed/synthetic-catalog';

const origin = 'https://mobile.example';
const slug = 'square-neck-puff-midi';
const paths = { gallery: '/api/v1/archetypes', analyze: '/api/v1/search/analyze', query: '/api/v1/search/query' };
const headers = { 'x-vercel-forwarded-for': '203.0.113.10' };
const db = new PGlite({ extensions: { vector } });
const getGallery = () => gallery(new Request(origin + paths.gallery, { headers }));

function post(path: string, body: object) {
  return new Request(origin + path, {
    method: 'POST', headers: { ...headers, 'content-type': 'application/json' }, body: JSON.stringify(body),
  });
}

async function checkExample(name: string, response: Response, status = 200) {
  expect(response.status).toBe(status);
  const body = await response.json();
  await expect(JSON.stringify(body, null, 2) + '\n').toMatchFileSnapshot('../../contracts/mobile/v1/' + name + '.json');
  return body;
}

beforeAll(async () => {
  const migrations = new URL('../../supabase/migrations/', import.meta.url);
  for (const file of (await readdir(migrations)).filter(name => name.endsWith('.sql')).sort()) {
    await db.exec(await readFile(new URL(file, migrations), 'utf8'));
  }
  // Stable UUIDs keep published examples reproducible across fresh in-memory databases.
  await db.exec(`CREATE SEQUENCE example_ids;
    CREATE FUNCTION example_id() RETURNS uuid LANGUAGE sql AS $$
      SELECT ('10000000-0000-4000-8000-' || lpad(nextval('example_ids')::text, 12, '0'))::uuid
    $$;`);
  for (const table of ['patterns', 'pattern_views', 'pattern_size_bands']) {
    await db.exec('ALTER TABLE ' + table + ' ALTER COLUMN id SET DEFAULT example_id()');
  }
  await db.exec("ALTER TABLE query_sessions ALTER COLUMN id SET DEFAULT '10000000-0000-4000-8000-999999999999'::uuid");
  await seedSyntheticCatalog(db);
  await db.exec(`UPDATE patterns SET status = 'unpublished'
      WHERE slug NOT IN ('solene-square-puff-midi-dress', 'linden-cropped-square-blouse');
    UPDATE pattern_size_bands SET price_cents = NULL WHERE pattern_id IN
      (SELECT id FROM patterns WHERE slug = 'linden-cropped-square-blouse');
    UPDATE pattern_views SET flat_front_image_path = NULL, flat_back_image_path = NULL WHERE pattern_id IN
      (SELECT id FROM patterns WHERE slug = 'linden-cropped-square-blouse');`);
}, 30000);

beforeEach(async () => {
  vi.spyOn(database, 'getDbPool').mockReturnValue(db);
  vi.stubEnv('VERCEL', '1');
  vi.stubEnv('DAILY_AI_BUDGET_USD', '10');
  vi.stubEnv('RATE_LIMIT_IP_SALT', 'synthetic-fixture-salt');
  await db.exec('TRUNCATE rate_limit_windows, query_sessions, search_events, api_usage_ledger');
  await db.query('UPDATE curated_archetypes SET active = (slug = $1)', [slug]);
});
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllEnvs(); });
afterAll(async () => db.close());

it('lists public active samples in display order and handles withdrawal before selection', async () => {
  await db.exec('UPDATE curated_archetypes SET active = true');
  const response = await getGallery();
  expect(response.status).toBe(200);
  expect(response.headers.get('cache-control')).toContain('no-store');
  const items = await response.json();
  const ordered = await db.query<{ slug: string }>('SELECT slug FROM curated_archetypes ORDER BY sort_order, slug');
  expect(items.map((item: { slug: string }) => item.slug)).toEqual(ordered.rows.map(item => item.slug));
  expect(Object.keys(items[0]).sort()).toEqual(['caption', 'defaultFocusRegion', 'imageUrl', 'slug', 'title']);
  await db.exec('UPDATE curated_archetypes SET active = false');
  expect(await (await getGallery()).json()).toEqual([]);
  const stale = await analyze(post(paths.analyze, { archetypeSlug: items[0].slug }));
  expect(stale.status).toBe(404);
  expect((await stale.json()).code).toBe('ARCHETYPE_UNAVAILABLE');
});

it('serves the sample, search, refinement and recovery contracts used by both clients', async () => {
  await checkExample('gallery', await getGallery());
  const search = await checkExample('search', await analyze(post(paths.analyze, { archetypeSlug: slug })));
  const { querySessionId } = search;
  const refine = (options: object) => query(post(paths.query, { querySessionId, ...options }));
  const refined = await checkExample('refined', await refine({ focusRegion: 'bodice_neckline' }));
  expect(refined.results.map((card: { garmentCategory: string }) => card.garmentCategory)).toContain('top');

  const empty = await checkExample('empty', await refine({ filters: { userBustIn: 90 } }));
  expect(empty.results).toEqual([]);
  expect(empty.relaxationHints).toContainEqual(expect.objectContaining({ facet: 'userBustIn' }));
  // Model the stored profile for a partially visible reference using only synthetic data.
  await db.query(`UPDATE query_sessions SET query_status = 'low_visibility_partial',
    warnings = ARRAY['cropped_or_ambiguous_lower_frame'] WHERE id = $1`, [querySessionId]);
  const partial = await checkExample('partial', await refine({ focusRegion: 'bodice_neckline' }));
  expect(partial.results).toContainEqual(expect.objectContaining({
    garmentCategory: 'top', flatBackImageUrl: null, flatFrontImageUrl: null, priceCents: null, hipRangeIn: [null, null],
  }));
  await db.exec("UPDATE query_sessions SET expires_at = now() - interval '1 second'");
  await checkExample('expired', await refine({}), 404);

  // Fill both sides of a minute boundary so the assertion is stable at rollover.
  await db.exec(`INSERT INTO rate_limit_windows (bucket, subject_hash, window_start, hit_count)
    SELECT DISTINCT 'query_min', subject_hash, date_trunc('minute', now()) + delta, 120
    FROM rate_limit_windows CROSS JOIN (VALUES (interval '0 seconds'), (interval '1 minute')) AS windows(delta)
    ON CONFLICT (bucket, subject_hash, window_start) DO UPDATE SET hit_count = 120`);
  const limited = await getGallery();
  expect(Number(limited.headers.get('retry-after'))).toBeGreaterThan(0);
  await checkExample('limited', limited, 429);

  await db.exec("INSERT INTO api_usage_ledger (operation, estimated_cost_usd) VALUES ('search_vision', 100)");
  const bytes = await readFile(new URL('../../eval/fixtures/smoke-v1/images/01-floral-cowl.webp', import.meta.url));
  const upload = new FormData();
  upload.set('file', new Blob([new Uint8Array(bytes)], { type: 'image/webp' }), 'fixture.webp');
  const budget = await analyze(new Request(origin + paths.analyze, { method: 'POST', headers, body: upload }));
  await checkExample('budget', budget, 503);
});
