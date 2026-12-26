package nyayaflow;

import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** An error whose message is safe and useful to show on screen. */
public class Problem extends RuntimeException {
    final HttpStatus status;

    public Problem(HttpStatus status, String message) { super(message); this.status = status; }
    public static Problem bad(String message) { return new Problem(HttpStatus.BAD_REQUEST, message); }
    public static Problem missing(String what) { return new Problem(HttpStatus.NOT_FOUND, what + " not found"); }
    public static Problem conflict(String message) { return new Problem(HttpStatus.CONFLICT, message); }

    @RestControllerAdvice
    static class Handler {
        @ExceptionHandler
        ResponseEntity<Map<String, String>> problem(Problem p) { return ResponseEntity.status(p.status).body(Map.of("error", p.getMessage())); }
        @ExceptionHandler
        ResponseEntity<Map<String, String>> tooBig(MaxUploadSizeExceededException e) { return problem(new Problem(HttpStatus.CONTENT_TOO_LARGE, "The file is larger than 20 MB")); }
        /** The database refuses changes to a case the judge has accepted or put on hold. Say so in words. */
        @ExceptionHandler
        ResponseEntity<Map<String, String>> held(org.springframework.jdbc.UncategorizedSQLException e) {
            String m = String.valueOf(e.getSQLException().getMessage());
            for (String state : java.util.List.of("ACCEPTED", "HEARING")) if (m.contains(state.equals("ACCEPTED") ? "the judge has accepted this case" : "this case is waiting for a hearing or evidence")) return problem(conflict(Argue.held(state)));
            throw e;
        }
        @ExceptionHandler
        ResponseEntity<Map<String, String>> duplicate(DuplicateKeyException e) { return problem(conflict("That already exists, or someone else just changed it. Reload and try again.")); }
    }
}
