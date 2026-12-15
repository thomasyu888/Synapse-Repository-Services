# s3-gateway: S3 access to Synapse files, with Synapse's own checks

S3 clients (`aws s3 ls`, `aws s3 cp`, boto3) list and download Synapse files through this gateway. On the S3
side it is [s3proxy](https://github.com/gaul/s3proxy) 4.3.0. Behind that, its only backend is Synapse's REST API,
which it calls with the user's own token. The gateway makes no access decision and holds no storage credentials:

- a listing shows the folders and files Synapse lists for the user (`POST /entity/children`), with each file's size
  and MD5 from its file handle. Synapse counts those as the file's content: for a file behind access requirements the
  user has not met, it withholds them, and the listing shows the file at 0 bytes without an ETag, as the web client
  shows its name;
- for each download it asks Synapse for the file's URL, so Synapse runs its usual download check and writes its usual
  download record;
- it then streams the bytes from that URL.

Reads only: `ListObjectsV2` (and `ListObjects`, which s3proxy serves from it), `GetObject`, `HeadObject`,
`HeadBucket`. Everything else, `ListBuckets` included, answers `501 NotImplemented`.

## Addressing

- The bucket names a project, tried in this order:
  1. **its ID:** `syn3333`;
  2. **its alias:** `tier4` (`GET /entity/alias/{alias}`), Synapse's short project name for friendly URLs: letters,
     digits and underscores;
  3. **its exact name:** `S3-gateway-demo` (`POST /entity/child` without a parent). Case matters.

  S3 clients, and s3proxy itself, take only bucket names of letters, digits, `.`, `_` and `-` (3 to 255 characters,
  starting with a letter or digit), so a project whose name has spaces is named by its alias or ID. A project named
  like an ID (`syn123`) is named by its alias or ID too. An alias or name is looked up once per user and cache
  lifetime (`S3_GATEWAY_URL_TTL_SECONDS`), so a renamed project or a changed alias answers to its new name after that.
  Synapse answers 403 for a project name the user may not read.
- The key is either:
  - **a path of names in the project:** `s3://syn3333/data/participants.csv`, looked up one segment at a time with
    `POST /entity/child`;
  - **a file's ID:** `s3://syn3333/syn4444`, or `s3://syn3333/syn4444.3` for version 3. The file must be in that
    project.
- An S3 `versionId` is a Synapse version number (`--version-id 3`).

## Listing

- **Keys** are paths of names, the form GetObject takes, in S3's order: by their UTF-8 bytes (`a b.txt` before
  `a/x.txt`). Only folders and files are listed, not tables, views or links.
- **The delimiter** may be `/` (`aws s3 ls`): the folders at the prefix's level are the common prefixes, empty folders
  included, and the gateway does not walk into them. No delimiter (`aws s3 ls --recursive`, `aws s3 cp --recursive`,
  `aws s3 sync`) walks every folder under the prefix. Any other delimiter answers `501 NotImplemented`.
- **The prefix** is matched as S3 matches it: `data/r` lists what in the folder `data` starts with `r`. A prefix whose
  folders do not exist lists nothing.
- **Pages** hold up to `max-keys` (at most 1000). The continuation token is the page's last key or common prefix;
  a token or `start-after` inside a folder walks only the folders on its way, and skips the folders before it.
- **Cost:** one `POST /entity/children` per folder per 50 children, and one `GET /entity/{id}/filehandles` per file
  listed, 8 at a time. A page lists every child of each folder it walks, to sort them, so a folder with many thousands
  of files costs that listing again on each page.
- **Not listed:** a file at the top of a project whose name looks like an ID (`syn123`), since its key would name
  another file; it is still reached by its own ID.
- A key just listed is remembered for the cache lifetime, so `aws s3 cp --recursive` gets each file without looking
  its path up again.

## Keys

Two ways to get a key, both on port 8581, both for a Synapse token:

- **What they accept** (`keys.TokenCheck`), a token Synapse accepts that is:
  - **only `view` and `download`** (or fewer). A token with any other scope, such as the session token Synapse's
    sign-in gives (`modify`, `authorize` and more), gets no key: a key can only list and download, and one made of
    such a token would let whoever holds it, or a compromised gateway, change things in Synapse as the user;
  - **the user's own personal access token, or the access token of a listed app** (`S3_GATEWAY_ALLOWED_APPS`, the
    Synapse OAuth client IDs; a token's app is its `aud` claim). Every app a user ever approved holds tokens for that
    user; the list keeps keys to the apps meant to read through the gateway, such as the launcher below. An app gets
    such a token by asking for `offline_access` at consent and then refreshing with `scope=view download`: Synapse
    narrows the new access token to those, and the refresh token keeps the rest.
