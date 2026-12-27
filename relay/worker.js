/**
 * Olbyine 最高档直链加速中继（Cloudflare Worker，免费档设计）
 *
 * 设计原则：
 * 1. 零拷贝流式透传：一个入站 Range 请求 = 一次源站 fetch = 响应体直接流回下载器；
 *    不在 JS 里逐字节搬运/拼接，不缓存音乐本体。URL 里只有本机生成的短时效密文令牌。
 * 2. 令牌用 AES-256-GCM 加密（密钥 = SHA-256(RELAY_SECRET)）：绑定目标直链、源站请求头、
 *    建议文件名、过期时间；校验失败或过期直接 403，不回源、不消耗源站流量。
 * 3. 源站请求头由 Worker 在服务端加上，下载器只看到中继 URL，看不到请求头。
 * 4. 自带 Content-Disposition（RFC 5987 UTF-8 文件名），解决下载器显示 obj-xxx.flac 的问题。
 * 5. 不提供开放代理能力：任何未经本机密钥签名的目标都过不了 GCM 校验；拒绝内网/环回目标。
 *
 * 部署（公子自己操作，不要提交密钥到仓库）：
 *   wrangler deploy relay/worker.js --name olbyine-relay
 *   wrangler secret put RELAY_SECRET        # 至少 16 位，随机生成，与 App 设置里填的一致
 * 环境变量可选：ORIGIN_TIMEOUT_MS（默认 30000）
 *
 * 额度说明：免费档 10 万请求/天，带宽不计费、流式等待不计 CPU。
 * 一个入站 Range = 1 次请求 + 1 次源站子请求，远低于免费档 50 子请求/次上限。
 */

const BASE64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

function decodeBase64Url(input) {
  const clean = String(input || "").replace(/=+$/, "");
  if (!/^[A-Za-z0-9_-]+$/.test(clean)) throw new Error("bad_base64url");
  let bits = 0, value = 0;
  const out = [];
  for (let i = 0; i < clean.length; i++) {
    const idx = BASE64URL.indexOf(clean[i]);
    if (idx < 0) throw new Error("bad_base64url");
    value = (value << 6) | idx;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out.push((value >> bits) & 0xff);
    }
  }
  return new Uint8Array(out);
}

async function decryptToken(token, secret) {
  const raw = decodeBase64Url(token);
  if (raw.length < 12 + 16 + 2) throw new Error("token_too_short");
  const iv = raw.slice(0, 12);
  const ciphertext = raw.slice(12); // WebCrypto AES-GCM 密文尾部自带 16 字节 tag
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(secret));
  const key = await crypto.subtle.importKey("raw", digest, { name: "AES-GCM" }, false, ["decrypt"]);
  const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv, tagLength: 128 }, key, ciphertext);
  return JSON.parse(new TextDecoder().decode(plain));
}

function reject(status, code) {
  return new Response(JSON.stringify({ ok: false, error: code }), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
  });
}

