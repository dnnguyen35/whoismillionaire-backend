package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.repository.projection.LeaderboardEntrySnapshot;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Caller authorizes and owns the transaction. One SQL read keeps ranked rows and totals together. */
@Repository
public class LeaderboardRepository {
    private final JdbcTemplate jdbc;

    public LeaderboardRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Page<LeaderboardEntrySnapshot> findPage(UUID ruleSetId, boolean timerEnabled,
            Instant periodStart, Instant periodEnd, int page, int size) {
        if (ruleSetId == null || page < 0 || page > 10000 || size < 1 || size > 100
                || (periodStart == null) != (periodEnd == null)
                || (periodStart != null && !periodStart.isBefore(periodEnd))) {
            throw new IllegalArgumentException("Leaderboard requires a rule, valid paired time bounds, page 0 to 10000 and size 1 to 100");
        }
        String window = periodStart == null ? "" : " and s.finished_at >= ? and s.finished_at < ?";
        String sql = """
                with eligible as (
                    select s.id as session_id, s.player_id, p.nickname, p.avatar_code, s.score, s.finished_at,
                        row_number() over (partition by s.player_id
                            order by s.score desc, s.finished_at asc, s.id asc) as player_run
                    from game_sessions s
                    join players p on p.id = s.player_id
                    join accounts a on a.id = p.account_id
                    where s.rule_set_id = ? and s.timer_enabled = ?
                        and s.mode = 'CHALLENGE' and s.phase = 'FINISHED'
                        and s.result in ('WON', 'LOST', 'STOPPED')
                        and a.status = 'ACTIVE' and a.role = 'PLAYER'
                """ + window + """
                ), ranked as (
                    select session_id, player_id, nickname, avatar_code, score, finished_at,
                        row_number() over (order by score desc, finished_at asc, session_id asc) as board_rank
                    from eligible where player_run = 1
                ), totals as (
                    select count(*) as total_elements from ranked
                ), page_rows as (
                    select * from ranked order by board_rank offset ? rows fetch next ? rows only
                )
                select t.total_elements, r.session_id, r.player_id, r.nickname, r.avatar_code,
                    r.score, r.finished_at, r.board_rank
                from totals t left join page_rows r on 1 = 1 order by r.board_rank
                """;
        return jdbc.query(sql, statement -> {
            statement.setObject(1, ruleSetId);
            statement.setBoolean(2, timerEnabled);
            int parameter = 3;
            if (periodStart != null) {
                statement.setObject(parameter++, periodStart.atOffset(ZoneOffset.UTC));
                statement.setObject(parameter++, periodEnd.atOffset(ZoneOffset.UTC));
            }
            statement.setInt(parameter++, page * size);
            statement.setInt(parameter, size);
        }, rows -> {
            var content = new ArrayList<LeaderboardEntrySnapshot>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total_elements");
                var sessionId = rows.getObject("session_id", UUID.class);
                // The aggregate supplies one sentinel row even when this page has no entries.
                if (sessionId == null) continue;
                content.add(new LeaderboardEntrySnapshot(sessionId, rows.getLong("board_rank"),
                        rows.getObject("player_id", UUID.class), rows.getString("nickname"),
                        AvatarCode.valueOf(rows.getString("avatar_code")), rows.getLong("score"),
                        rows.getObject("finished_at", OffsetDateTime.class).toInstant()));
            }
            return new PageImpl<>(content, PageRequest.of(page, size), total);
        });
    }
}
