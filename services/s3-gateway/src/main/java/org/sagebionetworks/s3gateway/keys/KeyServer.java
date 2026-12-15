package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONObject;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The gateway's key service:
 * <ul>
 * <li>{@code POST /keys} with {@code Authorization: Bearer <Synapse token>} answers 200
 * {@code {"accessKeyId", "secretAccessKey", "userId", "userName"}} for a token Synapse accepts whose scopes are only
 * {@code view} and {@code download}, and that is a personal access token or a listed app's ({@link TokenCheck}), 401
 * {@code {"reason"}} for one Synapse refuses, and 403 {@code {"reason"}} for one {@link TokenCheck} refuses. Its keys
 * work as long as the token does;</li>
 * <li>{@code POST /} answers STS's {@code AssumeRoleWithWebIdentity} with keys that expire
 * ({@link WebIdentitySts});</li>
 * <li>{@code GET /health} answers 200 {@code {"status": "ok"}}.</li>
 * </ul>
 */
public class KeyServer {

	public static final String KEYS_PATH = "/keys";
	public static final String HEALTH_PATH = "/health";
	public static final String STS_PATH = "/";

	private static final Logger LOG = LoggerFactory.getLogger(KeyServer.class);
	private static final String BEARER_PREFIX = "bearer ";
	private static final String APPLICATION_JSON = "application/json";
	private static final int STOP_DELAY_SECONDS = 1;

	private final InetSocketAddress address;
	private final KeyVault vault;
	private final SynapseApi api;
	private final TokenCheck tokenCheck;
	private final WebIdentitySts sts;

	private HttpServer server;
	private ExecutorService executor;

	/**
	 * @param address where to listen; port 0 picks a free port, which {@link #port()} then reports
	 * @param clock    when STS keys are issued, from which they expire
	 */
	public KeyServer(InetSocketAddress address, KeyVault vault, SynapseApi api, TokenCheck tokenCheck, Clock clock) {
		this.address = address;
		this.vault = vault;
		this.api = api;
		this.tokenCheck = tokenCheck;
		this.sts = new WebIdentitySts(vault, api, tokenCheck, clock);
	}

	/** Binds the address and starts answering. */
	public synchronized void start() throws IOException {
		if (server != null) {
			throw new IllegalStateException("The key server is already started");
		}
		HttpServer created = HttpServer.create(address, 0);
		created.createContext(KEYS_PATH, this::handleKeys);
		created.createContext(HEALTH_PATH, this::handleHealth);
		// the root context gets every path the two above do not
		created.createContext(STS_PATH, this::handleRoot);
		// Each POST /keys waits on a call to Synapse, so every request gets its own (virtual) thread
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
		// give a request in progress a moment to finish
		server.stop(STOP_DELAY_SECONDS);
		executor.shutdownNow();
		server = null;
		executor = null;
	}

	/** The port the server is bound to. */
	public synchronized int port() {
		if (server == null) {
			throw new IllegalStateException("The key server is not started");
		}
		return server.getAddress().getPort();
	}

	private void handleKeys(HttpExchange exchange) throws IOException {
		try {
			// A context matches every path it prefixes, such as /keys/x and /keysx: answer only the path itself
			if (!KEYS_PATH.equals(exchange.getRequestURI().getPath())) {
				sendJson(exchange, 404, reason("Not found"));
			} else if (!"POST".equals(exchange.getRequestMethod())) {
				exchange.getResponseHeaders().set("Allow", "POST");
				sendJson(exchange, 405, reason("Use POST " + KEYS_PATH));
			} else {
				issueKey(exchange);
			}
		} catch (RuntimeException e) {
			LOG.error("POST {} failed", KEYS_PATH, e);
			if (exchange.getResponseCode() == -1) {
				sendJson(exchange, 500, reason("The gateway could not issue a key"));
			}
		} finally {
			exchange.close();
		}
	}

	private void issueKey(HttpExchange exchange) throws IOException {
		String token = bearerToken(exchange.getRequestHeaders().getFirst("Authorization"));
		if (token == null) {
			exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
			sendJson(exchange, 401, reason("Send a Synapse token as Authorization: Bearer <token>"));
			return;
		}
		UserProfileInfo profile;
		try {
			// Synapse decides whether the token is good; the gateway keeps nothing of it but the sealed copy
			profile = api.getMyProfile(token);
		} catch (SynapseApiException e) {
			if (e.isUnauthorized() || e.isForbidden()) {
				exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
				sendJson(exchange, 401, reason(e.getReason() != null ? e.getReason() : "Synapse refused the token"));
			} else {
				LOG.warn("Synapse answered {} to GET /userProfile: {}", e.getStatusCode(), e.getReason());
				sendJson(exchange, 502, reason("Synapse answered " + e.getStatusCode() + ": " + e.getReason()));
			}
			return;
		} catch (RuntimeException e) {
			LOG.warn("Synapse could not be reached for GET /userProfile", e);
			sendJson(exchange, 502, reason("Synapse could not be reached"));
			return;
		}
		Optional<String> refusal = tokenCheck.refusal(token);
		if (refusal.isPresent()) {
			sendJson(exchange, 403, reason(refusal.get()));
			return;
		}
		KeyVault.IssuedKey key = vault.issue(token);
		JSONObject body = new JSONObject();
		body.put("accessKeyId", key.accessKeyId());
		body.put("secretAccessKey", key.secretAccessKey());
		body.put("userId", profile.ownerId());
		body.put("userName", profile.userName());
		// the body holds a secret: keep it out of every cache on the way
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		sendJson(exchange, 200, body);
		LOG.info("Issued an S3 key to {} ({})", profile.userName(), profile.ownerId());
	}

	private void handleRoot(HttpExchange exchange) throws IOException {
		try {
			if (STS_PATH.equals(exchange.getRequestURI().getPath())) {
				sts.handle(exchange);
			} else {
				sendJson(exchange, 404, reason("Not found"));
			}
		} finally {
			exchange.close();
		}
	}

	private void handleHealth(HttpExchange exchange) throws IOException {
		try {
			if (!HEALTH_PATH.equals(exchange.getRequestURI().getPath())) {
				sendJson(exchange, 404, reason("Not found"));
			} else if (!"GET".equals(exchange.getRequestMethod())) {
				exchange.getResponseHeaders().set("Allow", "GET");
				sendJson(exchange, 405, reason("Use GET " + HEALTH_PATH));
			} else {
				sendJson(exchange, 200, new JSONObject().put("status", "ok"));
			}
		} finally {
			exchange.close();
		}
	}

	/** The token of a well-formed {@code Bearer} header, else null. The scheme is case-insensitive (RFC 9110). */
	static String bearerToken(String authorization) {
		if (authorization == null || authorization.length() <= BEARER_PREFIX.length()) {
			return null;
		}
		String scheme = authorization.substring(0, BEARER_PREFIX.length());
		if (!scheme.toLowerCase(Locale.ROOT).equals(BEARER_PREFIX)) {
			return null;
		}
		String token = authorization.substring(BEARER_PREFIX.length()).strip();
		if (token.isEmpty() || token.chars().anyMatch(Character::isWhitespace)) {
			return null;
		}
		return token;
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
