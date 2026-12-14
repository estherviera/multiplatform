import type { AuthSession } from './auth';
import type { VerifiedIdentity } from './identity';

type SessionState =
  | { kind: 'signedOut'; rejected?: true }
  | { kind: 'checking' }
  | { kind: 'unavailable' }
  | { kind: 'verified'; email: string; identity: VerifiedIdentity };

type VerifyIdentity = (accessToken: string, signal: AbortSignal) => Promise<VerifiedIdentity | null>;

export function createSessionStore(verifyIdentity: VerifyIdentity, revoke: (session: AuthSession) => Promise<void>) {
  let state: SessionState = { kind: 'signedOut' };
  let session: AuthSession | undefined;
  let pending: AbortController | undefined;
  let activeRequests: AbortController | undefined;
  const listeners = new Set<() => void>();

  function publish(next: SessionState) {
    state = next;
    listeners.forEach(listener => listener());
  }

  function clearSession(rejected?: true) {
    pending?.abort();
    pending = undefined;
    activeRequests?.abort();
    activeRequests = undefined;
    session = undefined;
    publish(rejected ? { kind: 'signedOut', rejected } : { kind: 'signedOut' });
  }

  async function check(candidate: AuthSession) {
    pending?.abort();
    const controller = new AbortController();
    pending = controller;
    publish({ kind: 'checking' });
    try {
      const identity = await verifyIdentity(candidate.accessToken, controller.signal);
      if (controller.signal.aborted) return;
      if (!identity || identity.userId.toLowerCase() !== candidate.user.id.toLowerCase()) {
        clearSession(true);
        return;
      }
      activeRequests = new AbortController();
      publish({ kind: 'verified', email: candidate.user.email, identity });
    } catch {
      if (!controller.signal.aborted) publish({ kind: 'unavailable' });
    } finally {
      if (pending === controller) pending = undefined;
    }
  }

  return {
    getSnapshot: () => state,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    start(candidate: AuthSession) {
      activeRequests?.abort();
      activeRequests = undefined;
      session = candidate;
      return check(candidate);
    },
    retry() {
      if (session && state.kind === 'unavailable') return check(session);
    },
    async runVerified<T>(operation: (token: string, signal: AbortSignal) => Promise<T | null>): Promise<T | undefined> {
      if (!session || state.kind !== 'verified' || !activeRequests) return;
      const { signal } = activeRequests;
      try {
        const result = await operation(session.accessToken, signal);
        if (signal.aborted) return;
        if (result === null) clearSession(true);
        else return result;
      } catch (error) {
        if (!signal.aborted) throw error;
      }
    },
    async signOut() {
      const previous = session;
      clearSession();
      if (!previous) return;
      try {
        await revoke(previous);
      } catch {
        // The local session has already been cleared.
      }
    },
    clear: clearSession,
  };
}

export type RunVerified = ReturnType<typeof createSessionStore>['runVerified'];
