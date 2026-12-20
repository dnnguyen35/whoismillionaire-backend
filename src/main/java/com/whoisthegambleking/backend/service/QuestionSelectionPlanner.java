package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

@Service
public class QuestionSelectionPlanner {
    public static final int MAX_CANDIDATES = 10000;
    public static final int MAX_INSPECTIONS = 100000;
    private final RandomGenerator random;

    public QuestionSelectionPlanner(RandomGenerator random) { this.random = Objects.requireNonNull(random); }

    public List<QuestionSelectionCandidate> select(List<QuestionSelectionCandidate> candidates, List<Integer> tierCounts,
                                                   int maxPerSubcategory) {
        int[] remaining = quotas(tierCounts);
        if (candidates == null || maxPerSubcategory < 1 || maxPerSubcategory > GameRuleValidationService.MAX_QUESTIONS) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (candidates.size() > MAX_CANDIDATES) throw new AppException(ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
        var pools = List.of(new ArrayList<QuestionSelectionCandidate>(), new ArrayList<QuestionSelectionCandidate>(),
                new ArrayList<QuestionSelectionCandidate>());
        for (var candidate : candidates) {
            validate(candidate);
            pools.get(candidate.tier() - 1).add(candidate);
        }
        for (int tier = 0; tier < pools.size(); tier++) {
            if (pools.get(tier).size() < remaining[tier]) throw new AppException(ErrorCode.INSUFFICIENT_QUESTIONS);
            Collections.shuffle(pools.get(tier), random);
        }
        var search = new Search(pools, remaining, maxPerSubcategory);
        if (!search.find(0, 0)) throw new AppException(ErrorCode.INSUFFICIENT_QUESTIONS);
        search.selected.sort(Comparator.comparingInt(QuestionSelectionCandidate::tier)
                .thenComparingInt(QuestionSelectionCandidate::difficulty));
        return List.copyOf(search.selected);
    }

    private int[] quotas(List<Integer> counts) {
        if (counts == null || counts.size() != 3) throw new AppException(ErrorCode.INVALID_REQUEST);
        var result = new int[3];
        int total = 0;
        for (int tier = 0; tier < result.length; tier++) {
            Integer count = counts.get(tier);
            if (count == null || count < 0 || count > GameRuleValidationService.MAX_QUESTIONS) {
                throw new AppException(ErrorCode.INVALID_REQUEST);
            }
            result[tier] = count;
            total += count;
        }
        if (total < 1 || total > GameRuleValidationService.MAX_QUESTIONS) throw new AppException(ErrorCode.INVALID_REQUEST);
        return result;
    }

    private void validate(QuestionSelectionCandidate candidate) {
        if (candidate == null || candidate.questionId() < 1 || candidate.versionId() == null || candidate.subcategoryId() < 1
                || candidate.conceptKey() == null || candidate.conceptKey().isBlank() || candidate.conceptKey().length() > 200
                || !validDifficulty(candidate.tier(), candidate.difficulty())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private boolean validDifficulty(int tier, int difficulty) {
        return tier == 1 && difficulty >= 1 && difficulty <= 3
                || tier == 2 && difficulty >= 4 && difficulty <= 6
                || tier == 3 && difficulty >= 7 && difficulty <= 10;
    }

    // All mutable search state is per invocation; no selected questions are cached.
    private static final class Search {
        private final List<ArrayList<QuestionSelectionCandidate>> pools;
        private final int[] remaining;
        private final int cap;
        private final Set<Long> questionIds = new HashSet<>();
        private final Set<UUID> versionIds = new HashSet<>();
        private final Set<String> concepts = new HashSet<>();
        private final Map<Long, Integer> subcategories = new HashMap<>();
        private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
        private int inspections;

        private Search(List<ArrayList<QuestionSelectionCandidate>> pools, int[] remaining, int cap) {
            this.pools = pools;
            this.remaining = remaining;
            this.cap = cap;
        }

        private boolean find(int tier, int start) {
            if (tier == pools.size()) return true;
            if (remaining[tier] == 0) return find(tier + 1, 0);
            var pool = pools.get(tier);
            // Increasing indices enumerate combinations once, not permutations.
            for (int index = start; index <= pool.size() - remaining[tier]; index++) {
                if (++inspections > MAX_INSPECTIONS) throw new AppException(ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
                var candidate = pool.get(index);
                int count = subcategories.getOrDefault(candidate.subcategoryId(), 0);
                if (questionIds.contains(candidate.questionId()) || versionIds.contains(candidate.versionId())
                        || concepts.contains(candidate.conceptKey()) || count >= cap) continue;
                selected.add(candidate);
                questionIds.add(candidate.questionId()); versionIds.add(candidate.versionId()); concepts.add(candidate.conceptKey());
                subcategories.put(candidate.subcategoryId(), count + 1);
                remaining[tier]--;
                if (find(tier, index + 1)) return true;
                remaining[tier]++;
                selected.removeLast();
                questionIds.remove(candidate.questionId()); versionIds.remove(candidate.versionId()); concepts.remove(candidate.conceptKey());
                if (count == 0) subcategories.remove(candidate.subcategoryId());
                else subcategories.put(candidate.subcategoryId(), count);
            }
            return false;
        }
    }
}
