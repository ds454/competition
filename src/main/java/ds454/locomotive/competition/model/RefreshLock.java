package ds454.locomotive.competition.model;

import org.springframework.data.mongodb.core.index.Indexed;

import lombok.Getter;

@Getter
public class RefreshLock {

    // Unique across all threads, randomly generated at acquisistion time.
    @Indexed
    private String threadId;

    // Time the lock was acquired in epoch seconds, for stealing locks from stalled threads and rate limiting new snapshots.
    private Long acquiredTime;

    protected RefreshLock() {
    }

    public RefreshLock(String threadId, Long acquiredTime) {
        this.threadId = threadId;
        this.acquiredTime = acquiredTime;
    }
}
