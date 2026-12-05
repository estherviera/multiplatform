export type VerifiedIdentity = {
  userId: string;
  expiresAt: string;
};

const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

export function createIdentityApi(baseUrl: string, request: typeof fetch = fetch) {
  return {
    async verify(accessToken: string, signal: AbortSignal): Promise<VerifiedIdentity | null> {
      const url = new URL('/api/v1/auth/me', baseUrl);
      const loopback = ['127.0.0.1', 'localhost', '10.0.2.2'].includes(url.hostname);
      if (url.protocol !== 'https:' && !(loopback && url.protocol === 'http:')) {
        throw new Error('La verificación de cuenta requiere HTTPS.');
      }

      const controller = new AbortController();
      const abort = () => controller.abort();
      signal.addEventListener('abort', abort, { once: true });
      if (signal.aborted) abort();
      const timer = setTimeout(abort, 8_000);
      try {
        const response = await request(url, {
          method: 'GET',
          headers: { Accept: 'application/json', Authorization: `Bearer ${accessToken}` },
          redirect: 'error',
          signal: controller.signal,
        });
        if (response.status === 401) return null;
        if (!response.ok) throw new Error('No se pudo verificar la cuenta.');
        return parseIdentity(await response.json());
      } finally {
        clearTimeout(timer);
        signal.removeEventListener('abort', abort);
      }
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
