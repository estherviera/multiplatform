// Servidor DE MENTIRA para probar la app sin backend, base de datos ni Supabase.
// Todo se guarda en memoria y se borra al cerrarlo. No usar fuera de tu ordenador.
import { createHash, randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { categories, courses, modulesFor } from './data.mjs';

const users = new Map(); // token -> usuario

function userFor(email) {
  const hex = createHash('sha256').update(email.toLowerCase()).digest('hex');
  const id = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-4${hex.slice(13, 16)}-a${hex.slice(17, 20)}-${hex.slice(20, 32)}`;
  let user = [...users.values()].find(item => item.id === id);
  if (!user) {
    user = {
      id, email, enrollments: [], completed: new Set(), certificates: [], notifications: [],
      preferences: { inAppEnabled: true, invitationEventsEnabled: true, certificateEventsEnabled: true, communityEventsEnabled: true },
    };
    notify(user, 'company_invitation', 'Bienvenida a Nexora', 'Estás en el modo demo: puedes probarlo todo sin miedo.', 'company', randomUUID());
  }
  return user;
}

function notify(user, kind, title, body, targetType, targetId) {
  user.notifications.unshift({
    id: randomUUID(), recipientUserId: user.id, kind, title, body, targetType, targetId,
    readAt: null, createdAt: new Date().toISOString(),
  });
}

function page(items, query, fallback) {
  const limit = Number(query.get('limit')) || fallback;
  const offset = Number(query.get('offset')) || 0;
  return { items: items.slice(offset, offset + limit), limit, offset, hasMore: offset + limit < items.length };
}

function learning(user, course) {
  const modules = modulesFor(course);
  const lessons = modules.flatMap(module => module.lessons);
  const completedLessonIds = lessons.map(lesson => lesson.id).filter(id => user.completed.has(id));
  const revisionId = `revision-${course.id}`;
  return {
    revision: { id: revisionId, courseId: course.id, modules },
    progress: {
      revisionId, completedLessonIds, completedLessons: completedLessonIds.length, totalLessons: lessons.length,
      percent: Math.floor(completedLessonIds.length * 100 / lessons.length),
    },
    canProgress: true,
  };
}

function auth(method, url, body, token) {
  if (url.pathname === '/signup' || url.pathname === '/token') {
    const email = String(body.email ?? '').trim();
    if (!email) return [400, { error_code: 'invalid_credentials' }];
    const user = userFor(email);
    const accessToken = `demo-${randomUUID()}`;
    users.set(accessToken, user);
    return [200, { access_token: accessToken, user: { id: user.id, email: user.email } }];
  }
  if (url.pathname === '/logout') {
    users.delete(token);
    return [204];
  }
  return [404, {}];
}

function api(method, url, body, token) {
  const path = url.pathname.replace(/^\/api\/v1/, '');
  const query = url.searchParams;

  if (path === '/catalog/taxonomy') return [200, { categories, topics: [] }];
  if (path === '/catalog/courses') {
    const categoryId = query.get('categoryId');
    return [200, page(courses.filter(course => !categoryId || course.categoryId === categoryId), query, 12)];
  }

  const user = users.get(token);
  if (!user) return [401, {}];
  let match;

  if (path === '/auth/me') {
    return [200, { userId: user.id, issuer: 'nexora-demo', audience: 'authenticated', expiresAt: new Date(Date.now() + 86_400_000).toISOString() }];
  }
  if (path === '/me/enrollments') return [200, page(user.enrollments, query, 20)];
  if ((match = path.match(/^\/courses\/([^/]+)\/enrollments$/)) && method === 'POST') {
    const course = courses.find(item => item.id === match[1]);
    if (!course) return [404, {}];
    if (course.priceMinor !== 0) return [409, {}];
    const existing = user.enrollments.find(item => item.courseId === course.id);
    if (existing) return [200, existing];
    const enrollment = { id: randomUUID(), courseId: course.id, courseTitle: course.title };
    user.enrollments.push(enrollment);
    return [201, enrollment];
  }
  if ((match = path.match(/^\/courses\/([^/]+)\/(learning|lessons\/([^/]+)\/complete)$/))) {
    const course = courses.find(item => item.id === match[1]);
    if (!course || !user.enrollments.some(item => item.courseId === course.id)) return [404, {}];
    if (!match[3]) return [200, learning(user, course)];
    if (!modulesFor(course).some(module => module.lessons.some(lesson => lesson.id === match[3]))) return [404, {}];
    user.completed.add(match[3]);
    return [200, learning(user, course).progress];
  }
  if (path === '/me/certificates') return [200, page(user.certificates, query, 20)];
  if ((match = path.match(/^\/enrollments\/([^/]+)\/certificate$/)) && method === 'POST') {
    const enrollment = user.enrollments.find(item => item.id === match[1]);
    if (!enrollment) return [404, {}];
    const existing = user.certificates.find(item => item.enrollmentId === enrollment.id);
    if (existing) return [200, existing];
    const course = courses.find(item => item.id === enrollment.courseId);
    const { revision, progress } = learning(user, course);
    if (progress.percent < 100) return [409, {}];
    const certificate = {
      id: randomUUID(), certificateNumber: `DEMO-${String(user.certificates.length + 1).padStart(4, '0')}`,
      enrollmentId: enrollment.id, courseId: course.id, companyId: course.companyId, userId: user.id,
      revisionId: revision.id, revisionNumber: 1, courseTitle: course.title, companyName: course.companyName,
      learnerName: user.email.split('@')[0], completedLessons: progress.completedLessons,
      totalLessons: progress.totalLessons, issuedAt: new Date().toISOString(),
    };
    user.certificates.unshift(certificate);
    notify(user, 'certificate_issued', 'Certificado emitido', `Ya tienes el certificado de ${course.title}.`, 'certificate', certificate.id);
    return [201, certificate];
  }

  const unread = () => user.notifications.filter(item => !item.readAt).length;
  if (path === '/me/notifications') {
    const items = user.notifications.filter(item => query.get('unreadOnly') !== 'true' || !item.readAt);
    return [200, { ...page(items, query, 20), unreadCount: unread() }];
  }
  if (path === '/me/notifications/read-all') {
    const markedCount = unread();
    user.notifications.forEach(item => { item.readAt ??= new Date().toISOString(); });
    return [200, { markedCount, unreadCount: 0 }];
  }
  if ((match = path.match(/^\/me\/notifications\/([^/]+)\/read$/))) {
    const notification = user.notifications.find(item => item.id === match[1]);
    if (!notification) return [404, {}];
    notification.readAt ??= new Date().toISOString();
    return [200, notification];
  }
  if (path === '/me/notification-preferences') {
    if (method === 'PUT') user.preferences = { ...user.preferences, ...body, updatedAt: new Date().toISOString() };
    return [200, { ...user.preferences, userId: user.id }];
  }
  return [404, {}];
}

// Solo acepta llamadas de la app abierta en este ordenador.
const localOrigin = /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/;

export function listen(handler, port) {
  const server = createServer(async (request, response) => {
    const origin = request.headers.origin;
    if (origin && localOrigin.test(origin)) {
      response.setHeader('Access-Control-Allow-Origin', origin);
      response.setHeader('Access-Control-Allow-Headers', 'Authorization, Content-Type, Accept, apikey');
      response.setHeader('Access-Control-Allow-Methods', 'GET, POST, PUT, OPTIONS');
    }
    if (request.method === 'OPTIONS') return response.writeHead(204).end();
    try {
      let text = '';
      for await (const chunk of request) {
        text += chunk;
        if (text.length > 100_000) throw new Error('Petición demasiado grande');
      }
      const token = request.headers.authorization?.replace(/^Bearer /, '');
      const [status, data] = handler(request.method, new URL(request.url, 'http://localhost'), text ? JSON.parse(text) : {}, token);
      response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
      response.end(data ? JSON.stringify(data) : undefined);
    } catch (error) {
      console.error(error.message);
      response.writeHead(400).end();
    }
  });
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, '127.0.0.1', () => resolve(server));
  });
}

export const startDemoServers = () => Promise.all([listen(api, 8080), listen(auth, 55421)]);
