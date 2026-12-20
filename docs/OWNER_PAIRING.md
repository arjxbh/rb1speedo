# Pair an RB1 dashcam

## Pair from the Midlife Motor members page

Sign in to the members paddock with an approved Google account and select **Get dashcam pairing QR**. On the parked dashcam phone, join unmetered Wi-Fi and scan the QR with the camera. Tap **Open RB1 Speed**, then **Pair this phone**. Each QR can enroll one phone within ten minutes. In **Settings → Camera & clips**, check the upload status or tap **Upload now on Wi-Fi**.

Rollout requires the RB1 API release containing the local `pair-member` command, the matching MidlifeMotors members service on the shared host, and an RB1 Speed APK with the pairing-link handler. Deploy the API before enabling the members UI. The members service reads the deployed table name and region from `/etc/rb1/api.env`. The issuing member ID is recorded on the device enrollment. After enrollment the device renews its own credentials independently of the browser session.

## Pairing codes from your laptop using IAM / SigV4

The recommended owner workflow is a separate Lambda Function URL authenticated by AWS IAM. AWS validates Signature Version 4 before invoking the handler. It is not an anonymous code-generation API and it does not implement custom signature checking on EC2. The existing phone API, its enrollment format, and Android 1.6.0 stay unchanged.

Once the one-time owner stack deployment is complete:

```sh
npm run pair
# Or select an existing AWS profile explicitly:
npm run pair -- --profile YOUR_PROFILE
```

The helper discovers `RB1OwnerStack`'s URL through CloudFormation, resolves credentials through the AWS SDK's normal profile/provider chain, signs `POST /pairing-codes` for the `lambda` service in `us-east-1`, and prints the code and phone API address. Temporary credentials/session tokens are supported. It does not export or print AWS credentials or signed headers. No SSM session, SSH, new DNS record, or new phone APK is needed for routine pairing.

In the phone's Camera screen, enter the displayed code and `https://dashcam.midlifemotor.club`, then tap Pair this phone on unmetered Wi-Fi. The code expires after ten minutes and can enroll exactly one device. If a response was lost, run the owner command again to issue a new code.

## One-time deployment

Use Node 24+, AWS CLI v2, and an authorized profile in account `294281109519`, region `us-east-1`. From the updated repository:

```sh
npm ci --ignore-scripts
npm run deploy:owner -- --profile YOUR_PROFILE
```

This prepares only. It builds a locked, vendored Lambda package, runs tests, synthesizes and diffs `RB1OwnerStack`, and prepares a CloudFormation change set without execution. It discovers the existing RB1 metadata table from live stack outputs and records the RB1 template/outputs plus the full shared-host/four-application snapshot. No copy/pasted EC2 IDs or table names are used for deployment.

Review the exact changes:

```sh
less infra/owner-review.json
```

Then execute within one hour using the same profile:

```sh
npm run deploy:owner -- --profile YOUR_PROFILE --execute
```

Omit `--profile YOUR_PROFILE` throughout if your normal default profile or `AWS_PROFILE` is already correct. The script verifies the exact reviewed template/change list, rejects removals and replacements, and compares the existing infrastructure before/after. It verifies that the new Function URL requires IAM and returns HTTP 403 to an unsigned request. It does not issue a pairing code as a deployment health check.

The owner stack can create only its own Lambda, IAM execution role/policy, IAM-authenticated Function URL, retained seven-day log group, and CDK metadata. Its guard rejects EC2, SSM, DNS, table, and bucket resources, attachment to an existing role, and a public Function URL. For a Lambda code-only update, CloudFormation can report a conditional URL replacement through its ARN reference. The guard accepts that dependency only after comparing the deployed template to prove the URL and the function's other properties are unchanged; actual target changes and replacements remain blocked. There is no EC2 application release, Caddy reload, instance restart, or change to Piggy Ledger, Midlife Motors, Kaedama, Cranky Goose, or the existing RB1 CloudFormation template. Continue to use the original guarded `npm run deploy` path only for changes to the EC2-backed phone API.

If a local execution command was interrupted or appears stuck after CloudFormation completes, verify the retained review without submitting the change set again:

```sh
npm run deploy:owner -- --profile YOUR_PROFILE --verify
```

This read-only path works after the one-hour execution window and compares the deployed template, original dependency snapshot, Function URL IAM configuration, unsigned-request rejection, and existing site/API health. Ctrl+C stops a local waiter; it does not cancel an AWS deployment already submitted. The scripts choose create/update waiters from stack state before execution and print which waiter is running.

## Owner permissions

