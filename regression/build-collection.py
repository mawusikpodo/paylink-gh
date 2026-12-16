#!/usr/bin/env python3
"""Builds regression/paylink.postman_collection.json (#86): python3 regression/build-collection.py

The collection's test scripts are JavaScript inside JSON; this file is where they are edited. The JSON
it writes is committed too, and Postman or Newman use it as it is.
"""
import json
import os
import sys
import uuid

GW = "{{gateway}}/api/v1"


def script(kind, code):
    return {"listen": kind, "script": {"type": "text/javascript", "exec": code.strip("\n").split("\n")}}


def request(name, method, url, *, body=None, form=None, formdata=None, token=None, basic=None, headers=None,
            tests="", pre="", no_redirects=False, desc=None):
    hdr = []
    if token:
        hdr.append({"key": "Authorization", "value": "Bearer {{" + token + "}}"})
    if basic:
        hdr.append({"key": "Authorization", "value": "Basic {{" + basic + "}}"})
    for k, v in (headers or {}).items():
        hdr.append({"key": k, "value": v})
    req = {"method": method, "header": hdr, "url": url}
    if body is not None:
        hdr.append({"key": "Content-Type", "value": "application/json"})
        req["body"] = {"mode": "raw", "raw": body if isinstance(body, str) else json.dumps(body, indent=2)}
    if form is not None:
        req["body"] = {"mode": "urlencoded", "urlencoded": [{"key": k, "value": v} for k, v in form]}
    if formdata is not None:
        req["body"] = {"mode": "formdata", "formdata": formdata}
    if desc:
        req["description"] = desc
    item = {"name": name, "request": req, "event": []}
    if pre:
        item["event"].append(script("prerequest", pre))
    if tests:
        item["event"].append(script("test", tests))
    if no_redirects:
        item["protocolProfileBehavior"] = {"followRedirects": False}
    return item


def folder(name, desc, items):
    return {"name": name, "description": desc, "item": items}


def problem(status, code):
    """Assertions for an RFC 7807 refusal."""
    return f"""
pm.test("{status} {code}", () => {{
    pm.response.to.have.status({status});
    pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json");
    pm.expect(pm.response.json().code).to.eql("{code}");
}});"""


def balance(name, account, token, expected):
    return request(name, "GET", f"{GW}/accounts/{{{{{account}}}}}/balance", token=token, tests=f"""
pm.test("balance is GHS {expected}", () => {{
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().currency).to.eql("GHS");
    pm.expect(Number(pm.response.json().availableBalance).toFixed(2)).to.eql("{expected}");
}});""")


def login(who, user_var, password_var, token_var):
    """The web app's login, as a browser does it (#21): PKCE, the login form, the code exchange."""
    p = f"Log in as {who}: "
    return [
        request(p + "authorize", "GET",
                "{{auth}}/oauth2/authorize?response_type=code&client_id=paylink-web"
                "&redirect_uri={{redirectUri}}&scope=openid%20profile&state={{state}}"
                "&code_challenge={{codeChallenge}}&code_challenge_method=S256",
                no_redirects=True, pre="""
const crypto = require("crypto-js");
// A fresh browser: no session left from the previous login.
const jar = pm.cookies.jar();
jar.clear(pm.environment.get("auth"), () => {});
const verifier = (crypto.lib.WordArray.random(32).toString() + crypto.lib.WordArray.random(32).toString());
const challenge = crypto.SHA256(verifier).toString(crypto.enc.Base64)
    .replace(/\\+/g, "-").replace(/\\//g, "_").replace(/=+$/, "");
pm.collectionVariables.set("codeVerifier", verifier);
pm.collectionVariables.set("codeChallenge", challenge);
pm.collectionVariables.set("state", crypto.lib.WordArray.random(8).toString());""",
                tests="""
pm.test("sent to the login page", () => {
    pm.response.to.have.status(302);
    pm.expect(pm.response.headers.get("Location")).to.include("/login");
});"""),
        request(p + "login page", "GET", "{{auth}}/login", tests="""
pm.test("the login form has a CSRF token", () => {
    pm.response.to.have.status(200);
    const csrf = pm.response.text().match(/name="_csrf"[^>]*value="([^"]+)"/);
    pm.expect(csrf, "CSRF token").to.not.be.null;
    pm.collectionVariables.set("csrf", csrf[1]);
});"""),
        request(p + "submit the form", "POST", "{{auth}}/login", no_redirects=True,
                form=[("username", "{{" + user_var + "}}"), ("password", "{{" + password_var + "}}"),
                      ("_csrf", "{{csrf}}")], tests="""
pm.test("logged in: back to the authorization request", () => {
    pm.response.to.have.status(302);
    const location = pm.response.headers.get("Location");
    pm.expect(location).to.include("/oauth2/authorize");
    pm.expect(location).to.not.include("error");
    pm.collectionVariables.set("continueUrl", location);
});"""),
        request(p + "get the code", "GET", "{{continueUrl}}", no_redirects=True, tests="""
pm.test("redirected to the web app with a code and our state", () => {
    pm.response.to.have.status(302);
    const location = pm.response.headers.get("Location");
    pm.expect(location).to.include(pm.collectionVariables.get("redirectUri"));
    const param = name => (location.match(new RegExp("[?&]" + name + "=([^&#]*)")) || [])[1];
    pm.expect(param("error"), "an error from auth-service").to.be.undefined;
    pm.expect(decodeURIComponent(param("state"))).to.eql(pm.collectionVariables.get("state"));
    pm.expect(param("code")).to.be.a("string");
    pm.collectionVariables.set("authCode", decodeURIComponent(param("code")));
});"""),
        request(p + "exchange the code", "POST", "{{auth}}/oauth2/token",
                form=[("grant_type", "authorization_code"), ("code", "{{authCode}}"),
                      ("redirect_uri", "{{redirectUri}}"), ("client_id", "paylink-web"),
                      ("code_verifier", "{{codeVerifier}}")], tests=f"""
pm.test("an access token", () => {{
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().token_type).to.eql("Bearer");
    pm.collectionVariables.set("{token_var}", pm.response.json().access_token);
}});"""),
    ]


