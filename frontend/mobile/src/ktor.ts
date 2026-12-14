export function createAuthorizedKtorRequest(baseUrl: string, request: typeof fetch = fetch) {
  return async (
    path: string,
    method: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE',
    accessToken: string | undefined,
    signal: AbortSignal,
    body?: unknown,
    raw?: { body: ArrayBuffer; contentType: string; timeoutMs: number },
  ) => {
    const url = new URL(path, baseUrl);
    const loopback = ['127.0.0.1', 'localhost', '10.0.2.2'].includes(url.hostname);
    if (url.protocol !== 'https:' && !(loopback && url.protocol === 'http:')) {
      throw new Error('El acceso a la cuenta requiere HTTPS.');
    }

    const controller = new AbortController();
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const timer = setTimeout(abort, raw?.timeoutMs ?? 8_000);
    const headers: Record<string, string> = {
      Accept: 'application/json',
    };
    if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
    const init: RequestInit = {
      method,
      headers,
      redirect: 'error',
      signal: controller.signal,
    };
    if (raw) {
      headers['Content-Type'] = raw.contentType;
      init.body = raw.body;
    } else if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(body);
    }
    try {
      const response = await request(url, init);
      if (response.status === 204) return { status: response.status, data: undefined };
      const data: unknown = response.ok ? await response.json() : undefined;
      const error: unknown = response.ok ? undefined : await response.json().catch(() => undefined);
      return { status: response.status, data, error };
    } finally {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
    }
  };
}
