package com.readict.review.application;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.application.GroupEligibility.Input;
import com.readict.review.application.GroupEligibility.Probe;
import com.readict.review.application.GroupEligibility.Proof;
import com.readict.review.application.ReviewCommandExecutor.Deferred;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Scope;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.group.GroupSchedule;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GroupStartService {
    private static final int PAGE_SIZE = 50;
    private static final int BUDGET = 200;
    private static final int MAX_SCANS = 128;
    private static final Duration SCAN_TTL = Duration.ofMinutes(5);

    private final ReviewRepository reviews;
    private final ReviewCommandExecutor commands;
    private final ReviewWriteCoordinator coordinator;
    private final DictionaryMapper dictionary;
    private final GroupEligibility eligibility;
    private final GroupTransactions groups;
    private final TransactionTemplate tx;
    private final Map<UUID, Scan> scans = new HashMap<>();

    public GroupStartService(ReviewRepository reviews, ReviewCommandExecutor commands, ReviewWriteCoordinator coordinator,
                             DictionaryMapper dictionary, GroupEligibility eligibility, GroupTransactions groups, TransactionTemplate tx) {
        this.reviews = reviews;
        this.commands = commands;
        this.coordinator = coordinator;
        this.dictionary = dictionary;
        this.eligibility = eligibility;
        this.groups = groups;
        this.tx = tx;
    }

    public sealed interface StartResult permits Resolved, ScanMore {}
    public record Resolved(ExecutionResult result) implements StartResult {}
    public record ScanMore(UUID token) implements StartResult {}

    private record CandidateProof(Input input, Proof proof) {}
    private record Scan(UUID userId, ReviewCommand command, Kind kind, Instant cutoff, Instant expiresAt,
                        long version, long activeVersion, ReviewRows.Candidate after,
                        List<CandidateProof> ready, boolean blockers) {}

    /** Probe calls run outside the coordinator. They must return bounded, safe evidence and may report uncertainty. */
    public StartResult start(ReadictPrincipal principal, ReviewCommand command, UUID token, Probe probe) {
        return start(principal, command, token, probe, false);
    }

    public StartResult start(ReadictPrincipal principal, ReviewCommand command, UUID token, Probe probe, boolean requireZone) {
        if (command.operation() != ReviewCommand.Operation.START) throw new IllegalArgumentException("Expected START");
        Kind kind = (Kind) command.body().get("kind");
        var begin = new ArrayList<Scan>(1);
        var initial = commands.execute(principal, command, scope -> {
            var existing = reviews.findActiveGroup(scope.userId(), kind);
            var reuse = reuseOrVerifyReplacement(existing, command);
            if (reuse != null) return reuse;
            if (!command.sourceKeys().isEmpty()) {
                var validKeys = reviews.sources(scope.userId()).stream().map(ReviewRows.Source::sourceKey)
                        .collect(java.util.stream.Collectors.toSet());
                if (!validKeys.containsAll(InitialSources.keys(command.sourceKeys()))) {
                    throw new ApiProblem(409, "REVIEW_SOURCE_UNAVAILABLE", "新词来源已变化，请重新选择书籍");
                }
            }
            if (requireZone && ReviewTime.zone(reviews.findUserState(scope.userId()).zoneId()) == null) {
                throw new ApiProblem(409, "REVIEW_ZONE_REQUIRED", "请先确认学习时区");
            }
            long activeVersion = dictionary.activeVersion();
            Instant now = coordinator.now();
            Scan scan;
            if (token == null) {
                if (scope.userVersion() != (long) command.body().get("expectedUserVersion")) throw stale();
                scan = new Scan(scope.userId(), command, kind, now, now.plus(SCAN_TTL), scope.userVersion(),
                        activeVersion, null, List.of(), false);
            } else {
                scan = take(token, scope.userId(), command, now);
                requireCurrent(scope, activeVersion, scan);
            }
            begin.add(scan);
            return new Deferred();
        });
        if (!(initial instanceof Deferred)) {
            discard(token, principal.userId(), command);
            return new Resolved(initial);
        }

        Scan scan = begin.getLast();
        if (kind == Kind.DUE && reviews.hasUnsortableDue(scan.userId())) throw reconcile();
        var ready = new ArrayList<>(scan.ready());
        var after = scan.after();
        boolean blockers = scan.blockers();
        long version = scan.version();
        int checked = 0;
        while (checked < BUDGET && ready.size() < GroupSchedule.MAX_MEMBERS) {
            var page = reviews.scanCandidates(InitialSources.keys(command.sourceKeys()), scan.userId(), kind,
                    scan.cutoff(), after, PAGE_SIZE);
            for (var candidate : page) {
                var input = inspect(scan, candidate);
                var proof = probe.verify(input);
                if (proof == null || !proof.actionable(input)) throw reconcile();
                if (proof.qualification().eligibility() == Eligibility.BLOCKED) {
                    if (command.replaceGroupId() == null) version = confirmBlock(principal, scan, version, input, proof);
                    blockers = true;
                } else {
                    ready.add(new CandidateProof(input, proof));
                }
                after = candidate;
                checked++;
                if (ready.size() == GroupSchedule.MAX_MEMBERS) break;
            }
            if (ready.size() == GroupSchedule.MAX_MEMBERS || page.size() < PAGE_SIZE) {
                return finish(principal, new Scan(scan.userId(), command, kind, scan.cutoff(), scan.expiresAt(),
                        version, scan.activeVersion(), after, List.copyOf(ready), blockers));
            }
        }
        if (command.replaceGroupId() == null && reviews.findActiveGroup(scan.userId(), kind) != null) {
            return finish(principal, new Scan(scan.userId(), command, kind, scan.cutoff(), scan.expiresAt(),
                    version, scan.activeVersion(), after, List.copyOf(ready), blockers));
        }
        var progress = new Scan(scan.userId(), command, kind, scan.cutoff(), scan.expiresAt(),
                version, scan.activeVersion(), after, List.copyOf(ready), blockers);
        var userState = reviews.findUserState(scan.userId());
        requireCurrent(new Scope(scan.userId(), userState == null ? 0 : userState.version()),
                dictionary.activeVersion(), progress);
        return new ScanMore(remember(progress, coordinator.now()));
    }

    private Input inspect(Scan scan, ReviewRows.Candidate candidate) {
        var input = eligibility.inspect(scan.userId(), candidate, scan.cutoff(), scan.activeVersion());
        if (input == null || input.obligation().kind() != scan.kind()
                || scan.kind() == Kind.DUE && !candidate.sortAt().equals(input.obligation().originalDueAt())) {
            throw reconcile();
        }
        return input;
    }

    private long confirmBlock(ReadictPrincipal principal, Scan scan, long version, Input expected, Proof proof) {
        return tx.execute(status -> coordinator.withUserLock(principal, locked -> {
            if (locked.startingVersion() != version || dictionary.lockActiveVersionForShare() != scan.activeVersion()) {
                throw stale();
            }
            verifyCandidate(scan, expected);
            var stored = eligibility.store(expected, proof, coordinator.now());
            return stored == expected.task() ? version : locked.advanceVersion();
        }));
    }

    private void verifyCandidate(Scan scan, Input expected) {
        var row = reviews.findFavoriteCandidate(scan.userId(), expected.candidate().favoriteId());
        if (row == null || !row.createdAt().equals(expected.candidate().createdAt())
                || !expected.equals(inspect(scan, expected.candidate()))) throw stale();
    }

    private StartResult finish(ReadictPrincipal principal, Scan scan) {
        var outcome = commands.execute(principal, scan.command(), scope -> {
            var existing = reviews.findActiveGroup(scope.userId(), scan.kind());
            var reuse = reuseOrVerifyReplacement(existing, scan.command());
            if (reuse != null) return reuse;
            requireCurrent(scope, dictionary.lockActiveVersionForShare(), scan);
            if (!scan.expiresAt().isAfter(coordinator.now())) throw expired();
            if (scan.ready().isEmpty()) {
                return terminal(scan.blockers() ? Outcome.BLOCKED_ONLY : Outcome.NO_DUE_WORK, null, false);
            }
            Instant now = coordinator.now();
            for (var candidate : scan.ready()) verifyCandidate(scan, candidate.input());
            if (existing != null) groups.closeForSourceSwitch(existing, scan.activeVersion(), now);
            UUID groupId = UUID.randomUUID();
            int size = scan.ready().size();
            reviews.insertGroup(new ReviewRows.Group(groupId, scope.userId(), scan.kind().name(), "ACTIVE",
                    size, 0, 0, size, null, null, 0, 1, null, null, null, now, now));
            if (!scan.command().sourceKeys().isEmpty()) {
                reviews.saveGroupSources(scope.userId(), groupId, scan.command().sourceKeys());
            }
            int position = 0;
            for (var candidate : scan.ready()) {
                var task = eligibility.store(candidate.input(), candidate.proof(), now);
                position++;
                reviews.insertMember(new ReviewRows.Member(groupId, task.id(), scope.userId(), task.favoriteId(),
                        position, position, null, "WAITING", true));
            }
            return terminal(Outcome.APPLIED, groupId, true);
        });
        return new Resolved(outcome);
    }

    private static void requireCurrent(Scope scope, long activeVersion, Scan scan) {
        if (scope.userVersion() != scan.version() || activeVersion != scan.activeVersion()) throw stale();
    }

    private Terminal reuseOrVerifyReplacement(ReviewRows.Group group, ReviewCommand command) {
        UUID replace = command.replaceGroupId();
        if (replace != null && (group == null || !replace.equals(group.id()))) throw stale();
        if (group == null) return null;
        if (command.sourceKeys().equals(reviews.groupSources(group.userId(), group.id()))) {
            return terminal(Outcome.REUSED_GROUP, group.id(), false);
        }
        if (replace != null) return null;
        throw new ApiProblem(409, "REVIEW_SCOPE_CONFLICT", "已有其他来源的新词组，请在学习页切换书籍");
    }

    private static Terminal terminal(Outcome outcome, UUID groupId, boolean changed) {
        return new Terminal(new ReviewConfirmation.Facts(outcome, groupId, null, null, null), changed);
    }

    private synchronized Scan take(UUID token, UUID userId, ReviewCommand command, Instant now) {
        var scan = scans.get(token);
        if (scan == null || !scan.userId().equals(userId)) throw expired();
        if (!scan.command().equals(command)) {
            throw new ApiProblem(409, "IDEMPOTENCY_KEY_REUSED", "续扫必须使用原请求");
        }
        scans.remove(token);
        if (!scan.expiresAt().isAfter(now)) throw expired();
        return scan;
    }

    private synchronized void discard(UUID token, UUID userId, ReviewCommand command) {
        if (token == null) return;
        var scan = scans.get(token);
        if (scan != null && scan.userId().equals(userId) && scan.command().equals(command)) scans.remove(token);
    }

    private synchronized UUID remember(Scan scan, Instant now) {
        scans.values().removeIf(old -> !old.expiresAt().isAfter(now)
                || old.userId().equals(scan.userId()) && old.kind() == scan.kind());
        if (!scan.expiresAt().isAfter(now)) throw expired();
        if (scans.size() >= MAX_SCANS) throw new ApiProblem(503, "REVIEW_SCAN_BUSY", "复习扫描繁忙，请稍后重试");
        UUID token = UUID.randomUUID();
        scans.put(token, scan);
        return token;
    }

    private static ApiProblem expired() {
        return new ApiProblem(409, "REVIEW_SCAN_EXPIRED", "复习扫描已过期，请核对后重新开始");
    }
}
