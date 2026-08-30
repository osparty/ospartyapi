package net.osparty.api.web;

import java.time.Instant;
import java.util.List;
import net.osparty.api.model.AdReport;
import net.osparty.api.repository.AdReportRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Review outcomes that are not bans. Guarded by {@code InternalTokenFilter} via the
 * {@code /internal/} prefix; banning lives in {@link InternalBanController}.
 */
@RestController
@RequestMapping("/internal/reports")
public class InternalReportController {
	private final AdReportRepository reports;

	public InternalReportController(AdReportRepository reports) {
		this.reports = reports;
	}

	/**
	 * The pending review queue, newest first, for the moderation console. A trimmed view -- the reporter's
	 * hashed IP, session and the full ad snapshot stay in the row and off this list.
	 */
	@GetMapping("/pending")
	public List<PendingReport> pending(@RequestParam(defaultValue = "100") int limit) {
		int capped = Math.min(Math.max(limit, 1), 500);
		return reports.listPending(capped).stream().map(PendingReport::of).toList();
	}

	/** Marks a report reviewed with no action taken, so it stops looking unattended. */
	@PostMapping("/{id}/dismiss")
	public ResponseEntity<Void> dismiss(@PathVariable long id, @RequestBody DismissRequest request) {
		if (request == null || request.moderatorDiscordId() == null) {
			return ResponseEntity.badRequest().build();
		}
		boolean updated = reports.markReviewed(id, AdReport.STATUS_DISMISSED,
			request.moderatorDiscordId(), request.moderatorDiscordName(), null);
		// 404 lets the bot tell the moderator the report aged out of retention rather than
		// silently pretending the click did something.
		return updated ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
	}

	public record DismissRequest(String moderatorDiscordId, String moderatorDiscordName) {
	}

	/** One row of the review queue: enough to decide, without the reporter internals. */
	public record PendingReport(long id, Instant createdAt, String host, long hostAccountHash,
		String activity, String description, String reporterDescription, String world, String status) {
		static PendingReport of(AdReport report) {
			return new PendingReport(report.getId(), report.getCreatedAt(),
				report.getHostNameRaw() != null ? report.getHostNameRaw() : report.getHostName(),
				report.getHostAccountHash() == null ? 0 : report.getHostAccountHash(),
				report.getActivity(), report.getDescription(), report.getReporterDescription(),
				report.getWorld(), report.getStatus());
		}
	}
}
