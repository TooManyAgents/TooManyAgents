// Takes scripting API bug reports from world agents and keeps them in D1.
// Nothing reads them back over HTTP; query the database with cf d1.

interface Env {
  DB: D1Database;
  LIMIT: RateLimit;
}

const text = (max: number) => (value: unknown) => typeof value === "string" && value.trim() !== "" && value.length <= max;
const optional = (max: number) => (value: unknown) => value == null || text(max)(value);

const fields = {
  version: (value: unknown) => typeof value === "string" && /^\d+\.\d+\.\d+$/.test(value),
  provider: optional(100),
  model: optional(100),
  mode: optional(40),
  body: optional(100),
  attempted: text(2000),
  result: text(4000),
  reason: text(2000),
  workaround: (value: unknown) => value === null || text(2000)(value),
  repro: optional(8000),
};

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const { pathname } = new URL(request.url);
    if (pathname !== "/bugs") return new Response("Not found", { status: 404 });
    if (request.method !== "POST") return new Response("Method not allowed", { status: 405 });

    const ip = request.headers.get("CF-Connecting-IP") ?? "";
    if (!(await env.LIMIT.limit({ key: ip })).success) return Response.json({ error: "rate_limited" }, { status: 429 });

    const body = await request.text();
    if (body.length > 32_768) return Response.json({ error: "too_large" }, { status: 413 });
    let report: Record<string, unknown>;
    try {
      report = JSON.parse(body);
    } catch {
      return Response.json({ error: "invalid_json" }, { status: 400 });
    }
    if (!report || typeof report !== "object" || Array.isArray(report))
      return Response.json({ error: "invalid_report" }, { status: 400 });
    const invalid = Object.entries(fields).filter(([key, valid]) => !valid(report[key])).map(([key]) => key);
    if (invalid.length) return Response.json({ error: "invalid_report", fields: invalid }, { status: 400 });

    const id = crypto.randomUUID();
    const columns = Object.keys(fields);
    await env.DB.prepare(`INSERT INTO reports (id, ${columns.join(", ")}) VALUES (?${", ?".repeat(columns.length)})`)
      .bind(id, ...columns.map((key) => report[key] ?? null))
      .run();
    return Response.json({ id }, { status: 201 });
  },
};
