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

- **What they accept:** a token Synapse accepts whose scopes are only `view` and `download` (or fewer): a personal
  access token made with just those. A token with any other scope, such as the session token Synapse's sign-in gives
  (`modify`, `authorize` and more), gets no key: a key can only list and download, and one made of such a token would
  let whoever holds it, or a compromised gateway, change things in Synapse as the user.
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
- **The answer** is STS's XML, with an empty `SessionToken`: clients then sign with the key alone and send no
  `x-amz-security-token`, which s3proxy refuses without its own STS. Tried with the AWS CLI (2.13) and boto3; an SDK
  that sends the header even when empty would be refused.
- **Errors** are STS's: `InvalidIdentityToken` (400) for a token Synapse refuses, `IDPCommunicationError` (400) when
  Synapse cannot be asked (AWS clients retry both), `AccessDenied` (403) for other scopes or another role,
  `ValidationError` (400) for a session name that is not the user's or a malformed request, and `MissingAction` and
  `InvalidAction` (400).

`GET /health` answers `200 {"status": "ok"}`.

## Configuration (environment)

| Variable | Default | |
|---|---|---|
| `SYNAPSE_ENDPOINT` | `http://backend:8080/services-repository-develop-SNAPSHOT` | The gateway appends `/repo/v1` and `/file/v1` |
| `S3_GATEWAY_PORT` | `8580` | S3, on all interfaces |
| `S3_GATEWAY_KEYS_PORT` | `8581` | `POST /keys`, STS on `POST /`, `GET /health` |
| `S3_GATEWAY_MASTER_KEY_FILE` | `/gateway/master.key` | Base64 of at least 32 random bytes; required |
| `S3_GATEWAY_ALLOW_ANONYMOUS` | `true` | Unsigned requests become anonymous Synapse calls, so only open data with public READ |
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
| `keys.KeyServer` | `(java.net.InetSocketAddress address, KeyVault vault, SynapseApi api, java.time.Clock clock)`, with `start()`, `stop()`, `port()` |
| `keys.ScopeCheck` | `static Optional<String> refusal(String token)`: why a token may not become a key |
| `GatewayConfig` | `static GatewayConfig fromEnvironment(java.util.Map<String, String> env)` |
| `Main` | `main(String[])` |

All classes are in `org.sagebionetworks.s3gateway`.

## Build and test

```
mvn -B -ntp -f services/s3-gateway/pom.xml package
java -jar services/s3-gateway/target/s3-gateway.jar
```

This module is deliberately outside the Synapse build. s3proxy 4.3.0 is built against AWS SDK v2 2.59.4, and the
Synapse parent POM pins 2.40.3.
