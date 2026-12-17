package com.readict.review.api;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import com.readict.identity.api.AuthController;
import com.readict.identity.domain.ReadictPrincipal;
import com.readict.review.application.FavoriteReviewLifecycle;
import com.readict.review.application.GroupCommandService;
import com.readict.review.application.GroupStartService;
import com.readict.review.application.ReviewAnswers;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor;
import com.readict.review.application.ReviewCommandExecutor.Confirmed;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewConfirmation;
import com.readict.review.application.ReviewExerciseService;
import com.readict.review.application.ReviewGroups;
import com.readict.review.application.ReviewMaterialResolver;
import com.readict.review.application.ReviewViews;
import com.readict.shared.web.ApiProblem;
import com.readict.shared.web.Problems;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/review")
public class ReviewController {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(ReviewController.class);
    private final FavoriteReviewLifecycle schema;
    private final ReviewViews views;
    private final ReviewCommandExecutor commands;
    private final ReviewAnswers answers;
    private final GroupCommandService groupCommands;
    private final GroupStartService starts;
    private final ReviewGroups groups;
    private final ReviewExerciseService exercises;
    private final ReviewMaterialResolver materials;

    public ReviewController(FavoriteReviewLifecycle schema, ReviewViews views, ReviewCommandExecutor commands,
                            ReviewAnswers answers, GroupCommandService groupCommands, GroupStartService starts,
                            ReviewGroups groups, ReviewExerciseService exercises, ReviewMaterialResolver materials) {
        this.schema = schema;
        this.views = views;
        this.commands = commands;
        this.answers = answers;
        this.groupCommands = groupCommands;
        this.starts = starts;
        this.groups = groups;
        this.exercises = exercises;
        this.materials = materials;
    }

    public record Confirmation(UUID requestId, String operation, String result, String confirmedAt, String userVersion,
                               UUID groupId, UUID taskId, UUID exerciseId, UUID eventId, String groupSeq,
                               String formalResult, Boolean taskCompleted) {
        static Confirmation from(ReviewConfirmation value) {
            var facts = value.facts();
            var formal = facts.formal();
            return new Confirmation(value.requestId(), value.operation().name(), facts.outcome().name(),
                    ReviewViews.timestamp(value.confirmedAt()), Long.toString(value.userVersion()), facts.groupId(),
                    facts.taskId(), facts.exerciseId(), formal == null ? null : formal.eventId(),
                    formal == null ? null : Long.toString(formal.groupSeq()), formal == null ? null : formal.result().name(),
                    formal == null ? null : formal.taskCompleted());
        }
    }

    public record CommandResponse(Confirmation confirmation, boolean replayed, Object current, boolean currentUnavailable) {}
    public record ScanResponse(Confirmation confirmation, String result, String nextAction, UUID scanToken) {}
    public record RequestStatus(String status, Confirmation confirmation) {}

    @GetMapping("/home")
    public ResponseEntity<?> home(Authentication auth, @RequestParam(defaultValue = "") String sourceKeys) {
        return ok(views.home(principal(auth), sourceKeys));
    }

    @GetMapping("/preferences")
    public ResponseEntity<?> preferences(Authentication auth) {
        return ok(views.preferences(principal(auth)));
    }

