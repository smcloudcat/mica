import { actionError, type ActionError } from './action-errors';
import type { Download, Snapshot } from './types';

export type DownloadCommand = 'pause' | 'resume' | 'retry' | 'removeCompleted';
export type BatchProgress = { total: number; processed: number; changed: number; skipped: number;
  unconfirmed: number; remaining: string[]; error?: ActionError };
export function downloadEligible(item: Download, command: DownloadCommand) {
  return command === 'pause' ? ['queued', 'downloading'].includes(item.status)
    : item.status === ({ resume: 'paused', retry: 'failed', removeCompleted: 'completed' } as const)[command];
}
export function downloadBatchLimit(capability: Snapshot['downloadCapabilities']) {
  return capability && Number.isInteger(capability.maxBatch) && capability.maxBatch > 0
    ? Math.min(100, capability.maxBatch) : 100;
}
export async function processDownloadBatches(ids: string[], limit: number,
  invoke: (ids: string[]) => Promise<unknown>, current: () => boolean,
  progress: (value: BatchProgress) => void): Promise<BatchProgress> {
  const remaining = [...new Set(ids)];
  const result: BatchProgress = { total: remaining.length, processed: 0, changed: 0, skipped: 0, unconfirmed: 0, remaining };
  const size = Number.isInteger(limit) && limit > 0 ? Math.min(100, limit) : 100;
  progress({ ...result, remaining: [...remaining] });
  while (remaining.length && current()) {
    const batch = remaining.slice(0, size);
    try {
      const value = await invoke(batch) as { changed?: number; skipped?: number } | null;
      if (!value || !Number.isInteger(value.changed) || !Number.isInteger(value.skipped) ||
          value.changed! < 0 || value.skipped! < 0 || value.changed! + value.skipped! !== batch.length)
        throw new Error('下载回执无效');
      result.changed += value.changed!; result.skipped += value.skipped!;
      result.processed += batch.length; remaining.splice(0, batch.length);
    } catch (reason) {
      // A lost reply does not prove the native write failed. Keep this batch selected for an explicit retry.
      result.unconfirmed = batch.length; result.error = actionError(reason, 'downloadBatch');
      break;
    }
    progress({ ...result, remaining: [...remaining] });
  }
  return { ...result, remaining: [...remaining] };
}
