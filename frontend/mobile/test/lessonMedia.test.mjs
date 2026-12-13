import { strict as assert } from 'node:assert';
import { test } from 'node:test';
import { createLessonMediaApi, MAX_PDF_BYTES } from '../src/lessonMedia.ts';

const session = { token: 'test-token', signal: new AbortController().signal };
const base = 'https://ktor.example.test';
const item = { id: 'media', contentType: 'application/pdf', size: 15 };

test('uploads raw PDF bytes to the selected lesson and rejects oversized files before sending', async () => {
  const pdf = new TextEncoder().encode('%PDF-1.7\nSample').buffer;
  let requests = 0;
  const api = createLessonMediaApi(base, async (url, init) => {
    requests++;
    assert.equal(url.pathname, '/api/v1/media/lesson/lesson-1');
    assert.equal(init.method, 'POST');
    assert.equal(init.headers.Authorization, 'Bearer test-token');
    assert.equal(init.headers['Content-Type'], 'application/pdf');
    assert.deepEqual(new Uint8Array(init.body), new Uint8Array(pdf));
    return Response.json(item, { status: 201 });
  });
  assert.deepEqual(await api.upload('lesson-1', pdf, session), item);
  await assert.rejects(api.upload('lesson-1', new ArrayBuffer(MAX_PDF_BYTES + 1), session), /5 MiB/);
  assert.equal(requests, 1);
});

test('queries the latest revision for authors and lists only PDFs from the selected lesson', async () => {
  const revision = { id: 'revision', number: 2, modules: [{ id: 'module', title: 'Module', lessons: [{ id: 'lesson', title: 'Lesson' }] }] };
  const api = createLessonMediaApi(base, async (url, init) => {
    assert.equal(init.method, 'GET');
    if (url.pathname === '/api/v1/companies/company/courses/course/revisions/latest') return Response.json(revision);
    assert.equal(url.pathname, '/api/v1/media/lesson/lesson');
    return Response.json({ items: [item, { ...item, id: 'image', contentType: 'image/png' }] });
  });
  assert.deepEqual(await api.latest('company', 'course', session), revision);
  assert.deepEqual(await api.list('lesson', session), [item]);
});

test('distinguishes an unauthorized download and an unavailable scan without exposing the URL', async () => {
  const loggedOut = createLessonMediaApi(base, async () => new Response(null, { status: 401 }));
  assert.equal(await loggedOut.download(item.id, session), null);
  const unavailable = createLessonMediaApi(base, async () => Response.json({
    error: { code: 'media_storage_unavailable' },
  }, { status: 503 }));
  await assert.rejects(unavailable.upload('lesson', new ArrayBuffer(16), session), /análisis.*no están disponibles/i);
  const invalid = createLessonMediaApi(base, async () => Response.json({ url: 'javascript:void(0)', expiresIn: 60 }));
  await assert.rejects(invalid.download(item.id, session), /no es válido/);
});
