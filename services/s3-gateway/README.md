# s3-gateway: S3 access to Synapse files, with Synapse's own checks

S3 clients (`aws s3 ls`, `aws s3 cp`, boto3, rclone) list and download Synapse files through this gateway. On the S3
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

`POST http://<gateway>:8581/keys`, with `Authorization: Bearer <Synapse token>`, answers:

```json
{"accessKeyId": "SYN1…", "secretAccessKey": "…", "userId": "3350396", "userName": "researcher"}
```

- **What it accepts:** any token Synapse accepts. Use a personal access token with only the `view` and `download`
  scopes.
- **Errors:** an invalid token gets `401 {"reason": …}`.
- **What the key is:**
  - The access key ID is the token, sealed (AES-256-GCM) with the gateway's master key.
  - The secret is an HMAC of the access key ID.
  - So the gateway stores nothing.
- **Ending a key:** revoke the token in Synapse. Changing the master key ends every key.
- **Health check:** `GET /health` answers `200 {"status": "ok"}`.

## Configuration (environment)

| Variable | Default | |
|---|---|---|
| `SYNAPSE_ENDPOINT` | `http://backend:8080/services-repository-develop-SNAPSHOT` | The gateway appends `/repo/v1` and `/file/v1` |
| `S3_GATEWAY_PORT` | `8580` | S3, on all interfaces |
| `S3_GATEWAY_KEYS_PORT` | `8581` | `POST /keys`, `GET /health` |
| `S3_GATEWAY_MASTER_KEY_FILE` | `/gateway/master.key` | Base64 of at least 32 random bytes; required |
| `S3_GATEWAY_ALLOW_ANONYMOUS` | `true` | Unsigned requests become anonymous Synapse calls, so only open data with public READ |
| `S3_GATEWAY_URL_TTL_SECONDS` | `840` | How long a URL Synapse issued is reused (Synapse's last 900 s), and a bucket name or path remembered |

## Classes and constructors

| Class | Constructor |
|---|---|
| `synapse.HttpSynapseApi implements SynapseApi` | `(URI endpoint, java.net.http.HttpClient http)` |
| `fetch.HttpObjectFetcher implements ObjectFetcher` | `(java.net.http.HttpClient http)` |
| `s3.DownloadCache` | `(java.time.Clock clock, java.time.Duration ttl, int maxEntries)` |
| `s3.SynapseBlobStore implements org.gaul.s3proxy.blobstore.BlobStore` | `(SynapseApi api, ObjectFetcher fetcher, DownloadCache cache, String synapseTokenOrNull)` |
| `s3.ProjectLister` (package-private) | `(SynapseApi api, String tokenOrNull)`, with `list(projectId, prefix, rollUpFolders, afterOrNull, maxKeys)` |
| `s3.SynapseBlobStoreLocator implements org.gaul.s3proxy.BlobStoreLocator` | `(KeyVault vault, SynapseApi api, ObjectFetcher fetcher, DownloadCache cache, boolean allowAnonymous)` |
| `keys.AesKeyVault implements KeyVault` | `(byte[] masterKey)`, at least 32 bytes |
| `keys.KeyServer` | `(java.net.InetSocketAddress address, KeyVault vault, SynapseApi api)`, with `start()`, `stop()`, `port()` |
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
