import { getDbPool } from '@/lib/db';
import { listActiveArchetypes } from '@/modules/catalog/archetypes-repo';
import { admitPublicSearch, publicSearchError } from '@/modules/search/public-http';

export const runtime = 'nodejs';
export const dynamic = 'force-dynamic';

export async function GET(request: Request) {
  try {
    const db = getDbPool();
    await admitPublicSearch(db, request, false);
    const samples = await listActiveArchetypes(db);
    return Response.json(samples, { headers: { 'Cache-Control': 'no-store' } });
  } catch (error) {
    return publicSearchError(error);
  }
}
