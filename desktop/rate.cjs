const limits = [0,128,256,512,1024,2048,4096,8192,16384];
class RateGate {
  constructor() { this.queue=[]; this.set(0); }
  set(kib) {
    if (!limits.includes(kib)) throw new Error('无效的下载限速');
    if (this.rate===kib*1024) return;
    this.rate=kib*1024; this.credit=0; this.last=performance.now(); this.drain();
  }
  drain() {
    clearTimeout(this.timer);
    const now=performance.now();
    this.credit=Math.min(this.rate/4,this.credit+(now-this.last)*this.rate/1000); this.last=now;
    while (this.queue.length) {
      const entry=this.queue[0];
      if (!entry.signal.aborted && this.rate && entry.size>this.credit) {
        this.timer=setTimeout(()=>this.drain(),Math.ceil((entry.size-this.credit)*1000/this.rate));return;
      }
      this.queue.shift(); entry.signal.removeEventListener('abort',entry.abort);
      if (entry.signal.aborted) entry.reject(entry.signal.reason);
      else { if(this.rate)this.credit-=entry.size;entry.resolve(); }
    }
  }
  take(size,signal) {
    if (signal.aborted) return Promise.reject(signal.reason);
    if (!this.rate) return Promise.resolve();
    if (!Number.isInteger(size) || size<0 || size>16384) throw new Error('无效的下载块');
    return new Promise((resolve,reject)=>{
      const entry={size,signal,resolve,reject,abort:()=>{
        const index=this.queue.indexOf(entry);
        if (index>=0) this.queue.splice(index,1);
        reject(signal.reason); this.drain();
      }};
      signal.addEventListener('abort',entry.abort,{once:true});this.queue.push(entry);this.drain();
    });
  }
}
function selected(items,ids,command) {
  const status=new Map([['pause',['queued','downloading']],['resume',['paused']],['retry',['failed']],['removeCompleted',['completed']]]).get(command);
  if (!status || !Array.isArray(ids) || !ids.length || ids.length>100 || new Set(ids).size!==ids.length || ids.some(id=>typeof id!=='string'||!id||id.length>64))
    throw new Error('请选择 1 至 100 个不同的下载任务');
  return items.filter(item=>ids.includes(item.id)&&status.includes(item.status));
}
module.exports={RateGate,limits,selected};
