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

## #28: KYC and approval (built next; details confirmed then)

- `POST /onboarding/kyc` with the customer's token: Ghana Card number (`GHA-XXXXXXXXX-X`), date of
  birth (18 or older), selfie (JPEG or PNG, at most 2 MB). The record is found by the token's `sub`.
  The selfie goes behind a `DocumentStore` interface, stored on local disk first; MinIO later.
- `ADMIN` endpoints list `KYC_SUBMITTED` records and approve or reject with a reason. Approval opens
  the wallet: `POST /accounts` with `accounts.write` and the login's id as `authUserId`.
- No transfer before approval holds without extra code. There is no wallet, and transfer-service
  refuses a source wallet the caller does not own.
- Personal data (name, phone, card number, date of birth) never appears in logs. Request objects mask
  it in `toString`, log lines name the sign-up id, and a test scans the captured logs of a full
  onboarding for the values used.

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
