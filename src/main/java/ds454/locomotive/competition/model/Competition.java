package ds454.locomotive.competition.model;

import java.time.Instant;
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
public class Competition {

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

    private Long lastRefresh;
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
        this.lastRefresh = 0L;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Competition other && Objects.equals(uuid, other.uuid);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(uuid);
    }
}