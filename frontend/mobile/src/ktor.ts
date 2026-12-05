export function createAuthorizedKtorRequest(baseUrl: string, request: typeof fetch = fetch) {
  return async (path: string, method: 'GET' | 'POST', accessToken: string, signal: AbortSignal) => {
    const url = new URL(path, baseUrl);
    const loopback = ['127.0.0.1', 'localhost', '10.0.2.2'].includes(url.hostname);
    if (url.protocol !== 'https:' && !(loopback && url.protocol === 'http:')) {
      throw new Error('El acceso a la cuenta requiere HTTPS.');
    }

    const controller = new AbortController();
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const timer = setTimeout(abort, 8_000);
    try {
      const response = await request(url, {
        method,
        headers: { Accept: 'application/json', Authorization: `Bearer ${accessToken}` },
        redirect: 'error',
        signal: controller.signal,
      });
      const data: unknown = response.ok ? await response.json() : undefined;
      return { status: response.status, data };
    } finally {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
    }
  };
}
