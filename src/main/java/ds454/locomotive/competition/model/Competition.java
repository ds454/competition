package ds454.locomotive.competition.model;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import ds454.locomotive.generated.grpc.competition.CompetitionState;
import lombok.Getter;
import lombok.Setter;

@Getter
@Document(collection = "competitions")
public class Competition implements Comparable<Competition> {

    @Id
    private UUID uuid;

    @Setter
    private String name;

    @Indexed
    private CompetitionState state;
    private String cancellationReason;

    private String gameId;
    private String gameName;
    private User host;
    private Long creationTime;
    private Long startTime;
    private Long endTime;

    private Set<CompetitionInvitation> invitations = new HashSet<>();
    private Set<User> competitors = new HashSet<>();

    private Set<GameAchievement> winConditions = new HashSet<>();

    private CompetitionProgressSnapshot snapshot;

    private RefreshLock lock;

    protected Competition() {
    }

    public Competition(
            String name,
            String gameId,
            String gameName,
            User host,
            Long startTime,
            Long endTime,
            Set<GameAchievement> winConditions) {

        var now = Instant.now().getEpochSecond();

        this.uuid = UUID.randomUUID();
        this.name = name;
        this.gameId = gameId;
        this.gameName = gameName;
        this.host = host;
        this.creationTime = now;
        this.startTime = startTime;
        this.endTime = endTime;

        // The host also participates in the competition
        competitors.add(host);

        // If the start time is in the past, the competition is running. Otherwise, it
        // hasn't started yet.
        this.state = startTime < now ? CompetitionState.RUNNING : CompetitionState.NOT_STARTED;
        this.cancellationReason = null;

        this.winConditions.addAll(winConditions);
        
        // Nobody has any progress yet, so start everyone at zero. The first refresh fills it in.
        this.snapshot = CompetitionProgressSnapshot.BuildEmpty(competitors, this.winConditions);

        // The competition has never been updated, so we make the lock available for
        // anyone.
        this.lock = new RefreshLock("", 0L);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Competition other && Objects.equals(uuid, other.uuid);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(uuid);
    }

    // Display order. Only uses fields every competition has set, and that the short
    // competition projection loads.
    // 1. State: FINALIZING, RUNNING, NOT_STARTED, FINISHED, CANCELLED
    // 2. Time, depending on state (see timeKey):
    //    - NOT_STARTED: soonest start time first
    //    - RUNNING: soonest end time first
    //    - Everything else: most recent end time first
    // 3. Name, alphabetically, ignoring case
    // 4. Id, so only the same competition compares as equal (consistent with equals)
    private static final Comparator<Competition> DISPLAY_ORDER = Comparator
            .comparingInt((Competition c) -> stateRank(c.getState()))
            .thenComparingLong(Competition::timeKey)
            .thenComparing(Competition::getName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Competition::getUuid);

    // Sort key for step 2, smaller first. Only compared between competitions in the
    // same state, so each state can use its own time.
    private static long timeKey(Competition c) {
        return switch (c.getState()) {
            case NOT_STARTED -> c.getStartTime();
            case RUNNING -> c.getEndTime();
            // Negated so the most recent end time comes first
            default -> -c.getEndTime();
        };
    }

    private static int stateRank(CompetitionState state) {
        return switch (state) {
            case FINALIZING -> 0;
            case RUNNING -> 1;
            case NOT_STARTED -> 2;
            case FINISHED -> 3;
            case CANCELLED -> 4;
            // Proto's placeholder for a value this build doesn't know about
            case UNRECOGNIZED -> 5;
        };
    }

    // Safe for short competition objects
    @Override
    public int compareTo(Competition o) {
        return DISPLAY_ORDER.compare(this, o);
    }
}