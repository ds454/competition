package ds454.locomotive.competition.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import lombok.Getter;

@Getter
public class CompetitionProgressSnapshot {

    private Long timestamp;

    // Sorted by rank
    private List<UserCompetitionProgress> progress = new ArrayList<>();

    protected CompetitionProgressSnapshot() {
    }

    public CompetitionProgressSnapshot(Long timestamp, Collection<UserCompetitionProgress> userProgress) {
        this.timestamp = timestamp;
        rankProgress(userProgress);
    }

    public CompetitionProgressSnapshot(CompetitionProgressSnapshot other) {
        progress = new ArrayList<>(other.progress.size());
        for (UserCompetitionProgress fromOther : other.progress)
            progress.add(new UserCompetitionProgress(fromOther));
        this.timestamp = other.timestamp;
    }

    // Snapshot for a competition that hasn't been refreshed yet: every user has every win condition
    // not completed, so everyone ties at rank 1. The first refresh replaces it with real progress.
    public static CompetitionProgressSnapshot BuildEmpty(Collection<User> users, Collection<? extends Achievement> winConditions) {
        // var zeroProgress = new ArrayList<UserCompetitionProgress>(users.size());
        // for (User user : users) {
            // var notCompleted = new ArrayList<UserAchievement>(winConditions.size());
            // for (Achievement winCondition : winConditions)
                // notCompleted.add(new UserAchievement(winCondition, false, null));
// 
            // zeroProgress.add(new UserCompetitionProgress(user, notCompleted, null));
        // }
        var empty = new CompetitionProgressSnapshot(0L, new ArrayList<>());
        return empty;
    }

    // Copy without the given user. Everyone else keeps their stored rank and order,
    // so there can be a gap (e.g. no rank 1 if the user was first). The list may end
    // up empty. For competitions whose results shouldn't change any more.
    public CompetitionProgressSnapshot withoutUser(String userUuid) {
        var copy = new CompetitionProgressSnapshot();
        copy.timestamp = this.timestamp;
        for (UserCompetitionProgress entry : this.progress)
            if (!entry.getUser().getUuid().equals(userUuid))
                copy.progress.add(new UserCompetitionProgress(entry));
        return copy;
    }

    // Ranks users
    private void rankProgress(Collection<UserCompetitionProgress> partialProgress) {
        if (partialProgress.isEmpty()) {
            return;
            // throw new IllegalArgumentException("There must be at least one person in a competition");
        }

        progress = new ArrayList<>(partialProgress.size());

        // Copy the data so we own it
        for (UserCompetitionProgress fromArg : partialProgress)
            progress.add(new UserCompetitionProgress(fromArg));

        // If two or more people still tie, they all share the rank and the next lowest gets the next possible rank.
        // For example:
        // Three player competition: Two players have the same achievements and they unlocked their most recent one at the same time. They share the rank 1, and the third player gets rank 3.
        // Four player competition: If two players are tied with each other and another two players tie with each other, two players are in first, and two players are in third. 
        // Five player competition: Same as four player case, but the person in last is in fifth place unless they tie with the other two, then they are in third place.
        Collections.sort(progress);

        // We know the person in first has the first place rank, and that there is at least one person in the competition.
        progress.get(0).setRank(1);
        for (int i = 1; i < progress.size(); i++) {
            // Rank is i + 1 unless we are tied with the person before us
            var cursor = progress.get(i);
            if (progress.get(i - 1).compareTo(cursor) == 0)
                cursor.setRank(progress.get(i - 1).getRank());
            else
                cursor.setRank(i + 1);
        }
    }
}