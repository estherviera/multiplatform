import { createAuthorizedKtorRequest } from './ktor.ts';

const actions = ['editTitle', 'classify', 'assignTrainers', 'removeTrainers', 'publish', 'archive', 'publishRevision'] as const;
export type AdminActions = Record<typeof actions[number], boolean>;
export type AdminCourse = {
  id: string; companyId: string; companyName: string; companyStatus: 'active' | 'suspended';
  title: string; status: 'draft' | 'published' | 'archived'; visibility: 'public' | 'unlisted' | 'private';
  categoryId?: string; topicIds: string[]; trainerIds: string[]; primaryTrainerId?: string;
  primaryTrainerActive: boolean; priceMinor: number; currency: string; actions: AdminActions;
};
export type AdminCompany = { id: string; name: string; role: 'company_admin' | 'trainer' };
export type AdminTrainer = { id: string; displayName: string };
export type Page<T> = { items: T[]; limit: number; offset: number; hasMore: boolean };
export type AdminCoursePage = Page<AdminCourse> & { platformAvailable: boolean; staffAccess?: boolean };

type Request = { token: string; signal: AbortSignal };
export type Scope = 'staff' | 'platform';
export type EditableLesson = {
  title: string; activityKey: string; kind: 'text' | 'exercise'; body: string;
  resourceUrl?: string | null; prerequisiteKey?: string | null;
  exercise?: {
    maxAttempts: number; passingScorePercent: number;
    questions: { prompt: string; options: string[]; correctOption: number }[];
  } | null;
};
export type EditableRevision = {
  id: string; number: number; modules: { title: string; lessons: EditableLesson[] }[];
};
export type CourseEdit =
  | { kind: 'rename'; title: string }
  | { kind: 'classify'; categoryId: string | null; topicIds: string[] }
  | { kind: 'publish'; visibility: AdminCourse['visibility']; priceMinor: number; currency: string }
  | { kind: 'archive' }
  | { kind: 'assign' | 'remove' | 'primary'; trainerId: string }
  | { kind: 'revision'; syllabus: unknown };

const errorMessages: Record<string, string> = {
  course_not_found: 'El curso ya no está disponible para esta cuenta.',
  company_not_found: 'La empresa ya no está disponible para esta cuenta.',
  course_not_draft: 'Esta acción requiere que el curso esté en borrador.',
  course_not_published: 'Solo se pueden archivar cursos publicados.',
  active_primary_trainer_required: 'El curso requiere un formador principal activo.',
  course_archived: 'Los cursos archivados conservan su último temario.',
  platform_profile_required: 'Crea primero un perfil de Nexora para publicar el temario.',
  persistence_unavailable: 'El servidor no pudo consultar la base de datos. Inténtalo de nuevo.',
  not_found: 'Esta función no está disponible en el servidor configurado. Comprueba que Ktor está actualizado.',
  auth_verifier_unavailable: 'El servidor no pudo verificar la sesión con Supabase. Inténtalo de nuevo.',
};

export class CourseAdminError extends Error {
  readonly status: number;
  readonly code?: string;

  constructor(status: number, code?: string) {
    super(code && errorMessages[code] || (
      status === 403 ? 'Tu cuenta ya no tiene permiso para esta acción.'
        : status === 409 ? 'El curso cambió. Actualiza el panel antes de intentarlo otra vez.'
        : status === 400 || status === 422 ? 'Revisa los datos del formulario.'
        : status === 429 ? 'Espera un momento antes de volver a intentarlo.'
        : 'No se pudo completar la solicitud. Inténtalo de nuevo.'
    ));
    this.status = status;
    this.code = code;
  }

  get requiresMfa() {
    return this.status === 403 && (this.code === 'mfa_required' || this.code === 'mfa_reauthentication_required');
  }
}

