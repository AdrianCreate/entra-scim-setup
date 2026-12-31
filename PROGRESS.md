# Progress

What is done, why it was done that way, and what comes next. Updated after every milestone.
Related: [recon notes](docs/recon-notes.md), [AI mistakes log](docs/ai-mistakes-log.md).

**Now:** Step 10 (the dashboard) works live: setup from nothing, resuming after a failure, and Entra's automatic sync.
The fixes from the security review are checked live too, the README is written, and the demo is recorded. The app is
finished. The sign-in app and the test user stay in the tenant until the review is over, so the app can be shown live.

| Step | Status | Commit |
|---|---|---|
| 0. Manual recon | Done | `e240201` |
| 1. Settings and naming guard | Done | `1e100d8` |
| 2. Graph client and error classifier | Done | `571d229` |
| 3. Bounded retries | Done | `261bf7d` |
| 4. Admin sign-in and smoke test | Done, checked live | `fdb81a9` |
| 5. Create and clean up the enterprise app | Done, checked live | `3296d0b` |
| 6. Group and assignment | Done, checked live | `684e515` |
| 7. SCIM receiver, token and tunnel | Done, checked live | `6a0526c` |
| 8. Provisioning job | Done, checked live | `9f59e16` |
| 9. Orchestrator, resume and manual fallback | Done, checked live | `3fc1945` |
| 10. UI | Done, checked live | `13ef0dd` |
| 10b. Fixes from the security review | Done, checked live | `b4e4126` |
| 11. Final live run, README and demo | Done | `2f07862` |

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
  **Changed in Step 10:** this was too strict for new objects. After creating something, the limit is now
  eight in a row, about 22 seconds.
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

## Step 8: Provisioning job (2026-12-30)
**Done:** `POST /api/entra/steps/provisioning-job` finds or creates the job, gives Entra our address and a new token,
lets Entra test the connection, switches off groups and starts the job.
`POST /api/entra/steps/provision-on-demand` sends one user immediately instead of waiting for the next run.

**Decisions:**
- Tell Entra explicitly to send only assigned users (`SyncAll` = false). In the shared tenant, the other setting
  would send us everybody.
- Let Entra test the connection first, then save the address and token, then start the job. If the test fails,
  nothing is saved. (Saving first and testing the saved values failed live with `CredentialsMissing`.)
- Also start a job that is in quarantine. That can happen when the tunnel or token changed, and starting clears it.
- Edit Microsoft's schema instead of writing our own, so everything we do not know stays unchanged.
- Every run creates a new SCIM token, because we keep only a hash of the old one and cannot send it again.
- No new permission: `Synchronization.ReadWrite.All` was already requested in Step 4.
- Use HTTP/1.1 for Graph. With HTTP/2, Java does not state that an empty request has length 0, and Graph refused
  the start request with `411 Length Required`. The offline tests could not show this, because they replace the
  HTTP layer.

**Checked live (2026-12-30):**
- **The whole chain works.** Entra tested the connection, then searched for `adrian-test-user`, did not find it, and
  created it in our app. Its requests arrived within one second.
- The portal shows the scope "Sync only assigned users and groups", so `SyncAll` = false does what we want.
- The connection test only searched for a user with a random ID. Entra did not ask for groups.
- `externalId` contained the user's nickname, not Entra's Object ID.
- After a restart our app had forgotten the user. Entra noticed and created `adrian-test-user` again, with a new ID.
- It took three runs. The first two failed at the connection test and at the start; both causes are fixed.

**Known limit:** Entra's answer to the on-demand request contains the name of a Microsoft class where the result should
be. So our app reports "Unknown" and points to `/api/scim/users`, which shows whether the user arrived. What
our receiver got is the proof, not this answer.

**Seen later, in Step 10:** the automatic sync and a real deactivation by Entra.

