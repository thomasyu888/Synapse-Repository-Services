package org.sagebionetworks.s3gateway.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.s3gateway.s3.DownloadCache.CachedDownload;
import org.sagebionetworks.s3gateway.synapse.EntityInfo;
import org.sagebionetworks.s3gateway.synapse.FileHandleInfo;

public class DownloadCacheTest {

	private static final Duration TTL = Duration.ofSeconds(840);
	private static final String TOKEN = "a-synapse-token";
	private static final String FILE_ID = "syn300";

	private MutableClock clock;
	private DownloadCache cache;
	private String tokenKey;
	private CachedDownload download;
	private CachedDownload otherDownload;

	@BeforeEach
	public void before() {
		clock = new MutableClock(Instant.parse("2026-12-12T00:00:00Z"));
		cache = new DownloadCache(clock, TTL, 3);
		tokenKey = DownloadCache.tokenKey(TOKEN);
		EntityInfo file = new EntityInfo(FILE_ID, EntityInfo.FILE_ENTITY, "participants.csv", "syn200", 3L, "9001",
				Instant.parse("2026-11-02T10:15:30Z"));
		FileHandleInfo fileHandle = new FileHandleInfo("9001", 10L, "0cc175b9c0f1b6a831c399e269772661", "text/csv",
				"participants.csv");
		download = new CachedDownload(file, fileHandle, URI.create("http://storage.test/a?sig=1"));
		otherDownload = new CachedDownload(file, fileHandle, URI.create("http://storage.test/a?sig=2"));
	}

	@Test
	public void testTokenKeyWithToken() {
		// call under test
		String key = DownloadCache.tokenKey("abc");
		// the SHA-256 of "abc"
		assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", key);
	}

	@Test
	public void testTokenKeyWithNull() {
		// call under test
		assertEquals(DownloadCache.ANONYMOUS, DownloadCache.tokenKey(null));
	}

	@Test
	public void testTokenKeyWithTokenKeepsNoTokenText() {
		// call under test
		String key = DownloadCache.tokenKey(TOKEN);
		assertFalse(key.contains(TOKEN));
		assertEquals(64, key.length());
	}

