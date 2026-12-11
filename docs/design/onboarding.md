# Design note: onboarding (#27, #28)

**Decision:** a new `onboarding-service` (port 8083, `onboarding_db`) runs one record per sign-up through a
small state machine. It proves the phone number with a one-time code (OTP), creates the login in
auth-service, collects KYC, and opens the wallet in account-service once an `ADMIN` approves. The
customer can log in from the moment the phone is verified, but has no wallet, so cannot send money
until approval.

## States

```
PENDING_OTP ──verify ok──▶ PHONE_VERIFIED ──submit KYC──▶ KYC_SUBMITTED ──approve──▶ APPROVED
     │                                                         │    ▲
     ├─5 wrong codes──▶ LOCKED                                  │    └──resubmit──┐
     └─5 minutes pass──▶ (expired: verify refused; sign up again) └──reject──▶ REJECTED
```

`LOCKED` and an expired code are dead ends: the customer signs up again and gets a new record and code.

## #27: sign-up and OTP

| Call (through the gateway, `/api/v1` + ...) | Who | What happens |
|---|---|---|
| `POST /onboarding/signups` `{fullName, phoneNumber}` | anyone | New `PENDING_OTP` record, a 6-digit code sent; 202 with `signupId` and `expiresAt` |
| `POST /onboarding/signups/{id}/verify` `{code, password}` | anyone with the id | Code checked; on success the login is created in auth-service (`POST /internal/users`, scope `users.write`) and the record becomes `PHONE_VERIFIED`; 201 with the login's `userId` |

- **Code:** 6 digits from `SecureRandom`, leading zeros kept. Valid 5 minutes. The 5th wrong code
  locks the record. After that, even the right code gets 423 `OTP_LOCKED`. The attempt counter is
  updated under a row lock, so parallel guesses cannot get more than 5 tries.
- **Stored hashed:** HMAC-SHA256 with a server key (`ONBOARDING_OTP_KEY`, from the environment), never
  the code. A plain hash of a 6-digit code would fall to a million guesses offline. Without the key
  the stored value is useless. Compared in constant time.
