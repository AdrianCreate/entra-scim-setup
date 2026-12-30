# Progress

What is done, why it was done that way, and what comes next. Updated after every milestone.
Related: [recon notes](docs/recon-notes.md), [AI mistakes log](docs/ai-mistakes-log.md).

**Now:** Step 7 works through the tunnel. Next: commit it, then start Step 8 (provisioning job).

| Step | Status | Commit |
|---|---|---|
| 0. Manual recon | Done | `e240201` |
| 1. Settings and naming guard | Done | `1e100d8` |
| 2. Graph client and error classifier | Done | `571d229` |
| 3. Bounded retries | Done | `261bf7d` |
| 4. Admin sign-in and smoke test | Done, checked live | `fdb81a9` |
| 5. Create and clean up the enterprise app | Done, checked live | `3296d0b` |
| 6. Group and assignment | Done, checked live | `684e515` |
| 7. SCIM receiver, token and tunnel | Done, checked live | not committed yet |
| 8. Provisioning job | Planned | |
| 9. Orchestrator, resume and manual fallback | Planned | |
| 10. UI | Planned | |
| 11. Final live run, README and demo | Planned | |

## Step 0: Manual recon (2026-12-29)
**Done:** did the setup by hand in the Entra portal and Graph Explorer, and noted the real responses.

**Learned:**
- An enterprise app is two objects, application and service principal, with the same `appId`.
- Role order and IDs differ, so roles must never be picked by position or by a fixed ID.

## Step 1: Settings and naming guard (2026-12-29)
**Done:** settings come from environment variables or `.env`; the app refuses to start if one is missing.
`ResourceNamingGuard` only allows names that start with `adrian-`.

**Decisions:**
- The prefix can be made narrower (`adrian-dev-`) but never looser, because the tenant is shared.
- The guard matches exactly, including upper and lower case. "Almost our name" is not our name.

## Step 2: Graph client and error classifier (2026-12-29)
**Done:** one class sends all Graph requests, and one sorts failures into six categories.

**Decisions:**
- A 404 or an unexplained 401 is its own category. It can mean "too new to be visible" or "really not
  there", and only the caller knows which.
- Secrets are removed from Graph's error text before it is stored or logged.
- Redirects are not followed, so the access token only ever goes to the configured Graph address.

## Step 3: Bounded retries (2026-12-29)
**Done:** retries with growing waits, `Retry-After` support, and limits on attempts and total time.

**Decisions:**
- Separate modes for ordinary calls and for calls right after creating something.
- Stop after three unexplained 401s in a row, because it may be a real sign-in problem.
  **Open:** this gives up after about 1.5 seconds and may be too strict. The first live
  run (Step 5) did not hit the limit, but one run is not proof.
- Time is simulated in tests, so they run instantly.

## Step 4: Admin sign-in and smoke test (2026-12-30)
**Done:** OAuth authorization code flow with PKCE, and a read-only check of the tenant.

**Checked live:** sign-in worked, and all four smoke test checks passed. The tenant has Entra ID P2.

**Decisions:**
- Signed-in admin (delegated) instead of app-only, as in the recon.
- The token stays in the server-side session of the admin who signed in. The browser never gets it.
- Written by hand to keep each step visible. For a real product, use a library (Spring Security or MSAL).
- No automatic renewal: the admin signs in again after about an hour.

## Step 5: Create and clean up the enterprise app (2026-12-30)
**Done:** `POST /api/entra/steps/app` finds or creates `adrian-scim-app` and waits until it is usable.
`DELETE /api/entra/cleanup` deletes it again.

**Decisions:**
- Several apps with our name: stop and list them instead of guessing.
- A create that timed out is not repeated, because it may have worked. The admin runs the step again,
  and it finds the app if it exists.
- After creating, also wait until the search finds the app. The next run relies on the search.
- Cleanup judges each object by the name and `appId` Graph returned, and never deletes the sign-in app.
- `Application.ReadWrite.All` is the documented minimum for a signed-in admin.

