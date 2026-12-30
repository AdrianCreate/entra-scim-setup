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