    @PutMapping(path = "/preferences", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> savePreferences(Authentication auth, @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody String body) {
        var user = principal(auth);
        var request = ReviewRequest.decode(key, Operation.PUT_PREFERENCES, null, body);
        return respond(views.updatePreferences(user, request.command()), () -> views.preferences(user), user);
    }

    @PostMapping(path = "/groups/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> start(Authentication auth, @RequestHeader("Idempotency-Key") String key,
                                   @RequestBody String body) {
        var user = principal(auth);
        var request = ReviewRequest.decode(key, Operation.START, null, body);
        var result = starts.start(user, request.command(), request.scanToken(), materials.probe(), true);
        if (result instanceof GroupStartService.ScanMore scan) {
            return ok(new ScanResponse(null, "SCAN_MORE", "CONTINUE_SCAN", scan.token()));
        }
        return respond(((GroupStartService.Resolved) result).result(), null, user);
    }

    @GetMapping("/groups/{id}")
    public ResponseEntity<?> group(Authentication auth, @PathVariable String id) {
        return ok(views.group(principal(auth), ReviewRequest.uuid(id)));
    }

    @PostMapping(path = "/groups/{id}/{action:pause|resume|retry|select|publish}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> groupCommand(Authentication auth, @PathVariable String id, @PathVariable String action,
                                          @RequestHeader("Idempotency-Key") String key, @RequestBody String body) {
        var user = principal(auth);
        var operation = Operation.valueOf(action.toUpperCase(Locale.ROOT));
        var command = ReviewRequest.decode(key, operation, ReviewRequest.uuid(id), body).command();
        var result = switch (operation) {
            case PAUSE, RESUME -> groupCommands.changePause(user, command);
            case RETRY -> groups.retry(user, command);
            case SELECT -> groups.select(user, command);
            case PUBLISH -> exercises.publish(user, command);
            default -> throw new IllegalStateException("Unexpected group action");
        };
        return respond(result, null, user);
    }

    @PostMapping(path = "/exercises/{id}/{action:reveal|correct|reopen|submit}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> exerciseCommand(Authentication auth, @PathVariable String id, @PathVariable String action,
                                             @RequestHeader("Idempotency-Key") String key, @RequestBody String body) {
        var user = principal(auth);
        var operation = Operation.valueOf(action.toUpperCase(Locale.ROOT));
        var command = ReviewRequest.decode(key, operation, ReviewRequest.uuid(id), body).command();
        return respond(answers.execute(user, command), null, user);
    }

    @GetMapping("/requests/{id}")
    public ResponseEntity<?> request(Authentication auth, @PathVariable String id) {
        return switch (commands.lookup(principal(auth), ReviewRequest.uuid(id))) {
            case ReviewCommandExecutor.Found found -> ok(new RequestStatus("CONFIRMED", Confirmation.from(found.original())));
            case ReviewCommandExecutor.NotFoundYet ignored -> ok(new RequestStatus("NOT_FOUND_YET", null));
            case ReviewCommandExecutor.Unknown ignored -> throw unknown();
        };
    }

    @ExceptionHandler(ApiProblem.class)
    public ResponseEntity<ProblemDetail> problem(ApiProblem problem, HttpServletRequest request) {
        String code = problem.code();
        int status = problem.status();
        if ("REVIEW_MATERIAL_RETRY_REQUIRED".equals(code)) code = "REVIEW_PREPARATION_UNAVAILABLE";
        if ("REVIEW_RECONCILE_REQUIRED".equals(code)) status = 503;
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (problem.retryAfter() > 0) response.header("Retry-After", Integer.toString(problem.retryAfter()));
        return response.body(Problems.create(request, status, code, problem.getMessage(), status >= 500 || status == 429));
    }

    private ReadictPrincipal principal(Authentication auth) {
        var user = AuthController.principal(auth);
        if (!schema.reviewSchemaReady()) throw new ApiProblem(503, "SYSTEM_NOT_READY", "复习服务暂未就绪");
        return user;
    }

    private ResponseEntity<?> respond(ExecutionResult result, Supplier<?> read, ReadictPrincipal user) {
        if (!(result instanceof Confirmed confirmed)) throw unknown();
        var confirmation = Confirmation.from(confirmed.original());
        if (read == null && confirmation.groupId() != null) read = () -> views.group(user, confirmation.groupId());
        Object current = null;
        boolean unavailable = false;
        if (read != null) {
            try {
                current = read.get();
            } catch (RuntimeException failure) {
                unavailable = true;
                LOG.warn("Review confirmation available, current view failed operation={} reason={}",
                        confirmation.operation(), failure.getClass().getSimpleName());
            }
        }
        return ok(new CommandResponse(confirmation, confirmed.replayed(), current, unavailable));
    }

    private static ApiProblem unknown() {
        return new ApiProblem(503, "REVIEW_RECONCILE_REQUIRED", "暂未确认结果，请核对原请求");
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
