package org.sagebionetworks.s3gateway;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import org.gaul.s3proxy.S3Proxy;
import org.gaul.s3proxy.auth.AuthenticationType;
import org.sagebionetworks.s3gateway.fetch.HttpObjectFetcher;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.keys.AesKeyVault;
import org.sagebionetworks.s3gateway.keys.KeyServer;
import org.sagebionetworks.s3gateway.keys.KeyVault;
import org.sagebionetworks.s3gateway.keys.TokenCheck;
import org.sagebionetworks.s3gateway.s3.DownloadCache;
import org.sagebionetworks.s3gateway.s3.RefusingBlobStore;
import org.sagebionetworks.s3gateway.s3.SynapseBlobStoreLocator;
import org.sagebionetworks.s3gateway.synapse.HttpSynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs the gateway: the S3 endpoint and the key service, configured by {@link GatewayConfig#fromEnvironment}. */
public final class Main {

	private static final Logger LOG = LoggerFactory.getLogger(Main.class);
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
	private static final int DOWNLOAD_CACHE_ENTRIES = 10000;
	private static final String ALL_INTERFACES = "0.0.0.0";

	private Main() {
	}

	public static void main(String[] args) throws Exception {
		GatewayConfig config;
		byte[] masterKey;
		try {
			config = GatewayConfig.fromEnvironment(System.getenv());
			masterKey = config.readMasterKey();
		} catch (IllegalArgumentException e) {
			LOG.error("s3-gateway cannot start: {}", e.getMessage());
			System.exit(1);
			return;
		}

		// Never follow a redirect: Synapse's answers are read as they are, and a presigned URL is fetched itself.
		// HTTP/1.1 only: Tomcat and the storage front speak nothing newer over plain http, so no h2c upgrade offer.
		HttpClient http = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.followRedirects(HttpClient.Redirect.NEVER)
				.connectTimeout(CONNECT_TIMEOUT)
				.build();
		SynapseApi api = new HttpSynapseApi(URI.create(config.synapseEndpoint()), http);
		ObjectFetcher fetcher = new HttpObjectFetcher(http);
		DownloadCache cache = new DownloadCache(Clock.systemUTC(), Duration.ofSeconds(config.urlTtlSeconds()),
				DOWNLOAD_CACHE_ENTRIES);
		KeyVault vault = new AesKeyVault(masterKey);
		SynapseBlobStoreLocator locator = new SynapseBlobStoreLocator(vault, api, fetcher, cache,
				config.allowAnonymous(), Clock.systemUTC());

		S3Proxy proxy = S3Proxy.builder()
				.endpoint(URI.create("http://" + ALL_INTERFACES + ":" + config.port()))
				// The builder needs one identity and credential to turn signature checks on. The locator set below
				// replaces the one lookup that would accept them, so no one is meant to know them.
				.awsAuthentication(AuthenticationType.AWS_V2_OR_V4, randomValue(), randomValue())
				// The builder requires a store, used for unsigned requests whenever the locator names none. The
				// locator always names one, so this one only refuses.
				.blobStore(new RefusingBlobStore())
				// Keys have an empty session token, which AWS SDK for Java v2 (Nextflow's) still sends as an empty,
				// signed x-amz-security-token; s3proxy would answer it, as any x-amz- header it does not know, 501.
				// Headers it does not know grant nothing here: Synapse decides every read, the stores refuse every
				// write, and the signature still covers every x-amz- header
				.ignoreUnknownHeaders(true)
				.build();
		// The locator is the proxy's handler's, which build() makes; set before start() so that no request meets
		// the builder's own identity lookup
		proxy.setBlobStoreLocator(locator);
		KeyServer keyServer = new KeyServer(new InetSocketAddress(ALL_INTERFACES, config.keysPort()), vault, api,
				new TokenCheck(config.allowedApps()), Clock.systemUTC());

		proxy.start();
		try {
			keyServer.start();
		} catch (Exception e) {
			// Jetty's threads would keep the process up with half a gateway
			proxy.stop();
			throw e;
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(proxy, keyServer), "s3-gateway-shutdown"));
		LOG.info("s3-gateway: S3 on port {}, keys and STS on port {}, Synapse at {}, anonymous access {}, keys for"
				+ " personal access tokens and the tokens of apps {}", proxy.getPort(), keyServer.port(),
				config.synapseEndpoint(), config.allowAnonymous() ? "on" : "off", config.allowedApps());
	}

	private static void stop(S3Proxy proxy, KeyServer keyServer) {
		keyServer.stop();
		try {
			// waits for downloads in progress, up to the proxy's stop timeout
			proxy.stop();
		} catch (Exception e) {
			LOG.warn("s3-gateway: the S3 endpoint did not stop cleanly", e);
		}
	}

	private static String randomValue() {
		byte[] bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
