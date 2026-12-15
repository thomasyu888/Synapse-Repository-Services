package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.S3Key;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.StsException;
import org.sagebionetworks.s3gateway.launcher.SynapseOAuth.Tokens;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs that read Synapse through the S3 gateway as the user who started them, for as long as they take. A run acts as
 * its user on whatever that user may read; Synapse decides each file. What a run works on is the workflow service's
 * business, not the launcher's.
 * <ol>
 * <li>{@link #start()}: the user, signed in to Synapse, is sent to Synapse's consent page for this app, with
 * the scopes {@value #CONSENT_SCOPE}. Synapse asks once a year per user; after that it answers at once. The start
 * also gives a secret for the browser that started it, so that only that browser can finish it.</li>
 * <li>{@link #complete(String, String, String)}: Synapse sends the browser back with a code, which becomes a refresh
 * token. The run gets an ID and a secret: what a workflow service such as Cirro is handed, never a Synapse
 * token.</li>
 * <li>{@link #credentials(String, String)}: the run's AWS clients ask for keys, as from a container credentials
 * endpoint. The launcher narrows the refresh token to an access token with only {@value #KEY_SCOPE}, which the
 * gateway's scope rule accepts, and trades it at the gateway's STS for a key of {@link #KEY_DURATION}. Synapse's access
 * tokens last 72 hours, so the launcher refreshes before they run out, and a run can last as long as its refresh
 * token keeps being used (Synapse drops one after 180 days unused).</li>
 * <li>{@link #end(String, String)}: revokes the refresh token, and with it the run's access tokens and so its keys.
 * The user can do the same from Synapse's settings, which ends the run too.</li>
 * </ol>
 * A run that ends any other way (Synapse or the gateway refuses its token, or the launcher stops, see
 * {@link #endAll(Duration)}) has its token revoked too, as far as Synapse can be reached: Synapse keeps at most 100
 * refresh tokens per user and app, and drops the least recently used for a new one, so tokens left behind would end
 * the user's other runs.
 * <p>
 * Runs are kept in memory: a restart ends them all. Thread-safe.
 */
public class Launcher {

	/** What the app asks the user for: {@code offline_access} gives the refresh token. */
	public static final String CONSENT_SCOPE = "openid view download offline_access";
	/** What a run's access tokens may do: no more than the gateway lets a key do. */
	public static final String KEY_SCOPE = "view download";
	/** How long a start waits for its callback. */
	public static final Duration CONSENT_TIMEOUT = Duration.ofMinutes(10);

	static final Duration KEY_DURATION = Duration.ofHours(1);
	// AWS SDKs ask a container endpoint again 15 minutes before a key expires, so a key with less left is not handed out
	static final Duration KEY_MIN_LEFT = Duration.ofMinutes(20);
	// A new key needs an access token that outlives it
	static final Duration REFRESH_WHEN_LEFT = Duration.ofHours(2);
	// Synapse checks an access token's expiry when it revokes with it; one this close to expiry may lapse on the way
	static final Duration REVOKE_MIN_LEFT = Duration.ofMinutes(1);
	static final int MAX_PENDING_CONSENTS = 1000;

	private static final Logger LOG = LoggerFactory.getLogger(Launcher.class);
	private static final int SECRET_BYTES = 32;
	private static final int ID_BYTES = 16;

	private final SynapseOAuth oauth;
	private final SynapseApi api;
	private final GatewayStsClient sts;
	private final Clock clock;
	private final SecureRandom random;
	private final String redirectUri;
	private final String publicUrl;
	private final String s3Endpoint;
	private final String clientId;
	private final Map<String, PendingConsent> pending = new ConcurrentHashMap<>();
	private final Map<String, Run> runs = new ConcurrentHashMap<>();
	private volatile URI authorizationEndpoint;

	/**
	 * @param publicUrl  where browsers and runs reach the launcher, without a trailing slash
	 * @param s3Endpoint the gateway's S3 endpoint as runs reach it
	 */
	public Launcher(SynapseOAuth oauth, SynapseApi api, GatewayStsClient sts, String clientId, String publicUrl,
			String s3Endpoint, Clock clock, SecureRandom random) {
		this.oauth = Objects.requireNonNull(oauth, "oauth");
		this.api = Objects.requireNonNull(api, "api");
		this.sts = Objects.requireNonNull(sts, "sts");
		this.clientId = Objects.requireNonNull(clientId, "clientId");
		this.publicUrl = Objects.requireNonNull(publicUrl, "publicUrl");
		this.s3Endpoint = Objects.requireNonNull(s3Endpoint, "s3Endpoint");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.random = Objects.requireNonNull(random, "random");
		this.redirectUri = publicUrl + "/callback";
	}

	/**
	 * Where to send the user's browser to start a run as them, Synapse's consent page for this app, and the secret
	 * that browser must bring back to {@link #complete(String, String, String)}.
	 *
	 * @throws LauncherException 503 when there are too many consents open; 502 when Synapse's discovery document
	 *                           cannot be read
	 */
	public Consent start() {
		Instant now = clock.instant();
		pending.values().removeIf(consent -> consent.expired(now));
		if (pending.size() >= MAX_PENDING_CONSENTS) {
			throw new LauncherException(503, "Too many runs are waiting for consent; try again in a few minutes");
		}
		String state = randomToken(ID_BYTES);
		// The state travels in URLs (the consent page's, the callback's), so it cannot show which browser started;
		// this secret stays in that browser's cookie
		String browserSecret = randomToken(SECRET_BYTES);
		pending.put(state, new PendingConsent(now.plus(CONSENT_TIMEOUT), digest(browserSecret)));
		Map<String, String> params = new LinkedHashMap<>();
		params.put("response_type", "code");
		params.put("client_id", clientId);
		params.put("redirect_uri", redirectUri);
		params.put("scope", CONSENT_SCOPE);
		params.put("state", state);
		String query = params.entrySet().stream()
				.map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8).replace("+", "%20"))
				.collect(Collectors.joining("&"));
		String endpoint = authorizationEndpoint().toString();
		return new Consent(URI.create(endpoint + (endpoint.contains("?") ? "&" : "?") + query), state, browserSecret);
	}

	/**
	 * Starts the run the consent was for, with the code Synapse sent the browser back with. A state is good for one
	 * call, whatever its outcome.
	 *
	 * @param browserSecret what {@link #start()} gave the browser that started; without it, a sign-in started
	 *                      elsewhere (someone else's link, or someone else's code) is refused before its code is
	 *                      redeemed
	 * @throws LauncherException 400 for a state the launcher did not give or that is over 10 minutes old, the wrong
	 *                           browser secret, or a code Synapse refuses; 502 when Synapse fails or cannot be reached
	 */
	public RunStarted complete(String code, String state, String browserSecret) {
		PendingConsent consent = state == null ? null : pending.remove(state);
		if (consent == null || consent.expired(clock.instant())) {
			throw new LauncherException(400, "This sign-in is unknown or over " + CONSENT_TIMEOUT.toMinutes()
					+ " minutes old: start the run again");
		}
		if (browserSecret == null || !MessageDigest.isEqual(consent.browserSecretDigest(), digest(browserSecret))) {
			throw new LauncherException(400, "This sign-in was started in another browser, or this browser lost its"
					+ " cookie: start the run again");
		}
		if (code == null || code.isEmpty()) {
			throw new LauncherException(400, "Synapse sent no code");
		}
		Tokens tokens = callSynapse("redeem the code", () -> oauth.exchangeCode(code, redirectUri));
		UserProfileInfo user;
		try {
			user = callSynapse("read the user's profile", () -> api.getMyProfile(tokens.accessToken()));
		} catch (LauncherException e) {
			// No run holds the token, so nothing would ever revoke it
			revokeQuietly("a start", tokens.accessToken(), tokens.accessTokenExpiry(), tokens.refreshToken());
			throw e;
		}
		String runId = randomToken(ID_BYTES);
		String secret = randomToken(SECRET_BYTES);
		runs.put(runId, new Run(runId, digest(secret), user, tokens));
		LOG.info("Run {} started as {} ({})", runId, user.userName(), user.ownerId());
		return new RunStarted(runId, secret, user.ownerId(), user.userName(),
				publicUrl + "/runs/" + runId + "/credentials", s3Endpoint);
	}

	/**
	 * The run's current S3 key: the last one while it has more than {@link #KEY_MIN_LEFT} left, else a new one.
	 *
	 * @throws LauncherException 404 for no such run, 401 for the wrong secret, 403 when Synapse or the gateway no
	 *                           longer accept the run's token (the run then ends), 502 when either fails for now, 503
	 *                           when Synapse is limiting the launcher's requests
	 */
	public S3Key credentials(String runId, String secret) {
		Run run = authorized(runId, secret);
		run.lock.lock();
		try {
			requireActive(run);
			Instant now = clock.instant();
			if (run.key != null && run.key.expiration().isAfter(now.plus(KEY_MIN_LEFT))) {
				return run.key;
			}
			// The first access token has every scope the user approved, so it never becomes a key; the refresh token
			// gives the narrowed ones
			if (!run.narrowed || !run.accessTokenExpiry.isAfter(now.plus(REFRESH_WHEN_LEFT))) {
				refresh(run);
			}
			try {
				run.key = sts.assumeRole(run.accessToken, run.user.ownerId(), KEY_DURATION);
			} catch (StsException e) {
				if (e.isRefusal()) {
					endWithoutUser(run, "the S3 gateway refused its token (" + e.code() + ")");
					throw new LauncherException(403, "The S3 gateway refused this run's token, so the run has ended: "
							+ e.getMessage(), e);
				}
				throw new LauncherException(502, "The S3 gateway's STS failed (" + e.getMessage() + "); try again", e);
			} catch (UncheckedIOException e) {
				throw new LauncherException(502, "The S3 gateway's STS could not be reached; try again", e);
			}
			LOG.info("Run {}: a key until {}", run.id, run.key.expiration());
			return run.key;
		} finally {
			run.lock.unlock();
		}
	}

	/**
	 * Ends the run: revokes its refresh token, which ends its access tokens and so its keys, and forgets it.
	 *
	 * @throws LauncherException 404 for no such run, 401 for the wrong secret, 502 when Synapse fails, cannot be
	 *                           reached or refuses the launcher (the run is kept, so that ending it can be tried again)
	 */
	public void end(String runId, String secret) {
		Run run = authorized(runId, secret);
		run.lock.lock();
		try {
			requireActive(run);
			try {
				revoke(run.accessToken, run.accessTokenExpiry, run.refreshToken);
			} catch (SynapseApiException e) {
				throw new LauncherException(502, "Synapse could not revoke the run's token (" + e.getReason()
						+ "); try again", e);
			} catch (UncheckedIOException e) {
				throw new LauncherException(502, "Synapse could not be reached to revoke the run's token; try again",
						e);
			}
			runs.remove(run.id, run);
			LOG.info("Run {} ended", run.id);
		} finally {
			run.lock.unlock();
		}
	}

	/**
	 * Ends every run, as when the launcher stops: revokes each one's token, all at once, waiting at most the
	 * timeout. A token not revoked by then stays until its user revokes the app or it lapses unused.
	 *
	 * @return how many runs there were
	 */
	public int endAll(Duration timeout) {
		List<Run> ending = List.copyOf(runs.values());
		ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
		for (Run run : ending) {
			executor.submit(() -> {
				run.lock.lock();
				try {
					if (runs.get(run.id) == run) {
						endWithoutUser(run, "the launcher is stopping");
					}
				} finally {
					run.lock.unlock();
				}
			});
		}
		executor.shutdown();
		try {
			if (!executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				LOG.warn("{} of {} runs' tokens were not revoked within {}", runs.size(), ending.size(), timeout);
				executor.shutdownNow();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			executor.shutdownNow();
		}
		return ending.size();
	}

	// Called with the run's lock held: Synapse rotates refresh tokens, so two refreshes at once would lose the run
	private void refresh(Run run) {
		Tokens tokens;
		try {
			tokens = oauth.refresh(run.refreshToken, KEY_SCOPE);
		} catch (SynapseApiException e) {
			// 400 is Synapse's answer for a refresh token it no longer has (the user revoked the app, or it lapsed) or
			// no longer matches (a rotation whose answer was lost on the way): the run cannot go on. Other statuses
			// (the launcher's own client refused, throttling, outages) say nothing about the run's token
			if (e.getStatusCode() == 400) {
				endWithoutUser(run, "Synapse refused its refresh token");
				throw new LauncherException(403, "Synapse no longer lets this run act as " + run.user.userName() + " ("
						+ e.getReason() + "), so the run has ended: start it again", e);
			}
			if (e.getStatusCode() == 429) {
				throw new LauncherException(503, "Synapse is limiting the launcher's requests; try again shortly", e);
			}
			throw new LauncherException(502, "Synapse failed to renew the run's token (" + e.getReason()
					+ "); try again", e);
		} catch (UncheckedIOException e) {
			// Synapse may have rotated the token before the answer was lost; the next refresh then gets 400, and the
			// revocation there still reaches the rotated token through the access token kept here
			throw new LauncherException(502, "Synapse could not be reached to renew the run's token; try again", e);
		}
		run.refreshToken = tokens.refreshToken();
		run.accessToken = tokens.accessToken();
		run.accessTokenExpiry = tokens.accessTokenExpiry();
		run.narrowed = true;
		LOG.info("Run {}: renewed its Synapse token, until {}", run.id, tokens.accessTokenExpiry());
	}

	// Called with the run's lock held
	private void endWithoutUser(Run run, String why) {
		runs.remove(run.id, run);
		LOG.warn("Run {} ended: {}", run.id, why);
		revokeQuietly("run " + run.id, run.accessToken, run.accessTokenExpiry, run.refreshToken);
	}

	private void revokeQuietly(String whose, String accessToken, Instant accessTokenExpiry, String refreshToken) {
		try {
			revoke(accessToken, accessTokenExpiry, refreshToken);
		} catch (SynapseApiException | UncheckedIOException e) {
			LOG.warn("The Synapse token of {} could not be revoked ({}); its user can revoke the app in Synapse's"
					+ " settings", whose, e.getMessage());
		}
	}

	/*
	 * Returns once Synapse holds neither token; throws when that is not known. The access token goes first: Synapse
	 * revokes the refresh token behind it by ID, which reaches it even after a rotation the launcher missed. 404 is
	 * Synapse's answer when that refresh token is already gone.
	 */
	private void revoke(String accessToken, Instant accessTokenExpiry, String refreshToken) {
		if (accessToken != null && accessTokenExpiry.isAfter(clock.instant().plus(REVOKE_MIN_LEFT))) {
			try {
				oauth.revokeWithAccessToken(accessToken);
				return;
			} catch (SynapseApiException e) {
				if (e.getStatusCode() == 404) {
					return;
				}
				if (e.getStatusCode() >= 500 || e.getStatusCode() == 429) {
					throw e;
				}
				// The access token was not taken (expired on the way, say); the refresh token is the other way
			}
		}
		try {
			oauth.revoke(refreshToken);
		} catch (SynapseApiException e) {
			// 400 and 404: Synapse has no such refresh token
			if (e.getStatusCode() != 400 && e.getStatusCode() != 404) {
				throw e;
			}
		}
	}

	private Run authorized(String runId, String secret) {
		Run run = runId == null ? null : runs.get(runId);
		if (run == null) {
			throw new LauncherException(404, "No such run: it ended, or the launcher restarted");
		}
		if (secret == null || !MessageDigest.isEqual(run.secretDigest, digest(secret))) {
			throw new LauncherException(401, "Send the run's secret as the Authorization header");
		}
		return run;
	}

	// A request that waited for the run's lock while another ended it
	private void requireActive(Run run) {
		if (runs.get(run.id) != run) {
			throw new LauncherException(404, "No such run: it ended, or the launcher restarted");
		}
	}

	private URI authorizationEndpoint() {
		URI endpoint = authorizationEndpoint;
		if (endpoint == null) {
			endpoint = callSynapse("read its discovery document", oauth::authorizationEndpoint);
			authorizationEndpoint = endpoint;
		}
		return endpoint;
	}

	private <T> T callSynapse(String what, Supplier<T> call) {
		try {
			return call.get();
		} catch (SynapseApiException e) {
			int status = e.getStatusCode() >= 400 && e.getStatusCode() < 500 ? 400 : 502;
			throw new LauncherException(status, "Synapse would not " + what + ": " + e.getReason(), e);
		} catch (UncheckedIOException e) {
			throw new LauncherException(502, "Synapse could not be reached to " + what, e);
		}
	}

	private String randomToken(int bytes) {
		byte[] value = new byte[bytes];
		random.nextBytes(value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

	private static byte[] digest(String secret) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(UTF_8));
		} catch (NoSuchAlgorithmException e) {
			// every Java runtime has SHA-256
			throw new IllegalStateException(e);
		}
	}

	/**
	 * A start: where to send the browser, and what that browser keeps until the callback.
	 *
	 * @param state         the consent's {@code state}, which Synapse sends back with the code
	 * @param browserSecret for the browser alone (a cookie), never in a URL
	 */
	public record Consent(URI url, String state, String browserSecret) {

		/** Leaves the browser secret out, so that a log line can't leak it. */
		@Override
		public String toString() {
			return "Consent[url=" + url + "]";
		}
	}

	/**
	 * What starting a run gives: in production, what the launcher hands the workflow service.
	 *
	 * @param secret         the value of the run's credentials requests' Authorization header
	 * @param credentialsUrl where the run's AWS clients get keys ({@code AWS_CONTAINER_CREDENTIALS_FULL_URI})
	 * @param s3Endpoint     the gateway, as the run's S3 endpoint
	 */
	public record RunStarted(String runId, String secret, String userId, String userName,
			String credentialsUrl, String s3Endpoint) {

		/** Leaves the secret out, so that a log line can't leak it. */
		@Override
		public String toString() {
			return "RunStarted[runId=" + runId + ", userName=" + userName + "]";
		}
	}

	private record PendingConsent(Instant expiresAt, byte[] browserSecretDigest) {

		boolean expired(Instant now) {
			return !now.isBefore(expiresAt);
		}
	}

	// Its fields other than the final ones are guarded by its lock, which is not held across runs: a lock per run
	// (not synchronized, which pins a virtual thread's carrier while it waits on Synapse)
	private static final class Run {

		final ReentrantLock lock = new ReentrantLock();
		final String id;
		final byte[] secretDigest;
		final UserProfileInfo user;
		String refreshToken;
		// The latest access token: the consented one until the first refresh, then a narrowed one
		String accessToken;
		Instant accessTokenExpiry;
		boolean narrowed;
		S3Key key;

		Run(String id, byte[] secretDigest, UserProfileInfo user, Tokens consented) {
			this.id = id;
			this.secretDigest = secretDigest;
			this.user = user;
			this.refreshToken = consented.refreshToken();
			this.accessToken = consented.accessToken();
			this.accessTokenExpiry = consented.accessTokenExpiry();
		}
	}
}
