# One-click SCIM setup for Microsoft Entra ID

A Spring Boot prototype that sets up user provisioning in Entra ID with one click. It creates the enterprise app, a group
and the provisioning job through Microsoft Graph, and receives the users in a small SCIM 2.0 endpoint of its own. If a
step fails, it shows why, can continue later, and always gives the admin what is needed to finish by hand.

**[Watch the demo video](https://drive.google.com/file/d/15zH4_odL6GtdvBUGXA0IkDOHh8dOKIKX/view?usp=sharing)**

## Run it
**Needs Java 25** (Maven is included), an Entra tenant (P1 or P2 is required by Microsoft for dynamic groups and
group assignment; without it, the app falls back to an ordinary group and warns), and a public https tunnel to port 8080.

1. In Entra, register an app for the sign-in: web redirect URI `http://localhost:8080/auth/callback`, a client secret, and
   all six delegated Graph permissions listed in the Graph flow section below, with admin consent.
2. Start a tunnel, for example `cloudflared tunnel --url http://localhost:8080`.
3. Copy `.env.example` to `.env` and fill it in. `SCIM_PUBLIC_BASE_URL` is the address of the tunnel.
4. Start the app with `./mvnw spring-boot:run` (Windows: `.\mvnw.cmd spring-boot:run`).
5. Open `http://localhost:8080`, sign in as an admin and select **Run One-Click SCIM Setup**.

**Provision On Demand** sends one test user at once (paste the Entra Object ID of a user whose sign-in name starts with
`adrian-`). Entra's own sync took about 32 minutes in my test. `./mvnw test` runs all tests offline.

## Graph flow
All calls run as the signed-in admin (delegated), with OAuth authorization code flow and PKCE.

| Step | Graph calls (v1.0) | Permission | What can fail, and what the app does |
|---|---|---|---|
| 1. Check | none | none | Sign-in expired, or the address is not public: stops before changing the tenant |
| 2. App | `GET /servicePrincipals`, `POST /applicationTemplates/{id}/instantiate` | `Application.ReadWrite.All` | New app not readable yet: waits. Several apps with our name: stops and lists them |
| 3. Group and assignment | `POST /groups`, `POST /servicePrincipals/{id}/appRoleAssignedTo` | `Group.ReadWrite.All`, `AppRoleAssignment.ReadWrite.All` | Dynamic group refused (no P1): creates an ordinary group and warns. Role names differ: picks from the roles the app really has |
| 4. Provisioning | under `/servicePrincipals/{id}/synchronization`: create the job, `validateCredentials`, save the secrets, adjust the schema, `start` | `Synchronization.ReadWrite.All` | `401 UnknownError`: waits (see below). Entra cannot reach us: nothing is saved or started, and the likely causes are shown |

The read-only tenant check also uses `User.Read` and `Organization.Read.All`. Provisioning additionally needs a directory
role, at least Application Administrator or Cloud Application Administrator. I only tested as Global Administrator.

## Readiness, retries and errors
There are no fixed waits. After creating something, the app asks until the object can be read by its ID **and** found by
name, because the next run relies on the search. Waits start at 0.5 s and double up to 5 s, with random variation, and
`Retry-After` is respected. The limit is 6 attempts in 30 s, or 12 in 45 s after creating something.

| Kind of error | Reaction |
|---|---|
| Temporary: 429, 5xx, network | Retry, but never repeat a create that may have worked |
| Perhaps too new: 404, or 401 without a real reason | Retry only for something just created |
| Sign-in (401 with a named reason) or permission (403) | Stop and show the reason |
| Licence or input: 400, or 403 with a licence code | Stop, except for the group fallback above |

Every Graph failure shows the HTTP status, Graph's code and message, and both request IDs for Microsoft support; server
logs also capture `innerError` and `x-ms-ags-diagnostic`.

## Why the old setup failed

### The `401 UnknownError`
**What I saw live:** the new app was readable and the group was assigned. Then the provisioning service answered three times
within about 1.5 seconds with `401 UnknownError` and an empty message. The same sign-in had just worked for the other calls.
About four minutes later, "Resume" reused the same app and succeeded.

**Most likely cause:** the provisioning service learns about a new service principal later than the rest of Graph, so
"readable" does not mean "ready for provisioning". This is my conclusion from the timing; I found no Microsoft page that confirms it.

**It could also be permanent:** missing roles or consent may look the same
([one report](https://learn.microsoft.com/en-us/answers/questions/1160682/get-mgserviceprincipalsynchronizationjob-fails-wit)
suggests a missing role). I did not test that, nor whether a missing licence can cause it.

**What the app does:** only time can tell the two apart. For a new object, it accepts up to eight such answers in a row
(about 22 seconds), then stops with the request IDs and the manual steps. If it still fails minutes later, check roles,
consent and licences instead of retrying.

### The missing app role, and attribute mappings
Microsoft's instantiate response and service principal do not guarantee fixed role order, fixed IDs, or matching display
names and descriptions (on the test tenant, `User` and `msiam_access` both had empty `value` fields). Matching an exact
name and description fails on any tenant whose roles differ. `AppRoleSelector` inspects the live service principal's
`appRoles`, keeps only enabled roles for `User` (excluding Microsoft's internal `msiam_access`), prefers `User`
case-insensitively on `displayName` or `value`, falls back to the first enabled user role, and uses the default-access
ID (`00000000-0000-0000-0000-000000000000`) only when no user roles exist.

For attribute mappings, the app edits Microsoft's existing SCIM schema JSON in place—disabling Group sync and ensuring
User sync is enabled—rather than replacing the whole schema, keeping Microsoft's default user mappings intact without
hard-coding undocumented fields.

## Partial failure, resume and manual fallback
- Each step is `PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED` or `SKIPPED`, and a failure after resources already exist is
  marked `PARTIAL_FAILURE`. The page shows what already exists in the tenant and offers a **Clean Up** button.
- Every step looks for existing objects first, so running again continues without duplicates.
- After a failure, the page shows the SCIM address, the secret token (shown once until reload, with a button to generate
  a fresh one) and only the remaining portal steps.

## Security and safety
- **SCIM secret token:** generated with 256-bit `SecureRandom` (URL-safe Base64), returned once with
  `Cache-Control: no-store` (kept only in a page variable until reload), stored on the server only as a SHA-256 hash,
  and checked in constant time (`MessageDigest.isEqual`).
- **Minimum Graph permissions:** the core setup needs the four least-privileged delegated scopes documented by Microsoft
  (`Application.ReadWrite.All`, `Group.ReadWrite.All`, `AppRoleAssignment.ReadWrite.All`, `Synchronization.ReadWrite.All`).
  Narrower alternatives such as `Application.ReadWrite.OwnedBy` only exist as application permissions, not delegated.
  `User.Read` and `Organization.Read.All` are only used by the optional read-only smoke test (`/api/entra/smoke-test`).
- **Shared tenant & secrets:** `ResourceNamingGuard` enforces the `adrian-` prefix on every create, change and delete
  (and cleanup refuses to delete `ENTRA_CLIENT_ID`). Secrets come from environment variables and are masked before logging.
- **Tunnel and browser:** `BrowserSecurityFilter` limits the public tunnel to `/scim/v2/**`, requires `X-Requested-With`
  on state-changing admin requests (CSRF defense), and sets strict HTTP security headers (`Content-Security-Policy` with
  `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`).

## What was tested, and known limits
- **429 offline tests** with a simulated Graph.
- **Live:** setup from nothing (about 20 s), failure and resume, automatic sync, creating and deactivating a user, cleanup.
- **Not live:** a tenant without P1, a weaker admin role, and a complete setup by hand in the portal.
- **Test tenant:** it had Entra ID P2 and I had Global Administrator access, so no licence or consent workaround was
  needed; the missing public HTTPS SCIM address was worked around with a Cloudflare quick tunnel (`trycloudflare.com`).
- **Cleanup:** the **Clean Up** button deletes `adrian-scim-app` and `adrian-scim-group`. The sign-in app registration and
  `adrian-test-user` stay in the tenant for now, so the app can be shown live. I will delete them by hand after the review.

Known limits:
- Only users are synced. Groups just decide who is sent, and a new dynamic group may need a minute or two to fill.
- Users, runs and the SCIM token are kept in memory. After a restart, run the setup again.
- Every run replaces the SCIM token at once, so a failed run can interrupt a sync that worked.
- Without P1, the ordinary group may not help: Microsoft also
  [requires P1 to assign a group to an app](https://learn.microsoft.com/en-us/entra/identity/enterprise-apps/assign-user-or-group-access-portal).
- Only the first 100 assignments of an app are read.
- Microsoft can report a temporary problem as a `400`. I saw this live while Entra saved the SCIM credentials ("temporary
  internal storage issue"). The app treats every `400` as permanent, so it stops at once and wrongly says that a retry
  will not help. The admin can still select **Resume / Retry Setup** later.

## Real customers and more time
**I would test:** tenants without P1, the smallest admin role that works, restricted consent, large groups, throttling, and
how long the `401 UnknownError` lasts across many new apps.

**I would change:**
- Run the public SCIM endpoint and the private admin page as two separate apps.
- Keep the old token valid until Entra has confirmed the new one.
- Store users, runs and token hashes in a database, separately for each customer.
- Use Spring Security or MSAL for the sign-in, read all result pages, and assign users directly where groups cannot be.

## AI tools, and where they were wrong
Claude Code wrote most of the code, Gemini helped with planning and reviewed the result. I ran the live
tests, reviewed each step and committed it. The most useful mistakes, all from the [full log](docs/ai-mistakes-log.md):

| The AI assumed | What really happened |
|---|---|
| Three `401 UnknownError` in a row mean a sign-in problem | A new app needed longer, and a live setup gave up too early |
| Save the credentials, then test the saved ones | `400 CredentialsMissing`. Now they are tested first, then saved |
| A POST without a body just works | `411 Length Required` with Java's HTTP/2 client. The offline tests could not see it |
| A rule with only the domain selects our test users | In the shared tenant, it would have included other people's accounts |
| Protecting `/api` is enough behind a tunnel | The admin page and sign-in were public too. Only the separate review found it |

More detail: [progress and decisions](PROGRESS.md), [manual test before coding](docs/recon-notes.md).