def client_token(name, client_var, secret_var, scope, token_var):
    return request(name, "POST", "{{auth}}/oauth2/token",
                   form=[("grant_type", "client_credentials"), ("scope", scope)],
                   pre=f"""
pm.request.headers.upsert({{key: "Authorization",
    value: "Basic " + btoa(pm.environment.get("{client_var}") + ":" + pm.environment.get("{secret_var}"))}});""",
                   tests=f"""
pm.test("a token with {scope}", () => {{
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().scope).to.include("{scope}");
    pm.collectionVariables.set("{token_var}", pm.response.json().access_token);
}});""")


def poll(name, id_var, final, token="customerToken", tries=60):
    """Reads a rail transfer until it reaches `final`, once a second, at most `tries` times."""
    counter = name.replace(" ", "_") + "_tries"
    return request(name, "GET", f"{GW}/transfers/{{{{{id_var}}}}}", token=token, pre=f"""
const tries = Number(pm.collectionVariables.get("{counter}") || 0);
if (tries > 0) {{ setTimeout(() => {{}}, 1000); }}""", tests=f"""
const tries = Number(pm.collectionVariables.get("{counter}") || 0) + 1;
const status = pm.response.json().status;
if (status !== "{final}" && ["PENDING", "DEBITED", "SENT"].includes(status) && tries < {tries}) {{
    pm.collectionVariables.set("{counter}", tries);
    postman.setNextRequest(pm.info.requestName);   // not yet: read it again
}} else {{
    pm.collectionVariables.unset("{counter}");
    pm.test("{final} after " + tries + " reads", () => {{
        pm.response.to.have.status(200);
        pm.expect(status).to.eql("{final}");
    }});
}}""")


def transfer(name, payload, tests, *, key=None):
    headers = {"Idempotency-Key": "{{" + key + "}}"} if key else None
    return request(name, "POST", f"{GW}/transfers", token="customerToken", body=payload, headers=headers,
                   tests=tests)


# ---------------------------------------------------------------------------------------------------

