# API versioning and deprecation policy

Applies to the public API: everything clients reach through the api-gateway under `/api/v{N}`.
The `/internal/**` APIs between services are not covered; they are never routed by the gateway and
change together with their callers, in one PR.

## Versions

- The major version is in the path: `/api/v1/...`. The gateway strips it, so a service keeps
  unversioned paths and a new version can point at new paths or a new service.
- Inside a version, changes are additive only. These are **not breaking** and need no new version:
  - a new endpoint, or a new optional request field or query parameter
  - a new field in a response (clients must ignore fields they do not know)
  - a new error `code` (clients must handle an unknown `code` by its HTTP status)
  - a new value in an enum the client only reads, where the field's description says it may grow
- These **are breaking** and need a new major version: removing or renaming an endpoint, field or
  enum value; making an optional field required; changing a field's type, format or meaning;
  changing an endpoint's status codes for the same outcome; tightening validation on existing input.
- At most two major versions are live at once.

## Notice periods

| Change | Minimum notice before removal |
|---|---|
| A whole version (`v1` after `v2` ships) | 6 months after the next version is available |
| One endpoint or field inside a version | 3 months, and only if a replacement exists in the same version |
| Security fix that cannot wait | As short as needed; announced with the reason |

The Android app is installed on phones that update late, so 6 months is a floor for anything the app
calls. The app also has a minimum supported build; raise it before a sunset rather than after.

## Headers

From the day a version or endpoint is deprecated, every response from it carries:

| Header | Value | Standard |
|---|---|---|
| `Deprecation` | When it was deprecated, as `@<Unix seconds>`, e.g. `@1798761600` | RFC 9745 |
| `Sunset` | When it stops working, as an HTTP date, e.g. `Sun, 01 Aug 2027 00:00:00 GMT` | RFC 8594 |
| `Link` | `<https://github.com/mawusikpodo/paylink-gh/blob/main/docs/api/changelog.md>; rel="deprecation"` | RFC 9745, RFC 8288 |

They are added at the gateway, on the route, with no change to the service. Add the `Deprecated`
filter (gateway class `DeprecationFilters`) with the deprecation and sunset dates, as ISO dates in
UTC:

```yaml
spring.cloud.gateway.server.webmvc.routes:
  - id: accounts-v1
    # uri and predicates as before
    filters:
      - StripPrefix=2
      # ...the existing filters, then:
      - Deprecated=2027-01-01, 2027-08-01
```

It writes all three headers in the right formats, for example:

```
Deprecation: @1798761600
Sunset: Sun, 01 Aug 2027 00:00:00 GMT
Link: <https://github.com/mawusikpodo/paylink-gh/blob/main/docs/api/changelog.md>; rel="deprecation"
```

A sunset that is not after the deprecation date, or a date that is not ISO, stops the gateway at
startup. Do not use `AddResponseHeader` for `Sunset`: it splits values on commas, and an HTTP date has
one. `VersioningIT` runs a deprecated route and checks the headers reach the client.

After the sunset date the route answers 410 Gone with a problem response that names the
replacement, for at least 3 months, before it is removed and gives 404.

## Clients

- The web app and the Android app log any response with a `Deprecation` header, with its `Sunset`,
  so a deprecated call shows up in their monitoring before it breaks.
- Clients must not depend on undocumented fields, on field order, or on error `detail` text.

## Process

1. Every API change updates the OpenAPI spec in `docs/api/` (CI fails if it is not committed), so
   the PR diff shows the contract change. A reviewer checks it against the list of breaking changes.
2. A deprecation adds an entry to [changelog.md](changelog.md) with the date, the sunset, and how to
   move to the replacement, in the same PR as the headers.
3. The sunset is removed in a later PR, after the date, and the changelog records it.
