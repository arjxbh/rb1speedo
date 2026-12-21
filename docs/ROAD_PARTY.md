# Road Party on RB1

The [Android app](https://github.com/arjxbh/mmc-road-party) calls the RB1 HTTPS API at `https://dashcam.midlifemotor.club/v1/road-party/`. The existing RB1 service, metadata table, role and guarded deployment path support this feature. Run a single API process per host because only that process holds live positions.

## Leader approval

1. The phone generates a private random verifier and opens `/members/road-party/lead?phone=<sha256>` on midlifemotor.club with the SHA-256 hex digest. Existing club authentication and an explicit CSRF-protected approval are required.
2. The club returns a five-minute code in a package-targeted Android intent. The club stores only the digest of this code, the phone challenge, the issuing session reference and issuance time. RB1 checks the digest with the local members service on loopback port 3186. Keep the internal route out of the public proxy. A failed check cannot grant access. An unavailable service returns 503.
3. The phone redeems the code with its verifier. A conditional transaction consumes the approval in `ROAD-CLAIM#` and creates or updates a `ROAD#` group. Only a guest who passes this check can become a successor. An authenticated leader must explicitly complete the handoff.
4. Each authorized operation rechecks the leader’s login. Signing out, session expiry and club removal end access. Handoff also rechecks the target login and cannot extend the group lifetime. The endpoint never sends a club identity, cookie or email to any driver.

## Contract

Requests use JSON. Send a driver token only in the Authorization header as a Bearer credential. Keep invitations, codes, verifiers and location data out of query strings, logs and metrics. A browser invite uses a fragment that stays client-side. The scanner accepts only that exact link form.

| Method and route | Credential and effect |
| --- | --- |
| POST create | Club code, verifier and callsign. Returns a new membership token, roster and guest invite. |
| POST preview | Invite in body. Returns the leader’s callsign, count and expiry. |
| POST join | Invite and unique callsign. Returns a separate token and roster. |
| GET group | Driver. Returns callsigns and opaque IDs. The leader can see which drivers verified for handoff. |
| POST verify | Current guest with a new code and verifier. Allows the leader to choose this driver. |
| POST or DELETE invite | Leader. Replaces or closes the invitation. |
| POST transfer or remove | Leader with target driver ID. Both actions close the invitation. |
| DELETE membership | Guest. Removes the caller and their fix. |
| DELETE group | Leader. Clears positions and replaces the roster with an expiry tombstone. |
| GET, PUT or DELETE positions | Driver. Reads only the group, updates only the caller’s latest fix or deletes that fix. PUT uses capturedAt in milliseconds, latitude, longitude and optional accuracyM, heading and speedMps. |

All times use Unix seconds except serverTime, receivedAt and capturedAt in milliseconds. An invite lasts up to 15 minutes, a group up to eight hours or the leader’s earlier session expiry. Capacity is 32 including the leader. Server-generated IDs and credential hashes scope every operation to a group. The app decides when to start uploads. The server assigns the uploader’s ID and callsign from membership. Responses omit the calling driver’s own position.

## Data and operation

- No S3 objects, location history or location writes to DynamoDB. The process keeps one fresh fix per sharing driver, filters it out at 90 seconds and sweeps expired entries every five seconds. An API restart clears fixes. Membership persists across restarts.
- Membership metadata includes callsigns, role state, credential digests and timestamps. TTL cleanup can lag, so every request enforces expiry independently. Normal table recovery policies apply to membership metadata.
- The HTTP layer caps Road Party bodies at 2 KiB and uses rate limits independent from dashcam requests. Approval calls are loopback only. Use the existing guarded release process in [infra](../infra/README.md) and verify both services before publishing the app.
- Run `npm test` for authorization, single use, expiry, concurrent joining, handoff, isolation from dashcam APIs and locations, rate limits and the existing RB1 checks. Test with synthetic drivers and the club’s test sign-in fixture. Never print live invites or create test accounts in production.
