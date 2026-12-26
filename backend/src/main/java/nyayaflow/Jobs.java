package nyayaflow;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/** Background work, queued in Postgres so it survives a restart. */
@Configuration
public class Jobs {
    @Bean
    OneTimeTask<Void> readDocument(@Lazy Documents documents) {
        return Tasks.oneTime("read-document")
            .onFailure(new FailureHandler.OnFailureRetryLater<>(Duration.ofSeconds(30)))
            .execute((task, _) -> documents.readText(UUID.fromString(task.getId())));
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    Scheduler scheduler(DataSource db, OneTimeTask<Void> readDocument, @Lazy Handoff handoff, @Lazy Argue argue, org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer migrated) {
        var importAnswers = Tasks.recurring("import-answers", FixedDelay.ofSeconds(3)).execute((_, _) -> { handoff.importReady(); argue.importReady(); });
        return Scheduler.create(db, readDocument).startTasks(importAnswers).threads(4).pollingInterval(Duration.ofSeconds(1)).build();
    }

    @Component
    static class Queue {
        private final Scheduler scheduler;
        private final OneTimeTask<Void> task;
        Queue(Scheduler scheduler, OneTimeTask<Void> task) { this.scheduler = scheduler; this.task = task; }
        void read(UUID documentId) { scheduler.schedule(task.instance(documentId.toString()), Instant.now()); }
    }
}
