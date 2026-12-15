package org.sagebionetworks.s3gateway.s3;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.sagebionetworks.s3gateway.synapse.EntityInfo;
import org.sagebionetworks.s3gateway.synapse.FileHandleInfo;

/**
 * What the gateway remembers between requests, per caller, for {@code ttl}: the project a bucket name led to, the
 * entity a key led to, and the download URL Synapse issued for a file. S3 clients read a large file as many parallel
 * ranged GETs, and each URL Synapse issues writes a download record, so the URL is reused: one record per caller, file
 * and version per {@code ttl}. A reused URL skips Synapse's checks, so {@code ttl} is also how long a revoked token or
 * a lost permission can still fetch a file it fetched just before; keep it short.
 * <p>
 * Callers are told apart by {@link #tokenKey(String)}, a digest of their token; the cache never holds a token. Each of
 * the three maps holds at most {@code maxEntries} entries, dropping the least recently used. Thread-safe.
 */
public class DownloadCache {

	/** The {@link #tokenKey(String)} of signed-out callers. */
	public static final String ANONYMOUS = "anonymous";

	private static final String CURRENT_VERSION = "current";

	private final Clock clock;
	private final Duration ttl;
	private final ExpiringLruMap<BucketKey, String> projectIds;
	private final ExpiringLruMap<PathKey, String> entityIds;
	private final ExpiringLruMap<DownloadKey, CachedDownload> downloads;
	// One lock per download being built, so that parallel requests for the same file wait for one URL, not one each
	private final ConcurrentHashMap<DownloadKey, Object> loading = new ConcurrentHashMap<>();

	/**
	 * @param ttl        how long an entry is used; zero turns the cache off
	 * @param maxEntries the most entries each map keeps
	 */
	public DownloadCache(Clock clock, Duration ttl, int maxEntries) {
		this.clock = Objects.requireNonNull(clock, "clock");
		this.ttl = Objects.requireNonNull(ttl, "ttl");
		if (ttl.isNegative()) {
			throw new IllegalArgumentException("ttl must not be negative");
		}
		if (maxEntries < 1) {
			throw new IllegalArgumentException("maxEntries must be at least 1");
		}
		this.projectIds = new ExpiringLruMap<>(maxEntries);
		this.entityIds = new ExpiringLruMap<>(maxEntries);
		this.downloads = new ExpiringLruMap<>(maxEntries);
	}

	/**
	 * The key a caller's entries are filed under: the hex SHA-256 of the token, or {@link #ANONYMOUS} for null.
	 */
	public static String tokenKey(String tokenOrNull) {
		if (tokenOrNull == null) {
			return ANONYMOUS;
		}
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(tokenOrNull.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException e) {
			// every Java runtime has SHA-256
			throw new IllegalStateException(e);
		}
	}

	/** The project ID the caller's bucket name (a project's alias or name) led to, while it is fresh. */
	public Optional<String> getProjectId(String tokenKey, String bucket) {
		return Optional.ofNullable(projectIds.get(new BucketKey(tokenKey, bucket), clock.instant()));
	}

	public void putProjectId(String tokenKey, String bucket, String projectId) {
		Objects.requireNonNull(projectId, "projectId");
		projectIds.put(new BucketKey(tokenKey, bucket), projectId, expiry());
	}

	/** The entity ID the caller's key in the bucket led to, while it is fresh. */
	public Optional<String> getEntityId(String tokenKey, String bucket, String key) {
		return Optional.ofNullable(entityIds.get(new PathKey(tokenKey, bucket, key), clock.instant()));
	}

	public void putEntityId(String tokenKey, String bucket, String key, String entityId) {
		Objects.requireNonNull(entityId, "entityId");
		entityIds.put(new PathKey(tokenKey, bucket, key), entityId, expiry());
	}

	/**
	 * The caller's download of the file, while it is fresh.
	 *
	 * @param versionNumber the version asked for, or null for the current one
	 */
	public Optional<CachedDownload> getDownload(String tokenKey, String entityId, Long versionNumber) {
		return Optional.ofNullable(downloads.get(downloadKey(tokenKey, entityId, versionNumber), clock.instant()));
	}

