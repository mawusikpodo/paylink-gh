# Public API changelog

Changes to the public API under `/api/v{N}`, newest first. Deprecations follow
[deprecation-policy.md](deprecation-policy.md). Contracts: the OpenAPI specs in this folder.

## v1

- 2026-12-11: `/api/v1` through the api-gateway: `accounts`, `transfers` (10 transfer requests a
  minute per customer; 429 `RATE_LIMITED` with `Retry-After`), `onboarding` (from #27). Every call
  needs a bearer token from auth-service. Nothing is deprecated.
