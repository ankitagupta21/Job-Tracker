// Privacy test: the app must never contact anything except its own site and the
// JobTracker backend. It opens every page in a real browser against a faked backend,
// records every network request (including the service worker's), and fails on any
// other host or any Content-Security-Policy violation.
const { test, expect } = require("@playwright/test");

const APP_ORIGIN = "http://localhost:3100";
const BACKEND_ORIGIN = "http://localhost:8080";
const ALLOWED_ORIGINS = [APP_ORIGIN, BACKEND_ORIGIN];

const APPLICATIONS = [
  {
    id: "11111111-1111-1111-1111-111111111111",
    companyName: "Acme Corp",
    role: "Backend Engineer",
    jobUrl: "https://careers.example.org/job/1",
    status: "INTERVIEW",
    source: "GMAIL",
    appliedDate: "2026-11-20",
    notes: "Phone screen went well",
    createdAt: "2026-11-20T10:00:00",
    lastUpdated: "2026-11-25T09:00:00",
    deleted: false,
  },
];
const DELETED = [
  { ...APPLICATIONS[0], id: "22222222-2222-2222-2222-222222222222", companyName: "Globex Ltd", deleted: true },
];
const HISTORY = [
  { id: "h1", oldStatus: "APPLIED", newStatus: "INTERVIEW", changedBy: "AUTO", changedAt: "2026-11-25T09:00:00" },
];
const GMAIL_STATUS = { connected: false, email: null, state: "NOT_CONFIGURED", scanning: false, lastScan: null };

const CORS = {
  "access-control-allow-origin": APP_ORIGIN,
  "access-control-allow-methods": "GET,POST,PUT,DELETE,OPTIONS",
  "access-control-allow-headers": "*",
};

/** Answers the backend's API with fixed data, so the test needs no server. */
async function fakeBackend(context) {
  await context.route(`${BACKEND_ORIGIN}/**`, (route) => {
    const request = route.request();
    if (request.method() === "OPTIONS") {
      return route.fulfill({ status: 204, headers: CORS });
    }
    const path = new URL(request.url()).pathname;
    const wrap = (data) => ({ success: true, message: "ok", data });
    let body;
    if (path === "/auth/gmail/status") body = GMAIL_STATUS;
    else if (path === "/api/applications/deleted") body = wrap(DELETED);
    else if (path.endsWith("/history")) body = wrap(HISTORY);
    else if (path === "/api/applications") body = wrap(APPLICATIONS);
    else if (path.startsWith("/api/applications/")) body = wrap(APPLICATIONS[0]);
    else body = wrap(null);
    return route.fulfill({
      status: 200,
      headers: { ...CORS, "content-type": "application/json" },
      body: JSON.stringify(body),
    });
  });
}

/**
 * Records every http(s) request the browser attempts, from pages and service workers.
 * A request the Content-Security-Policy stopped is reported by the browser as failed with
 * the reason "csp": it was attempted but nothing left the machine.
 */
function recordRequests(context) {
  const attempts = [];
  const byRequest = new Map();
  context.on("request", (request) => {
    if (!/^https?:/.test(request.url())) return;
    const entry = { url: request.url(), stoppedByPolicy: false };
    byRequest.set(request, entry);
    attempts.push(entry);
  });
  context.on("requestfailed", (request) => {
    const entry = byRequest.get(request);
    if (entry && /csp/i.test(request.failure()?.errorText ?? "")) entry.stoppedByPolicy = true;
  });
  return attempts;
}

const urlsOf = (attempts) => attempts.map((entry) => entry.url);

const isAllowed = (url) => ALLOWED_ORIGINS.includes(new URL(url).origin);

/** Collects Content-Security-Policy violations reported by the browser. */
async function recordCspViolations(page) {
  await page.addInitScript(() => {
    window.__cspViolations = [];
    document.addEventListener("securitypolicyviolation", (event) => {
      window.__cspViolations.push(`${event.violatedDirective} blocked ${event.blockedURI}`);
    });
  });
}

const PAGES = [
  { name: "Dashboard", path: "/", text: /Acme Corp/ },
  { name: "Add application", path: "/add", text: /Add Application/ },
  { name: "Application detail", path: "/application/11111111-1111-1111-1111-111111111111", text: /Acme Corp/ },
  { name: "Settings", path: "/settings", text: /Settings/ },
  { name: "Trash", path: "/trash", text: /Globex Ltd/ },
];

test("every page renders and contacts nothing but localhost", async ({ page, context }) => {
  await fakeBackend(context);
  const requests = recordRequests(context);
  await recordCspViolations(page);

  for (const { name, path, text } of PAGES) {
    await page.goto(path);
    await expect(page.getByText(text).first(), `${name} should render`).toBeVisible();
    await page.waitForLoadState("networkidle");

    const violations = await page.evaluate(() => window.__cspViolations);
    expect(violations, `CSP violations on ${name}`).toEqual([]);
  }

  // Give the service worker time to register and make any requests of its own.
  await page.waitForTimeout(500);

  // Strict: even an attempt that the policy would have stopped means the app tried to load
  // something external, which should be fixed at the source.
  const external = urlsOf(requests).filter((url) => !isAllowed(url));
  expect(external, "requests to hosts other than localhost").toEqual([]);
  expect(urlsOf(requests).some((url) => url.startsWith(BACKEND_ORIGIN)), "the app should call the backend").toBe(true);
});

test("the Content-Security-Policy really blocks external requests", async ({ page, context }) => {
  // If this fails, the policy is missing or too loose: the browser would send these requests.
  await fakeBackend(context);
  const requests = recordRequests(context);
  await recordCspViolations(page);
  await page.goto("/");
  await expect(page.getByText(/Acme Corp/).first()).toBeVisible();

  const results = await page.evaluate(async () => {
    const attempts = {};
    attempts.fetch = await fetch("https://tracker.example.com/collect", { mode: "no-cors" })
      .then(() => "sent", () => "blocked");

    attempts.image = await new Promise((resolve) => {
      const img = new Image();
      img.onload = () => resolve("sent");
      img.onerror = () => resolve("blocked");
      img.src = "https://tracker.example.com/pixel.png";
    });

    attempts.script = await new Promise((resolve) => {
      const script = document.createElement("script");
      script.onload = () => resolve("sent");
      script.onerror = () => resolve("blocked");
      script.src = "https://cdn.example.com/inject.js";
      document.head.appendChild(script);
    });

    attempts.inlineScript = (() => {
      window.__inlineRan = false;
      const script = document.createElement("script");
      script.textContent = "window.__inlineRan = true";
      document.head.appendChild(script);
      return window.__inlineRan ? "ran" : "blocked";
    })();

    return attempts;
  });

  expect(results).toEqual({ fetch: "blocked", image: "blocked", script: "blocked", inlineScript: "blocked" });
  // The browser may report the attempts, but every one must have been stopped by the policy.
  const attempted = requests.filter((entry) => entry.url.includes("example.com"));
  expect(attempted.length, "the test should have attempted requests").toBeGreaterThan(0);
  expect(attempted.filter((entry) => !entry.stoppedByPolicy), "requests that left the browser").toEqual([]);
  expect(await page.evaluate(() => window.__cspViolations.length)).toBeGreaterThanOrEqual(4);
});
