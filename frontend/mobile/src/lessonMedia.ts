import { createAuthorizedKtorRequest } from './ktor.ts';

export const MAX_PDF_BYTES = 5 * 1024 * 1024;
const PDF = 'application/pdf';
export type Attachment = { id: string; contentType: string; size: number };
export type AuthorRevision = {
  id: string; number: number; modules: { id: string; title: string; lessons: { id: string; title: string }[] }[];
};
type Request = { token: string; signal: AbortSignal };

function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object';
}

function entry(value: unknown): value is { id: string; title: string } {
  return record(value) && typeof value.id === 'string' && typeof value.title === 'string';
}

function authorRevision(value: unknown): value is AuthorRevision {
  return record(value) && typeof value.id === 'string' && Number.isSafeInteger(value.number) &&
    Array.isArray(value.modules) && value.modules.every(module => record(module) &&
      Array.isArray(module.lessons) && module.lessons.every(entry) && entry(module));
}

function attachment(value: unknown): value is Attachment {
  return record(value) && typeof value.id === 'string' && typeof value.contentType === 'string' &&
    typeof value.size === 'number' && Number.isSafeInteger(value.size) && value.size > 0;
}

function codeOf(value: unknown): string | undefined {
  return record(value) && record(value.error) && typeof value.error.code === 'string' ? value.error.code : undefined;
}

const errors: Record<string, string> = {
  syllabus_not_found: 'Publica primero una revisión del temario para adjuntar un PDF.',
  course_not_found: 'Este temario no está disponible para esta cuenta.',
  media_not_found: 'El PDF no está disponible para esta cuenta o ya no existe.',
  media_target_not_found: 'No puedes adjuntar archivos a esta lección con tu cuenta.',
  media_quota_exceeded: 'Se alcanzó el límite de archivos de la lección o de almacenamiento del curso.',
  media_storage_unavailable: 'El almacenamiento o el análisis del archivo no están disponibles. Actualiza la lista antes de intentar subirlo otra vez.',
  media_target_changed: 'La lección cambió durante la subida. Actualiza la revisión.',
  media_busy: 'Hay varias subidas en curso. Inténtalo más tarde.',
  persistence_unavailable: 'Los PDF requieren que Ktor tenga configurado el almacenamiento privado y el escáner de archivos.',
};

export function checkPdfSize(size: number) {
  if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_PDF_BYTES) {
    throw new Error('Selecciona un PDF de hasta 5 MiB que contenga datos.');
  }
}

export function createLessonMediaApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);
  const lessonPath = (lessonId: string) => '/api/v1/media/lesson/' + encodeURIComponent(lessonId);

  async function call(path: string, method: 'GET' | 'POST', session: Request, pdf?: ArrayBuffer) {
    const result = await send(path, method, session.token, session.signal, undefined,
      pdf && { body: pdf, contentType: PDF, timeoutMs: 65_000 }).catch(error => {
      if (error instanceof TypeError || error instanceof Error && error.name === 'AbortError') {
        throw new Error(pdf
          ? 'Se interrumpió la conexión. Actualiza la lista para comprobar si se guardó el PDF antes de repetir la subida.'
          : 'No se pudo conectar con Ktor. Inténtalo de nuevo.');
      }
      throw error;
    });
    if (result.status === 401) return null;
    if (result.status >= 400) {
      const code = codeOf(result.error);
      throw new Error((code && errors[code]) || (result.status === 413 ? 'El PDF supera los 5 MiB.'
        : result.status === 422 ? 'El archivo no es un PDF válido o no superó el análisis.'
        : 'No se pudo completar la operación con el PDF.'));
    }
    return result;
  }

  return {
    async latest(companyId: string, courseId: string, session: Request): Promise<AuthorRevision | null> {
      const result = await call(
        `/api/v1/companies/${encodeURIComponent(companyId)}/courses/${encodeURIComponent(courseId)}/revisions/latest`, 'GET', session,
      );
      if (result === null) return null;
      if (result.status !== 200 || !authorRevision(result.data)) throw new Error('La revisión recibida no es válida.');
      return result.data;
    },
    async list(lessonId: string, session: Request): Promise<Attachment[] | null> {
      const result = await call(lessonPath(lessonId), 'GET', session);
      if (result === null) return null;
      if (result.status !== 200 || !record(result.data) || !Array.isArray(result.data.items) || !result.data.items.every(attachment)) {
        throw new Error('La lista de archivos recibida no es válida.');
      }
      return result.data.items.filter(item => item.contentType === PDF);
    },
    async upload(lessonId: string, pdf: ArrayBuffer, session: Request): Promise<Attachment | null> {
      checkPdfSize(pdf.byteLength);
      const result = await call(lessonPath(lessonId), 'POST', session, pdf);
      if (result === null) return null;
      if (result.status !== 201 || !attachment(result.data) || result.data.contentType !== PDF) {
        throw new Error('El servidor no confirmó el PDF. Actualiza la lista antes de repetir la subida.');
      }
      return result.data;
    },
    async download(mediaId: string, session: Request): Promise<{ url: string; expiresIn: number } | null> {
      const result = await call('/api/v1/media/' + encodeURIComponent(mediaId) + '/download', 'POST', session);
      if (result === null) return null;
      if (result.status !== 200 || !record(result.data) || typeof result.data.url !== 'string' ||
          typeof result.data.expiresIn !== 'number' || !Number.isSafeInteger(result.data.expiresIn) || result.data.expiresIn < 1) {
        throw new Error('El enlace temporal recibido no es válido.');
      }
      let url: URL;
      try { url = new URL(result.data.url); } catch { throw new Error('El enlace temporal recibido no es válido.'); }
      const local = ['localhost', '127.0.0.1', '10.0.2.2'].includes(url.hostname);
      if (url.username || url.password || (url.protocol !== 'https:' && !(local && url.protocol === 'http:'))) {
        throw new Error('El enlace temporal recibido no es válido.');
      }
      return { url: url.toString(), expiresIn: result.data.expiresIn };
    },
  };
}

export type LessonMediaApi = ReturnType<typeof createLessonMediaApi>;
