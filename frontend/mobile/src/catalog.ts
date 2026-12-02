export type PublicCourse = {
  id: string;
  companyId: string;
  companyName: string;
  title: string;
  categoryId?: string;
  topicIds: string[];
  priceMinor: number;
  currency: string;
};

export type CatalogPage = {
  items: PublicCourse[];
  limit: number;
  offset: number;
  hasMore: boolean;
};

type TaxonomyEntry = { id: string; label: string };
export type CatalogTaxonomy = { categories: TaxonomyEntry[]; topics: TaxonomyEntry[] };
export type CatalogFilters = { categoryId?: string; topicId?: string; offset?: number };

export const PAGE_SIZE = 12;
export const MAX_OFFSET = 10_000;

export function createCatalogApi(baseUrl: string, request: typeof fetch = fetch) {
  async function get(path: string, signal?: AbortSignal): Promise<unknown> {
    const timeout = new AbortController();
    const abort = () => timeout.abort();
    signal?.addEventListener('abort', abort, { once: true });
    if (signal?.aborted) abort();
    const timer = setTimeout(abort, 8_000);
    try {
      const response = await request(new URL(path, baseUrl), {
        headers: { Accept: 'application/json' },
        signal: timeout.signal,
      });
      if (!response.ok) {
        throw new Error(response.status === 503
          ? 'El catálogo no está disponible en el backend. Comprueba su conexión a la base de datos.'
          : `El servidor respondió con HTTP ${response.status}.`);
      }
      return await response.json();
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener('abort', abort);
    }
  }

  return {
    async courses(filters: CatalogFilters = {}, signal?: AbortSignal): Promise<CatalogPage> {
      const query = new URLSearchParams({
        limit: String(PAGE_SIZE),
        offset: String(filters.offset ?? 0),
      });
      if (filters.categoryId) query.set('categoryId', filters.categoryId);
      if (filters.topicId) query.set('topicId', filters.topicId);
      const data = await get(`/api/v1/catalog/courses?${query}`, signal);
      if (!isRecord(data) || !Array.isArray(data.items) || !data.items.every(isPublicCourse) ||
          !Number.isSafeInteger(data.limit) || !Number.isSafeInteger(data.offset) ||
          typeof data.hasMore !== 'boolean') {
        throw new Error('El backend devolvió un catálogo con un formato inesperado.');
      }
      return data as CatalogPage;
    },
    async taxonomy(signal?: AbortSignal): Promise<CatalogTaxonomy> {
      const data = await get('/api/v1/catalog/taxonomy', signal);
      if (!isRecord(data) || !isTaxonomyEntries(data.categories) || !isTaxonomyEntries(data.topics)) {
        throw new Error('El backend devolvió filtros con un formato inesperado.');
      }
      return { categories: data.categories, topics: data.topics };
    },
  };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isTaxonomyEntries(value: unknown): value is TaxonomyEntry[] {
  return Array.isArray(value) && value.every(
    item => isRecord(item) && typeof item.id === 'string' && typeof item.label === 'string',
  );
}

function isPublicCourse(value: unknown): value is PublicCourse {
  return isRecord(value) && typeof value.id === 'string' &&
    typeof value.companyId === 'string' && typeof value.companyName === 'string' &&
    typeof value.title === 'string' && (value.categoryId == null || typeof value.categoryId === 'string') &&
    Array.isArray(value.topicIds) && value.topicIds.every(id => typeof id === 'string') &&
    typeof value.priceMinor === 'number' && Number.isSafeInteger(value.priceMinor) && value.priceMinor >= 0 &&
    typeof value.currency === 'string' && /^[A-Z]{3}$/.test(value.currency);
}

export function formatCoursePrice(priceMinor: number, currency: string): string {
  if (priceMinor === 0) return 'Gratis';
  const formatter = new Intl.NumberFormat('es-ES', { style: 'currency', currency });
  const digits = formatter.resolvedOptions().maximumFractionDigits ?? 2;
  return formatter.format(priceMinor / 10 ** digits);
}