AWS now requires **both** `lambda:InvokeFunctionUrl` and `lambda:InvokeFunction` for new Function URLs. The signed request's caller must be in the same AWS account, pass normal IAM authorization for the specific function, and have access to describe `RB1OwnerStack` so the helper can discover the URL.

The owner stack outputs `CallerPolicy`, containing least-privilege invocation permissions for its exact function ARN and permission to describe only this owner stack for endpoint discovery. The `InvokeFunction` grant is conditional on `lambda:InvokedViaFunctionUrl=true`; the URL grant requires `lambda:FunctionUrlAuthType=AWS_IAM`. Attach that policy to a designated owner identity through your usual IAM management if your existing identity lacks those permissions. An administrator profile may already have them. The deployment does not silently modify your personal IAM user/role, another application's role, or grant public/cross-account invocation.

The Lambda execution role is a new role trusted only by Lambda. Its DynamoDB access is limited to `PutItem` and `UpdateItem` on the existing RB1 metadata table with leading keys `PAIR#*` and `PAIR-RATE#*`. It cannot read or modify device refresh/access credentials, clip metadata, or videos. Logs can be written only to its own log group.

## Code generation and privacy

- Only `POST /pairing-codes` with an empty JSON object is accepted. The caller cannot select a target table, prefix, token value or expiry.
- Codes are generated from 256 bits of fresh cryptographic randomness and returned only in the HTTPS response with `Cache-Control: no-store`. DynamoDB stores the SHA-256 verifier, expiry, unused flag, and issuing principal. This matches the original EC2 API's one-time enrollment transaction.
- A global DynamoDB-backed limit permits twelve codes per UTC hour. Counter items expire automatically. Failed/lost issuance attempts can consume a slot; this protects the endpoint from accidental loops.
- Application audit logs record only the issuing principal, request ID, expiry and success/failure type. Request bodies, raw codes, verifiers, AWS access keys/session tokens and signatures are not logged.
- The phone still stores only its own Keystore-encrypted device refresh credential and short-lived API access. AWS credentials never move to the phone or EC2 pairing handler. All existing refresh rotation, expiry and device-revocation behavior remains unchanged.

This adds usage-based Lambda compute, DynamoDB operations, and retained logs. There is no provisioned concurrency, VPC, NAT gateway or API Gateway for this occasional owner operation. Review actual AWS billing rather than treating the video-storage estimate as the entire account bill.

## Troubleshooting

- `RB1OwnerStack does not exist`: deploy the owner stack once using the guarded commands above.
- HTTP 403: confirm the profile/account and both invocation permissions. An unsigned browser visit is expected to receive 403; use `npm run pair`.
- HTTP 429: wait for the next UTC hour; the issuance limit was reached.
- Expired AWS profile/SSO: renew your existing AWS login and retry. Do not copy long-lived AWS keys into the app.
- No code after a network error: retry the command. Each successful response yields a fresh one-use code; codes from lost responses simply expire.

The original Session Manager `admin.cjs pair` command remains an operator fallback, not the required routine workflow.

Sources: [Lambda Function URL IAM authentication](https://docs.aws.amazon.com/lambda/latest/dg/urls-auth.html), [SigV4 invocation and trusted IAM request context](https://docs.aws.amazon.com/lambda/latest/dg/urls-invocation.html).

## Members dashcam library

The Dashcam tab uses the issuing roster ID from member QR pairing. Match the first eight characters or full device ID in **Settings → Camera & clips**. Owner codes carry no club membership and cannot expose their footage in the club. Re-pairing creates a different device ID. Preserve the membership database and its ID sequence across restores.

Roll out the guarded RB1 API release first. It adds a member-to-device row during enrollment and a time-ordered row when verifying a clip. Upgraded Android phones include a small optional JPEG in the completion request. Old clients still work. No reading or converting old videos is required.

For historical QR enrollments, run the following on an authorized operator workstation. The first invocation reports counts only. Check the account, region, stack and counts before applying. Use a principal authorized to scan and query this table and conditionally put index rows. Keep Scan off the shared host role.

```sh
export AWS_REGION=us-east-1
export RB1_TABLE="$(aws cloudformation describe-stacks --region "$AWS_REGION" --stack-name RB1DashcamStack --query 'Stacks[0].Outputs[?OutputKey==`TableName`].OutputValue | [0]' --output text)"
node scripts/index-member-clips.cjs
node scripts/index-member-clips.cjs --apply
```

The script reads projected device metadata, pages each eligible device’s clips and conditionally creates missing rows. It skips revoked devices and unverified or expired recordings. Repeating the run preserves existing previews. It emits counts only. Deploy the matching members service after indexing, then distribute the updated APK. Test with separate accounts, a prior clip, a new preview and a revoked device. Keep normal shared-host deployment checks in effect.