	@Test
	public void testConstructorWithNegativeTtl() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			new DownloadCache(clock, Duration.ofSeconds(-1), 3);
		});
	}

	@Test
	public void testConstructorWithNoEntries() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			new DownloadCache(clock, TTL, 0);
		});
	}

	@Test
	public void testGetEntityIdWithFreshEntry() {
		cache.putEntityId(tokenKey, "syn100", "data/participants.csv", FILE_ID);
		clock.advance(TTL.minusSeconds(1));
		// call under test
		assertEquals(Optional.of(FILE_ID), cache.getEntityId(tokenKey, "syn100", "data/participants.csv"));
	}

	@Test
	public void testGetEntityIdWithExpiredEntry() {
		cache.putEntityId(tokenKey, "syn100", "data/participants.csv", FILE_ID);
		clock.advance(TTL);
		// call under test
		assertEquals(Optional.empty(), cache.getEntityId(tokenKey, "syn100", "data/participants.csv"));
	}

	@Test
	public void testGetEntityIdWithOtherCaller() {
		cache.putEntityId(tokenKey, "syn100", "data/participants.csv", FILE_ID);
		// call under test
		assertEquals(Optional.empty(), cache.getEntityId(DownloadCache.ANONYMOUS, "syn100", "data/participants.csv"));
	}

	@Test
	public void testGetEntityIdWithOtherBucket() {
		cache.putEntityId(tokenKey, "syn100", "data/participants.csv", FILE_ID);
		// call under test
		assertEquals(Optional.empty(), cache.getEntityId(tokenKey, "syn101", "data/participants.csv"));
	}

	@Test
	public void testPutEntityIdWithMoreThanMaxEntries() {
		cache.putEntityId(tokenKey, "syn100", "a", "syn1");
		cache.putEntityId(tokenKey, "syn100", "b", "syn2");
		cache.putEntityId(tokenKey, "syn100", "c", "syn3");
		// "a" is now the most recently used, so "b" goes first
		assertEquals(Optional.of("syn1"), cache.getEntityId(tokenKey, "syn100", "a"));
		// call under test
		cache.putEntityId(tokenKey, "syn100", "d", "syn4");
		assertEquals(Optional.of("syn1"), cache.getEntityId(tokenKey, "syn100", "a"));
		assertEquals(Optional.empty(), cache.getEntityId(tokenKey, "syn100", "b"));
		assertEquals(Optional.of("syn3"), cache.getEntityId(tokenKey, "syn100", "c"));
		assertEquals(Optional.of("syn4"), cache.getEntityId(tokenKey, "syn100", "d"));
	}

	@Test
	public void testGetProjectIdWithFreshEntry() {
		cache.putProjectId(tokenKey, "tier4", "syn100");
		clock.advance(TTL.minusSeconds(1));
		// call under test
		assertEquals(Optional.of("syn100"), cache.getProjectId(tokenKey, "tier4"));
	}

	@Test
	public void testGetProjectIdWithExpiredEntry() {
		cache.putProjectId(tokenKey, "tier4", "syn100");
		clock.advance(TTL);
		// call under test
		assertEquals(Optional.empty(), cache.getProjectId(tokenKey, "tier4"));
	}

	@Test
	public void testGetProjectIdWithOtherCaller() {
		cache.putProjectId(tokenKey, "tier4", "syn100");
		// call under test
		assertEquals(Optional.empty(), cache.getProjectId(DownloadCache.tokenKey("another-token"), "tier4"));
		assertEquals(Optional.empty(), cache.getProjectId(DownloadCache.ANONYMOUS, "tier4"));
	}

	@Test
	public void testGetProjectIdWithOtherBucket() {
		cache.putProjectId(tokenKey, "tier4", "syn100");
		cache.putProjectId(tokenKey, "Tier4-Project", "syn200");
		// call under test
		assertEquals(Optional.of("syn200"), cache.getProjectId(tokenKey, "Tier4-Project"));
		assertEquals(Optional.empty(), cache.getProjectId(tokenKey, "tier3"));
	}

	@Test
	public void testGetProjectIdApartFromEntityIds() {
		cache.putEntityId(tokenKey, "tier4", "data", "syn200");
		// call under test
		assertEquals(Optional.empty(), cache.getProjectId(tokenKey, "tier4"));
	}

	@Test
	public void testPutProjectIdWithNullProjectId() {
		assertThrows(NullPointerException.class, () -> {
			// call under test
			cache.putProjectId(tokenKey, "tier4", null);
		});
	}

	@Test
	public void testGetDownloadWithLoaderAndCacheHit() {
		AtomicInteger loads = new AtomicInteger();
		cache.getDownload(tokenKey, FILE_ID, null, () -> {
			loads.incrementAndGet();
			return download;
		});
		// call under test
		CachedDownload result = cache.getDownload(tokenKey, FILE_ID, null, () -> {
			loads.incrementAndGet();
			return otherDownload;
		});
		assertSame(download, result);
		assertEquals(1, loads.get());
	}

	@Test
	public void testGetDownloadWithLoaderAndExpiredEntry() {
		cache.getDownload(tokenKey, FILE_ID, null, () -> download);
		clock.advance(TTL);
		// call under test
		CachedDownload result = cache.getDownload(tokenKey, FILE_ID, null, () -> otherDownload);
		assertSame(otherDownload, result);
	}

	@Test
	public void testGetDownloadWithLoaderAndZeroTtl() {
		DownloadCache uncached = new DownloadCache(clock, Duration.ZERO, 3);
		uncached.getDownload(tokenKey, FILE_ID, null, () -> download);
		// call under test
		CachedDownload result = uncached.getDownload(tokenKey, FILE_ID, null, () -> otherDownload);
		assertSame(otherDownload, result);
	}

	@Test
	public void testGetDownloadWithLoaderAndOtherVersion() {
		cache.getDownload(tokenKey, FILE_ID, null, () -> download);
		// call under test
		CachedDownload result = cache.getDownload(tokenKey, FILE_ID, 2L, () -> otherDownload);
		assertSame(otherDownload, result);
		assertEquals(Optional.of(download), cache.getDownload(tokenKey, FILE_ID, null));
		assertEquals(Optional.of(otherDownload), cache.getDownload(tokenKey, FILE_ID, 2L));
	}

	@Test
	public void testGetDownloadWithLoaderAndOtherCaller() {
		cache.getDownload(tokenKey, FILE_ID, null, () -> download);
		// call under test
		CachedDownload result = cache.getDownload(DownloadCache.ANONYMOUS, FILE_ID, null, () -> otherDownload);
		assertSame(otherDownload, result);
	}

	@Test
	public void testGetDownloadWithLoaderThrowing() {
		IllegalStateException failure = new IllegalStateException("refused");
		IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
			// call under test
			cache.getDownload(tokenKey, FILE_ID, null, () -> {
				throw failure;
			});
		});
		assertSame(failure, thrown);
		assertEquals(Optional.empty(), cache.getDownload(tokenKey, FILE_ID, null));
	}

	@Test
	public void testGetDownloadWithConcurrentCallers() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		Callable<CachedDownload> request = () -> cache.getDownload(tokenKey, FILE_ID, null, () -> {
			loads.incrementAndGet();
			try {
				// long enough for the other requests to arrive while this one loads
				Thread.sleep(200);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return download;
		});
		ExecutorService executor = Executors.newFixedThreadPool(8);
		try {
			List<Future<CachedDownload>> results = new ArrayList<>();
			for (int i = 0; i < 8; i++) {
				// call under test
				results.add(executor.submit(request));
			}
			for (Future<CachedDownload> result : results) {
				assertSame(download, result.get(10, TimeUnit.SECONDS));
			}
		} finally {
			executor.shutdownNow();
		}
		assertEquals(1, loads.get());
	}

	@Test
	public void testInvalidateWithStaleDownload() {
		cache.putDownload(tokenKey, FILE_ID, 3L, download);
		// call under test
		cache.invalidate(tokenKey, FILE_ID, 3L, download);
		assertEquals(Optional.empty(), cache.getDownload(tokenKey, FILE_ID, 3L));
	}

	@Test
	public void testInvalidateWithReplacedDownload() {
		cache.putDownload(tokenKey, FILE_ID, 3L, otherDownload);
		// call under test
		cache.invalidate(tokenKey, FILE_ID, 3L, download);
		assertEquals(Optional.of(otherDownload), cache.getDownload(tokenKey, FILE_ID, 3L));
	}

	@Test
	public void testInvalidateWithOtherVersion() {
		cache.putDownload(tokenKey, FILE_ID, null, download);
		// call under test
		cache.invalidate(tokenKey, FILE_ID, 3L, download);
		assertEquals(Optional.of(download), cache.getDownload(tokenKey, FILE_ID, null));
	}
}