function object(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function strings(value: unknown): value is string[] {
  return Array.isArray(value) && value.every(item => typeof item === 'string');
}

function editableLesson(value: unknown): value is EditableLesson {
  if (!object(value) || typeof value.title !== 'string' || typeof value.activityKey !== 'string' ||
      typeof value.body !== 'string' || (value.resourceUrl != null && typeof value.resourceUrl !== 'string') ||
      (value.prerequisiteKey != null && typeof value.prerequisiteKey !== 'string')) return false;
  if (value.kind === 'text') return value.exercise == null;
  const exercise = value.exercise;
  return value.kind === 'exercise' && object(exercise) &&
    Number.isInteger(exercise.maxAttempts) && Number.isInteger(exercise.passingScorePercent) &&
    Array.isArray(exercise.questions) && exercise.questions.every(question =>
      object(question) && typeof question.prompt === 'string' && strings(question.options) &&
      Number.isInteger(question.correctOption));
}

function editableRevision(value: unknown): value is EditableRevision {
  return object(value) && typeof value.id === 'string' && typeof value.number === 'number' &&
    Number.isSafeInteger(value.number) && value.number > 0 && Array.isArray(value.modules) &&
    value.modules.every(module => object(module) && typeof module.title === 'string' &&
      Array.isArray(module.lessons) && module.lessons.every(editableLesson));
}

function course(value: unknown): value is AdminCourse {
  if (!object(value)) return false;
  const permissions = value.actions;
  return typeof value.id === 'string' && typeof value.title === 'string' &&
    typeof value.companyId === 'string' && typeof value.companyName === 'string' &&
    ['active', 'suspended'].some(status => status === value.companyStatus) &&
    ['draft', 'published', 'archived'].some(status => status === value.status) &&
    ['public', 'private', 'unlisted'].some(visibility => visibility === value.visibility) &&
    strings(value.topicIds) && strings(value.trainerIds) && typeof value.primaryTrainerActive === 'boolean' &&
    (value.categoryId === undefined || typeof value.categoryId === 'string') &&
    (value.primaryTrainerId === undefined || typeof value.primaryTrainerId === 'string') &&
    typeof value.priceMinor === 'number' && typeof value.currency === 'string' &&
    object(permissions) && actions.every(action => typeof permissions[action] === 'boolean');
}

function page<T>(value: unknown, isItem: (row: unknown) => row is T): Page<T> {
  if (object(value) && Array.isArray(value.items) && value.items.every(isItem) &&
      typeof value.limit === 'number' && Number.isSafeInteger(value.limit) && value.limit > 0 &&
      typeof value.offset === 'number' && Number.isSafeInteger(value.offset) && value.offset >= 0 &&
      typeof value.hasMore === 'boolean') {
    return { items: value.items, limit: value.limit, offset: value.offset, hasMore: value.hasMore };
  }
  throw new Error('El servidor devolvió datos de administración con un formato inesperado.');
}

function company(value: unknown): value is AdminCompany & { status: string } {
  return object(value) && typeof value.id === 'string' && typeof value.name === 'string' &&
    typeof value.role === 'string' && typeof value.status === 'string';
}

function trainer(value: unknown): value is AdminTrainer {
  return object(value) && typeof value.id === 'string' && typeof value.displayName === 'string';
}

export function createCourseAdminApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);
  const api = '/api/v1';
  const id = encodeURIComponent;

  async function call(path: string, method: Parameters<typeof send>[1], session: Request, body?: unknown) {
    const response = await send(api + path, method, session.token, session.signal, body).catch(error => {
      if (error instanceof TypeError || error instanceof Error && error.name === 'AbortError') {
        throw new Error('No se pudo conectar con Ktor. Comprueba la conexión e inténtalo de nuevo.');
      }
      throw error;
    });
    if (response.status === 401) return null;
    if (response.status >= 400) {
      const error = object(response.error) ? response.error.error : undefined;
      const code = object(error) && typeof error.code === 'string' ? error.code : undefined;
      throw new CourseAdminError(response.status, code);
    }
    return { data: response.data };
  }

  return {
    async list(scope: Scope, session: Request, offset: number, companyId?: string, search?: string): Promise<AdminCoursePage | null> {
      const query = new URLSearchParams({ limit: '20', offset: String(offset) });
      if (companyId) query.set('companyId', companyId);
      if (search?.trim()) query.set('q', search.trim());
      const base = scope === 'platform' ? '/platform/courses' : '/me/course-administration';
      const result = await call(base + '?' + query, 'GET', session);
      if (result === null) return null;
      return { ...page(result.data, course),
        platformAvailable: object(result.data) && result.data.platformAvailable === true,
        ...(object(result.data) && typeof result.data.staffAccess === 'boolean' ? { staffAccess: result.data.staffAccess } : {}) };
    },
    async companies(session: Request, offset: number): Promise<Page<AdminCompany> | null> {
      const result = await call('/me/companies?limit=100&offset=' + offset, 'GET', session);
      if (result === null) return null;
      const items = page(result.data, company);
      return { ...items, items: items.items.filter(row => row.status === 'active' && ['trainer', 'company_admin'].includes(row.role)) };
    },
    async trainers(companyId: string, session: Request, offset: number): Promise<Page<AdminTrainer> | null> {
      const result = await call('/companies/' + id(companyId) + '/course-trainers?limit=50&offset=' + offset, 'GET', session);
      return result === null ? null : page(result.data, trainer);
    },
    async revision(scope: Scope, item: AdminCourse, session: Request, number?: number) {
      const path = (scope === 'platform' ? '/platform' : '') +
        '/companies/' + id(item.companyId) + '/courses/' + id(item.id) + '/revisions/editor';
      try {
        const result = await call(path + (number === undefined ? '' : '?number=' + number), 'GET', session);
        if (result === null) return null;
        if (!editableRevision(result.data)) throw new Error('El servidor devolvió un temario inesperado.');
        return result.data;
      } catch (error) {
        if (number === undefined && error instanceof CourseAdminError && error.code === 'syllabus_not_found') return undefined;
        throw error;
      }
    },
    async create(companyId: string, title: string, session: Request) {
      return (await call('/companies/' + id(companyId) + '/courses', 'POST', session, { title })) === null ? null : true;
    },
    async change(scope: Scope, item: AdminCourse, edit: CourseEdit, session: Request) {
      const companyPath = '/companies/' + id(item.companyId) + '/courses/' + id(item.id);
      if (scope === 'platform' && ['assign', 'remove', 'primary'].includes(edit.kind)) {
        throw new Error('Esta acción pertenece al equipo de la empresa.');
      }
      const path = scope === 'platform' ? '/platform' + companyPath : companyPath;
      let response;
      switch (edit.kind) {
        case 'rename': response = await call(path, 'PATCH', session, { title: edit.title }); break;
        case 'classify': response = await call(path + '/classification', 'PUT', session, {
          categoryId: edit.categoryId, topicIds: edit.topicIds,
        }); break;
        case 'publish': response = await call(path + '/publish', 'POST', session, {
          visibility: edit.visibility, priceMinor: edit.priceMinor, currency: edit.currency,
        }); break;
        case 'archive': response = await call(path + '/archive', 'POST', session); break;
        case 'assign': response = await call(path + '/trainers/' + id(edit.trainerId), 'PUT', session); break;
        case 'remove': response = await call(path + '/trainers/' + id(edit.trainerId), 'DELETE', session); break;
        case 'primary': response = await call(path + '/primary-trainer/' + id(edit.trainerId), 'PUT', session); break;
        case 'revision': response = await call(path + '/revisions', 'POST', session, edit.syllabus); break;
      }
      return response === null ? null : true;
    },
  };
}

export type CourseAdminApi = ReturnType<typeof createCourseAdminApi>;
