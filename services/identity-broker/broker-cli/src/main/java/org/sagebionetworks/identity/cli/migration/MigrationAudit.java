package org.sagebionetworks.identity.cli.migration;

import java.util.LinkedHashMap;
import java.util.Map;

import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;

/** The migration's rows in the broker's audit log ({@code POST /admin/audit}). A step that cannot write its row fails. */
public class MigrationAudit {

	private final BrokerAdminClient broker;

	public MigrationAudit(BrokerAdminClient broker) {
		this.broker = broker;
	}

	public void record(String event, String projectId, String outcome, String manifestSha256, String sessionArn) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("event", event);
		row.put("projectId", projectId);
		row.put("entityId", "syn" + projectId);
		row.put("outcome", outcome.length() > 255 ? outcome.substring(0, 255) : outcome);
		row.put("snapshotSha256", manifestSha256);
		row.put("sessionArn", sessionArn);
		JsonHttp.Response r = broker.appendAudit(row);
		if (!r.isSuccess()) {
			throw new IllegalStateException("The broker's audit log refused the " + event + " row: " + r.status() + " "
					+ r.body());
		}
	}
}
