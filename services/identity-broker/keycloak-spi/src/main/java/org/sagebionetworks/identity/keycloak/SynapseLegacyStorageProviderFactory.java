package org.sagebionetworks.identity.keycloak;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.keycloak.component.ComponentModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.storage.UserStorageProviderFactory;
import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.migration.LegacyUserMigrator;
import org.sagebionetworks.identity.synapse.HttpSynapseClient;

/**
 * Registers the {@code synapse-legacy} user-storage provider.
 * <p>
 * Settings come from the Keycloak container's environment:
 * {@code BROKER_SYNAPSE_REPO_URL}, {@code BROKER_SYNAPSE_AUTH_URL} (optional,
 * derived from the repo URL), {@code BROKER_URL} and
 * {@code BROKER_ADMIN_PASSWORD} (the broker admin API, which records the
 * {@code MIGRATED} audit rows; without BROKER_URL they are only logged). A
 * value set in the component's configuration overrides the environment.
 */
public class SynapseLegacyStorageProviderFactory implements UserStorageProviderFactory<SynapseLegacyStorageProvider> {

	public static final String PROVIDER_ID = "synapse-legacy";

	public static final String SYNAPSE_REPO_URL = "synapseRepoUrl";
	public static final String SYNAPSE_AUTH_URL = "synapseAuthUrl";
	public static final String BROKER_URL = "brokerUrl";
	public static final String BROKER_ADMIN_PASSWORD = "brokerAdminPassword";

	/** Component setting to environment variable. */
	static final Map<String, String> ENV = Map.of(
			SYNAPSE_REPO_URL, "BROKER_SYNAPSE_REPO_URL",
			SYNAPSE_AUTH_URL, "BROKER_SYNAPSE_AUTH_URL",
			BROKER_URL, "BROKER_URL",
			BROKER_ADMIN_PASSWORD, "BROKER_ADMIN_PASSWORD");

	private final Function<String, String> environment;

	public SynapseLegacyStorageProviderFactory() {
		this(System::getenv);
	}

	SynapseLegacyStorageProviderFactory(Function<String, String> environment) {
		this.environment = environment;
	}

	/** The component's value when set, else the environment variable. */
	String setting(ComponentModel model, String name) {
		String v = blankToNull(model.get(name));
		return v != null ? v : blankToNull(environment.apply(ENV.get(name)));
	}

	private final JsonHttp http = new JsonHttp();

	@Override
	public String getId() {
		return PROVIDER_ID;
	}

	@Override
	public String getHelpText() {
		return "Migrates legacy Synapse password users on their first sign-in (like Cognito's user-migration trigger).";
	}

	@Override
	public List<ProviderConfigProperty> getConfigProperties() {
		return ProviderConfigurationBuilder.create()
				.property().name(SYNAPSE_REPO_URL).label("Synapse repo URL")
				.helpText("Default: env BROKER_SYNAPSE_REPO_URL, e.g. http://backend:8080/services-repository-develop-SNAPSHOT/repo/v1")
				.type(ProviderConfigProperty.STRING_TYPE).add()
				.property().name(SYNAPSE_AUTH_URL).label("Synapse auth URL")
				.helpText("Default: env BROKER_SYNAPSE_AUTH_URL, else derived from the repo URL")
				.type(ProviderConfigProperty.STRING_TYPE).add()
				.property().name(BROKER_URL).label("Identity broker URL (optional)")
				.helpText("Default: env BROKER_URL. Records MIGRATED audit rows; unset: log only")
				.type(ProviderConfigProperty.STRING_TYPE).add()
				.property().name(BROKER_ADMIN_PASSWORD).label("Identity broker admin password")
				.helpText("Default: env BROKER_ADMIN_PASSWORD")
				.type(ProviderConfigProperty.PASSWORD).secret(true).add()
				.build();
	}

	@Override
	public SynapseLegacyStorageProvider create(KeycloakSession session, ComponentModel model) {
		String repoUrl = setting(model, SYNAPSE_REPO_URL);
		if (repoUrl == null) {
			throw new IllegalStateException("synapse-legacy needs BROKER_SYNAPSE_REPO_URL");
		}
		LegacyUserMigrator migrator = new LegacyUserMigrator(
				new HttpSynapseClient(http, repoUrl, setting(model, SYNAPSE_AUTH_URL), null));
		String brokerUrl = setting(model, BROKER_URL);
		BrokerAdminClient broker = brokerUrl == null ? null
				: new BrokerAdminClient(http, brokerUrl, setting(model, BROKER_ADMIN_PASSWORD));
		return new SynapseLegacyStorageProvider(session, model, migrator, broker, new KeycloakVerificationEmail(session));
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s;
	}
}
