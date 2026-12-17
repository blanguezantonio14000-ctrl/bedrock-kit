/**
 * 考试防作弊核心规则（纯函数、零运行时依赖、确定性可测）。
 *
 * 边界声明：浏览器无法阻止用户打开其他程序或网页——这是 Web 权限模型决定的。
 * 本模块做的是「检测 + 留证 + 自动处置」：全屏、失焦、缩放、复制粘贴检测后上报证据链，
 * 由调用方决定如何处置。真正的物理锁定需要 Kiosk 客户端，不在 Web 范围。
 */

export type ProctorEventType =
  | 'ZOOM' | 'BLUR' | 'VISIBILITY' | 'FULLSCREEN_EXIT'
  | 'PASTE' | 'COPY' | 'CAMERA_OFF' | 'CAMERA_OK' | 'DEVICE';

export type Severity = 'LOW' | 'MID' | 'HIGH';

export interface ProctorEvent {
  eventType: ProctorEventType;
  /** 通用主体标识，由调用方映射自己的业务 id */
  subjectId?: string | null;
  /** 通用资源标识，由调用方映射自己的业务 id */
  resourceId?: string | null;
  deviceFingerprint?: string | null;
  detail: Record<string, unknown>;
  severity: Severity;
  frameDigest?: string;
  ts: number;
}

/** 缩放判定：以 1.0 为基准，超过 ±tolerance 视为异常缩放。 */
export function isAbnormalZoom(scale: number, tolerance = 0.15): boolean {
  if (!Number.isFinite(scale) || scale <= 0) return false;
  return Math.abs(scale - 1) > tolerance;
}

/** 缩放严重度：偏离越大越严重；轻微（≤0.3）MID，严重 HIGH。 */
export function zoomSeverity(scale: number): 'MID' | 'HIGH' {
  return Math.abs(scale - 1) <= 0.3 ? 'MID' : 'HIGH';
}

/**
 * 稳定设备指纹（纯字符串哈希，不依赖 canvas，避免隐私合规争议）。
 * 输入为环境特征串，输出 64 位十六进制摘要。
 * 使用 FNV-1a 双散列模拟，确定性、可单测，可在无 crypto 环境降级；
 * 浏览器生产环境建议改用 crypto.subtle.digest('SHA-256', ...)。
 */
export function deviceFingerprint(features: string): string {
  const h1 = fnv1a64(features);
  const h2 = fnv1a64(features.split('').reverse().join('') + '|salt');
  const hex = (h1 + h2).toString(16).padStart(16, '0');
  return (hex + hex + hex + hex).slice(0, 64);
}

/** 可插拔摘要函数：输入环境特征串，返回十六进制摘要。 */
export type FingerprintHash = (features: string) => string | Promise<string>;

/**
 * 使用调用方注入的 hash 生成设备指纹，返回摘要原文。
 * 零运行时依赖：hash 由调用方提供，本库不引入 crypto 实现。
 */
export async function deviceFingerprintWith(features: string, hash: FingerprintHash): Promise<string> {
  if (typeof hash !== 'function') throw new TypeError('hash must be a function');
  return await hash(features);
}

/**
 * Web Crypto SHA-256 摘要（浏览器或 Node 19+ 全局 crypto.subtle）。
 * 返回 64 位小写 hex；不可用时抛出 TypeError，调用方应回退到 deviceFingerprint。
 */
export async function cryptoSubtleFingerprint(features: string): Promise<string> {
  const subtle = typeof globalThis !== 'undefined' ? globalThis.crypto?.subtle : undefined;
  if (!subtle) throw new TypeError('crypto.subtle is unavailable in this runtime');
  const bytes = new TextEncoder().encode(features);
  const digest = await subtle.digest('SHA-256', bytes);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}

/** FNV-1a 64 位（用两个 32 位半字模拟，确定性）。 */
function fnv1a64(s: string): bigint {
  let h = 0xcbf29ce484222325n;
  const prime = 0x100000001b3n;
  const mask = 0xffffffffffffffffn;
  for (let i = 0; i < s.length; i++) {
    h ^= BigInt(s.charCodeAt(i));
    h = (h * prime) & mask;
  }
  return h;
}

/** 切屏次数阈值：达到即建议自动处置。 */
export const AUTO_SUBMIT_SWITCH_THRESHOLD = 3;

export function shouldAutoSubmit(events: ProctorEvent[]): boolean {
  const switches = events.filter(
    (e) => e.eventType === 'BLUR' || e.eventType === 'VISIBILITY' || e.eventType === 'FULLSCREEN_EXIT'
  ).length;
  return switches >= AUTO_SUBMIT_SWITCH_THRESHOLD;
}

/** 批量上报前的去重：同类型 windowMs 内的重复事件合并。 */
export function dedupeBurst(events: ProctorEvent[], windowMs = 1000): ProctorEvent[] {
  const last = new Map<string, number>();
  const out: ProctorEvent[] = [];
  for (const e of events) {
    const lastTs = last.get(e.eventType) ?? -Infinity;
    if (e.ts - lastTs >= windowMs) {
      out.push(e);
      last.set(e.eventType, e.ts);
    }
  }
  return out;
}

/** 严重度升级：任一 HIGH 事件存在则整体 HIGH。 */
export function overallSeverity(events: ProctorEvent[]): 'LOW' | 'MID' | 'HIGH' {
  if (events.some((e) => e.severity === 'HIGH')) return 'HIGH';
  if (events.some((e) => e.severity === 'MID')) return 'MID';
  return 'LOW';
}
