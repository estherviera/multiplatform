import { createAuthorizedKtorRequest } from './ktor.ts';

export type VerifiedIdentity = {
  userId: string;
  expiresAt: string;
};

const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

export function createIdentityApi(baseUrl: string, request: typeof fetch = fetch) {
  const send = createAuthorizedKtorRequest(baseUrl, request);
  return {
    async verify(accessToken: string, signal: AbortSignal): Promise<VerifiedIdentity | null> {
      const { status, data } = await send('/api/v1/auth/me', 'GET', accessToken, signal);
      if (status === 401) return null;
      if (status !== 200) throw new Error('No se pudo verificar la cuenta.');
      return parseIdentity(data);
    },
    async initialize(accessToken: string, signal: AbortSignal): Promise<boolean> {
      const { status } = await send('/api/v1/me/profile/initialize', 'POST', accessToken, signal);
      if (status === 401) return false;
      if (status !== 204) throw new Error('No se pudo preparar tu perfil.');
      return true;
    },
  };
}

function parseIdentity(data: unknown): VerifiedIdentity {
  if (typeof data === 'object' && data !== null) {
    const { userId, issuer, audience, sessionId, aal, expiresAt } = data as Record<string, unknown>;
    if (typeof userId === 'string' && uuid.test(userId) &&
        typeof issuer === 'string' && issuer.length > 0 &&
        typeof audience === 'string' && audience.length > 0 &&
        (sessionId == null || (typeof sessionId === 'string' && uuid.test(sessionId))) &&
        (aal == null || typeof aal === 'string') &&
        typeof expiresAt === 'string' && Number.isFinite(Date.parse(expiresAt))) {
      return { userId, expiresAt };
    }
  }
  throw new Error('El backend devolvió una identidad con un formato inesperado.');
}
