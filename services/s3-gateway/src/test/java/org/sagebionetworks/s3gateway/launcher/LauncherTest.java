package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.S3Key;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.StsException;
import org.sagebionetworks.s3gateway.launcher.Launcher.Consent;
import org.sagebionetworks.s3gateway.launcher.Launcher.RunStarted;
import org.sagebionetworks.s3gateway.launcher.SynapseOAuth.Tokens;
import org.sagebionetworks.s3gateway.s3.MutableClock;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;

@ExtendWith(MockitoExtension.class)
public class LauncherTest {

	private static final Instant NOW = Instant.parse("2026-12-13T09:00:00Z");
	private static final String CLIENT_ID = "100001";
	private static final String PUBLIC_URL = "http://127.0.0.1:8582";
	private static final String REDIRECT_URI = PUBLIC_URL + "/callback";
	private static final String S3_ENDPOINT = "http://127.0.0.1:8580";
	private static final URI CONSENT_PAGE = URI.create("http://127.0.0.1:3010/");
	private static final UserProfileInfo RESEARCHER = new UserProfileInfo("3350396", "researcher");
	private static final Duration TOKEN_LIFE = Duration.ofHours(72);

	@Mock
	private SynapseOAuth mockOAuth;
	@Mock
	private SynapseApi mockApi;
	@Mock
	private GatewayStsClient mockSts;

	private MutableClock clock;
	private Launcher launcher;
	private boolean discoveryStubbed;

	@BeforeEach
	public void before() {
		clock = new MutableClock(NOW);
		launcher = new Launcher(mockOAuth, mockApi, mockSts, CLIENT_ID, PUBLIC_URL, S3_ENDPOINT, clock,
				new SecureRandom());
	}

	@Test
	public void testStart() {
		when(mockOAuth.authorizationEndpoint()).thenReturn(CONSENT_PAGE);

		// call under test
		Consent consent = launcher.start();

		String url = consent.url().toString();
		assertTrue(url.startsWith("http://127.0.0.1:3010/?response_type=code&client_id=100001"
				+ "&redirect_uri=http%3A%2F%2F127.0.0.1%3A8582%2Fcallback"
				+ "&scope=openid%20view%20download%20offline_access&state="), url);
		Map<String, String> params = query(consent.url());
		assertEquals("code", params.get("response_type"));
		assertEquals(CLIENT_ID, params.get("client_id"));
		assertEquals(REDIRECT_URI, params.get("redirect_uri"));
		assertEquals(Launcher.CONSENT_SCOPE, params.get("scope"));
		assertEquals(consent.state(), params.get("state"));
		assertTrue(consent.state().matches("[A-Za-z0-9_-]{22}"), consent.state());
		// the browser's secret is in no URL, and no log line
		assertTrue(consent.browserSecret().matches("[A-Za-z0-9_-]{43}"), consent.browserSecret());
		assertFalse(url.contains(consent.browserSecret()));
		assertFalse(consent.toString().contains(consent.browserSecret()));
	}

	@Test
	public void testStartWithEndpointThatHasQuery() {
		when(mockOAuth.authorizationEndpoint()).thenReturn(URI.create("https://signin.synapse.org/?lang=en"));

		// call under test
		URI consent = launcher.start().url();

		assertTrue(consent.toString().startsWith("https://signin.synapse.org/?lang=en&response_type=code&"),
				consent.toString());
	}

	@Test
	public void testStartReadsDiscoveryOnce() {
		when(mockOAuth.authorizationEndpoint()).thenReturn(CONSENT_PAGE);

		// call under test
		Consent first = launcher.start();
		// call under test
		Consent second = launcher.start();

		assertNotEquals(first.state(), second.state());
		assertNotEquals(first.browserSecret(), second.browserSecret());
		verify(mockOAuth, times(1)).authorizationEndpoint();
	}