signup = folder("1. Sign-up and one-time code", "A new customer signs up with no token, proves the phone "
                "number with the code sent to it, and logs in.", [
    request("Sign up", "POST", f"{GW}/onboarding/signups", pre="""
// A fresh Ghana number and Ghana Card for every run.
const digits = n => Array.from({length: n}, () => Math.floor(Math.random() * 10)).join("");
pm.collectionVariables.set("phone", "+2332" + digits(8));
pm.collectionVariables.set("ghanaCard", "GHA-" + digits(9) + "-" + digits(1));
pm.collectionVariables.set("password", "regression-" + digits(12));""",
            body='{\n  "fullName": "Esi Regression",\n  "phoneNumber": "{{phone}}"\n}', tests="""
pm.test("202 with a sign-up id", () => {
    pm.response.to.have.status(202);
    pm.expect(pm.response.json().signupId).to.be.a("string");
    pm.collectionVariables.set("signupId", pm.response.json().signupId);
});"""),
    request("A wrong code is refused", "POST", f"{GW}/onboarding/signups/{{{{signupId}}}}/verify",
            pre="""
// The real code, from onboarding-service's console delivery (regression/otp-reader.py).
pm.sendRequest(pm.environment.get("otpReader") + "/signups/" + pm.collectionVariables.get("signupId"),
    (err, res) => {
        if (err || res.code !== 200) { throw new Error("No code logged for this sign-up: " + (err || res.code)); }
        const code = res.json().code;
        pm.collectionVariables.set("otp", code);
        pm.collectionVariables.set("wrongOtp", String((Number(code) + 1) % 1000000).padStart(6, "0"));
    });""",
            body='{\n  "code": "{{wrongOtp}}",\n  "password": "{{password}}"\n}',
            tests=problem(422, "OTP_INVALID")),
    request("Verify with the code", "POST", f"{GW}/onboarding/signups/{{{{signupId}}}}/verify",
            body='{\n  "code": "{{otp}}",\n  "password": "{{password}}"\n}', tests="""
pm.test("201: the login exists", () => {
    pm.response.to.have.status(201);
    pm.expect(pm.response.json().userId).to.be.a("string");
    pm.collectionVariables.set("userId", pm.response.json().userId);
});"""),
    request("The code works only once", "POST", f"{GW}/onboarding/signups/{{{{signupId}}}}/verify",
            body='{\n  "code": "{{otp}}",\n  "password": "{{password}}"\n}',
            tests=problem(409, "SIGNUP_ALREADY_COMPLETED")),
    *login("the new customer", "phone", "password", "customerToken"),
    request("No wallet before approval", "GET", f"{GW}/onboarding/me", token="customerToken", tests="""
pm.test("signed up, no wallet yet", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().walletId).to.be.null;
});"""),
])

kyc = folder("2. KYC and approval", "The customer sends a Ghana Card and a selfie; an ADMIN approves, "
             "which opens the wallet. A customer cannot approve.", [
    request("Submit KYC", "POST", f"{GW}/onboarding/kyc", token="customerToken", formdata=[
        {"key": "ghanaCardNumber", "value": "{{ghanaCard}}", "type": "text"},
        {"key": "dateOfBirth", "value": "1990-03-06", "type": "text"},
        {"key": "selfie", "type": "file", "src": "selfie.jpg"}], tests="""
pm.test("200: waiting for review", () => {
    pm.response.to.have.status(200);
});"""),
    request("A customer cannot approve", "POST", f"{GW}/onboarding/signups/{{{{signupId}}}}/approve",
            token="customerToken", tests=problem(403, "FORBIDDEN")),
    *login("an ADMIN", "adminUsername", "adminPassword", "adminToken"),
    request("The sign-up is in the review queue", "GET", f"{GW}/onboarding/signups?size=100",
            token="adminToken", tests="""
pm.test("listed for review", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.text()).to.include(pm.collectionVariables.get("signupId"));
});"""),
    request("Approve", "POST", f"{GW}/onboarding/signups/{{{{signupId}}}}/approve", token="adminToken",
            tests="""
pm.test("200: the wallet is open", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().walletId).to.be.a("string");
    pm.collectionVariables.set("walletId", pm.response.json().walletId);
});"""),
    request("The customer sees the wallet", "GET", f"{GW}/onboarding/me", token="customerToken", tests="""
pm.test("the wallet is hers", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().walletId).to.eql(pm.collectionVariables.get("walletId"));
});"""),
    balance("A new wallet is empty", "walletId", "customerToken", "0.00"),
    transfer("Nothing to send yet", '{\n  "type": "MOMO",\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationPhone": "+233241234567",\n  "amount": 1.00\n}', problem(422, "INSUFFICIENT_FUNDS")),
])

