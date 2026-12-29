import { request } from './client';
import type { Audit, Binding, Policy, Role } from '../pages/access/model';

const base = '/api/v1/rbac';
export const accessApi = {
  get: () => request<Policy>(base),
  audit: () => request<Audit[]>(base + '/audit'),
  togglePermission: (code: string, enabled: boolean, revision: number) =>
    request<number>(base + '/permissions/' + encodeURIComponent(code), {
      method: 'PUT', body: JSON.stringify({revision, enabled}),
    }),
  saveRole: ({code, permissions, enabled}: Role, revision: number) =>
    request<void>(base + '/roles/' + encodeURIComponent(code), {
      method: 'PUT', body: JSON.stringify({revision, permissions, enabled}),
    }),
  remove: (code: string, revision: number) =>
    request<void>(base + '/roles/' + encodeURIComponent(code) + '?revision=' + revision, {method: 'DELETE'}),
  assign: (id: number, items: Binding[], revision: number) =>
    request<void>(base + '/users/' + id, {method: 'PUT', body: JSON.stringify({
      revision, bindings: items.map(({envScope, roleCode}) => ({envScope, roleCode})),
    })}),
  effective: (id: number, scope: string) => request<string[]>(base + '/users/' + id + '?scope=' + encodeURIComponent(scope)),
};
