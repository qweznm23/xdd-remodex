// Loopback-only HTTP proxy for mobile in-app localhost preview without exposing public ports.
const http = require("node:http");

const ALLOWED_LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "::1", "[::1]"]);
const BLOCKED_LOOPBACK_PORTS = new Set([22, 23, 25, 445, 5037, 9222, 9229, 15037, 18022, 18023]);
const ALLOWED_METHODS = new Set(["GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"]);
const FORBIDDEN_REQUEST_HEADERS = new Set([
  "host", "connection", "content-length", "transfer-encoding", "upgrade", "keep-alive",
  "proxy-connection", "te", "trailer", "accept-encoding",
]);
const MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
const MAX_REQUEST_BODY_BYTES = 4 * 1024 * 1024;
const MAX_REDIRECTS = 5;

function proxyError(code, message, stage = "localhost_proxy", cause = undefined, extra = {}) {
  const err = new Error(message, cause ? { cause } : undefined);
  err.code = -32000;
  err.data = { errorCode: code, stage, ...extra };
  return err;
}

function parseAllowedLocalhostUrl(rawUrl) {
  if (typeof rawUrl !== "string" || !rawUrl.trim()) {
    throw proxyError("LOCALHOST_URL_INVALID", "Missing localhost URL to preview", "validate");
  }
  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch (cause) {
    throw proxyError("LOCALHOST_URL_INVALID", "Invalid localhost preview URL", "validate", cause);
  }
  if (parsed.protocol !== "http:") {
    throw proxyError("LOCALHOST_URL_FORBIDDEN", "Only http:// loopback URLs are allowed for localhost preview", "validate");
  }
  if (parsed.username || parsed.password) {
    throw proxyError("LOCALHOST_URL_FORBIDDEN", "Credentials in localhost preview URL are not allowed", "validate");
  }
  const host = parsed.hostname.toLowerCase();
  if (!ALLOWED_LOOPBACK_HOSTS.has(host)) {
    throw proxyError("LOCALHOST_URL_FORBIDDEN", `Host ${parsed.hostname} is not a loopback address`, "validate");
  }
  const port = parsed.port ? Number.parseInt(parsed.port, 10) : 80;
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw proxyError("LOCALHOST_URL_INVALID", "Invalid localhost port", "validate");
  }
  if (BLOCKED_LOOPBACK_PORTS.has(port)) {
    throw proxyError("LOCALHOST_PORT_BLOCKED", `Port ${port} is blocked for localhost preview`, "validate");
  }
  return {
    url: parsed,
    hostname: host === "localhost" ? "127.0.0.1" : host.replace(/^\[|\]$/g, ""),
    hostHeader: parsed.host,
    port,
    path: `${parsed.pathname || "/"}${parsed.search || ""}`,
  };
}

function sanitizeHeaders(rawHeaders) {
  const out = {};
  if (!rawHeaders || typeof rawHeaders !== "object" || Array.isArray(rawHeaders)) return out;
  for (const [k, v] of Object.entries(rawHeaders)) {
    const key = String(k || "").trim().toLowerCase();
    if (!key || FORBIDDEN_REQUEST_HEADERS.has(key)) continue;
    if (typeof v === "string") out[key] = v;
  }
  return out;
}

