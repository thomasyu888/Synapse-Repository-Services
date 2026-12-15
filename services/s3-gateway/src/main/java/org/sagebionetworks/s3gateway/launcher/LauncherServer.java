package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.S3Key;
import org.sagebionetworks.s3gateway.launcher.Launcher.Consent;
import org.sagebionetworks.s3gateway.launcher.Launcher.RunStarted;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The launcher's API, over {@link Launcher}:
 * <ul>
 * <li>{@code GET /start}: a run as the user whose browser this is; 302 to Synapse's consent page for the launcher's app, with a cookie
 * {@code launcher-<state>} for {@code /callback} that holds the start's browser secret;</li>
 * <li>{@code GET /callback?code=&state=}, where Synapse's consent page sends the browser back: 200
 * {@code {"runId", "userId", "userName", "credentialsUrl", "authorizationToken", "s3Endpoint"}}, what a
 * workflow service would be handed. It needs the start's cookie, so a sign-in finishes only in the browser that
 * started it, and clears it. {@code ?error=} (the user did not allow it) answers 400;</li>
 * <li>{@code GET /runs/{id}/credentials} with {@code Authorization: <the run's secret>}: the run's S3 key, in the
 * container credentials format AWS SDKs read from {@code AWS_CONTAINER_CREDENTIALS_FULL_URI} with
 * {@code AWS_CONTAINER_AUTHORIZATION_TOKEN}:
 * {@code {"AccessKeyId", "SecretAccessKey", "Token": "", "Expiration"}};</li>
 * <li>{@code DELETE /runs/{id}} with the same header: 204, the run ended;</li>
 * <li>{@code GET /health}: 200 {@code {"status": "ok"}}.</li>
 * </ul>
 * Errors answer {@code {"reason"}} with {@link LauncherException}'s status.
 */
public class LauncherServer {

	public static final String START_PATH = "/start";
	public static final String CALLBACK_PATH = "/callback";
	public static final String RUNS_PATH = "/runs/";
	public static final String HEALTH_PATH = "/health";

	private static final Logger LOG = LoggerFactory.getLogger(LauncherServer.class);
	private static final String APPLICATION_JSON = "application/json";
	private static final String BEARER_PREFIX = "bearer ";
	private static final int STOP_DELAY_SECONDS = 1;
	private static final Pattern CREDENTIALS = Pattern.compile("/runs/([A-Za-z0-9_-]{1,64})/credentials");
	private static final Pattern RUN = Pattern.compile("/runs/([A-Za-z0-9_-]{1,64})");
	// What the launcher's states look like; only such a state names a cookie, so a header cannot be injected
	private static final Pattern STATE = Pattern.compile("[A-Za-z0-9_-]{1,64}");
	private static final String CONSENT_COOKIE_PREFIX = "launcher-";

	private final InetSocketAddress address;
	private final Launcher launcher;
	private final boolean secureCookies;
	private HttpServer server;
	private ExecutorService executor;

	/**
	 * @param address       where to listen; port 0 picks a free port, which {@link #port()} then reports
	 * @param secureCookies whether browsers reach the launcher over https, so that its cookie is sent only so
	 */
	public LauncherServer(InetSocketAddress address, Launcher launcher, boolean secureCookies) {
		this.address = address;
		this.launcher = launcher;
		this.secureCookies = secureCookies;
	}

	/** Binds the address and starts answering. */
	public synchronized void start() throws IOException {
		if (server != null) {
			throw new IllegalStateException("The launcher is already started");
		}
		HttpServer created = HttpServer.create(address, 0);
		// the root context gets every path; each request waits on Synapse or the gateway, so each gets its own
		// (virtual) thread
		created.createContext("/", this::handle);
		executor = Executors.newVirtualThreadPerTaskExecutor();
		created.setExecutor(executor);
		created.start();
		server = created;
	}

	/** Stops answering and releases the port; does nothing when not started. */
	public synchronized void stop() {
		if (server == null) {
			return;
		}
		server.stop(STOP_DELAY_SECONDS);
		executor.shutdownNow();
		server = null;
		executor = null;
	}

	/** The port the server is bound to. */
	public synchronized int port() {
		if (server == null) {
			throw new IllegalStateException("The launcher is not started");
		}
		return server.getAddress().getPort();
	}

	private void handle(HttpExchange exchange) throws IOException {
		try {
			exchange.getResponseHeaders().set("Cache-Control", "no-store");
			route(exchange);
		} catch (LauncherException e) {
			if (e.status() >= 500) {
				LOG.warn("{} {} failed: {}", exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
						e.getMessage(), e.getCause());
			}
			sendJson(exchange, e.status(), reason(e.getMessage()));
		} catch (RuntimeException e) {
			LOG.error("{} {} failed", exchange.getRequestMethod(), exchange.getRequestURI().getPath(), e);
			sendJson(exchange, 500, reason("The launcher failed; see its log"));
		} finally {
			exchange.close();
		}
	}

	private void route(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		Matcher credentials = CREDENTIALS.matcher(path);
		Matcher run = RUN.matcher(path);
		if (HEALTH_PATH.equals(path)) {
			requireMethod(exchange, "GET");
			sendJson(exchange, 200, new JSONObject().put("status", "ok"));
		} else if (START_PATH.equals(path)) {
			requireMethod(exchange, "GET");
			Consent consent = launcher.start();
			exchange.getResponseHeaders().add("Set-Cookie", consentCookie(consent.state(), consent.browserSecret(),
					Launcher.CONSENT_TIMEOUT.toSeconds()));
			exchange.getResponseHeaders().set("Location", consent.url().toString());
			exchange.sendResponseHeaders(302, -1);
		} else if (CALLBACK_PATH.equals(path)) {
			requireMethod(exchange, "GET");
			callback(exchange);
		} else if (credentials.matches()) {
			requireMethod(exchange, "GET");
			S3Key key = launcher.credentials(credentials.group(1), secret(exchange));
			sendJson(exchange, 200, new JSONObject().put("AccessKeyId", key.accessKeyId())
					.put("SecretAccessKey", key.secretAccessKey())
					// the gateway's keys have no session token; "" is the one value every AWS SDK's parser takes
					// (JS v3 refuses null or none, botocore none), and the gateway ignores the empty header Java's
					// sends
					.put("Token", "")
					.put("Expiration", DateTimeFormatter.ISO_INSTANT.format(key.expiration())));
		} else if (run.matches()) {
			requireMethod(exchange, "DELETE");
			launcher.end(run.group(1), secret(exchange));
			exchange.sendResponseHeaders(204, -1);
		} else {
			throw new LauncherException(404, "Not found");
		}
	}

	private void callback(HttpExchange exchange) throws IOException {
		Map<String, String> query = query(exchange);
		String state = query.get("state");
		String browserSecret = null;
		if (state != null && STATE.matcher(state).matches()) {
			browserSecret = cookie(exchange, CONSENT_COOKIE_PREFIX + state);
			// a state is good for one callback, whatever its outcome
			exchange.getResponseHeaders().add("Set-Cookie", consentCookie(state, "", 0));
		}
		String error = query.get("error");
		if (error != null) {
			String description = query.getOrDefault("error_description", "");
			throw new LauncherException(400, "Synapse did not authorize the run: " + error
					+ (description.isEmpty() ? "" : " (" + description + ")"));
		}
		RunStarted started = launcher.complete(query.get("code"), state, browserSecret);
		sendJson(exchange, 200, new JSONObject().put("runId", started.runId())
				.put("userId", started.userId()).put("userName", started.userName())
				.put("credentialsUrl", started.credentialsUrl()).put("authorizationToken", started.secret())
				.put("s3Endpoint", started.s3Endpoint()));
	}

	// Lax: browsers send it on the top-level redirect back from Synapse's consent page, not on other sites' requests
	private String consentCookie(String state, String value, long maxAgeSeconds) {
		return CONSENT_COOKIE_PREFIX + state + "=" + value + "; Path=" + CALLBACK_PATH + "; Max-Age=" + maxAgeSeconds
				+ "; HttpOnly; SameSite=Lax" + (secureCookies ? "; Secure" : "");
	}

	private static String cookie(HttpExchange exchange, String name) {
		List<String> headers = exchange.getRequestHeaders().get("Cookie");
		if (headers == null) {
			return null;
		}
		for (String header : headers) {
			for (String pair : header.split(";")) {
				int equals = pair.indexOf('=');
				if (equals > 0 && pair.substring(0, equals).strip().equals(name)) {
					String value = pair.substring(equals + 1).strip();
					return value.isEmpty() ? null : value;
				}
			}
		}
		return null;
	}

	private static void requireMethod(HttpExchange exchange, String method) {
		if (!method.equals(exchange.getRequestMethod())) {
			exchange.getResponseHeaders().set("Allow", method);
			throw new LauncherException(405, "Use " + method + " " + exchange.getRequestURI().getPath());
		}
	}

	// AWS SDKs send AWS_CONTAINER_AUTHORIZATION_TOKEN as the header's whole value; Bearer is taken too, for curl
	private static String secret(HttpExchange exchange) {
		String value = exchange.getRequestHeaders().getFirst("Authorization");
		if (value == null) {
			return null;
		}
		value = value.strip();
		if (value.toLowerCase(Locale.ROOT).startsWith(BEARER_PREFIX)) {
			value = value.substring(BEARER_PREFIX.length()).strip();
		}
		return value.isEmpty() ? null : value;
	}

	private static Map<String, String> query(HttpExchange exchange) {
		Map<String, String> params = new HashMap<>();
		String raw = exchange.getRequestURI().getRawQuery();
		if (raw == null || raw.isEmpty()) {
			return params;
		}
		for (String pair : raw.split("&")) {
			int equals = pair.indexOf('=');
			// the JDK's server has already refused a malformed escape (400), so these decode
			String name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), UTF_8);
			String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), UTF_8);
			if (params.putIfAbsent(name, value) != null) {
				throw new LauncherException(400, "The query names " + name + " twice");
			}
		}
		return params;
	}

	private static JSONObject reason(String reason) {
		return new JSONObject().put("reason", reason);
	}

	private static void sendJson(HttpExchange exchange, int status, JSONObject body) throws IOException {
		byte[] bytes = body.toString().getBytes(UTF_8);
		exchange.getResponseHeaders().set("Content-Type", APPLICATION_JSON);
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}
}
