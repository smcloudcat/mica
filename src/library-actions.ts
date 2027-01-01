import { useEffect, useRef, useState } from 'react';
import { bridge } from './bridge';
import { ActionError, actionError } from './action-errors';

export type LibraryScope = 'import' | 'export' | 'edit' | 'move' | 'remove';
type Failure = { error: ActionError; action: string };
type Model = { pending: LibraryScope | null; failures: Partial<Record<LibraryScope, Failure>> };
export function libraryReceipt(action: string, value: unknown, count: number) {
  if (action === 'pickBookmarkFile') return value === null || typeof value === 'string';
  if (action === 'exportBookmarks') return value === null || value === count;
  if (action === 'importChromeBookmarks') {
    if (value === null) return true;
    const row = value as Record<string, unknown> | undefined;
    return !!row && ['added', 'duplicate', 'invalid'].every(key => Number.isSafeInteger(row[key]) && Number(row[key]) >= 0 && Number(row[key]) <= 20000) &&
      Number(row.added) + count <= 2000 && typeof row.source === 'string' && ['Chrome', 'Edge'].includes(row.source);
  }
  if (action === 'moveBookmarks' || action === 'removeBookmarks') return value === count;
  if (action === 'removeBookmark') return value === true;
  return value === null;
}

export function useLibraryActions(context: string, revision: number, unavailable: boolean) {
  const session = useRef({ context, alive: true });
  if (session.current.context !== context) session.current = { context, alive: true };
  const owner = session.current;
  const current = () => owner.alive && session.current === owner;
  const gate = useRef(false);
  const [record, setRecord] = useState({ owner, pending: null as LibraryScope | null, failures: {} as Partial<Record<LibraryScope, Failure>> });
  const value: Model = record.owner === owner ? record : { pending: null, failures: {} };
  const update = (fn: (old: Model) => Model) => {
    if (current()) setRecord(old => ({ ...fn(old.owner === owner ? old : { pending: null, failures: {} }), owner }));
  };
  useEffect(() => { owner.alive = true; return () => { owner.alive = false; }; }, [context]);
  async function run<T>(scope: LibraryScope, action: string, payload: Record<string, unknown>, count: number,
    project: (result: unknown) => T, success: (result: T) => void) {
    if (!current() || unavailable || gate.current) return;
    gate.current = true; update(old => ({ ...old, pending: scope }));
    try {
      if (payload.revision !== revision) throw new ActionError('STALE_DOCUMENT', action);
      const result = await bridge.invoke(action, payload);
      if (!current()) return;
      if (!libraryReceipt(action, result, count)) throw new ActionError('BRIDGE_UNAVAILABLE', action);
      if (result === null && ['pickBookmarkFile', 'exportBookmarks', 'importChromeBookmarks'].includes(action)) return;
      const projected = project(result);
      update(old => { const failures = { ...old.failures }; delete failures[scope]; return { ...old, failures }; });
      success(projected);
    } catch (reason) {
      update(old => ({ ...old, failures: { ...old.failures, [scope]: { error: actionError(reason, action), action } } }));
    } finally { gate.current = false; update(old => ({ ...old, pending: null })); }
  }
  return { ...value, run, dismiss: (scope: LibraryScope) => update(old => {
    const failures = { ...old.failures }; delete failures[scope]; return { ...old, failures };
  }) };
}
