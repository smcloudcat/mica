import { useEffect, useRef, useState, type MutableRefObject } from 'react';
import { bridge } from './bridge';
import { ActionError, actionError } from './action-errors';

export type CredentialCsvReceipt = { total: number; added: number; duplicate: number; conflict: number; invalid: number; capacity: number };
type Scope = 'import' | 'remove';
type Failure = { error: ActionError; id?: string };
type Model = { pending: Scope | null; failures: Partial<Record<Scope, Failure>>; receipt: CredentialCsvReceipt | null };
const keys = ['added', 'duplicate', 'conflict', 'invalid', 'capacity'] as const;

export function credentialCsvReceipt(value: unknown): CredentialCsvReceipt {
  const row = value && typeof value === 'object' ? value as Record<string, unknown> : {};
  if (![...keys, 'total'].every(key => Number.isSafeInteger(row[key]) && Number(row[key]) >= 0 && Number(row[key]) <= 10000) ||
      keys.reduce((sum, key) => sum + Number(row[key]), 0) !== row.total)
    throw new ActionError('BRIDGE_UNAVAILABLE', 'importCredentialCsv');
  return Object.fromEntries([...keys, 'total'].map(key => [key, row[key]])) as CredentialCsvReceipt;
}

export function credentialImportMessage(receipt: CredentialCsvReceipt) {
  return `${receipt.added ? `已加密导入 ${receipt.added} 条` : '已加密导入 0 条（没有新增记录）'}；跳过重复 ${receipt.duplicate} 条、冲突 ${receipt.conflict} 条、无效 ${receipt.invalid} 条、超出容量 ${receipt.capacity} 条。`;
}

export function useCredentialActions(context: string, revision: number, tabId: string, unavailable: boolean,
  gate: MutableRefObject<boolean>) {
  const session = useRef({ context, alive: true });
  if (session.current.context !== context) session.current = { context, alive: true };
  const owner = session.current;
  const current = () => owner.alive && session.current === owner;
  const [record, setRecord] = useState({ owner, pending: null as Scope | null,
    failures: {} as Partial<Record<Scope, Failure>>, receipt: null as CredentialCsvReceipt | null });
  const value: Model = record.owner === owner ? record : { pending: null, failures: {}, receipt: null };
  const update = (change: (old: Model) => Model) => {
    if (current()) setRecord(old => ({ ...change(old.owner === owner ? old : { pending: null, failures: {}, receipt: null }), owner }));
  };
  useEffect(() => {
    owner.alive = true;
    return () => { owner.alive = false; };
  }, [context]);
  async function perform(scope: Scope, id?: string, confirmedRevision = revision): Promise<boolean> {
    if (!current() || gate.current || unavailable) return false;
    gate.current = true;
    update(old => ({ ...old, pending: scope, ...(scope === 'import' ? { receipt: null } : {}) }));
    try {
      if (scope === 'remove' && confirmedRevision !== revision) throw new ActionError('STALE_DOCUMENT', 'removeCredential');
      const result = await bridge.invoke(scope === 'import' ? 'importCredentialCsv' : 'removeCredential',
        { revision, tabId, ...(scope === 'remove' ? { id } : {}) });
      if (!current()) return false;
      if (scope === 'import' && result === null) return false;
      const receipt = scope === 'import' ? credentialCsvReceipt(result) : null;
      if (scope === 'remove' && result !== null) throw new ActionError('BRIDGE_UNAVAILABLE', 'removeCredential');
      update(old => {
        const failures = { ...old.failures }; delete failures[scope];
        return { ...old, failures, ...(receipt ? { receipt } : {}) };
      });
      return true;
    } catch (reason) {
      update(old => ({ ...old, failures: { ...old.failures, [scope]: { error: actionError(reason), ...(id ? { id } : {}) } } }));
      return false;
    } finally {
      gate.current = false;
      update(old => ({ ...old, pending: null }));
    }
  }
  return { ...value, importCsv: () => perform('import'), remove: (id: string, confirmedRevision: number) => perform('remove', id, confirmedRevision),
    dismiss: (scope: Scope) => update(old => { const failures = { ...old.failures }; delete failures[scope]; return { ...old, failures }; }) };
}
