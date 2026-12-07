package ds454.locomotive.competition.model;

import java.util.Objects;

import org.springframework.data.mongodb.core.index.Indexed;

import lombok.Getter;

@Getter
public abstract class Achievement {

    @Indexed
    private String achievementId;

    protected Achievement() {
    }

    public Achievement(String id) {
        this.achievementId = id;
    }

    // Since the following is true:
    // - Achievements will only be compared with achievements in the same game.
    // - Achievements in the same game must have unique achievement ids.
    // We can safely check if achievements are equal by comparing their ids.
    // Note that different games may have achievements with the same achievement id.
    @Override
    public boolean equals(Object o) {
        return o instanceof Achievement other && Objects.equals(achievementId, other.achievementId);
    }

    // Same reasoning as above.
    @Override
    public int hashCode() {
        return Objects.hashCode(achievementId);
    }
}
