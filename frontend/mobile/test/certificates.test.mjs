import assert from 'node:assert/strict';
import test from 'node:test';
import { CERTIFICATE_PAGE_SIZE, createCertificateApi } from '../src/certificates.ts';
import { createSessionStore } from '../src/session.ts';

const baseUrl = 'https://api.nexora.test';
const account = { user: { id: 'account-a', email: 'a@example.test' }, accessToken: 'account-a' };
const enrollmentId = 'e1000000-0000-4000-8000-000000000001';
const sampleCert = {
  id: 'c1000000-0000-4000-8000-000000000001',
  certificateNumber: 'NX-2026-ABCDEF1234',
  enrollmentId,
  courseId: 'c2000000-0000-4000-8000-000000000002',
  companyId: 'a1000000-0000-4000-8000-000000000001',
  userId: 'account-a',
  revisionId: 'd1000000-0000-4000-8000-000000000001',
  revisionNumber: 1,
  courseTitle: 'Java desde cero',
  companyName: 'Nexora Academy',
  learnerName: 'Carla Cert',
  completedLessons: 2,
  totalLessons: 2,
  averageExerciseScorePercent: 100,
  issuedAt: '2026-12-06T00:00:00Z',
};
const signal = new AbortController().signal;

function createStore() {
  return createSessionStore(async token => ({ userId: token, expiresAt: '2026-12-06T01:00:00Z' }), async () => {});
}

test('lists issued certificates and supports idempotent certificate issuance', async () => {
  let calls = 0;
  const api = createCertificateApi(baseUrl, async (url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer account-a');
    if (url.pathname === '/api/v1/me/certificates') {
      assert.equal(options.method, 'GET');
      assert.equal(url.searchParams.get('limit'), String(CERTIFICATE_PAGE_SIZE));
      assert.equal(url.searchParams.get('offset'), '0');
      return Response.json({ items: [sampleCert], limit: CERTIFICATE_PAGE_SIZE, offset: 0, hasMore: false });
    }
    assert.equal(url.pathname, `/api/v1/enrollments/${enrollmentId}/certificate`);
    assert.equal(options.method, 'POST');
    return Response.json(sampleCert, { status: calls++ === 0 ? 201 : 200 });
  });

  const list = await api.list(0, account.accessToken, signal);
  assert.deepEqual(list?.items, [sampleCert]);
  assert.deepEqual(await api.issue(enrollmentId, account.accessToken, signal), sampleCert);
  assert.deepEqual(await api.issue(enrollmentId, account.accessToken, signal), sampleCert);
});

test('handles 409 incomplete course and clears session on 401 or insecure URL', async () => {
  const conflictApi = createCertificateApi(baseUrl, async () => new Response(null, { status: 409 }));
  await assert.rejects(() => conflictApi.issue(enrollmentId, account.accessToken, signal), /100 %/);

  const unauthApi = createCertificateApi(baseUrl, async () => new Response(null, { status: 401 }));
  const store = createStore();
  await store.start(account);
  assert.equal(await store.runVerified((token, reqSignal) => unauthApi.list(0, token, reqSignal)), undefined);
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut', rejected: true });

  const insecureApi = createCertificateApi('http://api.nexora.test');
  await assert.rejects(() => insecureApi.list(0, account.accessToken, signal), /HTTPS/);
});

test('sign-out aborts and discards late certificate list responses', async () => {
  const store = createStore();
  await store.start(account);
  const pending = Promise.withResolvers();
  const api = createCertificateApi(baseUrl, async () => pending.promise);
  const req = store.runVerified((token, reqSignal) => api.list(0, token, reqSignal));

  await store.signOut();
  pending.resolve(Response.json({ items: [sampleCert], limit: CERTIFICATE_PAGE_SIZE, offset: 0, hasMore: false }));
  assert.equal(await req, undefined);
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut' });
});
