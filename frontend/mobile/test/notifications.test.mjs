import assert from 'node:assert/strict';
import test from 'node:test';
import { createNotificationApi, NOTIFICATION_PAGE_SIZE } from '../src/notifications.ts';
import { createSessionStore } from '../src/session.ts';

const baseUrl = 'https://api.nexora.test';
const account = { user: { id: 'account-a', email: 'a@example.test' }, accessToken: 'account-a' };
const notificationId = 'a1000000-0000-4000-8000-000000000011';
const sampleNotification = {
  id: notificationId,
  recipientUserId: 'account-a',
  companyId: 'c1000000-0000-4000-8000-000000000001',
  courseId: null,
  kind: 'company_invitation',
  title: 'Invitación a Academia',
  body: 'Has recibido una invitación para unirte con rol member.',
  targetType: 'company_invitation',
  targetId: 't1',
  readAt: null,
  createdAt: '2026-12-06T00:00:00Z',
};
const samplePrefs = {
  userId: 'account-a',
  inAppEnabled: true,
  invitationEventsEnabled: false,
  certificateEventsEnabled: true,
  communityEventsEnabled: true,
  updatedAt: '2026-12-06T00:00:00Z',
};
const signal = new AbortController().signal;

function createStore() {
  return createSessionStore(async token => ({ userId: token, expiresAt: '2026-12-06T01:00:00Z' }), async () => {});
}

test('reads inbox, marks individual and all notifications read, and updates preferences with PUT JSON', async () => {
  const api = createNotificationApi(baseUrl, async (url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer account-a');
    if (url.pathname === '/api/v1/me/notifications' && options.method === 'GET') {
      assert.equal(url.searchParams.get('limit'), String(NOTIFICATION_PAGE_SIZE));
      assert.equal(url.searchParams.get('unreadOnly'), 'true');
      return Response.json({
        items: [sampleNotification],
        unreadCount: 1,
        limit: NOTIFICATION_PAGE_SIZE,
        offset: 0,
        hasMore: false,
      });
    }
    if (url.pathname === `/api/v1/me/notifications/${notificationId}/read` && options.method === 'POST') {
      return Response.json({ ...sampleNotification, readAt: '2026-12-06T00:01:00Z' });
    }
    if (url.pathname === '/api/v1/me/notifications/read-all' && options.method === 'POST') {
      return Response.json({ markedCount: 1, unreadCount: 0 });
    }
    if (url.pathname === '/api/v1/me/notification-preferences' && options.method === 'GET') {
      return Response.json(samplePrefs);
    }
    if (url.pathname === '/api/v1/me/notification-preferences' && options.method === 'PUT') {
      assert.equal(options.headers['Content-Type'], 'application/json');
      assert.deepEqual(JSON.parse(String(options.body)), {
        inAppEnabled: true,
        invitationEventsEnabled: false,
        certificateEventsEnabled: true,
        communityEventsEnabled: true,
      });
      return Response.json(samplePrefs);
    }
    assert.fail(`Unexpected request: ${options.method} ${url.pathname}`);
  });

  const inbox = await api.list(0, true, account.accessToken, signal);
  assert.equal(inbox?.unreadCount, 1);
  const read = await api.markRead(notificationId, account.accessToken, signal);
  assert.ok(read?.readAt);
  const all = await api.markAllRead(account.accessToken, signal);
  assert.deepEqual(all, { markedCount: 1, unreadCount: 0 });
  const prefs = await api.getPreferences(account.accessToken, signal);
  assert.equal(prefs?.invitationEventsEnabled, false);
  const updated = await api.updatePreferences({
    inAppEnabled: true,
    invitationEventsEnabled: false,
    certificateEventsEnabled: true,
    communityEventsEnabled: true,
  }, account.accessToken, signal);
  assert.equal(updated?.invitationEventsEnabled, false);
});

test('clears verified session on 401, discards late responses after sign-out, and rejects HTTP remoto', async () => {
  const unauthApi = createNotificationApi(baseUrl, async () => new Response(null, { status: 401 }));
  const store = createStore();
  await store.start(account);
  assert.equal(await store.runVerified((token, reqSignal) => unauthApi.list(0, false, token, reqSignal)), undefined);
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut', rejected: true });

  await store.start(account);
  const pending = Promise.withResolvers();
  const slowApi = createNotificationApi(baseUrl, async () => pending.promise);
  const promise = store.runVerified((token, reqSignal) => slowApi.getPreferences(token, reqSignal));
  await store.signOut();
  pending.resolve(Response.json(samplePrefs));
  assert.equal(await promise, undefined);
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut' });

  const insecureApi = createNotificationApi('http://api.nexora.test');
  await assert.rejects(() => insecureApi.getPreferences(account.accessToken, signal), /HTTPS/);
});
