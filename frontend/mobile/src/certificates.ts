import { createAuthorizedKtorRequest } from './ktor.ts';

export const CERTIFICATE_PAGE_SIZE = 20;

export type CourseCertificate = {
  id: string;
  certificateNumber: string;
  enrollmentId: string;
  courseId: string;
  companyId: string;
  userId: string;
  revisionId: string;
  revisionNumber: number;
  courseTitle: string;
  companyName: string;
  learnerName: string;
  completedLessons: number;
  totalLessons: number;
  averageExerciseScorePercent?: number | null;
  issuedAt: string;
};

export type CertificatePage = {
  items: CourseCertificate[];
  limit: number;
  offset: number;
  hasMore: boolean;
};

export function createCertificateApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);

  return {
    async list(offset: number, token: string, signal: AbortSignal): Promise<CertificatePage | null> {
      const params = new URLSearchParams({ limit: String(CERTIFICATE_PAGE_SIZE), offset: String(offset) });
      const { status, data } = await send(`/api/v1/me/certificates?${params}`, 'GET', token, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudieron cargar tus certificados.');
      if (!isRecord(data) || !Array.isArray(data.items) || !data.items.every(isCourseCertificate) ||
          data.limit !== CERTIFICATE_PAGE_SIZE || data.offset !== offset || typeof data.hasMore !== 'boolean') {
        throw new Error('El servidor devolvió una lista de certificados inesperada.');
      }
      return { items: data.items, limit: data.limit, offset, hasMore: data.hasMore };
    },
    async issue(enrollmentId: string, token: string, signal: AbortSignal): Promise<CourseCertificate | null> {
      const path = `/api/v1/enrollments/${encodeURIComponent(enrollmentId)}/certificate`;
      const { status, data } = await send(path, 'POST', token, signal);
      if (status === 401) return null;
      if (status === 409) throw new Error('Completa el 100 % del curso antes de emitir tu certificado.');
      if (status === 404) throw new Error('No se encontró la matrícula para emitir el certificado.');
      if (status !== 200 && status !== 201) throw new Error('No se pudo emitir el certificado.');
      if (!isCourseCertificate(data) || data.enrollmentId.toLowerCase() !== enrollmentId.toLowerCase()) {
        throw new Error('El servidor devolvió un certificado inesperado.');
      }
      return data;
    },
  };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isCourseCertificate(value: unknown): value is CourseCertificate {
  return isRecord(value) &&
    typeof value.id === 'string' &&
    typeof value.certificateNumber === 'string' &&
    typeof value.enrollmentId === 'string' &&
    typeof value.courseId === 'string' &&
    typeof value.companyId === 'string' &&
    typeof value.userId === 'string' &&
    typeof value.revisionId === 'string' &&
    typeof value.revisionNumber === 'number' && Number.isSafeInteger(value.revisionNumber) &&
    typeof value.courseTitle === 'string' &&
    typeof value.companyName === 'string' &&
    typeof value.learnerName === 'string' &&
    typeof value.completedLessons === 'number' && Number.isSafeInteger(value.completedLessons) &&
    typeof value.totalLessons === 'number' && Number.isSafeInteger(value.totalLessons) &&
    (value.averageExerciseScorePercent == null ||
      (typeof value.averageExerciseScorePercent === 'number' && Number.isSafeInteger(value.averageExerciseScorePercent))) &&
    typeof value.issuedAt === 'string';
}
