package com.whoisthegambleking.backend.repository.projection;

/** Counts from one committed SQL statement; no identities, content or persistent counters. */
public record AdminStatisticsSnapshot(boolean timerEnabled, long sessionsCreated, long sessionsFinished,
        long sessionsWon, long sessionsLost, long sessionsStopped,
        long sessionsAbandoned, long sessionsInactivity, long answersTotal,
        long answersCorrect, long answersWrong, long answersTimeout,
        long lifelinesTotal, long lifelinesFiftyFifty, long lifelinesAskAudience,
        long lifelinesPhoneAFriend, long lifelinesAskExperts, long reportsCreated,
        long reportsReviewed, long reportsResolved, long reportsDismissed) {}
