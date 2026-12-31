# One-click SCIM setup for Microsoft Entra ID

A Spring Boot prototype that automates Entra ID SCIM 2.0 user provisioning through Microsoft Graph, verifies it with a
built-in SCIM receiver, and fails gracefully with diagnostics, resume, and manual fallback.

**[Watch the demo video](https://drive.google.com/file/d/15zH4_odL6GtdvBUGXA0IkDOHh8dOKIKX/view?usp=sharing)**

## Run it
**Requires Java 25** (Maven wrapper included), an Entra tenant (P1/P2 for dynamic groups and group assignment), and a
public HTTPS tunnel to port 8080.

1. Register an Entra app with redirect URI `http://localhost:8080/auth/callback`, a client secret, and all six delegated
   Graph permissions listed in **Graph flow** below (admin-consented).
2. Start a tunnel (e.g. `cloudflared tunnel --url http://localhost:8080`), copy `.env.example` to `.env`, and set
   `SCIM_PUBLIC_BASE_URL` to the tunnel URL.
3. Run `./mvnw spring-boot:run` (Windows: `.\mvnw.cmd spring-boot:run`), open `http://localhost:8080`, sign in, and
   select **Run One-Click SCIM Setup**.

Use **Provision On Demand** with the Entra Object ID of an `adrian-` test user for immediate proof (automatic sync took
~32 min live). `./mvnw test` runs all **429 offline tests**.

## Graph flow
All calls run delegated as the signed-in admin (OAuth 2.0 authorization code + PKCE).

| Step | Graph v1.0 calls | Permission | Failure handling |
|---|---|---|---|
| 1. Check | none | none | Stops before touching the tenant if sign-in expired or URL isn't public |
| 2. App | `GET /servicePrincipals`, `POST /applicationTemplates/{id}/instantiate` | `Application.ReadWrite.All` | Polls until readable & searchable; stops and lists IDs if duplicates exist |
| 3. Group & role | `POST /groups`, `POST /servicePrincipals/{id}/appRoleAssignedTo` | `Group.ReadWrite.All`, `AppRoleAssignment.ReadWrite.All` | Falls back to an ordinary group + warning if P1 is missing; picks role dynamically |
| 4. Provisioning | `/servicePrincipals/{id}/synchronization`: create job, `validateCredentials`, save secrets, edit schema, `start` | `Synchronization.ReadWrite.All` | Retries `401 UnknownError` (below); never saves or starts if connection test fails |

The optional read-only smoke test (`/api/entra/smoke-test`) also uses `User.Read` and `Organization.Read.All`.
Provisioning additionally requires at least Application Administrator or Cloud Application Administrator (tested as
Global Administrator).

## Readiness, retries and errors
No fixed sleeps. After creating an object, the app polls until it is readable by ID **and** searchable by name (needed
for idempotent re-runs), using exponential backoff with jitter (`0.5s` doubling to `5s`), `Retry-After` support, and
hard caps: **6 attempts / 30s** normally, **12 attempts / 45s** post-create.

| Error type | Reaction |
|---|---|
| Transient infra (`429`, `5xx`, network) | Retry, except creates whose outcome is unknown (re-run finds it) |
| Possible propagation lag (`404`, unexplained `401`) | Retry only on newly created objects |
| Auth (`401` with reason) or permission (`403`) | Stop immediately and show the reason |
| Licence or input (`400`, licence `403`) | Stop immediately (except dynamic-group fallback) |

Every Graph failure reports HTTP status, Graph code/message, and both `request-id` and `client-request-id`; server logs
also capture `innerError` and `x-ms-ags-diagnostic`.

## Why the old setup failed
- **`401 UnknownError`:** I hit this live: after the new app was readable and the group assigned, Entra's provisioning
  service returned `401 UnknownError` with an empty message three times (~1.5s) using the same valid token. Four minutes
  later, resuming on the same app succeeded. **Likely cause:** the provisioning service learns about new service
  principals later than core Graph (not officially confirmed by Microsoft), though missing roles or consent can look
  identical ([similar report](https://learn.microsoft.com/en-us/answers/questions/1160682/get-mgserviceprincipalsynchronizationjob-fails-wit)).
  **Fix:** on new objects, allow up to 8 consecutive unexplained 401s (~22s), then stop with diagnostics and manual
  steps instead of retrying for minutes; real token errors still stop on attempt 1.
- **Missing app role & schema:** Entra does not guarantee role order, IDs, or exact display names/descriptions (both
  `User` and `msiam_access` had empty `value` fields live). `AppRoleSelector` inspects the live service principal's
  `appRoles`, filters for enabled `User` roles excluding `msiam_access`, prefers `User` (on `displayName` or `value`),
  falls back to the first enabled user role, and uses `00000000-0000-0000-0000-000000000000` only if no user roles
  exist. For attribute mappings, the app edits Microsoft's existing schema JSON in place (disabling Group sync while
  keeping default User mappings intact).

## Partial failure, fallback and security
- **Resume & manual fallback:** Steps track `PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED` or `SKIPPED` (`PARTIAL_FAILURE`
  if objects already exist). Every step reuses existing resources to prevent duplicates; the page shows created objects,
  a **Clean Up** button, the SCIM URL, the one-time token (with a button to generate a fresh one), and only the
  remaining portal steps.
- **SCIM secret token:** 256-bit `SecureRandom` (URL-safe Base64), returned once with `Cache-Control: no-store` (kept
  only in page memory until reload), stored as a SHA-256 hash, and verified in constant time (`MessageDigest.isEqual`).
- **Permissions & safety:** Uses the four least-privileged delegated write scopes (`Application.ReadWrite.OwnedBy` is
  app-only). `ResourceNamingGuard` enforces the `adrian-` prefix on every write/delete and protects `ENTRA_CLIENT_ID`.
  Env secrets are never logged. `BrowserSecurityFilter` limits the tunnel to `/scim/v2/**`, enforces `X-Requested-With`
  (CSRF), and sets strict headers (`CSP` with `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `nosniff`,
  `no-referrer`).

## Tested live, limits and next steps
- **Verified live:** clean setup (~20s), failure and resume, automatic sync, user creation & deactivation, cleanup.
  **Not live:** non-P1 tenant, weaker admin role, full manual portal setup.
- **Test tenant & cleanup:** the shared tenant had Entra ID P2 and Global Admin; the missing public HTTPS SCIM address
  used a Cloudflare quick tunnel. **Clean Up** deletes `adrian-scim-app` and `adrian-scim-group`; the sign-in app
  registration and `adrian-test-user` remain for now so it can be shown live and will be deleted after review.
- **Known limits:** users-only sync (new dynamic groups need 1–2 min to fill); in-memory state (re-run after restart);
  each run immediately rotates the SCIM token (a failed run can interrupt an existing sync); Microsoft also
  [requires P1 to assign a group to an app](https://learn.microsoft.com/en-us/entra/identity/enterprise-apps/assign-user-or-group-access-portal);
  only the first 100 app assignments are read; Entra can return a transient storage error as `400` (seen live while
  saving credentials), which the app treats as permanent, so the admin has to select **Resume / Retry Setup** later.
- **For real customers / with more time:** test non-P1 tenants, least-privilege admin roles, restricted consent,
  throttling, and `401` duration across tenants; split the public SCIM receiver and private admin page into separate
  apps; keep the old SCIM token valid until Entra confirms the new one; persist state per tenant in a database; use
  Spring Security/MSAL, paginate Graph results, and support direct user assignment where groups aren't licensed.

## AI tools, and where they were wrong
Claude Code wrote most of the code; Gemini helped with planning and review. I ran all live tests, reviewed each step and
committed incrementally. Key catches from the [full log](docs/ai-mistakes-log.md): I found the first three in live runs
against Entra, the fourth by checking the rule against the shared tenant, and the last in a separate security review.

| The AI assumed | What really happened |
|---|---|
| 3 consecutive `401 UnknownError`s mean bad auth | New app needed longer; live setup gave up too early |
| Save secrets, then test saved credentials | `400 CredentialsMissing`; fixed by testing first, then saving |
| Bodyless `POST` works like any other call | `411 Length Required` over HTTP/2 (invisible to offline mocks); fixed with HTTP/1.1 |
| Domain-only dynamic group rule is fine | Would pull in other candidates' accounts on the shared tenant |
| Protecting `/api` is enough behind a tunnel | Admin UI & sign-in were public too; caught in review and blocked |

More detail: [progress and decisions](PROGRESS.md), [manual recon notes](docs/recon-notes.md).
