import assert from 'node:assert/strict';
import test from 'node:test';
import { createCourseAdminApi } from '../src/courseAdmin.ts';

const session = { token: 'test-token', signal: new AbortController().signal };

test('uses the scoped inventory and retains the global access flag', async () => {
  const api = createCourseAdminApi('http://127.0.0.1:8080', async (url, options) => {
    const request = new URL(url);
    assert.equal(request.pathname, '/api/v1/me/course-administration');
    assert.equal(request.searchParams.get('companyId'), 'company');
    assert.equal(request.searchParams.get('q'), 'lessons');
    assert.equal(options.headers.Authorization, 'Bearer test-token');
    return Response.json({ items: [], limit: 20, offset: 20, hasMore: false, platformAvailable: true });
  });
  assert.deepEqual(await api.list('staff', session, 20, 'company', ' lessons '),
    { items: [], limit: 20, offset: 20, hasMore: false, platformAvailable: true });
});

test('distinguishes an MFA requirement from an ordinary permission denial', async () => {
  for (const [code, requiresMfa] of [['mfa_reauthentication_required', true], ['global_admin_required', false]]) {
    const api = createCourseAdminApi('http://127.0.0.1:8080', async url => {
      assert.equal(new URL(url).pathname, '/api/v1/platform/courses');
      return Response.json({ error: { code } }, { status: 403 });
    });
    await assert.rejects(() => api.list('platform', session, 0), error => error.requiresMfa === requiresMfa);
  }
});

test('sends an elevated edit through the platform endpoint and accepts an empty success response', async () => {
  const api = createCourseAdminApi('http://127.0.0.1:8080', async (url, options) => {
    assert.equal(new URL(url).pathname, '/api/v1/platform/companies/company/courses/course/classification');
    assert.equal(options.method, 'PUT');
    assert.deepEqual(JSON.parse(options.body), { categoryId: null, topicIds: [] });
    return new Response(null, { status: 204 });
  });
  const course = { id: 'course', companyId: 'company' };
  assert.equal(await api.change('platform', course, { kind: 'classify', categoryId: null, topicIds: [] }, session), true);
  await assert.rejects(() => api.change('platform', course, { kind: 'assign', trainerId: 'other' }, session));
});
