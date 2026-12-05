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
  const listeners = new Set<() => void>();

  function publish(next: SessionState) {
    state = next;
    listeners.forEach(listener => listener());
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
        session = undefined;
        publish({ kind: 'signedOut', rejected: true });
        return;
      }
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
      session = candidate;
      return check(candidate);
    },
    retry() {
      if (session && state.kind === 'unavailable') return check(session);
    },
    async signOut() {
      const previous = session;
      pending?.abort();
      pending = undefined;
      session = undefined;
      publish({ kind: 'signedOut' });
      if (!previous) return;
      try {
        await revoke(previous);
      } catch {
        // The local session has already been cleared.
      }
    },
  };
}
