package org.sagebionetworks.s3gateway.s3;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Optional;

import org.gaul.s3proxy.AccessGrant;
import org.gaul.s3proxy.BlobStoreLocator;
import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.keys.KeyVault;
import org.sagebionetworks.s3gateway.keys.KeyVault.OpenedKey;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;

/**
 * Maps an S3 access key to the secret its signatures are checked against and a {@link SynapseBlobStore} that calls
 * Synapse with the token the key stands for. The answer depends on the key alone, never on the bucket: Synapse decides
 * what each caller may read. A key past its expiry is refused before any call to Synapse.
 */
public class SynapseBlobStoreLocator implements BlobStoreLocator {

	private final KeyVault vault;
	private final SynapseApi api;
	private final ObjectFetcher fetcher;
	private final DownloadCache cache;
	private final boolean allowAnonymous;
	private final Clock clock;

	/**
	 * @param allowAnonymous whether unsigned requests become anonymous Synapse calls, or are refused
	 * @param clock          what a key's expiry is compared with
	 */
	public SynapseBlobStoreLocator(KeyVault vault, SynapseApi api, ObjectFetcher fetcher, DownloadCache cache,
			boolean allowAnonymous, Clock clock) {
		this.vault = Objects.requireNonNull(vault, "vault");
		this.api = Objects.requireNonNull(api, "api");
		this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
		this.cache = Objects.requireNonNull(cache, "cache");
		this.allowAnonymous = allowAnonymous;
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/**
	 * The grant for an access key this gateway issued; null for any other, which s3proxy answers InvalidAccessKeyId.
	 *
	 * @throws software.amazon.awssdk.services.s3.model.S3Exception {@code 400 ExpiredToken} for a key past its expiry
	 */
	@Override
	public AccessGrant locateBlobStore(String identity, String container, String blob) {
		if (identity == null) {
			return null;
		}
		Optional<OpenedKey> opened = vault.open(identity);
		if (opened.isEmpty()) {
			return null;
		}
		OpenedKey key = opened.get();
		if (key.expiresAt() != null && !clock.instant().isBefore(key.expiresAt())) {
			throw S3Exceptions.withCode(400, "ExpiredToken", "This key expired at "
					+ DateTimeFormatter.ISO_INSTANT.format(key.expiresAt())
					+ ". AWS clients with a web identity profile get a new one themselves; with POST /keys, get another",
					null);
		}
		return new AccessGrant(key.secretAccessKey(), new SynapseBlobStore(api, fetcher, cache, key.synapseToken()));
	}

	@Override
	public boolean scopesBuckets() {
		return false;
	}

	/**
	 * The store for unsigned requests: a signed-out {@link SynapseBlobStore} when anonymous access is allowed, else a
	 * {@link RefusingBlobStore}. Never null, since s3proxy would then serve the request from its default store.
	 */
	@Override
	public AccessGrant locateAnonymousBlobStore(String container, String blob) {
		if (allowAnonymous) {
			return AccessGrant.anonymous(new SynapseBlobStore(api, fetcher, cache, null));
		}
		return AccessGrant.anonymous(new RefusingBlobStore());
	}
}
