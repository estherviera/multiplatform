import assert from 'node:assert/strict';
import test from 'node:test';
import { createCatalogApi, formatCoursePrice, PAGE_SIZE } from '../src/catalog.ts';

const sample = {
  id: 'course-a',
  companyId: 'company-a',
  companyName: 'Nexora Academy',
  title: 'Fundamentos',
  categoryId: 'category-a',
  topicIds: ['topic-a'],
  priceMinor: 1250,
  currency: 'EUR',
};

test('sends category, topic and offset to the public Ktor catalog', async () => {
  const page = { items: [sample], limit: PAGE_SIZE, offset: PAGE_SIZE, hasMore: true };
  const api = createCatalogApi('http://127.0.0.1:8080', async (url, options) => {
    assert.equal(url.pathname, '/api/v1/catalog/courses');
    assert.equal(url.searchParams.get('categoryId'), sample.categoryId);
    assert.equal(url.searchParams.get('topicId'), sample.topicIds[0]);
    assert.equal(url.searchParams.get('limit'), String(PAGE_SIZE));
    assert.equal(url.searchParams.get('offset'), String(PAGE_SIZE));
    assert.equal(options.headers.Accept, 'application/json');
    assert.equal(options.headers.Authorization, undefined);
    return Response.json(page);
  });

  assert.deepEqual(await api.courses({ categoryId: sample.categoryId, topicId: sample.topicIds[0], offset: PAGE_SIZE }), page);
});

test('accepts empty results and loads the categories and topics from the API', async () => {
  const empty = { items: [], limit: PAGE_SIZE, offset: 0, hasMore: false };
  const taxonomy = { categories: [{ id: 'category-a', label: 'Tecnología' }], topics: [] };
  const api = createCatalogApi('http://127.0.0.1:8080', async url => Response.json(
    url.pathname.endsWith('/taxonomy') ? taxonomy : empty,
  ));

  assert.deepEqual(await api.courses(), empty);
  assert.deepEqual(await api.taxonomy(), taxonomy);
});

test('separates service failures and malformed responses from an empty catalog', async () => {
  const unavailable = createCatalogApi('http://127.0.0.1:8080', async () => new Response(null, { status: 503 }));
  const invalid = createCatalogApi('http://127.0.0.1:8080', async () => Response.json({ items: [null] }));
  await assert.rejects(() => unavailable.courses(), /base de datos/);
  await assert.rejects(() => invalid.courses(), /formato inesperado/);
});

test('uses the currency precision for paid courses', () => {
  assert.equal(formatCoursePrice(0, 'EUR'), 'Gratis');
  assert.match(formatCoursePrice(1250, 'EUR'), /12,50/);
  assert.match(formatCoursePrice(1250, 'JPY'), /1250/);
});
