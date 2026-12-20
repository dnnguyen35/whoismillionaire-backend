package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.QuestionReportResponse;
import com.whoisthegambleking.backend.mapper.QuestionReportMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

/** Keeps submission, current authorization and safe owner mapping in one transaction. */
@Service
public class QuestionReportSubmissionService {
    private final QuestionReportService submissions;
    private final QuestionReportMapper mapper;

    public QuestionReportSubmissionService(QuestionReportService submissions, QuestionReportMapper mapper) {
        this.submissions = submissions;
        this.mapper = mapper;
    }

    @Transactional
    public Result submit(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number, String description) {
        var result = submissions.submit(principal, sessionId, requestId, number, description);
        return new Result(mapper.toOwner(result.report()), result.created());
    }

    /** Internal metadata selects HTTP status; only report is serialized in the response body. */
    public record Result(QuestionReportResponse report, boolean created) {}
}
