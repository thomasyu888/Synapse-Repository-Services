package org.sagebionetworks.identity.broker.config;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.synapse.HttpSynapseClient;

/**
 * The broker's settings, all from environment variables (identity/CONTRACT.md,
 * "Broker configuration"). The AWS keys themselves are not read here: the AWS
 * SDK's default chain reads AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY (in the
 * sandbox) or the task role (in AWS).
 */
public record BrokerConfig(
		String issuer,
		String jwksUrl,
		String audience,
		Set<String> allowedClients,
		Set<String> serviceAccountClients,
		String webClientId,
		String sdkClientId,
		String authorizationEndpoint,
		String tokenEndpoint,
		String synapseRepoUrl,
		String synapseAuthUrl,
		String synapseFileUrl,
		String awsEndpoint,
		String s3PublicEndpoint,
		String region,
		String userDataRoleArn,
		String brokerPrincipalArn,
		Set<String> allowedBuckets,
		Set<String> allowedRoleArns,
		int sessionDurationSeconds,
		String dbUrl,
		String dbUser,
		String dbPassword,
		String adminPassword,
		Set<String> corsOrigins) {

	public static BrokerConfig fromEnvironment() {
		return fromMap(System.getenv());
	}

	public static BrokerConfig fromMap(Map<String, String> env) {
		Env e = new Env(env);
		String issuer = JsonHttp.trimTrailingSlash(e.required("BROKER_ISSUER"));
		String repoUrl = JsonHttp.trimTrailingSlash(e.required("BROKER_SYNAPSE_REPO_URL"));
		String roleArn = e.required("BROKER_USER_DATA_ROLE_ARN");
		return new BrokerConfig(
				issuer,
				e.get("BROKER_JWKS_URL", issuer + "/protocol/openid-connect/certs"),
				e.get("BROKER_AUDIENCE", "identity-broker"),
				e.set("BROKER_ALLOWED_CLIENTS", "identity-broker-web,identity-broker-sdk,pipeline-demo"),
				e.set("BROKER_SERVICE_ACCOUNT_CLIENTS", "pipeline-demo"),
				e.get("BROKER_WEB_CLIENT_ID", "identity-broker-web"),
				e.get("BROKER_SDK_CLIENT_ID", "identity-broker-sdk"),
				e.get("BROKER_AUTHORIZATION_ENDPOINT", issuer + "/protocol/openid-connect/auth"),
				e.get("BROKER_TOKEN_ENDPOINT", issuer + "/protocol/openid-connect/token"),
				repoUrl,
				e.get("BROKER_SYNAPSE_AUTH_URL", HttpSynapseClient.sibling(repoUrl, "auth")),
				e.get("BROKER_SYNAPSE_FILE_URL", HttpSynapseClient.sibling(repoUrl, "file")),
				e.get("BROKER_AWS_ENDPOINT", null),
				e.get("BROKER_S3_PUBLIC_ENDPOINT", null),
				e.get("AWS_REGION", "us-east-1"),
				roleArn,
				e.get("BROKER_PRINCIPAL_ARN", "arn:aws:iam::" + accountOf(roleArn) + ":user/identity-broker"),
				e.set("BROKER_ALLOWED_BUCKETS", "sandbox-user-signed-data"),
				e.set("BROKER_ALLOWED_ROLE_ARNS", ""),
				Integer.parseInt(e.get("BROKER_SESSION_DURATION_SECONDS", "3600")),
				e.required("BROKER_DB_URL"),
				e.get("BROKER_DB_USER", "identitybroker"),
				e.get("BROKER_DB_PASSWORD", ""),
				e.required("BROKER_ADMIN_PASSWORD"),
				e.set("BROKER_CORS_ORIGINS", "http://127.0.0.1:8888"));
	}

	/** The account id of an IAM ARN. */
	public static String accountOf(String arn) {
		String[] parts = arn.split(":");
		if (parts.length < 6 || !parts[0].equals("arn")) {
			throw new IllegalArgumentException("Not an ARN: " + arn);
		}
		return parts[4];
	}

	private record Env(Map<String, String> env) {

		String get(String name, String defaultValue) {
			String v = env.get(name);
			return v == null || v.isBlank() ? defaultValue : v.trim();
		}

		String required(String name) {
			String v = get(name, null);
			if (v == null) {
				throw new IllegalStateException("Environment variable " + name + " is required");
			}
			return v;
		}

		Set<String> set(String name, String defaultValue) {
			String v = get(name, defaultValue);
			Set<String> s = new LinkedHashSet<>();
			Arrays.stream(v.split(",")).map(String::trim).filter(x -> !x.isEmpty()).forEach(s::add);
			return Set.copyOf(s);
		}
	}
}
