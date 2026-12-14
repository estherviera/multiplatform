import { createAuthorizedKtorRequest } from './ktor.ts';
import type { RunVerified } from './session';

export type CompanyRole = 'company_admin' | 'trainer' | 'member';
export const companyRoles: CompanyRole[] = ['member', 'trainer', 'company_admin'];
export const roleLabel: Record<CompanyRole, string> = { member: 'Cliente', trainer: 'Formador', company_admin: 'Organizador' };
export type CompanyOption = { id: string; name: string };
export type Page<T> = { items: T[]; limit: number; offset: number; hasMore: boolean };
export type AccountStatus = 'active' | 'unconfirmed' | 'disabled';
export type AccountMembership = { companyId: string; companyName: string; role: CompanyRole; status: string };
export type AccountRow = { id: string; email: string; displayName?: string; status: AccountStatus; memberships: AccountMembership[] };
export type CompanyAccount = { id: string; userId: string; email?: string; displayName?: string; role: CompanyRole; status: string; disabled: boolean };
export type OwnInvitation = { id: string; companyId: string; companyName?: string; role: CompanyRole; status: string; expiresAt: string };
type CompanySummary = CompanyOption & { status: string; membershipStatus: string; role: CompanyRole };
type Delivery = { id: string; status: string; delivery: 'sent' | 'failed' | 'unchanged' };
export type UserAdminAccess = { companyAvailable: boolean; platformAvailable: boolean };
export type AccountSearch = { search: string; companyId?: string; role?: CompanyRole; status?: AccountStatus };
export const userPageSize = 20;

const messages: Record<string, string> = {
  company_not_found: 'Esta empresa no está disponible para tu cuenta.',
  last_company_admin: 'La empresa debe conservar un administrador activo.',
  last_active_admin: 'La empresa debe conservar un administrador activo.',
  last_active_admin_required: 'La empresa debe conservar un administrador activo.',
  membership_already_exists: 'La persona ya tiene una membresía en esta empresa.',
  invitation_conflict: 'Ya hay una invitación pendiente con otro rol.',
  invitation_not_pending: 'La invitación ya no está pendiente. Puedes iniciar una nueva si caducó.',
  transfer_company_admin_first: 'Transfiere primero las funciones de administración de esta persona en sus empresas.',
  self_suspension_forbidden: 'La cuenta de administración global no se puede suspender a sí misma.',
  account_unavailable: 'La cuenta debe estar activa y tener el correo confirmado.',
  account_email_unavailable: 'El servicio de correo no pudo completar el envío. Puedes reintentarlo.',
  account_directory_unavailable: 'El directorio de cuentas no está disponible.',
};

export class UserAdminError extends Error {
  readonly status: number;
  readonly code: string;
  constructor(status: number, code: string) {
    super(messages[code] ?? (status === 403 ? 'La cuenta no tiene permiso para esta acción.'
      : status === 409 ? 'La operación no es compatible con el estado actual. La empresa debe conservar un administrador activo.'
        : status === 429 ? 'Espera un momento antes de volver a intentarlo.' : 'No se pudo completar la operación.'));
    this.status = status;
    this.code = code;
  }
  get requiresMfa() {
    return this.status === 403 && ['mfa_required', 'mfa_reauthentication_required'].includes(this.code);
  }
}

export function createUserAdminApi(baseUrl: string, fetcher: typeof fetch = fetch) {
  const request = createAuthorizedKtorRequest(baseUrl, fetcher);
  async function send<T>(run: RunVerified, path: string, method: 'GET' | 'POST' | 'PATCH' = 'GET', body?: object, token?: string) {
    return run(async (access, signal) => {
      const { status, data, error } = await request(path, method, token ?? access, signal, body);
      if (status === 401 && !token) return null;
      if (status >= 200 && status < 300) return (data ?? true) as T;
      const code = (error as { error?: { code?: string } } | undefined)?.error?.code ?? '';
      throw new UserAdminError(status, code);
    });
  }
  const collection = (company: string, global: boolean) => '/api/v1/' + (global ? 'platform/' : '') +
    'companies/' + encodeURIComponent(company) + '/user-administration';
  const query = (offset: number, filters: Record<string, string | undefined> = {}) => {
    const params = new URLSearchParams({ offset: String(offset), limit: String(userPageSize) });
    for (const [key, value] of Object.entries(filters)) if (value) params.set(key, value);
    return '?' + params.toString();
  };
  return {
    async requestRecovery(email: string): Promise<void> {
      const { status, error } = await request('/api/v1/auth/recovery', 'POST', undefined, new AbortController().signal, { email });
      if (status !== 202) throw new UserAdminError(status, (error as { error?: { code?: string } } | undefined)?.error?.code ?? '');
    },
    access: (run: RunVerified) => send<UserAdminAccess>(run, '/api/v1/me/user-administration'),
    companies: async (run: RunVerified, global: boolean, offset: number, token?: string): Promise<Page<CompanyOption> | undefined> => {
      if (global) return send<Page<CompanyOption>>(run, '/api/v1/platform/users/companies' + query(offset), 'GET', undefined, token);
      const page = await send<Page<CompanySummary>>(run, '/api/v1/me/companies' + query(offset));
      return page && { ...page, items: page.items.filter(row => row.role === 'company_admin' && row.status === 'active' && row.membershipStatus === 'active') };
    },
    users: (run: RunVerified, filter: AccountSearch, offset: number, token?: string) => send<Page<AccountRow>>(run,
      '/api/v1/platform/users' + query(offset, { q: filter.search, companyId: filter.companyId, role: filter.role, status: filter.status }), 'GET', undefined, token),
    user: (run: RunVerified, id: string, token?: string) => send<AccountRow>(run, '/api/v1/platform/users/' + encodeURIComponent(id), 'GET', undefined, token),
    accountAction: (run: RunVerified, id: string, action: 'suspend' | 'reactivate' | 'recovery', token?: string) =>
      send<true>(run, '/api/v1/platform/users/' + encodeURIComponent(id) + '/' + action, 'POST', undefined, token),
    companyRows: (run: RunVerified, company: string, global: boolean, invitations: boolean, offset: number, token?: string) =>
      send<Page<CompanyAccount>>(run, collection(company, global) + (invitations ? '/invitations' : '/members') + query(offset), 'GET', undefined, token),
    invite: (run: RunVerified, company: string, global: boolean, email: string, role: CompanyRole, token?: string) =>
      send<Delivery>(run, collection(company, global) + '/invitations', 'POST', { email, role }, token),
    invitationAction: (run: RunVerified, company: string, global: boolean, id: string, action: 'resend' | 'revoke', token?: string) =>
      send<Delivery>(run, collection(company, global) + '/invitations/' + encodeURIComponent(id) + '/' + action, 'POST', undefined, token),
    membershipAction: (run: RunVerified, company: string, user: string, action: 'role' | 'suspend' | 'reactivate', role?: CompanyRole) =>
      send<true>(run, '/api/v1/companies/' + encodeURIComponent(company) + '/memberships/' + encodeURIComponent(user) + '/' + action,
        action === 'role' ? 'PATCH' : 'POST', role ? { role } : undefined),
    ownInvitations: (run: RunVerified, offset: number) => send<Page<OwnInvitation>>(run, '/api/v1/me/invitations' + query(offset)),
    respondInvitation: (run: RunVerified, id: string, accept: boolean) =>
      send<true>(run, '/api/v1/me/invitations/' + encodeURIComponent(id) + (accept ? '/accept' : '/decline'), 'POST'),
  };
}
export type UserAdminApi = ReturnType<typeof createUserAdminApi>;
