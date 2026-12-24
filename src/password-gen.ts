export type PasswordOptions = { length: number; lower: boolean; upper: boolean; digits: boolean; symbols: boolean };

export const DEFAULT_PASSWORD_OPTIONS: PasswordOptions = {
  length: 20, lower: true, upper: true, digits: true, symbols: true,
};
const SETS = {
  lower: 'abcdefghijkmnopqrstuvwxyz',
  upper: 'ABCDEFGHJKLMNPQRSTUVWXYZ',
  digits: '23456789',
  symbols: '!@#$%&*()-_=+[]{}?',
};

export function generatePassword(options: PasswordOptions, random: (max: number) => number = cryptoRandom): string {
  const length = Math.round(options.length);
  if (!Number.isFinite(length) || length < 8 || length > 64) throw new Error('密码长度须在 8 到 64 位之间');
  const pools = (['lower', 'upper', 'digits', 'symbols'] as const).filter(key => options[key]).map(key => SETS[key]);
  if (!pools.length) throw new Error('请至少选择一种字符类型');
  const all = pools.join('');
  const result: string[] = pools.map(pool => pool[random(pool.length) % pool.length]);
  while (result.length < length) result.push(all[random(all.length) % all.length]);
  for (let i = result.length - 1; i > 0; i--) {
    const j = random(i + 1) % (i + 1);
    [result[i], result[j]] = [result[j], result[i]];
  }
  return result.join('');
}

function cryptoRandom(max: number) {
  if (max <= 1) return 0;
  const limit = Math.floor(0x100000000 / max) * max;
  const values = new Uint32Array(1);
  for (;;) {
    crypto.getRandomValues(values);
    if (values[0] < limit) return values[0] % max;
  }
}