## Step 9: One-click setup, resume and manual fallback (2026-12-30)
**Done:** `POST /api/entra/setup/run` does all steps in the background: checks, app, group, provisioning job.
`GET /api/entra/setup/runs/{runId}` and `/latest` show the progress. If a step fails, the state contains the reason,
what already exists in Entra, and the remaining steps for doing it by hand.
`POST /api/entra/setup/fallback-token` creates a new token for the manual way.

**Decisions:**
- There is no separate "resume". Every step reuses what exists, so starting again continues the work.
- The sign-in lives in the browser session, which a background thread cannot see. So it is lent to that thread for one
  run and removed afterwards. It is never stored in the run state.
- One run at a time. The lock comes before the new token; otherwise a double-click would end the token that the first
  run is using. Creating a fallback token and the cleanup are also refused during a run.
- An app, group or job is reported as soon as it exists, even if its step fails later. So the admin sees what is
  really in the tenant.
- Manual steps say "search first, create only if it is not there", so nobody creates duplicates by hand.
- "Succeeded" means that Entra reached our receiver and the job was started. It does not mean that a user has arrived;
  `/api/scim/users` shows that.

**Checked live (2026-12-30):**
- With everything already there: all four steps succeeded in 5 seconds and reused the app, group and job.
- After a cleanup: created everything from nothing in 21 seconds (app 10.5, group 1.8, job 8.5).
- The new app was readable only on the 5th attempt (4th in Step 5), the group and the job on the 1st. Without the
  retries, this run would have failed.
- The background thread could use the admin's sign-in.

**Not seen live yet:** a whole setup by hand in the portal. (A failed run and continuing after it were seen in Step 10.
There, the portal pages for the provisioning steps were also compared with our instructions, and one was corrected.)

**Known limits:**
- Every start creates a new token. If the run then fails before the last step, a job that worked before has the old
  token, until a later run succeeds or the new token is entered by hand.
- Runs are kept in memory (the last 20) and are gone after a restart. Starting again still finds everything in Entra.
- (Fixed in Step 10b: the single-step endpoints and `/api/scim/token/generate` were not blocked during a run.)

## Step 10: Dashboard (2026-12-30)
**Done:** one page at `/` for everything: sign in, run the setup and watch it, see the resources, clean up, get the
token and manual steps, send a user and see what arrived. Plain HTML, CSS and JavaScript, no build tools.
After the sign-in, the admin now lands on this page instead of seeing JSON.

**Decisions:**
- The page itself is public, but contains no data. Everything it shows comes from `/api`, which needs the sign-in.
- If the sign-in fails, the address only contains Microsoft's error codes. The full text can contain names, and
  addresses end up in the browser history, so it is only in the app's log.
- The SCIM token is kept in one variable of the page. A reload forgets it, and then only a new token helps.
- Texts from the server are inserted as text, never as HTML. As a second lock, the page forbids inline scripts.
- The browser checks for a new version of the page every time, so nobody uses an old one after an update.
- After a failed run, a running job is marked in amber: it may still have the previous token.
- For a single user, the page says in one sentence what our receiver got, such as "was created in our app". Entra's
  unclear answer is folded away under "Technical details", because it looked like an error although the user had arrived.
- If our receiver refuses Entra's token, the page says so in red and suggests running the setup again. This was seen live
  after a new fallback token, which Entra apparently did not have yet.

**Checked in the browser with a pretend Microsoft (2026-12-30):** refused and successful sign-in, setup from nothing,
failure in the last step and at the first create, a tenant without licence, cleanup, new token, sending a user, and
the app stopping during a run. HTML hidden in names and error messages was shown as harmless text.

**Live (2026-12-30):** sign-in and progress worked with the real tenant. App and group were created, then the last step
failed: the app was already readable, but Entra's provisioning service answered three times with an unexplained 401. Our
limit of three was too low, so it is now eight for new objects. The page also showed an empty error box, because
Microsoft's message was empty; now it always shows a sentence. The page did open the manual steps and offer a retry.

