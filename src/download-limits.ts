/** 整体下载限速档位（KiB/s，0 表示不限速）；设置页与下载中心共用同一组取值与文案。 */
export const DOWNLOAD_LIMITS = [0, 128, 256, 512, 1024, 2048, 4096, 8192, 16384];

export const limitLabel = (kib: number) =>
  kib === 0 ? "不限速" : kib >= 1024 ? `${kib / 1024} MB/s` : `${kib} KB/s`;