setup = folder("3. Setup: money in, a second wallet (not a journey)",
               "Credits GHS 500.00 to the new wallet straight through account-service's internal ledger API "
               "(no gateway route, as a cash-in would be), and an ADMIN opens a second customer's wallet to "
               "send to.", [
    client_token("Ledger token (transfer-service's client)", "ledgerClient", "ledgerSecret",
                 "internal.postings", "ledgerToken"),
    request("Credit GHS 500.00", "POST", "{{accountService}}/internal/postings", token="ledgerToken",
            body='{\n  "transferId": "{{$guid}}",\n  "debitAccountId": "00000000-0000-0000-0000-000000000001",\n'
                 '  "creditAccountId": "{{walletId}}",\n  "amount": 500.00\n}', tests="""
pm.test("posted", () => pm.expect(pm.response.code).to.be.oneOf([200, 201]));"""),
    request("Open the recipient's wallet", "POST", f"{GW}/accounts", token="adminToken", pre="""
const digits = n => Array.from({length: n}, () => Math.floor(Math.random() * 10)).join("");
pm.collectionVariables.set("recipientPhone", "+2335" + digits(8));""",
            body='{\n  "fullName": "Kwesi Recipient",\n  "phoneNumber": "{{recipientPhone}}",\n'
                 '  "authUserId": "{{$guid}}"\n}', tests="""
pm.test("201: open", () => {
    pm.response.to.have.status(201);
    pm.collectionVariables.set("recipientId", pm.response.json().id);
});"""),
    balance("GHS 500.00 to spend", "walletId", "customerToken", "500.00"),
])

wallet = folder("4. Wallet transfer", "To another PayLink wallet: finished at once, both balances move. "
                "More than the balance is refused and moves nothing.", [
    transfer("Send GHS 100.00", '{\n  "sourceAccountId": "{{walletId}}",\n  "destinationAccountId": "{{recipientId}}",\n'
             '  "amount": 100.00,\n  "narration": "regression: wallet"\n}', """
pm.test("201 COMPLETED", () => {
    pm.response.to.have.status(201);
    pm.expect(pm.response.json().status).to.eql("COMPLETED");
    pm.expect(pm.response.json().type).to.eql("WALLET");
    pm.expect(pm.response.headers.get("Location")).to.include("/api/v1/transfers/");
});"""),
    balance("Sender has GHS 400.00", "walletId", "customerToken", "400.00"),
    balance("Recipient has GHS 100.00", "recipientId", "adminToken", "100.00"),
    transfer("More than the balance is refused", '{\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationAccountId": "{{recipientId}}",\n  "amount": 400.01\n}', problem(422, "INSUFFICIENT_FUNDS")),
    request("Someone else's wallet is not hers to send from", "POST", f"{GW}/transfers", token="customerToken",
            body='{\n  "sourceAccountId": "{{recipientId}}",\n  "destinationAccountId": "{{walletId}}",\n'
                 '  "amount": 1.00\n}', tests=problem(403, "FORBIDDEN")),
    balance("Still GHS 400.00", "walletId", "customerToken", "400.00"),
])

momo = folder("5. MoMo transfer", "To a mobile-money number: accepted (202), then COMPLETED when "
              "momo-simulator's signed callback arrives.", [
    transfer("Send GHS 50.00 to a MoMo number", '{\n  "type": "MOMO",\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationPhone": "0241234567",\n  "amount": 50.00,\n  "narration": "regression: momo"\n}', """
pm.test("202 accepted", () => {
    pm.response.to.have.status(202);
    pm.expect(pm.response.json().type).to.eql("MOMO");
    pm.expect(pm.response.json().destination).to.eql("+233241234567");
    pm.collectionVariables.set("momoTransferId", pm.response.json().id);
});"""),
    poll("Wait for the MoMo callback", "momoTransferId", "COMPLETED"),
    balance("GHS 350.00 left", "walletId", "customerToken", "350.00"),
])