function isPrivateHost(hostname) {
  const host = String(hostname || "").toLowerCase().replace(/^\[|\]$/g, "");
  if (!host) return true;
  if (host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true;
  if (host === "::1" || host === "0:0:0:0:0:0:0:1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) return true;
  if (/^127\./.test(host) || /^10\./.test(host) || /^192\.168\./.test(host) || /^169\.254\./.test(host)) return true;
  if (/^172\.(1[6-9]|2\d|3[01])\./.test(host)) return true;
  return false;
}

function sanitizeFileName(name) {
  let clean = String(name || "").replace(/[\r\n"\\\/]/g, "_").trim();
  if (!clean) clean = "download.bin";
  if (clean.length > 180) {
    const dot = clean.lastIndexOf(".");
    const ext = dot > 0 ? clean.slice(dot) : "";
    clean = clean.slice(0, 180 - ext.length) + ext;
  }
  return clean;
}

function contentDisposition(name) {
  const clean = sanitizeFileName(name);
  const ascii = clean.replace(/[^\x20-\x7e]/g, "_").replace(/[;"\\]/g, "_") || "download.bin";
  const encoded = encodeURIComponent(clean).replace(/['()*]/g, c => "%" + c.charCodeAt(0).toString(16).toUpperCase());
  return `attachment; filename="${ascii}"; filename*=UTF-8''${encoded}`;
}

function allowedHeadersFromToken(headers) {
  const out = new Headers();
  if (!Array.isArray(headers)) return out;
  const skip = new Set(["host", "content-length", "content-range", "range", "connection", "upgrade", "accept-encoding", "transfer-encoding", "cookie"]);
  for (const line of headers.slice(0, 12)) {
    if (typeof line !== "string") continue;
    const idx = line.indexOf(":");
    if (idx <= 0) continue;
    const name = line.slice(0, idx).trim();
    const value = line.slice(idx + 1).trim();
    if (!name || !value || skip.has(name.toLowerCase())) continue;
    try { out.set(name, value); } catch (_) { /* 非法头名直接忽略 */ }
  }
  return out;
}

function copyResponseHeaders(upstream, fileName) {
  const headers = new Headers();
  const pass = ["content-type", "content-length", "content-range", "accept-ranges", "last-modified", "etag"];
  for (const name of pass) {
    const value = upstream.headers.get(name);
    if (value) headers.set(name, value);
  }
  // 只透传源站声明的 Accept-Ranges，不伪造分段能力
  headers.set("Content-Disposition", contentDisposition(fileName));
  headers.set("Cache-Control", "no-store");
  // 让下载器/代理知道这是长流，不缓存；不设置 CORS，非浏览器下载器不需要
  headers.set("X-Accel-Buffering", "no");
  return headers;
}

async function handle(request, env) {
  const url = new URL(request.url);
  // T18：URL 路径末段可携带建议文件名（/v1/accelerate/<UTF-8 编码文件名>?t=token），
  // 文件名只参与解析与响应头拼接，不增加任何请求、不增加回源 CPU。
  const accelPrefix = "/v1/accelerate";
  const isAccelPath = url.pathname === accelPrefix || url.pathname.startsWith(accelPrefix + "/");
  if (!isAccelPath && url.pathname !== "/") {
    return reject(404, "not_found");
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    return reject(405, "method_not_allowed");
  }
  const secret = env && env.RELAY_SECRET ? String(env.RELAY_SECRET) : "";
  if (secret.length < 16) return reject(500, "relay_secret_not_configured");

  const token = url.searchParams.get("t") || "";
  if (!token || token.length > 12000) return reject(403, "missing_or_invalid_token");

  let payload;
  try {
    payload = await decryptToken(token, secret);
  } catch (_) {
    // 签名校验失败直接拒绝，绝不回源
    return reject(403, "invalid_token");
  }

  const now = Math.floor(Date.now() / 1000);
  const expires = Number(payload && payload.e);
  if (!Number.isFinite(expires) || expires <= now) return reject(403, "expired_token");

  let target;
  try {
    target = new URL(String(payload.u || ""));
  } catch (_) {
    return reject(400, "bad_target");
  }
  if (target.protocol !== "https:" && target.protocol !== "http:") return reject(400, "bad_target_scheme");
  // 仅本地沙箱实测可显式打开 ALLOW_PRIVATE_TARGETS=1；线上部署绝不设置它
  if (!(env && env.ALLOW_PRIVATE_TARGETS === "1") && isPrivateHost(target.hostname)) {
    return reject(403, "private_target_denied");
  }

  const upstreamHeaders = allowedHeadersFromToken(payload.h);
  const range = request.headers.get("range");
  if (range) upstreamHeaders.set("Range", range);
  // 要求源站返回原始字节，避免边缘节点解压导致 Content-Length/Content-Range 不一致
  upstreamHeaders.set("Accept-Encoding", "identity");

  const controller = new AbortController();
  const timeoutMs = Math.min(60000, Math.max(5000, Number(env.ORIGIN_TIMEOUT_MS || 30000)));
  const timer = setTimeout(() => controller.abort("origin_timeout"), timeoutMs);
  let upstream;
  try {
    // 关键：一个入站请求只发一次源站 fetch，响应体后面直接作为 Response.body 流回；
    // 不在 Worker 里读 body、不切片、不拼接，CPU 与内存都最小。
    upstream = await fetch(target.toString(), {
      method: request.method,
      headers: upstreamHeaders,
      redirect: "follow",
      signal: controller.signal,
      cf: { cacheEverything: false, cacheTtl: 0 },
    });
  } catch (_) {
    clearTimeout(timer);
    return reject(502, "origin_fetch_failed");
  }
  // 流式响应期间不 clearTimeout 会让源站在长时间下载中途被 abort；这里在拿到响应头后清除超时，
  // 连接生命周期交给下载器断开与 Cloudflare 运行时管理。
  clearTimeout(timer);

  let pathFileName = "";
  if (url.pathname.startsWith(accelPrefix + "/")) {
    try {
      pathFileName = decodeURIComponent(url.pathname.slice(accelPrefix.length + 1));
    } catch (_) {
      return reject(400, "bad_path_filename");
    }
  }
  // 优先级：令牌内的建议文件名（本机生成、带 GCM 完整性）> URL 路径末段 > 源站文件名
  // 有些下载器只看 URL 末段，有些只看响应头 Content-Disposition，两处给同一个名字。
  const fileName = payload.f || pathFileName || (target.pathname.split("/").pop() || "download.bin");
  const headers = copyResponseHeaders(upstream, fileName);
  const noBody = request.method === "HEAD" || upstream.status === 204 || upstream.status === 304;
  return new Response(noBody ? null : upstream.body, {
    status: upstream.status,
    statusText: upstream.statusText,
    headers,
  });
}

export default {
  async fetch(request, env) {
    try {
      return await handle(request, env);
    } catch (_) {
      return reject(500, "internal_error");
    }
  },
};