import { useEffect, useRef, useState } from 'react';
import { bridge } from './bridge';
import { ActionError, actionError } from './action-errors';
import type { Profile, Snapshot } from './types';

export type ProxyIntent = { action: 'connect' | 'switch' | 'disconnect' | 'cancel'; id?: string; node?: string };
type Failure = { intent: ProxyIntent; error: ActionError };
export function useProxyActions(context: string, profiles: Profile[], proxy: Snapshot['proxy']) {
  const session = useRef({ context, alive: true, sequence: 0, pending: null as ProxyIntent | null });
  if (session.current.context !== context) session.current = { context, alive: true, sequence: 0, pending: null };
  const owner = session.current;
  const current = () => owner.alive && session.current === owner && !!context;
  const [record, setRecord] = useState({ owner, pending: null as ProxyIntent | null, failure: null as Failure | null });
  const value = record.owner === owner ? record : { pending: null, failure: null };
  const update = (patch: Partial<typeof value>) => setRecord(old => ({
    ...(old.owner === owner ? old : { pending: null, failure: null }), ...patch, owner,
  }));
  useEffect(() => {
    owner.alive = true;
    return () => { owner.alive = false; owner.sequence++; };
  }, [context]);
  async function perform(intent: ProxyIntent) {
    if (!current()) return;
    const cancel = intent.action === 'cancel';
    if (owner.pending && (!cancel || !['connect', 'switch'].includes(owner.pending.action))) return;
    const sequence = ++owner.sequence;
    owner.pending = intent; update({ pending: intent });
    try {
      if (intent.action === 'connect' || intent.action === 'switch') {
        const profile = profiles.find(row => row.id === intent.id);
        if (!profile || intent.node !== undefined && !profile.nodes.includes(intent.node)) throw new ActionError('INVALID_INPUT', 'connectProxy');
        // Retry reconnects this exact target even after a failed switch disabled the route.
        if (intent.action === 'switch' && proxy.enabled && proxy.profileId === intent.id)
          await bridge.invoke('selectNode', { profileId: intent.id, node: intent.node });
        else await bridge.invoke('connectProxy', { id: intent.id, ...(intent.node ? { node: intent.node } : {}) });
      } else await bridge.invoke(cancel ? 'cancelProxyConnection' : 'disconnectProxy');
      if (current() && sequence === owner.sequence) update({ failure: null });
    } catch (reason) {
      if (current() && sequence === owner.sequence) update({ failure: { intent, error: actionError(reason, 'proxy') } });
    } finally {
      if (current() && sequence === owner.sequence) { owner.pending = null; update({ pending: null }); }
    }
  }
  return { ...value, perform, retry: () => value.failure ? perform(value.failure.intent) : Promise.resolve(),
    dismiss: () => update({ failure: null }) };
}

export function proxyErrorMessage(error: ActionError) {
  if (error.code === 'TIMEOUT') return '代理连接超时。请检查网络后重试；不会自动切换到其他节点。';
  if (error.code === 'NETWORK_FAILED') return '代理连接未完成。请检查网络和节点配置后重试。';
  if (error.code === 'INVALID_INPUT') return '订阅或节点已不可用，请重新选择。';
  if (error.code === 'STALE_DOCUMENT') return '这次连接已取消或被更新，请重新选择连接。';
  return error.message;
}
