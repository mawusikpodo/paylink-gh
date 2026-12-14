# Developer portal

The public API documentation for partners and app developers (#32), published to GitHub Pages
by `.github/workflows/portal.yml` on every push to `main` that changes it.

| File | What it is |
|---|---|
| `index.html`, `portal.css` | The guide: base URL, getting a token, example requests, errors, limits, versions |
| `redocly.yaml` | The APIs on the portal and the decorators applied to each |
| `plugins/paylink.js` | Decorators that show each service's spec through the gateway: the `/api/v1` server, no `/internal/**` paths |
| `package.json`, `package-lock.json` | The one npm tool, `@redocly/cli`, pinned; Dependabot proposes updates (#82) |
| `build.mjs` | Bundles each API, renders it with Redoc, and fills the error-code table from `ErrorCode.java` |

Build and look at it locally (Node 22):

```bash
npm ci --prefix docs/portal            # @redocly/cli at the version in package-lock.json
node docs/portal/build.mjs /tmp/paylink-portal
python3 -m http.server -d /tmp/paylink-portal 8000   # then open http://localhost:8000
```

The specs come from `docs/api`, which each service's `*ApiIT` regenerates; CI fails if they are not
committed. auth-service's spec is left out on purpose: its only API is internal (`/internal/users`).
