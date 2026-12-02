type AuthUser = { id: string; email: string };
export type AuthSession = { user: AuthUser; accessToken: string };
type Registration = { session: AuthSession | null };

const defaults = {
  invalid_credentials: 'El correo o la contraseña no son correctos.',
  email_not_confirmed: 'Confirma tu correo antes de iniciar sesión.',
  weak_password: 'Elige una contraseña más fuerte.',
  over_email_send_rate_limit: 'Espera un momento antes de volver a intentarlo.',
} as const;

export function createAuthApi(url: string | undefined, publishableKey?: string, request: typeof fetch = fetch) {
  async function post(path: string, body?: object, token?: string) {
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
    const timeout = setTimeout(() => controller.abort(), 10_000);
    try {
      const headers: Record<string, string> = { Accept: 'application/json' };
      if (body) headers['Content-Type'] = 'application/json';
      if (publishableKey) headers.apikey = publishableKey;
      if (token) headers.Authorization = `Bearer ${token}`;
      const response = await request(new URL(endpoint.toString().replace(/\/$/, '') + path), {
        method: 'POST', headers, body: body && JSON.stringify(body), signal: controller.signal,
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
    }
  }

  return {
    async signUp(email: string, password: string): Promise<Registration> {
      const data = await post('/signup', { email, password });
      if (data.access_token) return { session: parseSession(data) };
      if (typeof (data.user ?? data).id !== 'string') throw new Error('No se pudo confirmar el registro.');
      return { session: null };
    },
    async signIn(email: string, password: string): Promise<AuthSession> {
      return parseSession(await post('/token?grant_type=password', { email, password }));
    },
    async signOut(session: AuthSession): Promise<void> {
      await post('/logout?scope=local', undefined, session.accessToken);
    },
  };
}

function parseSession(data: { user?: Partial<AuthUser>; access_token?: unknown }): AuthSession {
  if (typeof data.access_token !== 'string' || typeof data.user?.id !== 'string' || typeof data.user.email !== 'string') {
    throw new Error('Supabase Auth no devolvió una sesión válida.');
  }
  return { user: { id: data.user.id, email: data.user.email }, accessToken: data.access_token };
}
