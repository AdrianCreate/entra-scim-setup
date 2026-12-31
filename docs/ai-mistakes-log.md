# AI mistakes log

## Step 4: finding the non-gallery app template
- **Assumed:** the template can be found with a name filter such as `displayName eq '...'` on
  `GET /applicationTemplates`.
- **Actually:** the docs list only `contains` as a filter for `displayName`, and identify the non-gallery
  template by its ID, not by a name. We read `GET /applicationTemplates/{id}` instead.
- **Verified:** in the Microsoft Graph v1.0 docs (`applicationTemplate` resource and `instantiate`), and
  live on 2026-12-30: the lookup by ID worked and returned the name `Custom` with provisioning type `sync`.

## Step 4: permissions for the smoke test
- **Assumed:** the four permissions in `recon-notes.md` cover every read-only call.
- **Actually:** `GET /me` needs `User.Read`, which was not in the notes. It was added to `entra.scopes`.
- **Verified:** in the Graph v1.0 permission table for `GET /me`, and live on 2026-12-30: the call worked
  with `User.Read` granted.

## Step 5: a narrower permission for creating the app
- **Assumed:** `Application.ReadWrite.OwnedBy` could be a smaller alternative to `Application.ReadWrite.All`.
- **Actually:** it only exists as an application permission, not for a signed-in admin. For delegated sign-in,
  `Application.ReadWrite.All` is the least privileged permission for `instantiate` and for deleting
  applications and service principals. `entra.scopes` stays unchanged.
- **Verified:** in the Graph v1.0 permissions reference and the permission table of each call. Live on
  2026-12-30, creating and deleting the app worked with `Application.ReadWrite.All`.

