package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.repository.projection.AdminStatisticsSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Caller authorizes, owns the transaction and flushes pending JPA writes before this scalar read. */
@Repository
public class AdminStatisticsRepository {
    private final JdbcTemplate jdbc;

    public AdminStatisticsRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<AdminStatisticsSnapshot> aggregate(UUID ruleSetId, Instant periodStart, Instant periodEnd) {
        if ((periodStart == null) != (periodEnd == null)
                || (periodStart != null && !periodStart.isBefore(periodEnd))) {
            throw new IllegalArgumentException("Statistics require paired increasing time bounds or neither bound");
        }
        var parameters = new ArrayList<Object>();
        String scope = "";
        if (ruleSetId != null) { scope = " and rule_set_id = ?"; parameters.add(ruleSetId); }
        String window = "";
        if (periodStart != null) {
            window = " where event_at >= ? and event_at < ?";
            parameters.add(periodStart.atOffset(ZoneOffset.UTC));
            parameters.add(periodEnd.atOffset(ZoneOffset.UTC));
        }
        String sql = """
                with scoped_sessions as (
                    select id, timer_enabled, created_at, finished_at, phase, result
                    from game_sessions where mode = 'CHALLENGE'
                """ + scope + """
                ), events as (
                    select timer_enabled, 'SESSION_CREATED' as metric, created_at as event_at from scoped_sessions
                    union all
                    select timer_enabled, 'SESSION_' || result, finished_at from scoped_sessions where phase = 'FINISHED'
                    union all
                    select s.timer_enabled, 'ANSWER_' || a.outcome, a.answered_at
                    from game_answers a join scoped_sessions s on s.id = a.session_id
                    union all
                    select s.timer_enabled, 'FIFTY_FIFTY', u.used_at
                    from game_fifty_fifty_uses u join scoped_sessions s on s.id = u.session_id
                    union all
                    select s.timer_enabled, 'ASK_AUDIENCE', u.used_at
                    from game_audience_uses u join scoped_sessions s on s.id = u.session_id
                    union all
                    select s.timer_enabled, 'PHONE_A_FRIEND', u.used_at
                    from game_phone_friend_uses u join scoped_sessions s on s.id = u.session_id
                    union all
                    select s.timer_enabled, 'ASK_EXPERTS', u.used_at
                    from game_expert_panel_uses u join scoped_sessions s on s.id = u.session_id
                    union all
                    select s.timer_enabled, 'REPORT_CREATED', r.created_at
                    from question_reports r join scoped_sessions s on s.id = r.session_id
                    union all
                    select s.timer_enabled, 'REPORT_' || r.status, r.reviewed_at
                    from question_reports r join scoped_sessions s on s.id = r.session_id
                    where r.status in ('RESOLVED', 'DISMISSED') and r.reviewed_at is not null
                ), window_events as (select timer_enabled, metric from events
                """ + window + """
                ), totals as (
                    select timer_enabled,
                        sum(case when metric = 'SESSION_CREATED' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_created,
                        sum(case when metric = 'SESSION_WON' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_won,
                        sum(case when metric = 'SESSION_LOST' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_lost,
                        sum(case when metric = 'SESSION_STOPPED' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_stopped,
                        sum(case when metric = 'SESSION_ABANDONED' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_abandoned,
                        sum(case when metric = 'SESSION_INACTIVITY' then cast(1 as bigint) else cast(0 as bigint) end) as sessions_inactivity,
                        sum(case when metric = 'ANSWER_CORRECT' then cast(1 as bigint) else cast(0 as bigint) end) as answers_correct,
                        sum(case when metric = 'ANSWER_WRONG' then cast(1 as bigint) else cast(0 as bigint) end) as answers_wrong,
                        sum(case when metric = 'ANSWER_TIMEOUT' then cast(1 as bigint) else cast(0 as bigint) end) as answers_timeout,
                        sum(case when metric = 'FIFTY_FIFTY' then cast(1 as bigint) else cast(0 as bigint) end) as lifelines_fifty_fifty,
                        sum(case when metric = 'ASK_AUDIENCE' then cast(1 as bigint) else cast(0 as bigint) end) as lifelines_ask_audience,
                        sum(case when metric = 'PHONE_A_FRIEND' then cast(1 as bigint) else cast(0 as bigint) end) as lifelines_phone_a_friend,
                        sum(case when metric = 'ASK_EXPERTS' then cast(1 as bigint) else cast(0 as bigint) end) as lifelines_ask_experts,
                        sum(case when metric = 'REPORT_CREATED' then cast(1 as bigint) else cast(0 as bigint) end) as reports_created,
                        sum(case when metric = 'REPORT_RESOLVED' then cast(1 as bigint) else cast(0 as bigint) end) as reports_resolved,
                        sum(case when metric = 'REPORT_DISMISSED' then cast(1 as bigint) else cast(0 as bigint) end) as reports_dismissed
                    from window_events group by timer_enabled
                ), timings as (select true as timer_enabled union all select false)
                select t.timer_enabled,
                    coalesce(a.sessions_created, 0) as sessions_created,
                    coalesce(a.sessions_won, 0) + coalesce(a.sessions_lost, 0) + coalesce(a.sessions_stopped, 0) + coalesce(a.sessions_abandoned, 0) + coalesce(a.sessions_inactivity, 0) as sessions_finished,
                    coalesce(a.sessions_won, 0) as sessions_won,
                    coalesce(a.sessions_lost, 0) as sessions_lost,
                    coalesce(a.sessions_stopped, 0) as sessions_stopped,
                    coalesce(a.sessions_abandoned, 0) as sessions_abandoned,
                    coalesce(a.sessions_inactivity, 0) as sessions_inactivity,
                    coalesce(a.answers_correct, 0) + coalesce(a.answers_wrong, 0) + coalesce(a.answers_timeout, 0) as answers_total,
                    coalesce(a.answers_correct, 0) as answers_correct,
                    coalesce(a.answers_wrong, 0) as answers_wrong,
                    coalesce(a.answers_timeout, 0) as answers_timeout,
                    coalesce(a.lifelines_fifty_fifty, 0) + coalesce(a.lifelines_ask_audience, 0) + coalesce(a.lifelines_phone_a_friend, 0) + coalesce(a.lifelines_ask_experts, 0) as lifelines_total,
                    coalesce(a.lifelines_fifty_fifty, 0) as lifelines_fifty_fifty,
                    coalesce(a.lifelines_ask_audience, 0) as lifelines_ask_audience,
                    coalesce(a.lifelines_phone_a_friend, 0) as lifelines_phone_a_friend,
                    coalesce(a.lifelines_ask_experts, 0) as lifelines_ask_experts,
                    coalesce(a.reports_created, 0) as reports_created,
                    coalesce(a.reports_resolved, 0) + coalesce(a.reports_dismissed, 0) as reports_reviewed,
                    coalesce(a.reports_resolved, 0) as reports_resolved,
                    coalesce(a.reports_dismissed, 0) as reports_dismissed
                from timings t left join totals a on a.timer_enabled = t.timer_enabled
                order by t.timer_enabled desc
                """;
        return jdbc.query(sql, statement -> {
            for (int i = 0; i < parameters.size(); i++) statement.setObject(i + 1, parameters.get(i));
        }, (rows, rowNumber) -> new AdminStatisticsSnapshot(rows.getBoolean("timer_enabled"),
                rows.getLong("sessions_created"), rows.getLong("sessions_finished"), rows.getLong("sessions_won"),
                rows.getLong("sessions_lost"), rows.getLong("sessions_stopped"), rows.getLong("sessions_abandoned"),
                rows.getLong("sessions_inactivity"), rows.getLong("answers_total"), rows.getLong("answers_correct"),
                rows.getLong("answers_wrong"), rows.getLong("answers_timeout"), rows.getLong("lifelines_total"),
                rows.getLong("lifelines_fifty_fifty"), rows.getLong("lifelines_ask_audience"), rows.getLong("lifelines_phone_a_friend"),
                rows.getLong("lifelines_ask_experts"), rows.getLong("reports_created"), rows.getLong("reports_reviewed"),
                rows.getLong("reports_resolved"), rows.getLong("reports_dismissed")));
    }
}