**Checked live (2026-12-30):**
- First run created the app, the second run reused it, and cleanup removed it.
- The new app was readable only on the 4th attempt, after roughly 3.5 seconds of waiting. So the delay after
  creating is real, and an app that carries on immediately would fail. (In Step 0 there were 15 minutes
  between the steps, which hid this.)
- The app had two roles, `User` and `msiam_access`, both without a `value`. Step 6 must not rely on `value`.
- Deleting the application also removed its service principal.

**Still open:** which errors came before the 4th attempt (404, 401 or both). The app's log shows it.

## Step 6: Group and assignment (2026-12-30)
**Done:** `POST /api/entra/steps/group-assignment` finds or creates the app and `adrian-scim-group`, picks an
app role and assigns the group to the app. Cleanup now deletes the group too.

**Decisions:**
- Members are chosen by a rule: the sign-in name starts with `adrian-` **and** ends with
  `SCIM_TARGET_DOMAIN` (if set). The planned rule used only the domain, which in the shared tenant would
  also pick up other people's accounts. For a real customer, the domain alone would be right.
- If Microsoft refuses the rule-based group (no P1 licence), create an ordinary group and warn the admin.
  A missing permission does not trigger this; it stops with an error.
- The role is picked from what the app really has: "User" first, else the first enabled user role.
- An existing group is never changed. If its rule differs, the result contains a warning.
- Before every attempt to assign, look whether it is already assigned. So retrying is safe here.
- New permission: `AppRoleAssignment.ReadWrite.All`.

**Checked live (2026-12-30):**
- First run created and assigned the group; the second run changed nothing and returned the same IDs.
- The new group was readable on the 1st attempt, while the app in Step 5 needed 4. The delay varies, so
  waiting must be based on checking, not on a fixed time.
- The rule works: the group contains only `adrian-test-user`. It was empty at first and filled in the
  background shortly after (not timed). Later steps must not assume that members are there immediately.
- Cleanup deleted the app and the group, and creating both again worked.

## Step 7: SCIM receiver and token (2026-12-30)
**Done:** `/scim/v2` receives users from Entra (search, create, change, deactivate, delete). It keeps users and
the last 200 requests in memory. Signed-in admins can see them under `/api/scim/users` and `/api/scim/events`,
and create the secret token with `POST /api/scim/token/generate`.

**Decisions:**
- Everything under `/api` now needs the admin sign-in. The tunnel makes the whole app public, so otherwise
  anyone who finds the address could create their own valid token.
- Only a hash of the token is kept. Nobody can read it from the app later, but we can still recognise it.
- Accept what Entra really sends: `Replace` with a capital letter, and `"False"` as text.
- Attributes we do not store (such as department) are ignored. Refusing them would make Entra give up on the user.
- An unclear `active` value or search filter is refused, never guessed. A wrong guess could give someone access.
- In the event log, `PROBE` means "searched and found nobody". Entra does this for its connection test and also
  before creating a user, and the two cannot be told apart.

**Checked live (2026-12-30), by hand through a Cloudflare tunnel:**
- Without a valid token, every request was refused (401) and recorded as `AUTH_FAILED`.
- With the token, a test user was created (201), deactivated with `"False"` as text (200) and deleted (204).
- Entra itself has not called the receiver yet. That happens in Step 8.

## Open points
- Groups are not supported (`/scim/v2/Groups` answers 404). Microsoft's guide says Entra may also look for a group
  during its connection test. In Step 8, turn group provisioning off or add minimal support.
- After a restart, the token and the received users are gone, and a quick tunnel gets a new address each time it
  starts. During Step 8, keep both running.
- Where the SCIM token is kept, so that setup can continue after a restart (Step 7 or 9).
- At the end: delete all `adrian-` objects from the tenant, including the sign-in app registration.
