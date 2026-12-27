/**
 * 沙箱实测：同一文件（6 MiB 仿真 FLAC，非真实歌曲）在
 * 原始单连接 / 原始多连接 / 加速直链多连接（16/32/64/128 线程）下的速度、请求数、
 * 完整性哈希与 Content-Disposition。
 *
 * 仿真的源站限速模型（还原公子真机 1DM+ 0.3MB/s 且多连接没拉起来）：
 * - 直连客户端（Host=127.0.0.1）按客户端 IP 全局限速 0.32 MiB/s（多连接不叠加）；
 * - Worker 回源（Host=localhost）按单连接 0.32 MiB/s 限速，N 条并发可叠加到 N×0.32。
 * 这不是实际音乐源站；真实源站带宽/路由差异需真机确认。
 *
 * 运行：node relay/bench/bench.mjs
 */
import http from "node:http";
import crypto from "node:crypto";
import { Readable } from "node:stream";
import worker from "../worker.js";

const SECRET = "sandbox-relay-secret-2026-123456";
const FILE_SIZE = 6 * 1024 * 1024;
const RATE = Math.floor(0.32 * 1024 * 1024); // 0.32 MiB/s
const CHUNK = 32 * 1024;
const FILE_NAME = "晴天 - 周杰伦 - 44.1kHz.flac";
const PORT = 18181;
const RELAY_PORT = 18182;

const file = Buffer.allocUnsafe(FILE_SIZE);
for (let i = 0; i < FILE_SIZE; i++) file[i] = (i * 31 + 17) & 0xff;
file.write("fLaC", 0, "ascii");
const fileHash = sha256(file);
let originFetches = 0;
let originBytes = 0;
let directSchedule = 0;

function sha256(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex");
}
function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }
function nowMs() { return Number(process.hrtime.bigint() / 1000n) / 1000; }

function parseRange(value) {
  if (!value) return null;
  const m = /^bytes=(\d*)-(\d*)$/.exec(value.trim());
  if (!m) return null;
  const start = m[1] === "" ? 0 : Number(m[1]);
  const end = m[2] === "" ? FILE_SIZE - 1 : Math.min(Number(m[2]), FILE_SIZE - 1);
  if (!Number.isFinite(start) || !Number.isFinite(end) || start > end || start >= FILE_SIZE) return { invalid: true };
  return { start, end };
}

const origin = http.createServer(async (req, res) => {
  const host = req.headers.host || "";
  const isRelay = host.startsWith("localhost");
  const needReferer = "https://music.example.com/";
  const needUa = "OlbyineTestUA/1.0";
  if (req.headers["referer"] !== needReferer || req.headers["user-agent"] !== needUa) {
    res.writeHead(403, { "Content-Type": "text/plain" });
    res.end("missing source headers");
    return;
  }
  originFetches++;
  if (req.method === "HEAD") {
    res.writeHead(200, {
      "Content-Type": "audio/flac", "Content-Length": FILE_SIZE, "Accept-Ranges": "bytes",
      "Content-Disposition": 'attachment; filename="obj-3f9a.flac"',
    });
    res.end();
    return;
  }
  const range = parseRange(req.headers.range);
  if (range && range.invalid) {
    res.writeHead(416, { "Content-Range": `bytes */${FILE_SIZE}` });
    res.end();
    return;
  }
  const start = range ? range.start : 0;
  const end = range ? range.end : FILE_SIZE - 1;
  const len = end - start + 1;
  const headers = {
    "Content-Type": "audio/flac",
    "Content-Length": len,
    "Accept-Ranges": "bytes",
    "Content-Disposition": 'attachment; filename="obj-3f9a.flac"',
  };
  if (range) headers["Content-Range"] = `bytes ${start}-${end}/${FILE_SIZE}`;
  res.writeHead(range ? 206 : 200, headers);

  let pos = start;
  let connSchedule = nowMs();
  while (pos <= end) {
    if (res.destroyed) break;
    const n = Math.min(CHUNK, end - pos + 1);
    if (isRelay) {
      // Worker 回源：每条连接独立 0.32 MiB/s
      connSchedule = Math.max(connSchedule, nowMs()) + (n / RATE) * 1000;
      const wait = connSchedule - nowMs();
      if (wait > 0) await sleep(wait);
    } else {
      // 直连客户端：同一 IP 全局限速 0.32 MiB/s，多开连接不叠加
      directSchedule = Math.max(directSchedule, nowMs()) + (n / RATE) * 1000;
      const wait = directSchedule - nowMs();
      if (wait > 0) await sleep(wait);
    }
    originBytes += n;
    if (!res.write(file.subarray(pos, pos + n))) await new Promise(r => res.once("drain", r));
    pos += n;
  }
  res.end();
});