- **What a key is:**
  - The access key ID is the token, sealed (AES-256-GCM) with the gateway's master key, with the key's expiry when it
    has one.
  - The secret is an HMAC of the access key ID.
  - So the gateway stores nothing.
- **Ending a key:** revoke the token in Synapse. Every listing, HeadObject and new download is then refused, since
  each calls Synapse with the token. A GetObject of a file the same key downloaded within the cache lifetime
  (`S3_GATEWAY_URL_TTL_SECONDS`, 30 s) reuses the URL Synapse issued and still works until then; the same holds
  after a permission change. Changing the master key ends every key.

### `POST /keys`: a key for as long as the token works

With `Authorization: Bearer <Synapse token>`, it answers:

```json
{"accessKeyId": "SYN1…", "secretAccessKey": "…", "userId": "3350396", "userName": "researcher"}
```

A token Synapse refuses gets `401 {"reason": …}`; one with other scopes `403 {"reason": …}`.

### `POST /`: STS's `AssumeRoleWithWebIdentity`, keys that expire

AWS clients get and renew keys themselves from a profile whose web identity is the Synapse token:

```ini
[profile synapse]
web_identity_token_file = ~/.synapse/token
role_arn = arn:aws:iam::000000000000:role/synapse-gateway
role_session_name = researcher
services = synapse-gateway
s3 =
  addressing_style = path

[services synapse-gateway]
s3 =
  endpoint_url = http://<gateway>:8580
sts =
  endpoint_url = http://<gateway>:8581
```

- **It is not AWS's STS.** It issues no AWS credentials: its keys are this gateway's, as `POST /keys` issues them,
  sealed with an expiry (access key IDs `SYN2…`). A key past it gets `400 ExpiredToken`; clients ask again before then.
- **The request** is the AWS query protocol's form on `POST /`: `Action=AssumeRoleWithWebIdentity`,
  `Version=2011-06-15`, `RoleArn`, `RoleSessionName`, `WebIdentityToken` (whitespace around it, such as the newline
  that ends a token file, is dropped), and `DurationSeconds` (900 to 43200, default 3600). `GET` is refused, since a
  query string would put the token in access logs.
- **The session name** (`role_session_name`) must be the token's user's Synapse user name (any case) or ID. The AWS
  CLI caches these keys on disk by role and session name, not by token, and leaves out the name it makes up when the
  profile sets none: with one role here, every profile on a machine would share the first one's key, and act in
  Synapse as that user. A profile without it, or with another user's name, gets `ValidationError` naming the line to
  add. Rotating the token behind one profile keeps the cached key until it expires (or the old token is revoked; then
  delete `~/.aws/cli/cache`).
- **The role** is the one above and no other. It grants nothing: what a key reaches is what Synapse lets the user
  reach. `Policy`, `PolicyArns` and any other parameter are refused, since ignoring them would issue other keys than
  were asked for.
