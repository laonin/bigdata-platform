/** 註冊、啟用或驗證通過均不能代替最近一次探測。 */
export function assetProbeKey(status?:string) {
  switch(status) {
    case 'UP': return 'ops.statusUp';
    case 'DOWN': return 'ops.statusDown';
    case 'DEGRADED': return 'ops.statusDegraded';
    default: return 'ops.statusUnknown';
  }
}

export function registrationKey(status:string) {
  switch(status) {
    case 'ACTIVE': return 'ops.spiActive';
    case 'DISABLED': return 'badge.disabled';
    case 'FENCED_COLLISION': return 'ux.assetFenced';
    case 'PENDING_VERIFICATION': return 'ux.assetPending';
    default: return 'ops.statusUnknown';
  }
}
