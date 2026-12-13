import { createAuthorizedKtorRequest } from './ktor.ts';

export type Lesson = {
  id: string;
  activityKey: string;
  title: string;
  kind: 'text' | 'exercise';
  body?: string;
  resourceUrl?: string | null;
  exercise?: { questions: { prompt: string; options: string[] }[] } | null;
  prerequisiteKey?: string | null;
};

type Module = { id: string; title: string; lessons: Lesson[] };

export type LearningProgress = {
  revisionId: string;
  completedLessonIds: string[];
  completedLessons: number;
  totalLessons: number;
  percent: number;
};

type Attempt = { lessonId: string; scorePercent: number; passed: boolean };
export type LearningView = {
  revision: { id: string; courseId: string; modules: Module[] };
  progress: LearningProgress;
  canProgress: boolean;
  attempts?: Attempt[];
};

export function createLearningApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);

  return {
    async open(courseId: string, token: string, signal: AbortSignal): Promise<LearningView | null> {
      const { status, data } = await send(`/api/v1/courses/${encodeURIComponent(courseId)}/learning`, 'GET', token, signal);
      if (status === 401) return null;
      if (status === 404) throw new Error('El curso no está disponible para esta cuenta.');
      if (status === 409) throw new Error('El curso aún no tiene un temario publicado.');
      if (status !== 200) throw new Error('No se pudo cargar el temario.');
      if (!isRecord(data) || !isRecord(data.revision) || typeof data.revision.id !== 'string' ||
          data.revision.courseId !== courseId || !Array.isArray(data.revision.modules) ||
          !data.revision.modules.every(isModule) || typeof data.canProgress !== 'boolean') {
        throw new Error('El servidor devolvió un temario inesperado.');
      }
      return {
        revision: { id: data.revision.id, courseId, modules: data.revision.modules },
        progress: parseProgress(data.progress, data.revision.id),
        canProgress: data.canProgress,
        ...(Array.isArray(data.attempts) ? { attempts: data.attempts.filter(isAttempt) } : {}),
      };
    },
    async attempt(courseId: string, revisionId: string, lessonId: string, answers: number[], token: string, signal: AbortSignal) {
      const path = `/api/v1/courses/${encodeURIComponent(courseId)}/lessons/${encodeURIComponent(lessonId)}/attempts`;
      const { status, data } = await send(path, 'POST', token, signal, { answers });
      if (status === 401) return null;
      if (status === 409) throw new Error('El intento ya no está disponible. Actualiza el temario para revisar tus resultados.');
      if (status !== 201 || !isRecord(data) || !isAttempt(data.attempt) || data.attempt.lessonId !== lessonId) {
        throw new Error('No se pudo confirmar el intento.');
      }
      return { attempt: data.attempt, progress: parseProgress(data.progress, revisionId) };
    },
    async complete(courseId: string, revisionId: string, lessonId: string, token: string, signal: AbortSignal): Promise<LearningProgress | null> {
      const path = `/api/v1/courses/${encodeURIComponent(courseId)}/lessons/${encodeURIComponent(lessonId)}/complete`;
      const { status, data } = await send(path, 'POST', token, signal);
      if (status === 401) return null;
      if (status === 404) throw new Error('La lección ya no está disponible para esta cuenta.');
      if (status === 409) throw new Error('La lección no se puede completar ahora. Actualiza el temario y comprueba su estado.');
      if (status !== 200) throw new Error('No se pudo guardar el progreso.');
      const progress = parseProgress(data, revisionId);
      if (!progress.completedLessonIds.includes(lessonId)) {
        throw new Error('El servidor no confirmó que se completara la lección.');
      }
      return progress;
    },
  };
}

export function completedActivityKeys(view: LearningView): Set<string> {
  const completed = new Set(view.progress.completedLessonIds);
  return new Set(view.revision.modules.flatMap(module =>
    module.lessons.filter(lesson => completed.has(lesson.id)).map(lesson => lesson.activityKey),
  ));
}

export function textLessonStatus(lesson: Lesson, completed: ReadonlySet<string>, canProgress: boolean) {
  if (lesson.kind !== 'text') return 'exercise';
  if (completed.has(lesson.activityKey)) return 'completed';
  if (lesson.prerequisiteKey && !completed.has(lesson.prerequisiteKey)) return 'locked';
  return canProgress ? 'available' : 'readOnly';
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isModule(value: unknown): value is Module {
  return isRecord(value) && typeof value.id === 'string' && typeof value.title === 'string' &&
    Array.isArray(value.lessons) && value.lessons.every(isLesson);
}

function isLesson(value: unknown): value is Lesson {
  return isRecord(value) && typeof value.id === 'string' && typeof value.activityKey === 'string' &&
    typeof value.title === 'string' && (value.kind === 'text' || value.kind === 'exercise') &&
    (value.body === undefined || typeof value.body === 'string') &&
    (value.resourceUrl == null || typeof value.resourceUrl === 'string') &&
    (value.exercise == null || (isRecord(value.exercise) && Array.isArray(value.exercise.questions) &&
      value.exercise.questions.every(question => isRecord(question) && typeof question.prompt === 'string' &&
        Array.isArray(question.options) && question.options.every(option => typeof option === 'string')))) &&
    (value.prerequisiteKey == null || typeof value.prerequisiteKey === 'string');
}

function isAttempt(value: unknown): value is Attempt {
  return isRecord(value) && typeof value.lessonId === 'string' &&
    isCount(value.scorePercent) && value.scorePercent <= 100 && typeof value.passed === 'boolean';
}

export function lessonLinks(lesson: Lesson): string[] {
  return [...new Set([lesson.resourceUrl, ...(lesson.body?.match(/https:\/\/[^\s]+/g) ?? [])])].flatMap(value => {
    if (!value) return [];
    try {
      const url = new URL(value);
      return url.protocol === 'https:' && !url.username && !url.password ? [url.href] : [];
    } catch { return []; }
  });
}

function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function parseProgress(value: unknown, revisionId: string): LearningProgress {
  if (!isRecord(value) || value.revisionId !== revisionId ||
      !Array.isArray(value.completedLessonIds) || !value.completedLessonIds.every(id => typeof id === 'string') ||
      !isCount(value.completedLessons) || value.completedLessonIds.length !== value.completedLessons ||
      !isCount(value.totalLessons) || value.completedLessons > value.totalLessons ||
      !isCount(value.percent) || value.percent > 100) {
    throw new Error('El servidor devolvió un progreso inesperado.');
  }
  return {
    revisionId,
    completedLessonIds: value.completedLessonIds,
    completedLessons: value.completedLessons,
    totalLessons: value.totalLessons,
    percent: value.percent,
  };
}
