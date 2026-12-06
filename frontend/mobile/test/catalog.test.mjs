import assert from 'node:assert/strict';
import test from 'node:test';
import {
  createCatalogApi,
  formatCoursePrice,
  PAGE_SIZE,
  parseSafeCompanyBranding,
  safeAccentColor,
} from '../src/catalog.ts';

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

test('sanitizes structured companyBranding and drops unsafe HTML, invalid hex colors, and path traversal', async () => {
  const brandedCourse = {
    ...sample,
    companyBranding: {
      displayName: '  Nexora Pro  ',
      tagline: 'Aprende seguro',
      primaryColor: '#1a2b3c',
      accentColor: '#ff5500',
      logoPath: 'companies/company-a/logo.png',
    },
  };
  const unsafeCourse = {
    ...sample,
    id: 'course-b',
    companyBranding: {
      displayName: '<script>alert(1)</script>',
      tagline: 'bad\ncontrol',
      primaryColor: 'javascript:alert(1)',
      secondaryColor: '#123',
      accentColor: '#GGGGGG',
      logoPath: '../secret.png',
      bannerPath: 'https://evil.test/x.png',
    },
  };
  const api = createCatalogApi('http://127.0.0.1:8080', async () => Response.json({
    items: [brandedCourse, unsafeCourse],
    limit: PAGE_SIZE,
    offset: 0,
    hasMore: false,
  }));

  const page = await api.courses();
  assert.deepEqual(page.items[0].companyBranding, {
    displayName: 'Nexora Pro',
    tagline: 'Aprende seguro',
    primaryColor: '#1A2B3C',
    accentColor: '#FF5500',
    logoPath: 'companies/company-a/logo.png',
  });
  assert.equal(page.items[1].companyBranding, undefined);
  assert.equal(safeAccentColor(page.items[0].companyBranding, '#7439EA'), '#FF5500');
  assert.equal(safeAccentColor(page.items[1].companyBranding, '#7439EA'), '#7439EA');
  assert.equal(parseSafeCompanyBranding(null), undefined);
});