function singleLoopbackRequest(target, { method, headers, bodyBuffer, timeoutMs }) {
  return new Promise((resolve, reject) => {
    const reqHeaders = {
      ...headers,
      host: target.hostHeader,
      "accept-encoding": "identity",
    };
    if (bodyBuffer && bodyBuffer.length > 0) {
      reqHeaders["content-length"] = String(bodyBuffer.length);
    }
    const req = http.request(
      {
        hostname: target.hostname,
        port: target.port,
        path: target.path,
        method,
        headers: reqHeaders,
      },
      res => {
        const rawCt = String(res.headers?.["content-type"] || "").toLowerCase();
        if (rawCt.includes("text/event-stream")) {
          req.destroy(proxyError(
            "LOCALHOST_EVENT_STREAM_UNSUPPORTED",
            "Streaming responses (SSE) are not supported in localhost preview",
            "read",
          ));
          return;
        }
        const chunks = [];
        let total = 0;
        res.on("data", chunk => {
          total += chunk.length;
          if (total > MAX_RESPONSE_BYTES) {
            req.destroy(proxyError(
              "LOCALHOST_RESPONSE_TOO_LARGE",
              `Response from ${target.hostHeader} exceeds ${MAX_RESPONSE_BYTES} bytes`,
              "read",
            ));
            return;
          }
          chunks.push(chunk);
        });
        res.on("error", cause => reject(proxyError("LOCALHOST_READ_FAILED", cause.message || "Failed reading localhost response", "read", cause)));
        res.on("end", () => {
          const responseHeaders = {};
          for (const [k, v] of Object.entries(res.headers || {})) {
            if (Array.isArray(v)) responseHeaders[k.toLowerCase()] = v.join(", ");
            else if (typeof v === "string") responseHeaders[k.toLowerCase()] = v;
          }
          resolve({
            status: res.statusCode || 200,
            statusText: res.statusMessage || "",
            headers: responseHeaders,
            body: Buffer.concat(chunks),
          });
        });
      },
    );
    const timer = setTimeout(() => {
      req.destroy(proxyError(
        "LOCALHOST_TIMEOUT",
        `Local server ${target.hostHeader} did not respond within ${timeoutMs}ms`,
        "timeout",
      ));
    }, timeoutMs);
    req.on("close", () => clearTimeout(timer));
    req.on("error", cause => {
      if (cause?.data?.errorCode) {
        reject(cause);
        return;
      }
      if (cause?.code === "ECONNREFUSED") {
        reject(proxyError(
          "LOCALHOST_NOT_LISTENING",
          `No local service is listening on ${target.hostHeader}`,
          "connect",
          cause,
        ));
        return;
      }
      reject(proxyError("LOCALHOST_PROXY_ERROR", cause?.message || "Localhost request failed", "connect", cause));
    });
    if (bodyBuffer && bodyBuffer.length > 0 && method !== "GET" && method !== "HEAD") {
      req.write(bodyBuffer);
    }
    req.end();
  });
}

async function proxyLocalhostFetch(params = {}) {
  let target = parseAllowedLocalhostUrl(params.url);
  let method = String(params.method || "GET").trim().toUpperCase();
  if (!ALLOWED_METHODS.has(method)) {
    throw proxyError("LOCALHOST_METHOD_FORBIDDEN", `Unsupported HTTP method: ${method}`, "validate");
  }
  const timeoutMs = Math.min(Math.max(1000, Number(params.timeoutMs) || 12000), 30000);
  const headers = sanitizeHeaders(params.headers);
  let bodyBuffer = null;
  if (typeof params.bodyBase64 === "string" && params.bodyBase64.length > 0) {
    bodyBuffer = Buffer.from(params.bodyBase64, "base64");
    if (bodyBuffer.length > MAX_REQUEST_BODY_BYTES) {
      throw proxyError("LOCALHOST_REQUEST_TOO_LARGE", "Request body exceeds limit", "validate");
    }
  }

  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const res = await singleLoopbackRequest(target, { method, headers, bodyBuffer, timeoutMs });
    const location = res.headers.location;
    if ([301, 302, 303, 307, 308].includes(res.status) && location && hop < MAX_REDIRECTS) {
      const nextUrl = new URL(location, target.url).toString();
      try {
        target = parseAllowedLocalhostUrl(nextUrl);
      } catch (err) {
        if (err?.data?.errorCode === "LOCALHOST_URL_FORBIDDEN") {
          throw proxyError(
            "LOCALHOST_EXTERNAL_REDIRECT_BLOCKED",
            "The local server redirected to an external site, which preview does not open",
            "redirect",
            err,
          );
        }
        throw err;
      }
      if (res.status === 303 || ((res.status === 301 || res.status === 302) && method === "POST")) {
        method = "GET";
        bodyBuffer = null;
      }
      continue;
    }
    const contentType = res.headers["content-type"] || "application/octet-stream";
    return {
      status: res.status,
      statusText: res.statusText,
      contentType,
      headers: res.headers,
      bodyBase64: res.body.toString("base64"),
      byteLength: res.body.length,
      finalUrl: target.url.toString(),
    };
  }
  throw proxyError("LOCALHOST_TOO_MANY_REDIRECTS", "Too many localhost redirects", "redirect");
}

module.exports = {
  parseAllowedLocalhostUrl,
  proxyLocalhostFetch,
};
