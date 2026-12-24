package cn.czzu.mica;

import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.BooleanSupplier;

final class DownloadGate {
    static final List<Integer> RATES=List.of(0,128,256,512,1024,2048,4096,8192,16384);
    private final ArrayDeque<Object> pending=new ArrayDeque<>();
    private double rate,credit;
    private long last;
    synchronized void set(int kib) {
        if (!RATES.contains(kib)) throw new IllegalArgumentException("无效的下载限速");
        if (rate==kib*1024) return;
        rate=kib*1024; last=System.nanoTime(); credit=0; notifyAll();
    }
    synchronized void wake() { notifyAll(); }
    synchronized void take(int size,BooleanSupplier cancelled) throws InterruptedIOException {
        if (size<0 || size>16384) throw new IllegalArgumentException("无效的下载块");
        if (rate==0) return;
        Object slot=new Object(); pending.addLast(slot);
        try {
            while (rate>0) {
                if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("下载已暂停");
                if (pending.peekFirst()!=slot) { wait(250); continue; }
                long now=System.nanoTime(); credit=Math.min(rate/4,credit+(now-last)*rate/1e9); last=now;
                if (credit>=size) { credit-=size;return; }
                wait(Math.max(1,(long)Math.ceil(1000*(size-credit)/rate)));
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt();throw new InterruptedIOException("下载已暂停"); }
        finally { pending.remove(slot);notifyAll(); }
    }
    static boolean supports(String command) { return List.of("pause","resume","retry","removeCompleted").contains(command); }
    static boolean eligible(String command,String status) {
        return switch (command) {
            case "pause" -> "queued".equals(status)||"downloading".equals(status);
            case "resume" -> "paused".equals(status);
            case "retry" -> "failed".equals(status);
            case "removeCompleted" -> "completed".equals(status);
            default -> false;
        };
    }
}