## Step 6: who a domain-only membership rule includes
- **Assumed:** (in the step's plan) `user.userPrincipalName -endsWith "@<domain>"` selects our test users.
- **Actually:** it selects every account of that domain, including other people's in the shared tenant. With
  an empty `SCIM_TARGET_DOMAIN` it would end in `"@"`, which is not a usable condition. The rule now also
  requires the name to start with our prefix.
- **Verified:** by reasoning and offline tests of the request we send. Live on 2026-12-30, the
  group with the new rule contained only `adrian-test-user`.

## Step 6: the "default access" role is not a general fallback
- **Assumed:** (in the step's plan) role ID `00000000-0000-0000-0000-000000000000` works whenever no role fits.
- **Actually:** Microsoft documents it only for apps that declare no roles at all. If an app has only
  `msiam_access` or disabled roles, Graph may refuse it. We still try it, and would show Graph's error.
- **Verified:** in the Graph v1.0 `appRoleAssignment` reference. Our real app has a `User` role, so this
  case has not come up live.

## Step 7: a new Cloudflare quick tunnel is not reachable right away
- **Assumed:** a `trycloudflare.com` address works about a minute after `cloudflared` prints it. When two
  addresses failed, the AI concluded that the free tunnels were broken and suggested switching to ngrok.
- **Actually:** the address can be missing from DNS for several minutes, although `cloudflared` already reports
  a healthy connection. The browser shows `DNS_PROBE_FINISHED_NXDOMAIN` meanwhile. The third address appeared
  after about 6 minutes, with no changes to the project or computer. The second was given up after about 3
  minutes, probably too early. The first was still missing after about 10 minutes, so waiting may not always help.
- **Verified:** live on 2026-12-30. Cloudflare's own name server did not know the second address, but later
  returned IP addresses for the third. `/scim/v2/Users` then answered 401 through the tunnel, as expected
  without a token.
- **Lesson:** keep the tunnel running, because every restart gives a new address and starts the wait again. Before
  opening the address, check it with `Resolve-DnsName <address> -Server kevin.ns.cloudflare.com -DnsOnly`. Opening
  it too early can make the computer remember "not found"; `ipconfig /flushdns` clears that.

## Step 8: details of the provisioning API that differ from the plan
Found in Microsoft's Graph v1.0 reference. The live result of 2026-12-30 is given where there is one.
- **Switching off groups. Assumed:** a synchronization rule has an `enabled` field. **Actually:** the field is on the
  object mappings inside the rule.
- **Who is sent. Assumed:** address and token are all that has to be saved. **Actually:** a third value, `SyncAll`,
  decides between all users and only assigned ones. We save `false`. Microsoft's text says the value is
  "generally True" for apps, although its own example uses `false`. **Live:** with `false`, the portal shows
  "Sync only assigned users and groups".
- **Starting. Assumed:** a job whose schedule is `Active` needs no start. **Actually:** it can still be in quarantine,
  which is a separate status, and `start` clears it.
- **On-demand answer. Assumed:** it has `statusCode`, `description` and `steps`. **Actually:** it has a `key` and a
  `value`, both texts that contain JSON. **Live (2026-12-30):** the user was created, but `key` was only the text
  `Microsoft.ActiveDirectory.Connector.DataContracts.ProvisioningLogs.StatusInfo`, with no result in it. It looks like
  a bug at Microsoft (a class name instead of the contents); we found no documentation of it. We report "Unknown" and
  point to the users our receiver got.

## Step 8: testing the saved credentials right after saving them
- **Assumed:** after `PUT .../synchronization/secrets`, `validateCredentials` with `useSavedCredentials: true` checks
  the values just saved.
- **Actually:** saving succeeded, but the test directly after it failed with `400 CredentialsMissing`. The cause is not
  confirmed; a delay before saved values are visible is likely. Our error message also wrongly blamed the tunnel.
- **Fix:** follow the order in Microsoft's provisioning API tutorial: send the address and token with
  `validateCredentials`, and save them only if that works.
- **Verified:** live on 2026-12-30. The first order failed; with the new one, test and saving both succeeded.

## Step 8: starting the job failed with 411 Length Required
- **Assumed:** a POST without a body works through Java's HTTP client like any other request.
- **Actually:** Java's client uses HTTP/2 by default and then does not send `Content-Length: 0`. Microsoft's server
  refuses such a request with an HTML page and status 411, before Graph even sees it. `start` is our only request
  without a body, so nothing else was affected. Our tests replace the HTTP layer and could not notice it.
- **Fix:** the client now uses HTTP/1.1, which sends the length. A new test checks the real request headers.
- **Verified:** reproduced on 2026-12-30 with an anonymous request and a made-up ID: 411 over HTTP/2, but the normal
  "not signed in" answer (401) over HTTP/1.1. With the fix, the job started live.

## Step 8: what externalId contains
- **Assumed:** (in a code comment) `externalId` is Entra's ID for the user.
- **Actually:** Entra sent `adrian-test-user`, not the Object ID. By default, it is filled from the mail nickname, which
  an admin can change. Our code never relied on it; the comment is corrected.
- **Verified:** live on 2026-12-30 in the user that Entra created.

## Step 10: three unexplained 401s in a row do not mean a sign-in problem
- **Assumed:** a new object may cause one or two `401 UnknownError` answers. After three in a row, about 1.5 seconds, a
  real sign-in problem is more likely. And once the new app is readable, the other Graph services know it too.
- **Actually:** the app was readable after 4 attempts and the group was assigned, but reading the app's provisioning jobs
  then failed three times with `401 UnknownError`. The same sign-in had just worked for the other calls. The message
  was an empty text, which our page showed as an empty box. That the provisioning service learns about new apps later
  is our explanation; Microsoft's answer does not say so.
- **Fix:** eight in a row after creating something, about 22 seconds. A missing or expired sign-in has its own error code
  and still stops at once. An empty message is replaced by a sentence.
- **Verified:** the failure was seen live on 2026-12-30 and is reproduced by a test. With the
  fix, a setup from nothing succeeded live the same day. We did not check whether the 401s occurred again in that run.

## Step 10: where groups are switched off in the portal
- **Assumed:** (in our manual steps) the group mapping is switched off under Provisioning -> Attribute mapping.
- **Actually:** in the current portal, that page only lists which fields are sent and has no visible switch. Microsoft's
  documentation puts the switch under Provisioning -> Scoping filters -> Groups, in the scope settings.
- **Verified:** the missing switch was seen in the portal on 2026-12-30/31; the new place comes from Microsoft's pages on
  attribute mappings and scoping filters. **Live (2026-12-31):** after an automatic setup, the portal shows there "Enabled"
  for users and "Disabled" for groups, so switching groups off through Graph works.

## After Step 10: problems that only a separate review found
Neither the development nor its tests found these. A second AI tool did, on 2026-12-31. All are fixed, and the first four
are covered by automated tests that failed before the fix.
- **The tunnel. Assumed:** it is enough that `/api` needs a sign-in. **Actually:** the page and the sign-in were public as
  well, and every visit to `/auth/login` used some memory. **Fix:** through the tunnel, only the SCIM receiver answers.
- **Requests from other pages (CSRF). Assumed:** the cookie setting `SameSite=Lax` is enough. **Actually:** browsers treat
  all ports of `localhost` as the same site, so another local page could have started a setup or replaced the token.
  **Fix:** changes need a header that other pages cannot send.
- **Embedding our page. Assumed:** a security policy inside the page covers everything. **Actually:** browsers ignore its
  rule against embedding (`frame-ancestors`) there. **Fix:** the server sends the policy and three more headers.
- **The lock. Known, but left open:** single steps and a new token were possible during a setup. **Fix:** same lock.
- **Old data on the page:** if the sign-in ended during a setup, the steps disappeared but the old resources stayed.
  **Fix:** everything is cleared together. Checked by hand in the browser.
- **Too many requests:** if the browser's clock was ahead, the page asked for the sign-in status every second.
  **Fix:** at most every 10 seconds. Checked by hand in the browser.
- **Lesson:** our tests checked what we had thought of. A review by someone else, also another AI, asks other questions. But
  each finding has to be checked: one of them was wrong, and several were rated too high.

## Step 11: a group without automatic membership may not help without P1
- **Assumed:** (in Step 6) if a tenant has no P1 licence, an ordinary group can be assigned to the app instead.
- **Actually:** Microsoft also requires P1 or P2 to assign any group to an app. So the group would be created, but
  assigning it may be refused. Assigning users directly would be the way out; this is not built.
- **Verified:** only in Microsoft's documentation on 2026-12-31. We have no tenant without P1 to try it.

## After Step 11: a 400 can also be temporary
- **Assumed:** a `400` always means that our request is wrong, so trying again cannot help.
- **Actually:** while saving the SCIM address and token, Entra answered `400 BadRequest` with the text "temporary internal
  storage issue ... Please try again later". The connection test just before it had passed. The app gave up after one
  attempt and showed "Retryable: No".
- **Verified:** seen live twice in a row while recording the demo. The cause inside Entra is not known. **Not fixed:** the
  app should retry this case, which is safe because it saves the same values again.