bank = folder("6. Bank transfer with name enquiry", "Name enquiry first (GhIPSS), then the transfer: "
              "SENT, then COMPLETED when GhIPSS reports it settled. A closed account is REVERSED and the "
              "money comes back.", [
    request("Name enquiry: an open account", "GET", f"{GW}/banks/300302/accounts/2020000000014",
            token="customerToken", tests="""
pm.test("the holder's name, ACTIVE", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().accountName).to.eql("Akosua Owusu");
    pm.expect(pm.response.json().bankName).to.eql("Ashanti Savings Bank");
    pm.expect(pm.response.json().status).to.eql("ACTIVE");
});"""),
    request("Name enquiry: a closed account", "GET", f"{GW}/banks/300301/accounts/1010000000037",
            token="customerToken", tests="""
pm.test("CLOSED", () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().status).to.eql("CLOSED");
});"""),
    request("Name enquiry: no such account", "GET", f"{GW}/banks/300302/accounts/2020000000999",
            token="customerToken", tests=problem(404, "ACCOUNT_NOT_FOUND")),
    transfer("Send GHS 25.00 to the open account", '{\n  "type": "BANK",\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationBankCode": "300302",\n  "destinationAccountNumber": "2020000000014",\n'
             '  "amount": 25.00,\n  "narration": "regression: bank"\n}', """
pm.test("202 accepted", () => {
    pm.response.to.have.status(202);
    pm.expect(pm.response.json().type).to.eql("BANK");
    pm.collectionVariables.set("bankTransferId", pm.response.json().id);
});"""),
    poll("Wait for GhIPSS to settle", "bankTransferId", "COMPLETED"),
    balance("GHS 325.00 left", "walletId", "customerToken", "325.00"),
    transfer("Send GHS 10.00 to the closed account", '{\n  "type": "BANK",\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationBankCode": "300301",\n  "destinationAccountNumber": "1010000000037",\n'
             '  "amount": 10.00\n}', """
pm.test("202: GhIPSS decides", () => {
    pm.response.to.have.status(202);
    pm.collectionVariables.set("closedTransferId", pm.response.json().id);
});"""),
    poll("It is reversed", "closedTransferId", "REVERSED"),
    balance("The GHS 10.00 came back: still GHS 325.00", "walletId", "customerToken", "325.00"),
])

retry = folder("7. Idempotent retry", "The same request with the same Idempotency-Key, as a phone on a bad "
               "network would send it: one transfer, one debit. The key with a different request is refused.", [
    transfer("Send GHS 10.00 with a key", '{\n  "sourceAccountId": "{{walletId}}",\n  "destinationAccountId": "{{recipientId}}",\n'
             '  "amount": 10.00,\n  "narration": "regression: retry"\n}', """
pm.test("201 COMPLETED", () => {
    pm.response.to.have.status(201);
    pm.expect(pm.response.headers.has("Idempotent-Replayed")).to.be.false;
    pm.collectionVariables.set("retriedTransferId", pm.response.json().id);
});""", key="idempotencyKey"),
    transfer("Send it again", '{\n  "sourceAccountId": "{{walletId}}",\n  "destinationAccountId": "{{recipientId}}",\n'
             '  "amount": 10.00,\n  "narration": "regression: retry"\n}', """
pm.test("the same transfer, replayed", () => {
    pm.response.to.have.status(201);
    pm.expect(pm.response.headers.get("Idempotent-Replayed")).to.eql("true");
    pm.expect(pm.response.json().id).to.eql(pm.collectionVariables.get("retriedTransferId"));
});""", key="idempotencyKey"),
    balance("Debited once: GHS 315.00", "walletId", "customerToken", "315.00"),
    transfer("The key with another amount is refused", '{\n  "sourceAccountId": "{{walletId}}",\n'
             '  "destinationAccountId": "{{recipientId}}",\n  "amount": 11.00,\n  "narration": "regression: retry"\n}',
             problem(422, "IDEMPOTENCY_KEY_REUSED"), key="idempotencyKey"),
    balance("Still GHS 315.00", "walletId", "customerToken", "315.00"),
])
retry["event"] = [script("prerequest", """
if (!pm.collectionVariables.get("idempotencyKey")) {
    pm.collectionVariables.set("idempotencyKey", pm.variables.replaceIn("{{$guid}}"));
}""")]

