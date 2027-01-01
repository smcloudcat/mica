import { useState } from 'react';
import { Activity, CircleAlert, CircleCheck, CircleMinus, LockKeyhole, Network, RefreshCw, ShieldCheck, Unplug } from 'lucide-react';
import type { NativeBridge, Snapshot } from './types';
import { Button } from './ui/Button';

type Route = 'proxy' | 'system' | 'blocked' | 'dnsOnly' | 'failed' | 'idle';
type Report = {
  core?: boolean | null; secureDns: boolean; armed: boolean; checkedAt: number;
} & ({ normal: Route; private: Route; rtc: 'restricted' | 'idle' | 'failed'; quicOff: boolean }
  | { webView: Route; management: Route; downloads: Route });
type Check = [string, string, boolean | null];
type Props = {
  proxy: Snapshot['proxy']; busy: boolean; invoke: NativeBridge['invoke']; android: boolean;
};

const routes = { proxy: '仅代理', system: '系统网络', blocked: '已拦截', dnsOnly: '仅自定义 DNS', failed: '路由异常', idle: '未开启' };
function routeCheck(label: string, route: Route, value = routes[route]): Check {
  return [label, value, route === 'failed' ? false : route === 'proxy' || route === 'blocked' ? true : null];
}
function Results({ report, proxy }: { report: Report; proxy: Props['proxy'] }) {
  const active = proxy.enabled || proxy.blocked;
  const android = 'webView' in report;
  const checks: Check[] = android ? [
    routeCheck('WebView 代理', report.webView, report.webView === 'proxy' ? '已应用' : routes[report.webView]),
    routeCheck('应用内请求', report.management),
    routeCheck('下载', report.downloads, report.downloads === 'system' ? '直连' : routes[report.downloads]),
  ] : [routeCheck('普通会话', report.normal), routeCheck('无痕会话', report.private)];
  checks.push(
    ['本地代理内核', report.core == null ? '未连接' : report.core ? '节点选择一致' : '未能确认', report.core ?? null],
    ['断线保护', report.armed ? '重启后保持' : proxy.killSwitch ? '待连接' : '已关闭', active ? report.armed : null],
    android && proxy.blocked ? ['加密 DNS 策略', '已暂停解析', null] :
      ['加密 DNS 策略', report.secureDns ? '仅 HTTPS' : proxy.dnsProtection ? '待连接' : '未强制', active ? report.secureDns : null],
  );
  if (android) checks.push(['WebRTC', '无法核验', null], ['浏览器 QUIC', '无法核验', null]);
  else checks.push(
    ['WebRTC', report.rtc === 'idle' ? '暂无网页' : report.rtc === 'restricted' ? '已限制直连' : '策略异常',
      report.rtc === 'idle' ? null : report.rtc === 'restricted'],
    ['浏览器 QUIC', report.quicOff ? '已限制' : '未限制', report.quicOff],
  );
  return <div data-testid="privacy-results" role="status">
    <dl className="network-checks">
      {checks.map(([label, value, ok]) => {
        const Icon = ok === null ? CircleMinus : ok ? CircleCheck : CircleAlert;
        return <div key={label} data-result={ok === null ? 'idle' : ok ? 'ok' : 'warning'}>
          <dt><Icon size={16} aria-hidden="true" />{label}</dt><dd>{value}</dd>
        </div>;
      })}
    </dl>
    <p className="network-checked">{new Date(report.checkedAt).toLocaleTimeString('zh-CN', { hour12: false })} · 本机结果，不含公网 IP、远端 DNS 或节点连通性。</p>
  </div>;
}

export default function NetworkPrivacyPanel({ proxy, busy, invoke, android }: Props) {
  const [pending, setPending] = useState('');
  const [report, setReport] = useState<Report | null>(null);
  const [failed, setFailed] = useState(false);
  const locked = !!(proxy.enabled || proxy.connecting || proxy.blocked);
  const disabled = busy || !!pending;
  async function change(key: string, value: boolean) {
    setPending(key);
    try { await invoke('settings', { [key]: value }); }
    finally { setPending(''); }
  }
  async function check() {
    setPending('check');
    setFailed(false);
    try {
      const data = await invoke('checkNetworkPrivacy') as Report | undefined;
      setReport(data ?? null);
      setFailed(!data);
    } finally { setPending(''); }
  }
  return <section className="network-privacy" aria-label="网络保护" data-testid="network-privacy">
    <div className="network-heading">
      <h2>网络保护</h2>
      {locked && <span><LockKeyhole size={13} aria-hidden="true" />断开代理后可更改</span>}
    </div>
    {[
      { key: 'proxyKillSwitch', label: '代理断线保护', on: !!proxy.killSwitch, icon: Unplug,
        hint: proxy.killSwitch ? '连接失败或内核退出时阻止直连，重启后仍生效。' : '代理中断后将恢复系统网络。' },
      { key: 'proxyDnsProtection', label: 'DNS 防泄漏', on: !!proxy.dnsProtection, icon: Network,
        hint: proxy.dnsProtection ? '代理模式仅使用加密 DNS，节点域名由内置 DoH 解析。' : '不强制加密，解析可能经过系统 DNS。' },
    ].map(({ key, label, on, icon: Icon, hint }) => <div className="network-item" key={key}>
      <Icon size={18} aria-hidden="true" /><div><strong>{label}</strong><p id={key}>{hint}</p></div>
      <button type="button" role="switch" aria-checked={on} aria-label={label} aria-describedby={key}
        data-testid={key} disabled={disabled || locked} className={`toggle ${on ? 'on' : ''}`}
        onClick={() => void change(key, !on)}><i /></button>
    </div>)}
    <div className="network-item" data-testid="proxy-privacy">
      <ShieldCheck size={18} aria-hidden="true" />
      {android ? <div><strong>WebView 保护范围</strong><p>普通页和无痕页共用代理设置。系统 WebView 不提供 WebRTC 和 QUIC 策略核验。</p></div>
        : <div><strong>WebRTC 已限制非代理 UDP</strong><p>普通页和无痕页均生效，部分音视频通话可能受限。</p></div>}
    </div>
    <div className="network-item">
      <Activity size={18} aria-hidden="true" /><div><strong>匿名性自检</strong><p>仅检查本机配置，不访问外部检测站。</p></div>
      <Button data-testid="privacy-check" loading={pending === 'check'} disabled={disabled || proxy.connecting}
        onClick={() => void check()} icon={<RefreshCw size={15} />}>{report || failed ? '重新检查' : '开始检查'}</Button>
    </div>
    {failed && <p role="alert">未能完成检查，请重试。</p>}
    {report && <Results report={report} proxy={proxy} />}
  </section>;
}
