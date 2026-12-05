import assert from 'node:assert/strict';
import test from 'node:test';
import { createAuthApi } from '../src/auth.ts';
import { createIdentityApi } from '../src/identity.ts';
import { createSessionStore } from '../src/session.ts';

const user = { id: 'bab4fe5d-1534-485c-a6e3-71a214aac963', email: 'person@example.test' };
const session = { user, accessToken: 'access' };
const identity = {
  userId: user.id,
  issuer: 'http://127.0.0.1:55421',
  audience: 'authenticated',
  sessionId: null,
  aal: 'aal1',
  expiresAt: '2026-12-05T19:00:00Z',
};

function createStore(fetchIdentity, revoke = async () => {}) {
  const api = createIdentityApi('https://api.nexora.test', fetchIdentity);
  return createSessionStore(api.verify, revoke);
}

for (const flow of ['signin', 'signup']) {
  test(`verifies the Supabase session from ${flow} with Ktor`, async () => {
    const auth = createAuthApi(identity.issuer, undefined, async () => Response.json({
      user, access_token: session.accessToken,
    }));
    const store = createStore(async (url, options) => {
      assert.equal(url.href, 'https://api.nexora.test/api/v1/auth/me');
      assert.equal(options.method, 'GET');
      assert.equal(options.headers.Authorization, 'Bearer access');
      return Response.json(identity);
    });
    const candidate = flow === 'signin'
      ? await auth.signIn(user.email, 'testing-password')
      : (await auth.signUp(user.email, 'testing-password')).session;

    await store.start(candidate);
    assert.deepEqual(store.getSnapshot(), {
      kind: 'verified', email: user.email, identity: { userId: user.id, expiresAt: identity.expiresAt },
    });
  });
}

test('clears the session and requests sign-in again on 401', async () => {
  let requests = 0;
  const store = createStore(async () => {
    requests++;
    return new Response(null, { status: 401 });
  });

  await store.start(session);
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut', rejected: true });
  await store.retry();
  assert.equal(requests, 1);
});

for (const failure of ['503', 'network']) {
  test(`retries with the same session after a ${failure} failure`, async () => {
    let attempts = 0;
    const store = createStore(async (_url, options) => {
      assert.equal(options.headers.Authorization, 'Bearer access');
      if (++attempts === 1) {
        if (failure === 'network') throw new TypeError('Network failure');
        return new Response(null, { status: 503 });
      }
      return Response.json(identity);
    });

    await store.start(session);
    assert.deepEqual(store.getSnapshot(), { kind: 'unavailable' });
    await store.retry();
    assert.equal(store.getSnapshot().kind, 'verified');
    assert.equal(attempts, 2);
  });
}

test('clears the account immediately on sign-out and discards a late identity response', async () => {
  const response = Promise.withResolvers();
  const revocation = Promise.withResolvers();
  let signal;
  const store = createStore((_url, options) => {
    signal = options.signal;
    return response.promise;
  }, previous => {
    assert.equal(previous, session);
    return revocation.promise;
  });
  const checking = store.start(session);
  assert.deepEqual(store.getSnapshot(), { kind: 'checking' });
  const signingOut = store.signOut();
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut' });
  assert.equal(signal.aborted, true);

  response.resolve(Response.json(identity));
  await checking;
  revocation.reject(new Error('Auth unavailable'));
  await signingOut;
  assert.deepEqual(store.getSnapshot(), { kind: 'signedOut' });
});

test('requires a valid response for the same Supabase user', async () => {
  const malformed = createStore(async () => Response.json({ userId: user.id }));
  await malformed.start(session);
  assert.deepEqual(malformed.getSnapshot(), { kind: 'unavailable' });

  const mismatched = createStore(async () => Response.json({
    ...identity, userId: '4ea95042-36a5-43d2-872e-a7f29de24da4',
  }));
  await mismatched.start(session);
  assert.deepEqual(mismatched.getSnapshot(), { kind: 'signedOut', rejected: true });
});

test('keeps bearer credentials off unencrypted remote connections', async () => {
  let requested = false;
  const api = createIdentityApi('http://api.nexora.test', async () => { requested = true; });
  await assert.rejects(() => api.verify(session.accessToken, new AbortController().signal), /HTTPS/);
  assert.equal(requested, false);
});