- **The answer** is STS's XML, with an empty `SessionToken`: clients then sign with the key alone. botocore (the AWS
  CLI, boto3) and the Go and JS v3 SDKs send no `x-amz-security-token`; AWS SDK for Java v2's synchronous client
  (Nextflow's, 2.33 to 2.60) sends it empty, and signed. s3proxy answers any `x-amz-` header it does not know with
  501, so the gateway sets `ignoreUnknownHeaders`: such headers grant nothing here, since Synapse decides every read
  and every write is refused, and an unsigned one is still refused (403).
- **Errors** are STS's: `InvalidIdentityToken` (400) for a token Synapse refuses, `IDPCommunicationError` (400) when
  Synapse cannot be asked (AWS clients retry both), `AccessDenied` (403) for other scopes or another role,
  `ValidationError` (400) for a session name that is not the user's or a malformed request, and `MissingAction` and
  `InvalidAction` (400).

`GET /health` answers `200 {"status": "ok"}`.

## The launcher: runs that act as their user

`launcher.LauncherMain`, in the same jar, is a reference for the service that starts a workflow run (on Cirro, say)
as the Synapse user who asks, so that the run reads through the gateway with Synapse's checks for that user, for as
long as it runs. It is that user's Synapse OAuth app, holds no master key, and calls the gateway only at its STS.

1. `GET /start` sends the browser to Synapse's consent page for the app, asking for
   `openid view download offline_access`. The user is signed in to Synapse, so it asks only to allow, and only the
   first time: Synapse remembers consent for a year per user, app and scopes. The answer also sets a cookie for
   `/callback`, `launcher-<state>`, holding a secret that is in no URL.
2. Synapse sends the browser back to `GET /callback?code=&state=`. Without the cookie of that start the launcher
   refuses (400) before it redeems the code, so neither a start link someone else made nor someone else's code
   starts a run in this browser. Otherwise it redeems the code for a refresh token and answers the run:
   `{"runId", "userId", "userName", "credentialsUrl", "authorizationToken", "s3Endpoint"}`. A workflow service gets
   those, never a Synapse token. The run acts as its user on whatever they may read (Synapse decides each file);
   what it works on is the workflow service's to say.
3. The run's AWS clients get keys from `GET /runs/{id}/credentials` with `Authorization: <authorizationToken>`: set
   `AWS_CONTAINER_CREDENTIALS_FULL_URI` and `AWS_CONTAINER_AUTHORIZATION_TOKEN`, and they renew keys themselves. The
   answer is the container credentials format, `{"AccessKeyId", "SecretAccessKey", "Token": "", "Expiration"}`; AWS
   SDKs take an http URL only on loopback, so a run off the machine needs https.
   - Each key is the gateway's, for 1 hour, of an access token the launcher got by refreshing with
     `scope=view download`, which `TokenCheck` accepts. A key with more than 20 minutes left is handed out again
     (AWS SDKs ask 15 minutes before expiry).
   - Synapse's access tokens last 72 hours, so the launcher refreshes when 2 hours are left, keeping the refresh
     token Synapse rotates in. A run lasts as long as that refresh token is used: a week-long workflow refreshes three
     times.
   - Answers: 401 for another secret, 404 for a run that ended, 403 when Synapse answers the refresh with 400 (the
     user revoked the app in Synapse's settings, or the token lapsed) or the gateway refuses the run's token (the run
     then ends), 503 while Synapse throttles the launcher, 502 for the rest (outages, or Synapse refusing the
     launcher's own client), after which the run is kept.
4. `DELETE /runs/{id}`, same header: revokes the refresh token, which ends its access tokens and so the keys made of
   them, at once. 204; 502, with the run kept, when Synapse cannot confirm it.

**Revocation.** The launcher revokes with the run's latest access token (`token_type_hint=access_token`): Synapse
then revokes the refresh token it names by ID, which rotation keeps, and falls back to the refresh token itself once
that access token has expired. It does so for every run that ends, not only at `DELETE`: when Synapse or the gateway
refuse the run, when a start fails after its code was redeemed, and for every run when the launcher stops (up to 15
seconds). Synapse keeps at most 100 refresh tokens per user and app and drops the least recently used for a new one,
so tokens left behind would end that user's oldest runs.

**Limits.**
- A refresh whose answer is lost on the way (Synapse rotated the token, the launcher never saw the new one) ends the
  run at the next refresh: Synapse has no way to ask for the same rotation twice. The revocation above still reaches
  the token the launcher missed.
- `/start` needs no sign-in, so anyone who can reach the launcher can fill its 1,000 open consents for 10 minutes. A
  service for real use limits starts per client, or sits behind the workflow service's own sign-in.
- Runs are kept in memory, so a restart ends them. A service for real use keeps them in a store that encrypts the
  refresh tokens, starts the workflow itself (the `/callback` answer goes to the workflow service, not the browser),
  and ends the run when the workflow does.

| Variable | Default | |
|---|---|---|
| `SYNAPSE_ENDPOINT` | as the gateway's | The launcher appends `/auth/v1` and `/repo/v1` |
| `S3_LAUNCHER_PORT` | `8582` | On all interfaces |
| `S3_LAUNCHER_PUBLIC_URL` | `http://127.0.0.1:8582` | Where browsers and runs reach it; the app's redirect URI is `<this>/callback`. With `https`, its cookie is `Secure` |
| `S3_LAUNCHER_STS_URL` | `http://s3-gateway:8581` | The gateway's keys port |
| `S3_LAUNCHER_S3_ENDPOINT` | `http://127.0.0.1:8580` | The gateway as runs reach it, handed to them |
| `S3_LAUNCHER_APP_FILE` | `/launcher/app.env` | `S3_LAUNCHER_CLIENT_ID=<id>` and `S3_LAUNCHER_CLIENT_SECRET=<secret>` lines: a verified Synapse OAuth app whose redirect URI is the launcher's |

## Configuration (environment)

| Variable | Default | |
|---|---|---|
| `SYNAPSE_ENDPOINT` | `http://backend:8080/services-repository-develop-SNAPSHOT` | The gateway appends `/repo/v1` and `/file/v1` |
| `S3_GATEWAY_PORT` | `8580` | S3, on all interfaces |
| `S3_GATEWAY_KEYS_PORT` | `8581` | `POST /keys`, STS on `POST /`, `GET /health` |
| `S3_GATEWAY_MASTER_KEY_FILE` | `/gateway/master.key` | Base64 of at least 32 random bytes; required |
| `S3_GATEWAY_ALLOW_ANONYMOUS` | `true` | Unsigned requests become anonymous Synapse calls, so only open data with public READ |
| `S3_GATEWAY_ALLOWED_APPS` | (none) | The Synapse OAuth apps, by client ID (commas or spaces between), whose access tokens may become keys besides personal access tokens |
| `S3_GATEWAY_URL_TTL_SECONDS` | `30` | How long a URL Synapse issued is reused, and a bucket name or path remembered: one download record per user, file and version this often, and how long a revoked token or lost permission can still fetch a file just fetched. Under 900 s, the URL's own life |

## Classes and constructors

| Class | Constructor |
|---|---|
| `synapse.HttpSynapseApi implements SynapseApi` | `(URI endpoint, java.net.http.HttpClient http)` |
| `fetch.HttpObjectFetcher implements ObjectFetcher` | `(java.net.http.HttpClient http)` |
| `s3.DownloadCache` | `(java.time.Clock clock, java.time.Duration ttl, int maxEntries)` |
| `s3.SynapseBlobStore implements org.gaul.s3proxy.blobstore.BlobStore` | `(SynapseApi api, ObjectFetcher fetcher, DownloadCache cache, String synapseTokenOrNull)` |
| `s3.ProjectLister` (package-private) | `(SynapseApi api, String tokenOrNull)`, with `list(projectId, prefix, rollUpFolders, afterOrNull, maxKeys)` |
| `s3.SynapseBlobStoreLocator implements org.gaul.s3proxy.BlobStoreLocator` | `(KeyVault vault, SynapseApi api, ObjectFetcher fetcher, DownloadCache cache, boolean allowAnonymous, java.time.Clock clock)` |
| `keys.AesKeyVault implements KeyVault` | `(byte[] masterKey)`, at least 32 bytes |
| `keys.KeyServer` | `(java.net.InetSocketAddress address, KeyVault vault, SynapseApi api, TokenCheck tokenCheck, java.time.Clock clock)`, with `start()`, `stop()`, `port()` |
| `keys.TokenCheck` | `(java.util.Set<String> allowedApps)`, with `Optional<String> refusal(String token)`: why a token may not become a key |
| `GatewayConfig` | `static GatewayConfig fromEnvironment(java.util.Map<String, String> env)` |
| `Main` | `main(String[])` |
| `launcher.SynapseOAuth` | `(URI endpoint, java.net.http.HttpClient http, OAuthApp app, java.time.Clock clock)`, with `authorizationEndpoint()`, `exchangeCode(code, redirectUri)`, `refresh(refreshToken, scope)`, `revoke(refreshToken)`, `revokeWithAccessToken(accessToken)` |
| `launcher.GatewayStsClient` | `(URI stsUrl, java.net.http.HttpClient http)`, with `assumeRole(token, sessionName, duration)` |
| `launcher.Launcher` | `(SynapseOAuth oauth, SynapseApi api, GatewayStsClient sts, String clientId, String publicUrl, String s3Endpoint, java.time.Clock clock, java.security.SecureRandom random)`, with `start()` (a `Consent`: URL, state, browser secret), `complete(code, state, browserSecret)`, `credentials(runId, secret)`, `end(runId, secret)`, `endAll(timeout)` |
| `launcher.LauncherServer` | `(java.net.InetSocketAddress address, Launcher launcher, boolean secureCookies)`, with `start()`, `stop()`, `port()` |
| `launcher.LauncherConfig` | `static LauncherConfig fromEnvironment(java.util.Map<String, String> env)`, with `readApp()` |
| `launcher.LauncherMain` | `main(String[])`: `java -cp s3-gateway.jar org.sagebionetworks.s3gateway.launcher.LauncherMain` |

All classes are in `org.sagebionetworks.s3gateway`.

## Build and test

```
mvn -B -ntp -f services/s3-gateway/pom.xml package
java -jar services/s3-gateway/target/s3-gateway.jar
```

This module is deliberately outside the Synapse build. s3proxy 4.3.0 is built against AWS SDK v2 2.59.4, and the
Synapse parent POM pins 2.40.3.
