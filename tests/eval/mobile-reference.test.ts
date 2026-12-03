import { describe, expect, it, vi } from 'vitest';
import { captureReference } from '../../scripts/eval/mobile-reference';

const origin = 'https://staging.example';
const sample = { slug: 'cowl', defaultFocusRegion: 'full_silhouette' };
const result = {
  querySessionId: 'test-session', queryStatus: 'ok',
  results: [{ patternId: 'pattern', viewId: 'view', matchedSizeBandId: 'edition', title: 'Cowl dress', viewLabel: 'A' }],
};

describe('native reference run', () => {
  it('captures ranked views using the selected sample and the same session for refinement', async () => {
    const requests: Array<{path: string; body?: unknown}> = [];
    const request = vi.fn(async (url: URL, init?: RequestInit) => {
      requests.push({path: url.pathname, body: init?.body && JSON.parse(String(init.body))});
      return Response.json(url.pathname.endsWith('/archetypes') ? [sample] : result);
    });
    const reference = await captureReference(origin, sample.slug, request);
    expect(requests).toEqual([
      {path: '/api/v1/archetypes', body: undefined},
      {path: '/api/v1/search/analyze', body: {archetypeSlug: 'cowl', focusRegion: 'full_silhouette', filters: {}}},
      {path: '/api/v1/search/query', body: {querySessionId: 'test-session', focusRegion: 'bodice_neckline', filters: {}}},
    ]);
    expect(reference.initial.views[0]).toMatchObject({viewId: 'view', matchedSizeBandId: 'edition'});
    expect(reference.refinement.views).toEqual(reference.initial.views);
  });

  it('fails clearly for an empty catalog or an unavailable requested reference', async () => {
    await expect(captureReference(origin, undefined, async () => Response.json([]))).rejects.toThrow(/no active samples/i);
    await expect(captureReference(origin, 'other', async () => Response.json([sample]))).rejects.toThrow(/other/);
  });

  it('refuses to record a changed session as comparable rankings', async () => {
    const responses = [[sample], result, {...result, querySessionId: 'other'}];
    await expect(captureReference(origin, undefined, async () => Response.json(responses.shift()))).rejects.toThrow(/session/i);
  });

  it('reports the public error code and records no partial success', async () => {
    const request = vi.fn()
      .mockResolvedValueOnce(Response.json([sample]))
      .mockResolvedValueOnce(Response.json({code: 'RATE_LIMITED', message: 'Please wait.'}, {status: 429}));
    await expect(captureReference(origin, undefined, request)).rejects.toThrow(/429 RATE_LIMITED/);
    expect(request).toHaveBeenCalledTimes(2);
  });
});
