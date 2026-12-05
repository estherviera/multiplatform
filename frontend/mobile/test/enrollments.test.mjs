import assert from 'node:assert/strict';
import test from 'node:test';
import { createEnrollmentApi } from '../src/enrollments.ts';
import { createSessionStore } from '../src/session.ts';

const baseUrl = 'https://api.nexora.test';
const courseId = 'c7082a31-834d-48e0-b4a8-febd02ad89e4';
const enrollment = { id: 'my-enrollment', courseId };
const account = { user: { id: 'account-a', email: 'a@example.test' }, accessToken: 'account-a' };
const another = { user: { id: 'account-b', email: 'b@example.test' }, accessToken: 'account-b' };
const signal = new AbortController().signal;
const page = items => ({ items, limit: 20, offset: 0, hasMore: false });

function createStore() {
  return createSessionStore(async token => ({ userId: token, expiresAt: '2026-12-05T19:00:00Z' }), async () => {});
}

test('creates a free enrollment and accepts an idempotent retry', async () => {
  let calls = 0;
  const api = createEnrollmentApi(baseUrl, async (url, options) => {
    assert.equal(url.pathname, `/api/v1/courses/${courseId}/enrollments`);
    assert.equal(options.method, 'POST');
    assert.equal(options.headers.Authorization, 'Bearer account-a');
    assert.equal(options.body, undefined);
    return Response.json(enrollment, { status: calls++ === 0 ? 201 : 200 });
  });
  assert.deepEqual(await api.enroll(courseId, account.accessToken, signal), enrollment);
  assert.deepEqual(await api.enroll(courseId, account.accessToken, signal), enrollment);
});

test('lists a bounded page with titles when present and accepts older responses', async () => {
  const entries = [{ ...enrollment, courseTitle: 'Java desde cero' }, { ...enrollment, id: 'older-enrollment' }];
  const response = { items: entries, limit: 20, offset: 20, hasMore: true };
  const api = createEnrollmentApi(baseUrl, async (url, options) => {
    assert.equal(url.pathname, '/api/v1/me/enrollments');
    assert.equal(url.searchParams.get('offset'), '20');
    assert.equal(url.searchParams.get('limit'), '20');
    assert.equal(options.method, 'GET');
    return Response.json(response);
  });
  assert.deepEqual(await api.list(20, account.accessToken, signal), response);
});

test('an unavailable list can be retried without losing the account', async () => {
  const store = createStore();
  await store.start(account);
  let first = true;
  const api = createEnrollmentApi(baseUrl, async () => {
    if (first) {
      first = false;
      return new Response(null, { status: 503 });
    }
    return Response.json(page([]));
  });
  const list = () => store.runVerified((token, requestSignal) => api.list(0, token, requestSignal));
  await assert.rejects(list, /cargar tus cursos/);
  assert.equal(store.getSnapshot().kind, 'verified');
  assert.deepEqual(await list(), page([]));
});

test('401 on either enrollment request clears the verified session', async () => {
  const api = createEnrollmentApi(baseUrl, async () => new Response(null, { status: 401 }));
  for (const operation of [
    (token, requestSignal) => api.list(0, token, requestSignal),
    (token, requestSignal) => api.enroll(courseId, token, requestSignal),
  ]) {
    const store = createStore();
    assert.equal(await store.runVerified(() => assert.fail('Unexpected guest request')), undefined);
    await store.start(account);
    assert.equal(await store.runVerified(operation), undefined);
    assert.deepEqual(store.getSnapshot(), { kind: 'signedOut', rejected: true });
  }
});

test('sign-out and account replacement discard old lists and late 401 responses', async () => {
  const store = createStore();
  await store.start(account);
  const oldList = Promise.withResolvers();
  const oldPost = Promise.withResolvers();
  const api = createEnrollmentApi(baseUrl, async (_url, options) => {
    if (options.headers.Authorization === 'Bearer account-b') return Response.json(page([]));
    return options.method === 'POST' ? oldPost.promise : oldList.promise;
  });
  const list = () => store.runVerified((token, requestSignal) => api.list(0, token, requestSignal));
  const pendingList = list();
  const pendingPost = store.runVerified((token, requestSignal) => api.enroll(courseId, token, requestSignal));

  await store.signOut();
  await store.start(another);
  oldList.resolve(Response.json(page([enrollment])));
  oldPost.resolve(new Response(null, { status: 401 }));
  assert.equal(await pendingList, undefined);
  assert.equal(await pendingPost, undefined);
  assert.deepEqual(await list(), page([]));
  assert.equal(store.getSnapshot().identity.userId, another.user.id);
});