	/**
	 * The caller's download of the file: the fresh one in the cache, or else the one the loader builds, which is then
	 * cached. Concurrent calls for the same caller, file and version wait for a single load. A loader that throws
	 * caches nothing, and its exception reaches the caller.
	 *
	 * @param versionNumber the version asked for, or null for the current one
	 */
	public CachedDownload getDownload(String tokenKey, String entityId, Long versionNumber,
			Supplier<CachedDownload> loader) {
		DownloadKey key = downloadKey(tokenKey, entityId, versionNumber);
		CachedDownload cached = downloads.get(key, clock.instant());
		if (cached != null) {
			return cached;
		}
		Object lock = loading.computeIfAbsent(key, k -> new Object());
		try {
			synchronized (lock) {
				cached = downloads.get(key, clock.instant());
				if (cached != null) {
					return cached;
				}
				CachedDownload loaded = Objects.requireNonNull(loader.get(), "loaded download");
				downloads.put(key, loaded, expiry());
				return loaded;
			}
		} finally {
			loading.remove(key, lock);
		}
	}

	/**
	 * @param versionNumber the version asked for, or null for the current one
	 */
	public void putDownload(String tokenKey, String entityId, Long versionNumber, CachedDownload download) {
		Objects.requireNonNull(download, "download");
		downloads.put(downloadKey(tokenKey, entityId, versionNumber), download, expiry());
	}

	/**
	 * Drops the caller's download of the file, for a URL that storage refused, but only while it is still the stale
	 * one: a download that a parallel request has already replaced is kept.
	 *
	 * @param versionNumber the version asked for, or null for the current one
	 */
	public void invalidate(String tokenKey, String entityId, Long versionNumber, CachedDownload stale) {
		downloads.remove(downloadKey(tokenKey, entityId, versionNumber), stale);
	}

	private Instant expiry() {
		return clock.instant().plus(ttl);
	}

	private static DownloadKey downloadKey(String tokenKey, String entityId, Long versionNumber) {
		Objects.requireNonNull(tokenKey, "tokenKey");
		Objects.requireNonNull(entityId, "entityId");
		return new DownloadKey(tokenKey, entityId, versionNumber == null ? CURRENT_VERSION : versionNumber.toString());
	}

	/**
	 * A download as Synapse granted it: the file's entity and file handle, and the presigned URL to read it from.
	 */
	public record CachedDownload(EntityInfo entity, FileHandleInfo fileHandle, URI url) {
	}

	private record BucketKey(String tokenKey, String bucket) {

		BucketKey {
			Objects.requireNonNull(tokenKey, "tokenKey");
			Objects.requireNonNull(bucket, "bucket");
		}
	}

	private record PathKey(String tokenKey, String bucket, String key) {

		PathKey {
			Objects.requireNonNull(tokenKey, "tokenKey");
			Objects.requireNonNull(bucket, "bucket");
			Objects.requireNonNull(key, "key");
		}
	}

	private record DownloadKey(String tokenKey, String entityId, String version) {
	}

	private record Stamped<V>(V value, Instant expiresAt) {
	}

	/** A map that forgets entries once they expire, and its least recently used ones beyond its size. */
	private static final class ExpiringLruMap<K, V> {

		private final LinkedHashMap<K, Stamped<V>> map;

		ExpiringLruMap(int maxEntries) {
			this.map = new LinkedHashMap<>(16, 0.75f, true) {

				private static final long serialVersionUID = 1L;

				@Override
				protected boolean removeEldestEntry(Map.Entry<K, Stamped<V>> eldest) {
					return size() > maxEntries;
				}
			};
		}

		synchronized V get(K key, Instant now) {
			Stamped<V> stamped = map.get(key);
			if (stamped == null) {
				return null;
			}
			if (!now.isBefore(stamped.expiresAt())) {
				map.remove(key);
				return null;
			}
			return stamped.value();
		}

		synchronized void put(K key, V value, Instant expiresAt) {
			map.put(key, new Stamped<>(value, expiresAt));
		}

		synchronized void remove(K key, V value) {
			Stamped<V> stamped = map.get(key);
			if (stamped != null && stamped.value().equals(value)) {
				map.remove(key);
			}
		}
	}
}