- **Sent:** through an `OtpSender`. For now the only one is `ConsoleOtpSender`, which logs the code
  with the sign-up id, never the phone number (the story's "logged to the console for now"). SMS
  goes through notification-service in a later phase.
- **SMS cost:** a phone number gets a new code at most once a minute and at most 5 times a day.
  Beyond that the answer is 429 `RATE_LIMITED` with `Retry-After`. Signing up an unknown number
  always looks the same, so the API does not reveal whether a number is registered. A number that
  already has a login fails at verify, after the code proves the caller holds the phone: 409
  `CUSTOMER_ALREADY_EXISTS`.
- **Password:** collected at verify, passed straight to auth-service, never stored or logged here.
- **auth-service down:** verify answers 503 and leaves the record and its attempt count as they
  were, so the customer can retry with the same code within the 5 minutes. A login created whose
  reply was lost shows up on the retry as 409. Making that call idempotent is Phase 3 work (#11's
  idempotency keys).
- **Gateway:** these two paths are the only ones open without a token. Everything else on
  onboarding-service needs one. As with the other services, the gateway strips `/api/v1`, so the
  service itself serves `/onboarding/signups`.

New error codes: `OTP_INVALID` (422), `OTP_EXPIRED` (410), `OTP_LOCKED` (423), `SIGNUP_NOT_FOUND`
(404).

Decided while building #27:

- `PayLinkException` can carry extra problem members and a `Retry-After`, so a wrong code answers
  with `attemptsLeft` and a resend limit with the wait. The shared handler adds both.
- Two sign-ups for one number are serialised with a Postgres advisory lock, so parallel requests
  cannot both pass the resend limits.
- Codes are bound to the sign-up id in the HMAC, so one record's stored value cannot be replayed
  against another's.
- The gateway's tests run the onboarding-service jar too, and sign up end to end through the
  gateway with the code read from the service's log.

## #28: KYC and approval

| Call (through the gateway, `/api/v1` + ...) | Who | What happens |
|---|---|---|
| `POST /onboarding/kyc` (multipart: `ghanaCardNumber`, `dateOfBirth`, `selfie`) | the customer | Their sign-up (found by the token's `sub`) becomes `KYC_SUBMITTED`; allowed from `PHONE_VERIFIED` or `REJECTED` |
| `GET /onboarding/me` | the customer | Status, the rejection reason if any, and the wallet id once approved |
| `GET /onboarding/signups?status=KYC_SUBMITTED` | `ADMIN` | The review queue, oldest first, with the KYC details |
| `GET /onboarding/signups/{id}/selfie` | `ADMIN` | The selfie image |
| `POST /onboarding/signups/{id}/approve` | `ADMIN` | Opens the wallet in account-service, then `APPROVED` with the wallet id |
| `POST /onboarding/signups/{id}/reject` `{reason}` | `ADMIN` | `REJECTED` with the reason, which the customer sees; they can submit again |

- **Checks:**
  - Ghana Card number must match `GHA-` + 9 digits + `-` + 1 digit.
  - The customer must be 18 or older on the service's clock, and born after 1900.
  - The selfie must be JPEG or PNG by its first bytes (not the name or declared type), at most
    2 MB.
  - One card number may belong to only one sign-up that is submitted or approved. A second
    gives 409 `IDENTITY_ALREADY_REGISTERED`.
- **Selfie storage:** behind `DocumentStore`.
  - For now `LocalDocumentStore` writes to `ONBOARDING_DOCUMENTS_DIR` with owner-only
    permissions. The default is under the system temp directory, for development only.
  - The database keeps only the file's key. MinIO replaces it in Phase 7 without changing callers.
- **Approval:**
  - Approval runs under the sign-up's row lock, so two admins cannot open two wallets.
  - It calls `POST /accounts` with onboarding-service's `accounts.write` token, the full name, the
    phone number and the login id as `authUserId`.
  - If account-service fails, the sign-up stays `KYC_SUBMITTED`, so approving again is safe.
  - A wallet that opened but whose reply was lost comes back as 409 on retry. Fixing that is the
    same Phase 3 idempotency work as #27's login.
  - The approving admin's id and the time are recorded.
- **No transfer before approval:** needs no new code. Until approval the customer has no wallet,
  and transfer-service refuses any source wallet the caller does not own. The gateway test signs
  up, tries to read a wallet, gets approved, then reads its own wallet.
- **No personal data in logs:**
  - Request objects and the entity mask their `toString`, and log lines name the sign-up id
    only.
  - A unique-key failure is caught in the service, because Postgres puts the duplicate value in
    its error message. Hibernate's SQL error logger is turned off for the same reason.
  - A test runs a full onboarding and scans everything logged for the name, phone, card number
    and date of birth.

Decided while building #28:

- onboarding-service has two Client Credentials registrations, `auth-service` (`users.write`) and
  `account-service` (`accounts.write`). Each call carries only the scope it needs.
- `AccountClient` logs why a wallet could not be opened: the HTTP status or the exception class,
  with the login id. It never logs the request.
- The integration tests run the real account-service jar, and the approval test reads the new
  wallet back with the customer's own token.

New error codes: `ONBOARDING_STEP_NOT_ALLOWED` (409: the sign-up is not at a step that allows this),
`IDENTITY_ALREADY_REGISTERED` (409).

## Shared code

transfer-service's Client Credentials setup (token client built from Boot's builder, a fixed
principal, a cached token) moves to `libs/common` as `ServiceTokens`, so onboarding-service, which
needs `users.write` and then `accounts.write`, uses the same setup.

## Tests

- Unit: code generation and format, HMAC and constant-time check, expiry and lock rules on a fixed
  clock.
- Integration (Postgres, and auth-service from its jar):
  - sign-up then verify creates a real login;
  - the stored hash never contains the code;
  - an expired code (clock moved on) is refused;
  - 5 wrong codes lock the record;
  - 20 parallel wrong guesses still give exactly 5 tries;
  - resend limits;
  - an existing number gives 409.
- Gateway: the two sign-up paths are reachable without a token, the rest are not.
