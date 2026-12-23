const test = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const { parseAllowedLocalhostUrl, proxyLocalhostFetch } = require("../src/localhost-preview");

test("localhost preview rejects non-loopback hosts, non-http schemes, and credentialed URLs", () => {
  assert.throws(() => parseAllowedLocalhostUrl("https://localhost:3000"), e => e.data?.errorCode === "LOCALHOST_URL_FORBIDDEN");
  assert.throws(() => parseAllowedLocalhostUrl("file:///etc/passwd"), e => e.data?.errorCode === "LOCALHOST_URL_FORBIDDEN");
  assert.throws(() => parseAllowedLocalhostUrl("http://192.168.1.5:3000"), e => e.data?.errorCode === "LOCALHOST_URL_FORBIDDEN");
  assert.throws(() => parseAllowedLocalhostUrl("http://example.com/"), e => e.data?.errorCode === "LOCALHOST_URL_FORBIDDEN");
  assert.throws(() => parseAllowedLocalhostUrl("http://user:pass@localhost:3000/"), e => e.data?.errorCode === "LOCALHOST_URL_FORBIDDEN");
  assert.throws(() => parseAllowedLocalhostUrl("http://localhost:22/"), e => e.data?.errorCode === "LOCALHOST_PORT_BLOCKED");
  assert.throws(() => parseAllowedLocalhostUrl("http://127.0.0.1:9222/json"), e => e.data?.errorCode === "LOCALHOST_PORT_BLOCKED");
  const ok = parseAllowedLocalhostUrl("http://localhost:5173/app?tab=1");
  assert.equal(ok.port, 5173);
  assert.equal(ok.path, "/app?tab=1");
});

test("proxyLocalhostFetch proxies HTML, follows localhost redirects, blocks external redirects, and reports ECONNREFUSED", async t => {
  const server = http.createServer((req, res) => {
    if (req.url === "/hello") {
      res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
      res.end("<h1>Localhost Works</h1>");
      return;
    }
    if (req.url === "/redir-local") {
      res.writeHead(302, { Location: "/hello" });
      res.end();
      return;
    }
    if (req.url === "/redir-ext") {
      res.writeHead(302, { Location: "http://example.com/evil" });
      res.end();
      return;
    }
    if (req.url === "/events") {
      res.writeHead(200, { "Content-Type": "text/event-stream" });
      res.write("data: ping\n\n");
      return;
    }
    res.writeHead(404);
    res.end("not found");
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(() => server.close());
  const port = server.address().port;

  const html = await proxyLocalhostFetch({ url: `http://localhost:${port}/hello` });
  assert.equal(html.status, 200);
  assert.match(html.contentType, /text\/html/);
  assert.equal(Buffer.from(html.bodyBase64, "base64").toString("utf8"), "<h1>Localhost Works</h1>");

  const redir = await proxyLocalhostFetch({ url: `http://127.0.0.1:${port}/redir-local` });
  assert.equal(redir.status, 200);
  assert.ok(redir.finalUrl.endsWith("/hello"));

  await assert.rejects(
    proxyLocalhostFetch({ url: `http://localhost:${port}/redir-ext` }),
    e => e.data?.errorCode === "LOCALHOST_EXTERNAL_REDIRECT_BLOCKED",
  );

  await assert.rejects(
    proxyLocalhostFetch({ url: `http://localhost:${port}/events` }),
    e => e.data?.errorCode === "LOCALHOST_EVENT_STREAM_UNSUPPORTED",
  );

  // Pick a closed port to verify LOCALHOST_NOT_LISTENING
  const temp = http.createServer();
  await new Promise(resolve => temp.listen(0, "127.0.0.1", resolve));
  const closedPort = temp.address().port;
  await new Promise(resolve => temp.close(resolve));
  await assert.rejects(
    proxyLocalhostFetch({ url: `http://127.0.0.1:${closedPort}/` }),
    e => e.data?.errorCode === "LOCALHOST_NOT_LISTENING",
  );
});
