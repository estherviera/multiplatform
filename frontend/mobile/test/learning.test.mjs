import assert from 'node:assert/strict';
import test from 'node:test';
import { completedActivityKeys, createLearningApi, textLessonStatus } from '../src/learning.ts';
import { createSessionStore } from '../src/session.ts';

const courseId = 'c7082a31-834d-48e0-b4a8-febd02ad89e4';
const revisionId = 'f4188c16-2a7f-4e8d-92d9-cd7ffec4c242';
const first = { id: 'lesson-1', activityKey: 'hello', title: 'Hola, mundo', kind: 'text', body: 'Lee el saludo.' };
const second = { id: 'lesson-2', activityKey: 'variables', title: 'Variables', kind: 'text', prerequisiteKey: 'hello' };
const revision = { id: revisionId, courseId, modules: [{ id: 'module-1', title: 'Primeros pasos', lessons: [first, second] }] };
const progress = {
  revisionId, completedLessonIds: [first.id], completedLessons: 1, totalLessons: 2, percent: 50,
};
const initial = {
  revision, canProgress: true,
  progress: { ...progress, completedLessonIds: [], completedLessons: 0, percent: 0 },
};
const apiUrl = 'https://api.nexora.test';
const { signal } = new AbortController();
const account = { user: { id: 'alumno', email: 'alumno@example.test' }, accessToken: 'test-token' };

test('opens the enrolled course with the pinned syllabus and server progress', async () => {
  const api = createLearningApi(apiUrl, async (url, options) => {
    assert.equal(url.pathname, `/api/v1/courses/${courseId}/learning`);
    assert.equal(options.method, 'GET');
    assert.equal(options.headers.Authorization, 'Bearer test-token');
    return Response.json(initial);
  });
  assert.deepEqual(await api.open(courseId, account.accessToken, signal), initial);
});

test('uses the server percentage for completion and its idempotent retry', async () => {
  const api = createLearningApi(apiUrl, async (url, options) => {
    assert.equal(url.pathname, `/api/v1/courses/${courseId}/lessons/${first.id}/complete`);
    assert.equal(options.method, 'POST');
    assert.equal(options.headers.Authorization, 'Bearer test-token');
    assert.equal(options.body, undefined);
    return Response.json(progress);
  });
  assert.deepEqual(await api.complete(courseId, revisionId, first.id, account.accessToken, signal), progress);
  assert.deepEqual(await api.complete(courseId, revisionId, first.id, account.accessToken, signal), progress);
});

test('checks prerequisites, read-only courses and lesson types', () => {
  const before = completedActivityKeys(initial);
  const after = completedActivityKeys({ ...initial, progress });
  assert.equal(textLessonStatus(first, before, true), 'available');
  assert.equal(textLessonStatus(second, before, true), 'locked');
  assert.equal(textLessonStatus(second, after, true), 'available');
  assert.equal(textLessonStatus(first, after, false), 'completed');
  assert.equal(textLessonStatus(second, after, false), 'readOnly');
  assert.equal(textLessonStatus({ ...first, kind: 'exercise' }, before, true), 'exercise');
});

test('denied or unpublished syllabi and failed completions remain errors', async () => {
  for (const [status, message] of [[404, /no está disponible/], [409, /no tiene un temario/], [503, /cargar el temario/]]) {
    const api = createLearningApi(apiUrl, async () => new Response(null, { status }));
    await assert.rejects(api.open(courseId, account.accessToken, signal), message);
  }
  const conflict = createLearningApi(apiUrl, async () => new Response(null, { status: 409 }));
  await assert.rejects(conflict.complete(courseId, revisionId, second.id, account.accessToken, signal), /Actualiza el temario/);
  const badProgress = createLearningApi(apiUrl, async () => Response.json({ ...progress, revisionId: 'other' }));
  await assert.rejects(badProgress.complete(courseId, revisionId, first.id, account.accessToken, signal), /progreso inesperado/);
});

test('session replacement drops pending syllabus or progress responses', async () => {
  const session = createSessionStore(async token => ({
    userId: token === account.accessToken ? account.user.id : 'otra-cuenta',
  }), async () => {});
  await session.start(account);
  const openResponse = Promise.withResolvers();
  const progressResponse = Promise.withResolvers();
  const api = createLearningApi(apiUrl, async (_url, options) =>
    options.method === 'GET' ? openResponse.promise : progressResponse.promise);
  const loading = session.runVerified((token, requestSignal) => api.open(courseId, token, requestSignal));
  const saving = session.runVerified((token, requestSignal) =>
    api.complete(courseId, revisionId, first.id, token, requestSignal));
  await session.signOut();
  await session.start({ user: { id: 'otra-cuenta', email: 'otra@example.test' }, accessToken: 'new-token' });
  openResponse.resolve(Response.json(initial));
  progressResponse.resolve(Response.json(progress));
  assert.equal(await loading, undefined);
  assert.equal(await saving, undefined);
  assert.equal(session.getSnapshot().kind, 'verified');
  assert.equal(session.getSnapshot().identity.userId, 'otra-cuenta');
});

test('a 401 from learning clears the verified session', async () => {
  const session = createSessionStore(async () => ({ userId: account.user.id }), async () => {});
  await session.start(account);
  const api = createLearningApi(apiUrl, async () => new Response(null, { status: 401 }));
  assert.equal(await session.runVerified((token, requestSignal) =>
    api.complete(courseId, revisionId, first.id, token, requestSignal)), undefined);
  assert.deepEqual(session.getSnapshot(), { kind: 'signedOut', rejected: true });
});

test('submits only answer indexes and uses the server grade for the pinned revision', async () => {
  const attempt = { lessonId: 'examen', scorePercent: 83, passed: true };
  const api = createLearningApi(apiUrl, async (url, options) => {
    assert.equal(url.pathname, `/api/v1/courses/${courseId}/lessons/examen/attempts`);
    assert.equal(options.method, 'POST');
    assert.deepEqual(JSON.parse(options.body), { answers: [1, 0] });
    return Response.json({ attempt, progress }, { status: 201 });
  });
  assert.deepEqual(await api.attempt(courseId, revisionId, 'examen', [1, 0], account.accessToken, signal),
    { attempt, progress });
  const denied = createLearningApi(apiUrl, async () => new Response(null, { status: 401 }));
  assert.equal(await denied.attempt(courseId, revisionId, 'examen', [1, 0], account.accessToken, signal), null);
});
