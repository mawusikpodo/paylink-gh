# ADR 003: OAuth 2.0 flows, JWT access tokens and token lifetimes

- **Status:** Accepted, amended 2026-12-11 (see the end)
- **Date:** 2026-12-11
- **Design note:** [phase2-auth-and-gateway.md](../design/phase2-auth-and-gateway.md)

## Context

Until Phase 1 the services trusted every caller and listened only on localhost. Phase 2 puts them
behind a gateway and lets customers in. Three kinds of caller need a different proof of identity:

- **Customers** in the web app (`paylink-web`, a React single-page app) and later the Android app.
  These apps run on devices we do not control, so they cannot keep a secret.
- **Services** calling other services, such as transfer-service posting to account-service. No user
  is present.
- **Admins**, who approve KYC. They are users with an extra role.

Every service must check a caller the same way, without asking another service on each request.
A stolen token must be useful for minutes, not days.

## Decision

1. **auth-service runs Spring Authorization Server** and is the only issuer of tokens. Users live
   in `auth_db` with BCrypt password hashes and the roles `CUSTOMER` and `ADMIN`. auth-service hosts
   the login page, so no client app ever sees a password.
2. **Customers use Authorization Code with PKCE.** `paylink-web` is a public client: no client
   secret, PKCE with `S256` required, exact redirect URIs only. The Android app will be a second
   public client the same way. The implicit and password grants are not enabled.
3. **Services use Client Credentials.** Each calling service is a confidential client with its own
   secret and only the scopes it needs, for example `transfer-service` gets `internal.postings`.
   It caches the token and fetches a new one 60 seconds before it expires.
4. **Access tokens are signed JWTs (RS256) that last 15 minutes**, for users and services alike.
   Claims: `iss`, `sub` (the user id, or the client id for a service), `aud`, `exp`, `iat`, `jti`,
   `scope`, and `roles` for users. Tokens carry no personal data: no name, phone or Ghana Card number.
5. **Refresh tokens rotate on every use** and only public user clients get them. A refresh returns a
   new refresh token and the old one stops working. A refresh token lasts at most 8 hours, so a
   customer logs in at least once a working day. Logout revokes it.
6. **Keys are distributed through JWKS.** auth-service signs with an RSA 2048 private key read
   from configuration (a PEM file path from an environment variable; locally a generated file that
   git ignores). It publishes the public key at `/oauth2/jwks` with a `kid`. Resource servers fetch
   and cache it, and fetch again when they meet an unknown `kid`.
7. **Every service is a resource server and checks every token itself**: signature, `iss`, `exp`,
   and the scope or role an endpoint needs. The gateway checks tokens too, to turn bad requests away
   early, but no service relies on the gateway having done it.

**Key rotation.** Add the new key to the JWKS next to the old one, then switch signing to the new
key once every resource server has had time to refresh its cache (5 minutes by default). Remove the
old key after the longest access token signed with it has expired (15 minutes more). No downtime,
no restart of resource servers.

## Consequences

- Services validate tokens locally. A request costs no call to auth-service, and the platform keeps
  working for 15 minutes if auth-service is down (no new logins or refreshes in that time).
- **An access token cannot be revoked before it expires.** Disabling a user or revoking their
  refresh token stops new tokens, but a token already issued works for up to 15 minutes. That is the
  accepted worst case; the transfer endpoint adds a rate limit per user on top.
- Spring Authorization Server rejects a used refresh token, but does not revoke the whole family
  when an old one is replayed (reuse detection). That is a known gap, to close before the web app
  ships in Phase 8.
- A public client in the browser holds tokens in JavaScript memory. The web app keeps them in memory
  only (never `localStorage`) and is served with a strict Content Security Policy (Phase 8). A
  backend-for-frontend would remove the tokens from the browser altogether; see the alternatives.
- The issuer URL is part of every token. auth-service must be reachable at one stable issuer URL from
  browsers and services alike, which takes care in Docker and Kubernetes (`PAYLINK_AUTH_ISSUER`).
- Every resource server needs the same Spring Security setup. It goes into `libs/common` as an
  auto-configuration, like the error handler, so the rules are written once.

## Alternatives considered

- **Opaque tokens with introspection.** Each service asks auth-service whether a token is valid.
  Revocation becomes instant, but every request adds a network call, auth-service becomes a single
  point of failure for all traffic, and its load grows with the platform's. JWTs with a 15-minute life
  give most of the safety for none of that cost.
- **A hosted or packaged identity provider (Keycloak, Auth0, Azure AD B2C).** This is what most
  banks run, and it is better hardened than anything built here. It was not chosen because this
  project exists to show OAuth 2.0 understood from the inside, and configuring Keycloak shows less of
  it. Moving later is cheap: resource servers only know the standard issuer and JWKS URLs.
- **Backend-for-frontend (BFF) for the web app.** The current IETF guidance for browser apps prefers
  it: a server-side client holds the tokens and the browser gets only a session cookie. It adds a
  stateful component and CSRF protection to build. It stays an option for Phase 8; Authorization Code
  with PKCE in a public client is still an accepted pattern and keeps Phase 2 in scope.
- **Shared-secret (HS256) signing.** Simpler keys, but every service that can verify a token could
  also mint one. With RS256 only auth-service holds the private key.
- **Mutual TLS between services instead of service tokens.** Proves which workload is calling but
  carries no scopes, and needs certificate management. Revisit with a service mesh in Kubernetes
  (Phase 5) as an extra layer, not a replacement.
- **Longer access tokens (1 hour) to cut refreshes.** Fewer calls to auth-service, but four times
  the exposure of a stolen token. For a payments API 15 minutes is the common choice.

## Amendment (2026-12-11, #21): refresh tokens for a public client

**Finding.** Spring Authorization Server 7.2 never issues a refresh token to a public client:
`OAuth2RefreshTokenGenerator` returns nothing when the client authenticated with method `none`, and
the public-client authenticator only accepts the PKCE code exchange. Decision 5 could not be met as
written.

**Decision.** auth-service extends the framework rather than drop decision 5:

- `RotatingRefreshTokenGenerator` issues refresh tokens to any client allowed the `refresh_token`
  grant. Only `paylink-web` is, among public clients.
- `PublicClientRefreshAuthenticationConverter` and `…Provider` accept a public client by `client_id`
  alone, on two requests only: the refresh at `/oauth2/token` and the revocation at `/oauth2/revoke`
  (logout). Introspection and everything else still need a secret. A confidential client that
  leaves out its secret is refused.
- The refresh token itself is still checked by the standard provider, including that it was issued
  to this client.

This follows RFC 9700 (OAuth 2.0 Security BCP), section 4.14.2: a refresh token for a public client
must either be sender-constrained or rotate. PayLink rotates: every refresh returns a new token and
the old one stops working (tested). A rotated token keeps the first token's expiry, so the 8 hours
in decision 5 are a hard cap from login, not a sliding window (tested).

**Also learned.** A Client Credentials token carries only the scopes the service asks for; asking for
none gives a token with no scopes. Each service names its scope in the token request (#23).

**Alternatives weighed at the time.** No refresh token, re-running Authorization Code with PKCE
every 15 minutes on the auth-service login session (framework default, but a redirect every 15
minutes); a backend-for-frontend (strongest, but a new component in Phase 2). Both stay open for
Phase 8, when the web app is built.

