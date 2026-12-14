# Contract tests: transfer-service → account-service

transfer-service calls account-service for access checks and postings. A Pact contract records
exactly what it sends and what it relies on back. account-service's build verifies it, so an API
change that would break transfer-service fails before anything is deployed. Background: ADR 005
(the #80 amendment) and `docs/design/phase4-pipeline.md`.

| What | Where |
| --- | --- |
| Consumer test: writes the contract | `services/transfer-service/src/test/java/gh/paylink/transfer/client/AccountServicePactTest.java` |
| The contract (committed) | `services/account-service/src/test/resources/pacts/transfer-service-account-service.json` |
| Provider test: verifies it | `services/account-service/src/test/java/gh/paylink/account/web/TransferServiceContractTest.java` |

Both are unit tests (`*Test`), so they run in `./mvnw verify` and in a single module's `test`.

## A contract test failed in account-service

The message names the interaction and what differs, for example:

```
1) Verifying a pact between transfer-service and account-service - the same debit sent again has a matching body
    1.1) body: $ Actual map is missing the following keys: replayed
```

1. Is the change in account-service meant to break transfer-service? Usually not: restore the field,
   status or error code. Adding fields is always safe; renaming, removing, or changing a status or
   a `code` is not.
2. If it is meant (a planned API change), change transfer-service first, or in the same PR:
   update `AccountClient`, update the interaction in `AccountServicePactTest`, run
   `./mvnw verify` (it rewrites the pact), and commit the pact with the change.

## CI says "the contract is out of date"

transfer-service's tests wrote a pact that differs from the committed one. Someone changed
`AccountServicePactTest` (or Pact's version) without committing the result:

```bash
./mvnw -pl services/transfer-service test -Dtest=AccountServicePactTest
./mvnw -pl services/account-service test -Dtest=TransferServiceContractTest   # verify the new contract
git add services/account-service/src/test/resources/pacts/
```

A Pact upgrade from Dependabot changes the version in the file's metadata, so its PR needs the same
two commands and a commit.

## Adding an interaction

When transfer-service starts to rely on something new from account-service:

1. In `AccountServicePactTest`, add a `@Pact(consumer = "transfer-service")` method: a provider
   state (`given(...)`, a plain sentence), a description, the request, and the response. Put in the
   response only what `AccountClient` reads, using matchers (`uuid`, `stringType`,
   `stringMatcher`) for values that may vary and exact values for those that mean something (a
   `code`, `replayed`).
2. Add a `@Test` with `@PactTestFor(pactMethod = "...")` that calls the real `AccountClient` and
   asserts what transfer-service does with the answer.
3. In `TransferServiceContractTest`, add a `@State("the same sentence")` method that makes the
   mocked services answer that way. Until you do, verification fails with "Provider state change callback failed for Interaction ...".
4. Run both tests, then commit the rewritten pact with the code.

Tokens: the pact holds example tokens. The provider test replaces them with real signed ones (a
service token with `internal.postings` for `/internal/**`, a customer token otherwise). A new path
needing another kind of caller needs a line there.
