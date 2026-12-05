import { createAuthorizedKtorRequest } from './ktor.ts';

export const ENROLLMENT_PAGE_SIZE = 20;

export type Enrollment = { id: string; courseId: string; courseTitle?: string };
export type EnrollmentPage = { items: Enrollment[]; limit: number; offset: number; hasMore: boolean };

export function createEnrollmentApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);

  return {
    async list(offset: number, token: string, signal: AbortSignal): Promise<EnrollmentPage | null> {
      const params = new URLSearchParams({ limit: String(ENROLLMENT_PAGE_SIZE), offset: String(offset) });
      const { status, data } = await send(`/api/v1/me/enrollments?${params}`, 'GET', token, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudieron cargar tus cursos.');
      if (!isRecord(data) || !Array.isArray(data.items) || !data.items.every(isEnrollment) ||
          data.limit !== ENROLLMENT_PAGE_SIZE || data.offset !== offset || typeof data.hasMore !== 'boolean') {
        throw new Error('El servidor devolvió una lista de cursos inesperada.');
      }
      return { items: data.items, limit: data.limit, offset, hasMore: data.hasMore };
    },
    async enroll(courseId: string, token: string, signal: AbortSignal): Promise<Enrollment | null> {
      const path = `/api/v1/courses/${encodeURIComponent(courseId)}/enrollments`;
      const { status, data } = await send(path, 'POST', token, signal);
      if (status === 401) return null;
      if (status === 404 || status === 409) throw new Error('Este curso ya no admite matrícula gratuita.');
      if (status !== 200 && status !== 201) throw new Error('No se pudo completar la matrícula.');
      if (!isEnrollment(data) || data.courseId.toLowerCase() !== courseId.toLowerCase()) {
        throw new Error('El servidor devolvió una matrícula inesperada.');
      }
      return data;
    },
  };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isEnrollment(value: unknown): value is Enrollment {
  return isRecord(value) && typeof value.id === 'string' && typeof value.courseId === 'string' &&
    (value.courseTitle === undefined || typeof value.courseTitle === 'string');
}
