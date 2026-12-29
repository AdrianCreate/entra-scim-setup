# Project: Reliable One-Click Entra ID SCIM Setup

## Purpose
Spring Boot prototype automating Microsoft Entra ID SCIM 2.0 enterprise app setup via Microsoft Graph API, proving end-to-end provisioning with a minimal SCIM receiver, and failing gracefully with a manual setup fallback.

## Tech Stack & Commands
- Java 17+, Maven, Spring Boot (Spring Web, `RestClient`, JUnit 5, Mockito)
- Build: `mvn clean compile`
- Test: `mvn test` (all automated tests MUST run offline with mocked HTTP; never hit live Entra in unit/CI tests)
- Run: `mvn spring-boot:run`

## Non-Negotiable Safety Rules (Shared Test Tenant)
1. **Strict `adrian-` Naming Guard:**
   - Every Entra resource this project creates (enterprise app, app registration, group, test user) MUST have a displayName/name prefixed with `adrian-` (e.g., `adrian-scim-app`, `adrian-scim-group`, `adrian-test-user`).
   - NEVER modify, update, assign, or delete any Entra object whose displayName does not start with `adrian-`.
   - Enforce this in code via a central `ResourceNamingGuard` invoked before every write/delete Graph request and cleanup action.
2. **Zero Secrets in Repo, Code, Logs, or Prompts:**
   - Never hardcode tenant IDs, client IDs, client secrets, admin passwords, OAuth access tokens, or SCIM bearer tokens.
   - Read all configuration/secrets from environment variables (`.env` is gitignored; maintain `.env.example` with blank placeholders only).
   - Never log raw `Authorization` headers, OAuth tokens, or SCIM secret tokens—mask them in logs and error reports.

## Engineering Requirements
- **No hard-coded Entra assumptions:** Never assume an app role is named `"User"`, a fixed template response shape, or that a tenant has Entra ID P1/P2 (dynamic groups). Inspect actual Graph responses dynamically and handle missing capabilities cleanly.
- **Bounded readiness & retries (no fixed sleeps):** Do not use arbitrary `Thread.sleep` waits. Poll for object readiness with exponential backoff, jitter, `Retry-After` header support, and a strict total time cap.
- **Error classification & diagnostics:** Distinguish transient/eventual-consistency errors (e.g., `401`/`404` right after object creation, `429`, `5xx`) from permanent errors (missing permissions/consent, licensing errors, `400` bad input). Capture HTTP status, Graph error code, message, and `request-id` / `client-request-id` headers.
- **Idempotency:** Re-running setup (or resuming after a failure) must look up and reuse existing `adrian-` resources rather than creating duplicates.
- **Partial failure & manual fallback:** Track per-step state (`PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED`). If any step fails, show exact diagnostics and ALWAYS expose the manual SCIM endpoint URL + secret token so the admin can finish by hand.

## Workflow & Git Hygiene
- Work one small vertical slice at a time. Wait for approval before implementing a new step.
- Do NOT run `git commit` automatically—leave changes unstaged/staged for human review so every commit is small, clean, and fully understood.
- Run `mvn test` after every code change before declaring a task done.
- Whenever a Microsoft Graph endpoint, permission, payload, or Entra behavior turns out to differ from what you initially assumed, append a short entry to `docs/ai-mistakes-log.md` (what was assumed, what actually happened, how it was verified).