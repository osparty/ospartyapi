package net.osparty.api.web;

import static org.assertj.core.api.Assertions.assertThat;

import net.osparty.api.model.AdReport;
import net.osparty.api.repository.InMemoryAdReportRepository;
import org.junit.jupiter.api.Test;

/** The review queue the console reads: only unreviewed reports, newest first, reviewed ones excluded. */
class InternalReportControllerTest {
	private final InMemoryAdReportRepository reports = new InMemoryAdReportRepository();
	private final InternalReportController controller = new InternalReportController(reports);

	@Test
	void thePendingQueueReturnsOnlyUnreviewedReportsNewestFirst() {
		long older = insert(AdReport.STATUS_PENDING, "HostA");
		long newer = insert(AdReport.STATUS_PENDING, "HostB");
		long banned = insert(AdReport.STATUS_BANNED, "HostC");

		var queue = controller.pending(100);

		assertThat(queue).extracting(InternalReportController.PendingReport::id)
			.containsExactly(newer, older);
		assertThat(queue).noneMatch(row -> row.id() == banned);
		assertThat(queue).allMatch(row -> AdReport.STATUS_PENDING.equals(row.status()));
	}

	@Test
	void theQueueIsTrimmedToTheRequestedLimit() {
		insert(AdReport.STATUS_PENDING, "A");
		insert(AdReport.STATUS_PENDING, "B");
		insert(AdReport.STATUS_PENDING, "C");

		assertThat(controller.pending(2)).hasSize(2);
	}

	private long insert(String status, String host) {
		AdReport report = new AdReport();
		report.setStatus(status);
		report.setHostNameRaw(host);
		report.setHostName(host.toLowerCase());
		report.setActivity("Chambers of Xeric");
		return reports.insert(report);
	}
}