function b64url(buf) {
  return Buffer.from(buf).toString("base64").replace(/=+$/, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function tokenFor({ secret = SECRET, target, headers = [], fileName = FILE_NAME, exp = Math.floor(Date.now() / 1000) + 600 }) {
  const iv = crypto.randomBytes(12);
  const key = crypto.createHash("sha256").update(secret).digest();
  const cipher = crypto.createCipheriv("aes-256-gcm", key, iv);
  const plain = Buffer.from(JSON.stringify({ u: target, e: exp, h: headers, f: fileName }), "utf8");
  const body = Buffer.concat([cipher.update(plain), cipher.final()]);
  const tag = cipher.getAuthTag();
  return b64url(Buffer.concat([iv, body, tag]));
}
function relayUrl(target, headers, opts = {}) {
  const name = encodeURIComponent(opts.fileName || FILE_NAME).replace(/%20/g, "%20");
  return `http://127.0.0.1:${RELAY_PORT}/v1/accelerate/${name}?t=${encodeURIComponent(tokenFor({ target, headers, ...opts }))}`;
}

// 本地把 Worker 的 Request/Response 适配到 Node HTTP server；Worker 本身零拷贝
const relay = http.createServer(async (req, res) => {
  try {
    const headers = new Headers();
    for (const [k, v] of Object.entries(req.headers)) if (v) headers.set(k, Array.isArray(v) ? v.join(", ") : v);
    const request = new Request(`http://127.0.0.1:${RELAY_PORT}${req.url}`, { method: req.method, headers });
    const response = await worker.fetch(request, { RELAY_SECRET: SECRET, ALLOW_PRIVATE_TARGETS: "1" });
    const out = {};
    response.headers.forEach((v, k) => { out[k] = v; });
    res.writeHead(response.status, out);
    if (response.body && req.method !== "HEAD") {
      Readable.fromWeb(response.body).pipe(res);
    } else res.end();
  } catch (e) {
    res.writeHead(500); res.end(String(e));
  }
});

async function fetchBuffer(url, headers = {}) {
  const r = await fetch(url, { headers });
  const buf = Buffer.from(await r.arrayBuffer());
  return { status: r.status, headers: r.headers, buf };
}

/** 独立 Range 连接下载（模拟外部多线程下载器 / 1DM 多连接），失败抛错。 */
async function rangeDownload(url, threads, extraHeaders = {}) {
  const total = FILE_SIZE;
  const chunk = Math.ceil(total / threads);
  const parts = new Array(threads);
  let requests = 0;
  const started = nowMs();
  let next = 0;
  async function workerLoop() {
    while (true) {
      const i = next++;
      if (i >= threads) return;
      const start = i * chunk;
      if (start >= total) { parts[i] = Buffer.alloc(0); continue; }
      const end = Math.min(total - 1, start + chunk - 1);
      const r = await fetch(url, { headers: { ...extraHeaders, Range: `bytes=${start}-${end}` } });
      requests++;
      if (r.status !== 206) throw new Error(`range ${i} HTTP ${r.status}`);
      const buf = Buffer.from(await r.arrayBuffer());
      if (buf.length !== end - start + 1) throw new Error(`range ${i} short ${buf.length}/${end - start + 1}`);
      parts[i] = buf;
    }
  }
  await Promise.all(Array.from({ length: Math.min(threads, 160) }, () => workerLoop()));
  const buf = Buffer.concat(parts);
  const elapsed = (nowMs() - started) / 1000;
  return { buf, requests, elapsed, speed: (buf.length / 1024 / 1024) / elapsed, hash: sha256(buf) };
}

async function singleDownload(url, headers = {}) {
  const started = nowMs();
  const r = await fetch(url, { headers });
  if (r.status !== 200) throw new Error(`single HTTP ${r.status}`);
  const buf = Buffer.from(await r.arrayBuffer());
  const elapsed = (nowMs() - started) / 1000;
  return { buf, requests: 1, elapsed, speed: (buf.length / 1024 / 1024) / elapsed, hash: sha256(buf) };
}

await new Promise(r => origin.listen(PORT, "127.0.0.1", r));
await new Promise(r => relay.listen(RELAY_PORT, "127.0.0.1", r));

const directUrl = `http://127.0.0.1:${PORT}/obj-3f9a.flac`;
const relayTarget = `http://localhost:${PORT}/obj-3f9a.flac`;
const sourceHeaders = { Referer: "https://music.example.com/", "User-Agent": "OlbyineTestUA/1.0" };

const report = {
  note: "沙箱本地仿真：6MiB 测试文件（非真实歌曲）；直连按客户端IP全局限速0.32MiB/s，Worker回源按单连接0.32MiB/s",
  fileSize: FILE_SIZE, fileSha256: fileHash, fileName: FILE_NAME, secret: SECRET,
  security: {}, range: {}, downloads: [],
};

// 安全与 Range/Content-Disposition 冒烟
{
  const before = originFetches;
  const bad = await fetchBuffer(`http://127.0.0.1:${RELAY_PORT}/v1/accelerate?t=${b64url(crypto.randomBytes(60))}`);
  const expiredToken = tokenFor({ target: relayTarget, headers: ["Referer: https://music.example.com/", "User-Agent: OlbyineTestUA/1.0"], exp: 1 });
  const expired = await fetchBuffer(`http://127.0.0.1:${RELAY_PORT}/v1/accelerate?t=${encodeURIComponent(expiredToken)}`);
  report.security = {
    invalidTokenStatus: bad.status, invalidTokenOriginFetches: originFetches - before,
    expiredTokenStatus: expired.status, expiredTokenOriginFetches: originFetches - before,
  };
  const headerSourceFetchesBefore = originFetches;
  const goodUrl = relayUrl(relayTarget, ["Referer: https://music.example.com/", "User-Agent: OlbyineTestUA/1.0"]);
  const head = await fetchBuffer(goodUrl, { Range: "bytes=0-1023" });
  report.range = {
    status: head.status,
    contentRange: head.headers.get("content-range"),
    contentLength: head.headers.get("content-length"),
    bytes: head.buf.length,
    contentDisposition: head.headers.get("content-disposition"),
    acceptRanges: head.headers.get("accept-ranges"),
    originFetches: originFetches - headerSourceFetchesBefore,
  };
}

// 原始单连接
{
  const r = await singleDownload(directUrl, sourceHeaders);
  report.downloads.push({ mode: "原始单连接", threads: 1, requests: r.requests, seconds: +r.elapsed.toFixed(2), speedMiBs: +r.speed.toFixed(3), hashOk: r.hash === fileHash });
}
// 原始多连接（16 线程；仿真“多连接也拉不起来”）
{
  const r = await rangeDownload(directUrl, 16, sourceHeaders);
  report.downloads.push({ mode: "原始多连接", threads: 16, requests: r.requests, seconds: +r.elapsed.toFixed(2), speedMiBs: +r.speed.toFixed(3), hashOk: r.hash === fileHash });
}
// 加速直链 16/32/64/128 线程（下载器不发送源站请求头，Worker 服务端代带）
const accelUrl = relayUrl(relayTarget, ["Referer: https://music.example.com/", "User-Agent: OlbyineTestUA/1.0"]);
for (const threads of [16, 32, 64, 128]) {
  const r = await rangeDownload(accelUrl, threads);
  report.downloads.push({ mode: "加速直链", threads, requests: r.requests, seconds: +r.elapsed.toFixed(2), speedMiBs: +r.speed.toFixed(3), hashOk: r.hash === fileHash });
}
// 单连接加速直链（确认单线程不加速，需要多连接）
{
  const r = await fetch(accelUrl, { headers: { Range: `bytes=0-${FILE_SIZE - 1}` } });
  const t0 = nowMs();
  const buf = Buffer.from(await r.arrayBuffer());
  const elapsed = (nowMs() - t0) / 1000;
  report.downloads.push({ mode: "加速直链", threads: 1, requests: 1, seconds: +elapsed.toFixed(2), speedMiBs: +((buf.length / 1024 / 1024) / elapsed).toFixed(3), hashOk: sha256(buf) === fileHash });
}
report.originFetches = originFetches;
report.originBytes = originBytes;
console.log(JSON.stringify(report, null, 2));
console.error("# originFetches=" + originFetches + " originBytes=" + originBytes);
origin.close(); relay.close();
process.exit(0);