rate = folder("8. Rate limit", "At most 10 transfer requests a minute per customer (#26), counted at the gateway. "
              "A customer of its own, just signed up, so the bucket starts full whatever the journeys before it "
              "sent. Invalid requests (amount 0.00): no wallet needed, no money moves.", [
    request("Another customer signs up", "POST", f"{GW}/onboarding/signups", pre="""
const digits = n => Array.from({length: n}, () => Math.floor(Math.random() * 10)).join("");
pm.collectionVariables.set("phone2", "+2332" + digits(8));
pm.collectionVariables.set("password2", "regression-" + digits(12));""",
            body='{\n  "fullName": "Yaw Limited",\n  "phoneNumber": "{{phone2}}"\n}', tests="""
pm.test("202", () => {
    pm.response.to.have.status(202);
    pm.collectionVariables.set("signupId2", pm.response.json().signupId);
});"""),
    request("Verify", "POST", f"{GW}/onboarding/signups/{{{{signupId2}}}}/verify", pre="""
pm.sendRequest(pm.environment.get("otpReader") + "/signups/" + pm.collectionVariables.get("signupId2"),
    (err, res) => {
        if (err || res.code !== 200) { throw new Error("No code logged for this sign-up: " + (err || res.code)); }
        pm.collectionVariables.set("otp2", res.json().code);
    });""",
            body='{\n  "code": "{{otp2}}",\n  "password": "{{password2}}"\n}', tests="""
pm.test("201", () => pm.response.to.have.status(201));"""),
    *login("that customer", "phone2", "password2", "limitedToken"),
    request("Ten transfer requests, then 429", "POST", f"{GW}/transfers", token="limitedToken",
            body='{\n  "sourceAccountId": "{{walletId}}",\n  "destinationAccountId": "{{recipientId}}",\n'
                 '  "amount": 0.00\n}', tests="""
const sent = Number(pm.collectionVariables.get("rateSent") || 0) + 1;
if (sent <= 10) {
    pm.test("request " + sent + " let through: 400 VALIDATION_FAILED, " + (10 - sent) + " left", () => {
        pm.response.to.have.status(400);
        pm.expect(pm.response.json().code).to.eql("VALIDATION_FAILED");
        pm.expect(pm.response.headers.get("X-RateLimit-Remaining")).to.eql(String(10 - sent));
    });
    pm.collectionVariables.set("rateSent", sent);
    postman.setNextRequest(pm.info.requestName);
} else {
    pm.collectionVariables.unset("rateSent");
    pm.test("request 11: 429 RATE_LIMITED, with Retry-After", () => {
        pm.response.to.have.status(429);
        pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json");
        pm.expect(pm.response.json().code).to.eql("RATE_LIMITED");
        pm.expect(Number(pm.response.headers.get("Retry-After"))).to.be.within(1, 6);
    });
}"""),
    request("Reads are not limited", "GET", f"{GW}/onboarding/me", token="limitedToken", tests="""
pm.test("200 while transfers are limited", () => pm.response.to.have.status(200));"""),
])

partner = folder("9. Partner name enquiry", "A partner (demo-partner, Client Credentials) confirms who holds "
                 "a wallet before paying into it (#31): the masked name only, under its own quota.", [
    client_token("Partner token", "partnerClient", "partnerSecret", "accounts.lookup", "partnerToken"),
    request("Who holds the wallet", "GET", f"{GW}/accounts/{{{{walletId}}}}/holder", token="partnerToken",
            tests="""
pm.test("200: the masked name, nothing else", () => {
    pm.response.to.have.status(200);
    const body = pm.response.json();
    pm.expect(body.accountId).to.eql(pm.collectionVariables.get("walletId"));
    pm.expect(body.holderName).to.eql("Esi R.");
    pm.expect(pm.response.text()).to.not.include(pm.collectionVariables.get("phone"));
    // The four documented fields and nothing else: no balance (GHS 315.00), no phone. Not the bare
    // digits "315", which a random wallet id can contain (it failed CI once on PR #152).
    pm.expect(Object.keys(body)).to.have.members(["accountId", "holderName", "status", "currency"]);
    pm.expect(pm.response.text()).to.not.include("315.00");
    pm.expect(Number(pm.response.headers.get("X-RateLimit-Limit"))).to.be.above(0);
});"""),
    request("A partner cannot read the balance", "GET", f"{GW}/accounts/{{{{walletId}}}}/balance",
            token="partnerToken", tests=problem(403, "FORBIDDEN")),
    request("A partner cannot send money", "POST", f"{GW}/transfers", token="partnerToken",
            body='{\n  "sourceAccountId": "{{walletId}}",\n  "destinationAccountId": "{{recipientId}}",\n'
                 '  "amount": 1.00\n}', tests=problem(403, "FORBIDDEN")),
    request("No token, no name", "GET", f"{GW}/accounts/{{{{walletId}}}}/holder", tests=problem(401, "UNAUTHENTICATED")),
])

collection = {
    "info": {
        "_postman_id": str(uuid.UUID("8d6f3b2a-86a0-4c1e-9b8d-0e5a7c4f8601")),
        "name": "PayLink GH regression (#86)",
        "description": "The main journeys through the gateway, end to end, against a local stack started by "
                       "regression/run.sh. See docs/runbooks/regression.md.",
        "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json",
    },
    "variable": [{"key": "redirectUri", "value": "http://localhost:5173/callback"}],
    "item": [signup, kyc, setup, wallet, momo, bank, retry, rate, partner],
}

here = os.path.dirname(os.path.abspath(__file__))
target = sys.argv[1] if len(sys.argv) > 1 else os.path.join(here, "paylink.postman_collection.json")
with open(target, "w") as out:
    json.dump(collection, out, indent=2, ensure_ascii=False)
    out.write("\n")