**Resume works live (2026-12-30):** "Resume / Retry Setup" about four minutes later reused the app and the group, created
the missing job and succeeded in 8.8 seconds.

**Automatic sync works live (2026-12-30):** without "Provision On Demand", Entra created `adrian-test-user` in our app about
32 minutes after the job was started. So a successful setup with an empty user table is normal at first.

**Deactivation works live (2026-12-31):** the account of `adrian-test-user` was disabled in Entra, and the next automatic
sync deactivated the user in our app.

**After a restart (2026-12-31):** Entra first asks for the user by the old ID, gets 404, searches by name and creates the
user again. So a 404 before a `CREATE` is normal, and the page no longer calls it a refusal.

**From nothing with the longer wait (2026-12-30):** after a restart and a cleanup, the setup succeeded on the first try in
20.1 seconds. The new app was readable on the 5th attempt. Whether the provisioning service answered 401 again this
time is not known; the app's log would show it.

## Step 10b: Fixes from a security review (2026-12-31)
**Done:** a second AI tool reviewed the code. We checked each finding and fixed the ones that mattered.

**Decisions:**
- Through the tunnel, only `/scim/v2` answers. The admin page and the sign-in work only on the host of
  `ENTRA_REDIRECT_URI`, because signing in is only possible there anyway.
- Requests that change something need the header `X-Requested-With`. Our page sends it, but another page in the same
  browser cannot. Entra does not need it, because the SCIM receiver has its own token.
- The security headers are sent by the server with every answer. In the page itself, the rule against embedding is ignored.
- The single-step endpoints stay, because tests and manual checks use them, but they now share the lock of the setup.
- One finding was wrong (an unsafe cast that can never be reached), so nothing was changed there.

**Checked in the browser with a pretend Microsoft:** the whole setup still works. Another page on `localhost` tried to start
a setup, replace the token, clean up and embed our page with the admin signed in, and all of it was refused.

**Checked live (2026-12-31):**
- Setup from nothing succeeded in 20.1 seconds, and `adrian-test-user` arrived with "Provision On Demand".
- The tunnel address only shows "Only the SCIM receiver is available at this address."
- The first "Provision On Demand" right after a setup sent no user, only a connection test. One or two minutes later it
  worked. Probably Entra had not filled the new dynamic group yet; the members were not checked at that moment.

**Known limits, not fixed:**
- A new setup run ends the old SCIM token at once, so a failed re-run can interrupt a sync that worked.
- Only the first 100 assignments of an app are read. Our own app has one.
- The error text in `/?authError=` can be written by anyone who makes a link. It is shown as plain text only.

## Step 11: README (2026-12-31)
**Done:** `README.md` with setup, Graph flow, errors, the `401 UnknownError`, limits and AI mistakes. `CLAUDE.md` now says
Java 25, like `pom.xml`.

**Decisions:**
- The cause of the `401 UnknownError` is called "most likely", because Microsoft does not confirm it.
- What only ran in offline tests is listed separately from what ran live.

**Found while writing:** Microsoft requires P1 not only for dynamic groups, but also to assign any group to an app. So our
ordinary group for tenants without P1 may fail one step later. Not tested, listed as a known limit.

**Overview:** [docs/overview.html](docs/overview.html) shows the whole app as diagrams. Open it in a browser.

## Open points
- If the connection test or saving fails, a job that was already running has the old, invalid token. Running the
  step again fixes it.
- Groups are not supported (`/scim/v2/Groups` answers 404). Step 8 switches them off in the job.
- After a restart, the token and the received users are gone, and a quick tunnel gets a new address each time it
  starts. During Step 8, keep both running.
- Entra once refused to save the SCIM address and token with a `400` and the text "temporary internal storage issue". The app
  treats every 400 as permanent, so it stopped after one attempt and showed "Retryable: No". Not fixed, listed in the README.
- After the review: delete all remaining `adrian-` objects. Cleanup only deletes the app and the group; the sign-in app
  registration and `adrian-test-user` have to be deleted by hand.
