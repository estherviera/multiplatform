import { createAuthorizedKtorRequest } from './ktor.ts';

export const NOTIFICATION_PAGE_SIZE = 20;

export type NotificationKind = 'company_invitation' | 'certificate_issued' | 'community_comment';

export type InAppNotification = {
  id: string;
  recipientUserId: string;
  companyId?: string | null;
  courseId?: string | null;
  kind: NotificationKind;
  title: string;
  body: string;
  targetType: string;
  targetId: string;
  readAt?: string | null;
  createdAt: string;
};

export type NotificationInboxPage = {
  items: InAppNotification[];
  unreadCount: number;
  limit: number;
  offset: number;
  hasMore: boolean;
};

export type NotificationPreferences = {
  userId: string;
  inAppEnabled: boolean;
  invitationEventsEnabled: boolean;
  certificateEventsEnabled: boolean;
  communityEventsEnabled: boolean;
  updatedAt?: string | null;
};

export type UpdateNotificationPreferences = {
  inAppEnabled: boolean;
  invitationEventsEnabled: boolean;
  certificateEventsEnabled: boolean;
  communityEventsEnabled: boolean;
};

const ALLOWED_KINDS = new Set<string>(['company_invitation', 'certificate_issued', 'community_comment']);

export function createNotificationApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);

  return {
    async list(
      offset: number,
      unreadOnly: boolean,
      token: string,
      signal: AbortSignal,
    ): Promise<NotificationInboxPage | null> {
      const params = new URLSearchParams({
        limit: String(NOTIFICATION_PAGE_SIZE),
        offset: String(offset),
        unreadOnly: unreadOnly ? 'true' : 'false',
      });
      const { status, data } = await send(`/api/v1/me/notifications?${params}`, 'GET', token, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudieron cargar tus notificaciones.');
      if (!isRecord(data) || !Array.isArray(data.items) || !data.items.every(isNotification) ||
          typeof data.unreadCount !== 'number' || !Number.isSafeInteger(data.unreadCount) || data.unreadCount < 0 ||
          data.limit !== NOTIFICATION_PAGE_SIZE || data.offset !== offset || typeof data.hasMore !== 'boolean') {
        throw new Error('El servidor devolvió una bandeja de notificaciones inesperada.');
      }
      return {
        items: data.items,
        unreadCount: data.unreadCount,
        limit: data.limit,
        offset,
        hasMore: data.hasMore,
      };
    },
    async markRead(notificationId: string, token: string, signal: AbortSignal): Promise<InAppNotification | null> {
      const path = `/api/v1/me/notifications/${encodeURIComponent(notificationId)}/read`;
      const { status, data } = await send(path, 'POST', token, signal);
      if (status === 401) return null;
      if (status === 404) throw new Error('La notificación no existe o ya no está disponible.');
      if (status !== 200) throw new Error('No se pudo marcar la notificación como leída.');
      if (!isNotification(data) || data.id.toLowerCase() !== notificationId.toLowerCase()) {
        throw new Error('El servidor devolvió una notificación inesperada.');
      }
      return data;
    },
    async markAllRead(token: string, signal: AbortSignal): Promise<{ markedCount: number; unreadCount: number } | null> {
      const { status, data } = await send('/api/v1/me/notifications/read-all', 'POST', token, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudieron marcar las notificaciones como leídas.');
      if (!isRecord(data) || typeof data.markedCount !== 'number' || !Number.isSafeInteger(data.markedCount) ||
          typeof data.unreadCount !== 'number' || !Number.isSafeInteger(data.unreadCount)) {
        throw new Error('El servidor devolvió una respuesta inesperada.');
      }
      return { markedCount: data.markedCount, unreadCount: data.unreadCount };
    },
    async getPreferences(token: string, signal: AbortSignal): Promise<NotificationPreferences | null> {
      const { status, data } = await send('/api/v1/me/notification-preferences', 'GET', token, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudieron cargar las preferencias de notificación.');
      if (!isPreferences(data)) throw new Error('El servidor devolvió preferencias inesperadas.');
      return data;
    },
    async updatePreferences(
      preferences: UpdateNotificationPreferences,
      token: string,
      signal: AbortSignal,
    ): Promise<NotificationPreferences | null> {
      const { status, data } = await send('/api/v1/me/notification-preferences', 'PUT', token, signal, preferences);
      if (status === 401) return null;
      if (status === 409) throw new Error('Crea tu perfil antes de guardar preferencias de notificación.');
      if (status !== 200) throw new Error('No se pudieron guardar las preferencias de notificación.');
      if (!isPreferences(data)) throw new Error('El servidor devolvió preferencias inesperadas.');
      return data;
    },
  };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isNotification(value: unknown): value is InAppNotification {
  return isRecord(value) &&
    typeof value.id === 'string' &&
    typeof value.recipientUserId === 'string' &&
    (value.companyId == null || typeof value.companyId === 'string') &&
    (value.courseId == null || typeof value.courseId === 'string') &&
    typeof value.kind === 'string' && ALLOWED_KINDS.has(value.kind) &&
    typeof value.title === 'string' &&
    typeof value.body === 'string' &&
    typeof value.targetType === 'string' &&
    typeof value.targetId === 'string' &&
    (value.readAt == null || typeof value.readAt === 'string') &&
    typeof value.createdAt === 'string';
}

function isPreferences(value: unknown): value is NotificationPreferences {
  return isRecord(value) &&
    typeof value.userId === 'string' &&
    typeof value.inAppEnabled === 'boolean' &&
    typeof value.invitationEventsEnabled === 'boolean' &&
    typeof value.certificateEventsEnabled === 'boolean' &&
    typeof value.communityEventsEnabled === 'boolean' &&
    (value.updatedAt == null || typeof value.updatedAt === 'string');
}
