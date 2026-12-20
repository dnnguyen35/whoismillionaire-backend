package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.repository.projection.QuestionReportSnapshot;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.UUID;

/** Caller authorizes scope and flushes its pending JPA writes; one SQL read keeps page/count coherent. */
@Repository
public class QuestionReportQueryRepository {
    private final JdbcTemplate jdbc;

    public QuestionReportQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Page<QuestionReportSnapshot> findPage(UUID playerId, QuestionReportStatus status, UUID versionId, int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Page must be 0 to 10000 and size 1 to 100");
        }
        var parameters = new ArrayList<Object>();
        String where = " where 1 = 1";
        if (playerId != null) { where += " and player_id = ?"; parameters.add(playerId); }
        if (status != null) { where += " and status = ?"; parameters.add(status.name()); }
        if (versionId != null) { where += " and question_version_id = ?"; parameters.add(versionId); }
        parameters.add(page * size); parameters.add(size);
        String sql = "with filtered as (select * from question_reports" + where + """
                ), totals as (select count(*) as total_elements from filtered), page_rows as (
                    select * from filtered order by created_at desc, id desc offset ? rows fetch next ? rows only
                )
                select t.total_elements, r.id, r.player_id, r.session_id, r.question_number, r.question_version_id,
                    r.description, r.status, r.created_at, r.reviewed_at, r.revision
                from totals t left join page_rows r on 1 = 1 order by r.created_at desc, r.id desc
                """;
        return jdbc.query(sql, statement -> {
            for (int i = 0; i < parameters.size(); i++) statement.setObject(i + 1, parameters.get(i));
        }, rows -> {
            var content = new ArrayList<QuestionReportSnapshot>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total_elements");
                UUID id = rows.getObject("id", UUID.class);
                if (id == null) continue;
                var reviewed = rows.getObject("reviewed_at", OffsetDateTime.class);
                content.add(new QuestionReportSnapshot(id, rows.getObject("player_id", UUID.class), rows.getObject("session_id", UUID.class),
                        rows.getInt("question_number"), rows.getObject("question_version_id", UUID.class), rows.getString("description"),
                        QuestionReportStatus.valueOf(rows.getString("status")), rows.getObject("created_at", OffsetDateTime.class).toInstant(),
                        reviewed == null ? null : reviewed.toInstant(), rows.getLong("revision")));
            }
            return new PageImpl<>(content, PageRequest.of(page, size), total);
        });
    }
}
