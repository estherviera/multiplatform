type AuthUser = { id: string; email: string };
export type AuthSession = { user: AuthUser; accessToken: string };
export type TotpFactor = { id: string; label: string };
type Registration = { session: AuthSession | null };

const defaults = {
  invalid_credentials: 'El correo o la contraseña no son correctos.',
  email_not_confirmed: 'Confirma tu correo antes de iniciar sesión.',
  weak_password: 'Elige una contraseña más fuerte.',
  over_email_send_rate_limit: 'Espera un momento antes de volver a intentarlo.',
} as const;

export function createAuthApi(url: string | undefined, publishableKey?: string, request: typeof fetch = fetch) {
  async function send(path: string, body?: object, token?: string, method: 'GET' | 'POST' = 'POST', signal?: AbortSignal) {
    if (!url) throw new Error('El servicio de cuentas no está configurado.');
    const endpoint = new URL(url);
    const loopback = ['127.0.0.1', 'localhost', '10.0.2.2'].includes(endpoint.hostname);
    if (endpoint.protocol !== 'https:' && !(loopback && endpoint.protocol === 'http:')) {
      throw new Error('El acceso a cuentas requiere una conexión HTTPS.');
    }
    if (publishableKey && !publishableKey.startsWith('sb_publishable_')) {
      throw new Error('Configura solo la clave publicable de Supabase.');
    }
    const controller = new AbortController();
    const abort = () => controller.abort();
    signal?.addEventListener('abort', abort, { once: true });
    if (signal?.aborted) abort();
    const timeout = setTimeout(() => controller.abort(), 10_000);
    try {
      const headers: Record<string, string> = { Accept: 'application/json' };
      if (body) headers['Content-Type'] = 'application/json';
      if (publishableKey) headers.apikey = publishableKey;
      if (token) headers.Authorization = `Bearer ${token}`;
      const response = await request(new URL(endpoint.toString().replace(/\/$/, '') + path), {
        method, headers, body: body && JSON.stringify(body), signal: controller.signal, redirect: 'error',
      });
      if (response.status === 204) return {};
      const data = await response.json().catch(() => ({}));
      if (!response.ok) {
        const code = data.error_code as keyof typeof defaults;
        throw new Error(defaults[code] ??
          (response.status === 429 ? 'Espera un momento antes de volver a intentarlo.' : 'No se pudo completar la solicitud de acceso.'));
      }
      return data;
    } catch (error) {
      if (error instanceof Error && (error.name === 'AbortError' || error.name === 'TypeError')) {
        throw new Error('No se pudo conectar con Supabase Auth.');
      }
      throw error;
    } finally {
      clearTimeout(timeout);
      signal?.removeEventListener('abort', abort);
    }
  }

  return {
    async signUp(email: string, password: string): Promise<Registration> {
      const data = await send('/signup', { email, password });
      if (data.access_token) return { session: parseSession(data) };
      if (typeof (data.user ?? data).id !== 'string') throw new Error('No se pudo confirmar el registro.');
      return { session: null };
    },
    async signIn(email: string, password: string): Promise<AuthSession> {
      return parseSession(await send('/token?grant_type=password', { email, password }));
    },
    async signOut(session: AuthSession): Promise<void> {
      await send('/logout?scope=local', undefined, session.accessToken);
    },
    async totpFactors(token: string, signal: AbortSignal): Promise<TotpFactor[]> {
      const { factors } = await send('/user', undefined, token, 'GET', signal);
      if (!Array.isArray(factors)) return [];
      return factors.flatMap(factor =>
        factor?.factor_type === 'totp' && factor.status === 'verified' && typeof factor.id === 'string'
          ? [{ id: factor.id, label: typeof factor.friendly_name === 'string' && factor.friendly_name.trim()
            ? factor.friendly_name : 'Autenticador' }]
          : [],
      );
    },
    async verifyTotp(token: string, factorId: string, code: string, signal: AbortSignal): Promise<string> {
      if (!/^\d{6}$/.test(code)) throw new Error('Introduce un código de seis dígitos.');
      const factorPath = '/factors/' + encodeURIComponent(factorId);
      const challenge = await send(factorPath + '/challenge', {}, token, 'POST', signal);
      if (typeof challenge.id !== 'string') throw new Error('No se pudo iniciar la verificación.');
      const data = await send(factorPath + '/verify', { challenge_id: challenge.id, code }, token, 'POST', signal);
      if (typeof data.access_token !== 'string') throw new Error('No se pudo verificar el código.');
      return data.access_token;
    },
  };
}

function parseSession(data: { user?: Partial<AuthUser>; access_token?: unknown }): AuthSession {
  if (typeof data.access_token !== 'string' || typeof data.user?.id !== 'string' || typeof data.user.email !== 'string') {
    throw new Error('Supabase Auth no devolvió una sesión válida.');
  }
  return { user: { id: data.user.id, email: data.user.email }, accessToken: data.access_token };
}