	@Test
	public void testStartWithDiscoveryFailing() {
		when(mockOAuth.authorizationEndpoint()).thenThrow(new SynapseApiException(503, "Down for maintenance"))
				.thenThrow(new UncheckedIOException(new IOException("Connection refused")));

		LauncherException down = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.start();
		});
		LauncherException unreachable = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.start();
		});

		assertEquals(502, down.status());
		assertEquals("Synapse would not read its discovery document: Down for maintenance", down.getMessage());
		assertEquals(502, unreachable.status());
		assertEquals("Synapse could not be reached to read its discovery document", unreachable.getMessage());
	}

	@Test
	public void testStartWithTooManyConsentsOpen() {
		when(mockOAuth.authorizationEndpoint()).thenReturn(CONSENT_PAGE);
		for (int i = 0; i < Launcher.MAX_PENDING_CONSENTS; i++) {
			launcher.start();
		}

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.start();
		});

		assertEquals(503, e.status());
		// the open consents expire, which makes room again
		clock.advance(Launcher.CONSENT_TIMEOUT);
		// call under test
		launcher.start();
	}

	@Test
	public void testComplete() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI)).thenReturn(tokens("consented", "refresh-1"));
		when(mockApi.getMyProfile("consented")).thenReturn(RESEARCHER);

		// call under test
		RunStarted run = launcher.complete("the-code", consent.state(), consent.browserSecret());

		assertEquals("3350396", run.userId());
		assertEquals("researcher", run.userName());
		assertEquals(PUBLIC_URL + "/runs/" + run.runId() + "/credentials", run.credentialsUrl());
		assertEquals(S3_ENDPOINT, run.s3Endpoint());
		assertTrue(run.runId().matches("[A-Za-z0-9_-]{22}"), run.runId());
		assertTrue(run.secret().matches("[A-Za-z0-9_-]{43}"), run.secret());
		assertFalse(run.toString().contains(run.secret()));
		// the consented token, with every scope the user approved, never becomes a key
		verify(mockOAuth, never()).refresh(anyString(), anyString());
		verifyNoInteractions(mockSts);
	}

	@Test
	public void testCompleteWithStateUnknown() {
		for (String state : new String[] { null, "", "made-up" }) {
			LauncherException e = assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.complete("the-code", state, "a-browser-secret");
			});

			assertEquals(400, e.status());
			assertEquals("This sign-in is unknown or over 10 minutes old: start the run again", e.getMessage());
		}
		verifyNoInteractions(mockOAuth, mockApi);
	}

	@Test
	public void testCompleteWithBrowserSecretWrong() {
		String otherBrowsers = start().browserSecret();
		for (String browserSecret : new String[] { null, "", "made-up", otherBrowsers }) {
			// someone else's start (a forced start), or someone else's code (a login CSRF), opened in this browser
			Consent consent = start();

			LauncherException e = assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.complete("the-code", consent.state(), browserSecret);
			});

			assertEquals(400, e.status());
			assertEquals("This sign-in was started in another browser, or this browser lost its cookie: start the run"
					+ " again", e.getMessage());
			// the state is used up: the right secret no longer finishes it
			assertEquals(400, assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.complete("the-code", consent.state(), consent.browserSecret());
			}).status());
		}
		verify(mockOAuth, never()).exchangeCode(anyString(), anyString());
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testCompleteWithStateExpired() {
		Consent consent = start();
		clock.advance(Launcher.CONSENT_TIMEOUT);

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("the-code", consent.state(), consent.browserSecret());
		});

		assertEquals(400, e.status());
		verify(mockOAuth, never()).exchangeCode(anyString(), anyString());
	}

	@Test
	public void testCompleteWithStateUsedTwice() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI)).thenReturn(tokens("consented", "refresh-1"));
		when(mockApi.getMyProfile("consented")).thenReturn(RESEARCHER);
		launcher.complete("the-code", consent.state(), consent.browserSecret());

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("the-code", consent.state(), consent.browserSecret());
		});

		assertEquals(400, e.status());
		verify(mockOAuth, times(1)).exchangeCode(anyString(), anyString());
	}

	@Test
	public void testCompleteWithoutCode() {
		Consent consent = start();

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("", consent.state(), consent.browserSecret());
		});

		assertEquals(400, e.status());
		assertEquals("Synapse sent no code", e.getMessage());
		verify(mockOAuth, never()).exchangeCode(anyString(), anyString());
	}

	@Test
	public void testCompleteWithCodeRefused() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI))
				.thenThrow(new SynapseApiException(400, "Authorization code has expired."));

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("the-code", consent.state(), consent.browserSecret());
		});

		assertEquals(400, e.status());
		assertEquals("Synapse would not redeem the code: Authorization code has expired.", e.getMessage());
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testCompleteWithProfileFailing() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI)).thenReturn(tokens("consented", "refresh-1"));
		when(mockApi.getMyProfile("consented")).thenThrow(new SynapseApiException(503, "Down for maintenance"));

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("the-code", consent.state(), consent.browserSecret());
		});

		assertEquals(502, e.status());
		assertEquals("Synapse would not read the user's profile: Down for maintenance", e.getMessage());
		// no run holds the redeemed token, so it is revoked now
		verify(mockOAuth).revokeWithAccessToken("consented");
	}

	@Test
	public void testCompleteWithProfileFailingAndRevokeFailing() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI)).thenReturn(tokens("consented", "refresh-1"));
		when(mockApi.getMyProfile("consented")).thenThrow(new UncheckedIOException(new IOException("Reset")));
		doThrow(new UncheckedIOException(new IOException("Reset"))).when(mockOAuth).revokeWithAccessToken("consented");

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.complete("the-code", consent.state(), consent.browserSecret());
		});

		// the start's own failure is what the browser sees
		assertEquals(502, e.status());
		assertEquals("Synapse could not be reached to read the user's profile", e.getMessage());
	}

	@Test
	public void testCredentials() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key key = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key);

		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertSame(key, credentials);
	}

	@Test
	public void testCredentialsReusesKeyWithTimeLeft() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key key = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key);
		launcher.credentials(run.runId(), run.secret());
		// 21 minutes left: more than the 15 minutes before expiry at which AWS SDKs ask again
		clock.advance(Duration.ofMinutes(39));

		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertSame(key, credentials);
		verify(mockSts, times(1)).assumeRole(anyString(), anyString(), any(Duration.class));
	}

	@Test
	public void testCredentialsWithKeyNearExpiry() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key first = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(first);
		launcher.credentials(run.runId(), run.secret());
		clock.advance(Duration.ofMinutes(40));
		S3Key second = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(second);

		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertSame(second, credentials);
		// the access token has 71 hours left, so it makes the new key without a refresh
		verify(mockOAuth, times(1)).refresh(anyString(), anyString());
	}

	@Test
	public void testCredentialsRefreshesBeforeTokenRunsOut() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key(Duration.ofHours(1)));
		launcher.credentials(run.runId(), run.secret());
		// two hours left of the 72
		clock.advance(Duration.ofHours(70));
		// Synapse rotated the refresh token: the launcher must send the new one
		when(mockOAuth.refresh("refresh-2", "view download")).thenReturn(tokens("narrowed-2", "refresh-3"));
		S3Key renewed = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-2", "3350396", Duration.ofHours(1))).thenReturn(renewed);

		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertSame(renewed, credentials);
	}

	@Test
	public void testCredentialsThroughAWeekLongRun() {
		RunStarted run = run();
		AtomicInteger refreshes = new AtomicInteger();
		when(mockOAuth.refresh(anyString(), any())).thenAnswer(invocation -> {
			int n = refreshes.get();
			// each refresh must present the refresh token the one before returned
			assertEquals("refresh-" + (n + 1), invocation.getArgument(0));
			assertEquals("view download", invocation.getArgument(1));
			refreshes.incrementAndGet();
			return tokens("narrowed-" + (n + 1), "refresh-" + (n + 2));
		});
		when(mockSts.assumeRole(anyString(), any(), any())).thenAnswer(invocation -> key(Duration.ofHours(1)));
		Instant end = NOW.plus(Duration.ofDays(7));

		// AWS SDKs ask again 15 minutes before each key expires
		while (clock.instant().isBefore(end)) {
			// call under test
			S3Key key = launcher.credentials(run.runId(), run.secret());

			assertTrue(key.expiration().isAfter(clock.instant().plus(Duration.ofMinutes(20))));
			clock.advance(Duration.ofMinutes(45));
		}

		// one refresh at the start, then one about every 70 hours
		assertEquals(3, refreshes.get());
		verify(mockSts, times(224)).assumeRole(anyString(), any(), any());
	}

	@Test
	public void testCredentialsWithWrongSecret() {
		RunStarted run = run();
		for (String secret : new String[] { null, "", "not-the-secret", run.secret() + "x" }) {
			LauncherException e = assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.credentials(run.runId(), secret);
			});

			assertEquals(401, e.status());
			assertEquals("Send the run's secret as the Authorization header", e.getMessage());
		}
		verify(mockOAuth, never()).refresh(anyString(), anyString());
		verifyNoInteractions(mockSts);
	}

	@Test
	public void testCredentialsWithRunUnknown() {
		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials("no-such-run", "secret");
		});

		assertEquals(404, e.status());
		assertEquals("No such run: it ended, or the launcher restarted", e.getMessage());
	}

	@Test
	public void testCredentialsWithRefreshTokenRefused() {
		RunStarted run = run();
		// the user revoked the app in Synapse's settings
		when(mockOAuth.refresh("refresh-1", "view download"))
				.thenThrow(new SynapseApiException(400, "The token does not match an existing token."));

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});

		assertEquals(403, e.status());
		assertEquals("Synapse no longer lets this run act as researcher (The token does not match an existing token.),"
				+ " so the run has ended: start it again", e.getMessage());
		verifyNoInteractions(mockSts);
		// whatever is left of the grant goes too
		verify(mockOAuth).revokeWithAccessToken("consented");
		LauncherException after = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		assertEquals(404, after.status());
	}

	@Test
	public void testCredentialsWithRotationLost() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key(Duration.ofHours(1)));
		launcher.credentials(run.runId(), run.secret());
		clock.advance(Duration.ofHours(70));
		// Synapse rotated refresh-2 into a token whose answer never arrived, so refresh-2 is no longer one
		when(mockOAuth.refresh("refresh-2", "view download"))
				.thenThrow(new UncheckedIOException(new IOException("Connection reset")))
				.thenThrow(new SynapseApiException(400, "The token does not match an existing token."));

		LauncherException lost = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		LauncherException refused = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});

		assertEquals(502, lost.status());
		assertEquals(403, refused.status());
		// the last access token still names the rotated refresh token, which the launcher never saw
		verify(mockOAuth).revokeWithAccessToken("narrowed-1");
		verify(mockOAuth, never()).revoke(anyString());
	}

	@Test
	public void testCredentialsWithSynapseThrottling() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download"))
				.thenThrow(new SynapseApiException(429, "Too many requests"))
				.thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key key = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key);

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertEquals(503, e.status());
		assertEquals("Synapse is limiting the launcher's requests; try again shortly", e.getMessage());
		assertSame(key, credentials);
		verify(mockOAuth, never()).revokeWithAccessToken(anyString());
	}

	@Test
	public void testCredentialsWithLauncherItselfRefused() {
		RunStarted run = run();
		// the launcher's client secret is wrong, or Sage unverified the app: no fault of the run's token
		when(mockOAuth.refresh("refresh-1", "view download"))
				.thenThrow(new SynapseApiException(401, "invalid_client"))
				.thenThrow(new SynapseApiException(403, "The OAuth client (100001) is not verified."));

		for (int i = 0; i < 2; i++) {
			LauncherException e = assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.credentials(run.runId(), run.secret());
			});

			assertEquals(502, e.status());
		}
		verify(mockOAuth, never()).revokeWithAccessToken(anyString());
		verify(mockOAuth, never()).revoke(anyString());
	}

	@Test
	public void testCredentialsWithRefreshFailingForNow() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download"))
				.thenThrow(new SynapseApiException(503, "Down for maintenance"))
				.thenThrow(new UncheckedIOException(new IOException("Connection refused")))
				.thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key key = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key);

		LauncherException down = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		LauncherException unreachable = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertEquals(502, down.status());
		assertEquals("Synapse failed to renew the run's token (Down for maintenance); try again", down.getMessage());
		assertEquals(502, unreachable.status());
		// the run is kept, and the next request gets its key
		assertSame(key, credentials);
	}

	@Test
	public void testCredentialsWithGatewayRefusing() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenThrow(new StsException(403,
				"AccessDenied", "This token belongs to the Synapse app 100001, which this gateway does not give S3 keys"
						+ " to.", true));

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});

		assertEquals(403, e.status());
		assertEquals("The S3 gateway refused this run's token, so the run has ended: AccessDenied: This token belongs"
				+ " to the Synapse app 100001, which this gateway does not give S3 keys to.", e.getMessage());
		verify(mockOAuth).revokeWithAccessToken("narrowed-1");
		assertEquals(404, assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		}).status());
	}

	@Test
	public void testCredentialsWithGatewayFailingForNow() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		S3Key key = key(Duration.ofHours(1));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1)))
				.thenThrow(new StsException(400, "IDPCommunicationError", "Synapse could not be reached", false))
				.thenThrow(new UncheckedIOException(new IOException("Connection refused")))
				.thenReturn(key);

		LauncherException failed = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		LauncherException unreachable = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		});
		// call under test
		S3Key credentials = launcher.credentials(run.runId(), run.secret());

		assertEquals(502, failed.status());
		assertEquals("The S3 gateway's STS failed (IDPCommunicationError: Synapse could not be reached); try again",
				failed.getMessage());
		assertEquals(502, unreachable.status());
		assertEquals("The S3 gateway's STS could not be reached; try again", unreachable.getMessage());
		assertSame(key, credentials);
		// the token renewed once is kept for the retries
		verify(mockOAuth, times(1)).refresh(anyString(), anyString());
	}

	@Test
	public void testEnd() {
		RunStarted run = run();
		when(mockOAuth.refresh("refresh-1", "view download")).thenReturn(tokens("narrowed-1", "refresh-2"));
		when(mockSts.assumeRole("narrowed-1", "3350396", Duration.ofHours(1))).thenReturn(key(Duration.ofHours(1)));
		launcher.credentials(run.runId(), run.secret());

		// call under test
		launcher.end(run.runId(), run.secret());

		// the latest access token, which names the refresh token whatever its rotations
		verify(mockOAuth).revokeWithAccessToken("narrowed-1");
		verify(mockOAuth, never()).revoke(anyString());
		assertEquals(404, assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.credentials(run.runId(), run.secret());
		}).status());
	}

	@Test
	public void testEndBeforeAnyKey() {
		RunStarted run = run();

		// call under test
		launcher.end(run.runId(), run.secret());

		verify(mockOAuth).revokeWithAccessToken("consented");
	}

	@Test
	public void testEndWithAccessTokenExpired() {
		RunStarted run = run();
		clock.advance(TOKEN_LIFE);

		// call under test
		launcher.end(run.runId(), run.secret());

		verify(mockOAuth, never()).revokeWithAccessToken(anyString());
		verify(mockOAuth).revoke("refresh-1");
	}

	@Test
	public void testEndWithAccessTokenNotTaken() {
		RunStarted run = run();
		doThrow(new SynapseApiException(401, "The access token has expired")).when(mockOAuth)
				.revokeWithAccessToken("consented");

		// call under test
		launcher.end(run.runId(), run.secret());

		verify(mockOAuth).revoke("refresh-1");
	}

	@Test
	public void testEndWithTokenAlreadyRevoked() {
		RunStarted run = run();
		// the user revoked the app in Synapse's settings
		doThrow(new SynapseApiException(404, "Refresh token with ID:7 does not exist")).when(mockOAuth)
				.revokeWithAccessToken("consented");

		// call under test
		launcher.end(run.runId(), run.secret());

		verify(mockOAuth, never()).revoke(anyString());
		assertEquals(404, assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.end(run.runId(), run.secret());
		}).status());
	}

	@Test
	public void testEndWithRefreshTokenAlreadyRevoked() {
		for (int status : new int[] { 400, 404 }) {
			RunStarted run = run();
			clock.advance(TOKEN_LIFE);
			doThrow(new SynapseApiException(status, "The refresh token does not exist.")).when(mockOAuth)
					.revoke("refresh-1");

			// call under test
			launcher.end(run.runId(), run.secret());

			assertEquals(404, assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.end(run.runId(), run.secret());
			}).status());
		}
	}

	@Test
	public void testEndWithLauncherItselfRefused() {
		RunStarted run = run();
		// a wrong client secret says nothing about whether the token is gone
		doThrow(new SynapseApiException(401, "invalid_client")).when(mockOAuth).revokeWithAccessToken("consented");
		doThrow(new SynapseApiException(401, "invalid_client")).doNothing().when(mockOAuth).revoke("refresh-1");

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.end(run.runId(), run.secret());
		});
		// call under test
		launcher.end(run.runId(), run.secret());

		assertEquals(502, e.status());
		assertEquals("Synapse could not revoke the run's token (invalid_client); try again", e.getMessage());
		verify(mockOAuth, times(2)).revoke("refresh-1");
	}

	@Test
	public void testEndWithSynapseFailingForNow() {
		RunStarted run = run();
		doThrow(new SynapseApiException(503, "Down for maintenance"))
				.doThrow(new UncheckedIOException(new IOException("Connection refused"))).doNothing()
				.when(mockOAuth).revokeWithAccessToken("consented");

		LauncherException down = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.end(run.runId(), run.secret());
		});
		LauncherException unreachable = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.end(run.runId(), run.secret());
		});
		// call under test
		launcher.end(run.runId(), run.secret());

		assertEquals(502, down.status());
		assertEquals("Synapse could not revoke the run's token (Down for maintenance); try again", down.getMessage());
		assertEquals(502, unreachable.status());
		verify(mockOAuth, times(3)).revokeWithAccessToken("consented");
		verify(mockOAuth, never()).revoke(anyString());
	}

	@Test
	public void testEndWithWrongSecret() {
		RunStarted run = run();

		LauncherException e = assertThrows(LauncherException.class, () -> {
			// call under test
			launcher.end(run.runId(), "not-the-secret");
		});

		assertEquals(401, e.status());
		verify(mockOAuth, never()).revoke(anyString());
		verify(mockOAuth, never()).revokeWithAccessToken(anyString());
	}

	@Test
	public void testEndAll() {
		RunStarted first = run();
		RunStarted second = run();
		doThrow(new SynapseApiException(503, "Down for maintenance")).doNothing().when(mockOAuth)
				.revokeWithAccessToken("consented");

		// call under test
		int ended = launcher.endAll(Duration.ofSeconds(5));

		assertEquals(2, ended);
		// one revocation failed: the runs end all the same, since the launcher is stopping
		verify(mockOAuth, times(2)).revokeWithAccessToken("consented");
		for (RunStarted run : new RunStarted[] { first, second }) {
			assertEquals(404, assertThrows(LauncherException.class, () -> {
				// call under test
				launcher.credentials(run.runId(), run.secret());
			}).status());
		}
	}

	@Test
	public void testEndAllWithSynapseHanging() throws Exception {
		run();
		CountDownLatch released = new CountDownLatch(1);
		doAnswer(invocation -> released.await(10, TimeUnit.SECONDS)).when(mockOAuth)
				.revokeWithAccessToken("consented");
		long began = System.nanoTime();
		try {
			// call under test
			int ended = launcher.endAll(Duration.ofMillis(200));

			assertEquals(1, ended);
			assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(5), "endAll waited past its timeout");
		} finally {
			released.countDown();
		}
	}

	@Test
	public void testEndAllWithNoRuns() {
		// call under test
		assertEquals(0, launcher.endAll(Duration.ofSeconds(1)));

		verifyNoInteractions(mockOAuth);
	}

	private Consent start() {
		// the launcher reads the discovery document once, so a second stub would go unused
		if (!discoveryStubbed) {
			when(mockOAuth.authorizationEndpoint()).thenReturn(CONSENT_PAGE);
			discoveryStubbed = true;
		}
		return launcher.start();
	}

	private RunStarted run() {
		Consent consent = start();
		when(mockOAuth.exchangeCode("the-code", REDIRECT_URI)).thenReturn(tokens("consented", "refresh-1"));
		when(mockApi.getMyProfile("consented")).thenReturn(RESEARCHER);
		return launcher.complete("the-code", consent.state(), consent.browserSecret());
	}

	private Tokens tokens(String accessToken, String refreshToken) {
		return new Tokens(accessToken, refreshToken, clock.instant().plus(TOKEN_LIFE));
	}

	private S3Key key(Duration life) {
		return new S3Key("SYN2-" + clock.instant(), "secret", clock.instant().plus(life));
	}

	private static Map<String, String> query(URI uri) {
		Map<String, String> params = new HashMap<>();
		for (String pair : uri.getRawQuery().split("&")) {
			int equals = pair.indexOf('=');
			params.put(pair.substring(0, equals), URLDecoder.decode(pair.substring(equals + 1), UTF_8));
		}
		return params;
	}
}
