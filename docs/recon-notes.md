# Step 0: manual recon notes

Before writing code, I ran the setup by hand in the Entra portal and Graph Explorer
(Graph v1.0) to see what Microsoft really returns.

## Tenant
- Shared test tenant, so everything I create starts with `adrian-`.
- Licence: Entra ID P2, so dynamic groups are available.
- My role: Global Administrator. This can hide permission problems that a customer
  admin with a weaker role would hit.

## Permissions I consented to (for my user only, not the whole organisation)
- `Organization.Read.All`: read licences and domains
- `Application.ReadWrite.All`: create and read the app
- `Group.ReadWrite.All`: create the group
- `Synchronization.ReadWrite.All`: read templates and create the job

These are what I used by hand, not a confirmed minimum.

## What I did
| Step | Call | Result |
|---|---|---|
| Create test user `adrian-test-user` | Entra portal | Created |
| Create dynamic group | `POST /groups` | Created |
| Create app from non-gallery template | `POST /applicationTemplates/{templateId}/instantiate` | Created |
| Read the service principal | `GET /servicePrincipals/{id}` | Worked, no 401/404 that I recall (not timed) |
| List sync templates | `GET /servicePrincipals/{id}/synchronization/templates` | Contains `scim` |
| Create provisioning job | `POST /servicePrincipals/{id}/synchronization/jobs` | 201, not started |
| List jobs | `GET /servicePrincipals/{id}/synchronization/jobs` | Exactly one job |
| Check group members | `GET /groups/{id}/members` | Only `adrian-test-user` |

Non-gallery template ID (Microsoft's public value): `8adf8e6e-67b2-4cf2-a259-e3dc5476c621`

Group rule: `(user.userPrincipalName -startsWith "adrian-")`

## What I noticed
- Creating the app returns two objects, `application` and `servicePrincipal`. They have
  different `id`s but the same `appId`. Provisioning uses `servicePrincipal.id`.
- The app had two roles, `User` and `msiam_access`, listed in a different order on each
  object. So: never pick a role by position.
- The `msiam_access` role ID differs from the one in Microsoft's docs sample. So: never
  hard-code role IDs.
- The templates response is very large because it includes the whole default schema.
- A new job is off by default (`Disabled` / `Paused`) and has a 40-minute interval (`PT40M`).

## Not tested yet
- Creating the job immediately after the app. By hand there were about 15 minutes between
  them, so this says nothing about readiness.
- IDEE's 401 `UnknownError`. I did not reproduce it.
- Assigning the group, saving the SCIM URL and token, starting the job, and real SCIM traffic.
- How long the dynamic group takes to fill. I did not time it.

## Clean-up
- Deleted `adrian-step0-app` (which also removes its job) and `adrian-step0-group`.
- Kept `adrian-test-user` for the end-to-end test.
