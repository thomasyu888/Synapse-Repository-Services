package org.sagebionetworks.s3gateway.launcher;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;

import org.sagebionetworks.s3gateway.synapse.HttpSynapseApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the launcher, configured by {@link LauncherConfig#fromEnvironment}. It holds no master key and calls the
 * gateway only through its STS, as any client would.
 */
public final class LauncherMain {

	private static final Logger LOG = LoggerFactory.getLogger(LauncherMain.class);
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
	// Within the 20 seconds compose gives the launcher to stop (stop_grace_period)
	private static final Duration SHUTDOWN_REVOKE_TIMEOUT = Duration.ofSeconds(15);
	private static final String ALL_INTERFACES = "0.0.0.0";

	private LauncherMain() {
	}

	public static void main(String[] args) throws Exception {
		LauncherConfig config;
		OAuthApp app;
		try {
			config = LauncherConfig.fromEnvironment(System.getenv());
			app = config.readApp();
		} catch (IllegalArgumentException e) {
			LOG.error("s3-launcher cannot start: {}", e.getMessage());
			System.exit(1);
			return;
		}
		HttpClient http = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.followRedirects(HttpClient.Redirect.NEVER)
				.connectTimeout(CONNECT_TIMEOUT)
				.build();
		URI synapse = URI.create(config.synapseEndpoint());
		Clock clock = Clock.systemUTC();
		Launcher launcher = new Launcher(new SynapseOAuth(synapse, http, app, clock), new HttpSynapseApi(synapse, http),
				new GatewayStsClient(URI.create(config.stsUrl() + "/"), http), app.clientId(), config.publicUrl(),
				config.s3Endpoint(), clock, new SecureRandom());
		LauncherServer server = new LauncherServer(new InetSocketAddress(ALL_INTERFACES, config.port()), launcher,
				config.publicUrl().startsWith("https:"));
		server.start();
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			server.stop();
			// the runs end with the process; their tokens should not outlive them
			int ended = launcher.endAll(SHUTDOWN_REVOKE_TIMEOUT);
			LOG.info("s3-launcher: stopped, and ended its {} runs", ended);
		}, "s3-launcher-shutdown"));
		LOG.info("s3-launcher: on port {} ({}), app {}, Synapse at {}, the gateway's STS at {}", server.port(),
				config.publicUrl(), app.clientId(), config.synapseEndpoint(), config.stsUrl());
	}
}
