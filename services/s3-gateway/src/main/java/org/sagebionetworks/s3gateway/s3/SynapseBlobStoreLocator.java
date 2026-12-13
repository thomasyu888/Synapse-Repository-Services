package org.sagebionetworks.s3gateway.s3;

import java.util.Objects;
import java.util.Optional;

import org.gaul.s3proxy.AccessGrant;
import org.gaul.s3proxy.BlobStoreLocator;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.keys.KeyVault;
import org.sagebionetworks.s3gateway.keys.KeyVault.OpenedKey;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;

/**
 * Maps an S3 access key to the secret its signatures are checked against and a {@link SynapseBlobStore} that calls
 * Synapse with the token the key stands for. The answer depends on the key alone, never on the bucket: Synapse decides
 * what each caller may read.
 */
public class SynapseBlobStoreLocator implements BlobStoreLocator {

	private final KeyVault vault;
	private final SynapseApi api;
	private final ObjectFetcher fetcher;
	private final DownloadCache cache;
	private final boolean allowAnonymous;

	/**
	 * @param allowAnonymous whether unsigned requests become anonymous Synapse calls, or are refused
	 */
	public SynapseBlobStoreLocator(KeyVault vault, SynapseApi api, ObjectFetcher fetcher, DownloadCache cache,
			boolean allowAnonymous) {
		this.vault = Objects.requireNonNull(vault, "vault");
		this.api = Objects.requireNonNull(api, "api");
		this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
		this.cache = Objects.requireNonNull(cache, "cache");
		this.allowAnonymous = allowAnonymous;
	}

	/**
	 * The grant for an access key this gateway issued; null for any other, which s3proxy answers InvalidAccessKeyId.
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
		return new AccessGrant(opened.get().secretAccessKey(),
				new SynapseBlobStore(api, fetcher, cache, opened.get().synapseToken()));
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
