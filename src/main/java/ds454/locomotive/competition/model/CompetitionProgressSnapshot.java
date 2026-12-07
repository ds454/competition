package ds454.locomotive.competition.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import lombok.Getter;

@Getter
public class CompetitionProgressSnapshot {

    // Sorted by rank
    private List<UserCompetitionProgress> progress = new ArrayList<>();

    protected CompetitionProgressSnapshot() {
    }

    public CompetitionProgressSnapshot(Collection<UserCompetitionProgress> partialProgress) throws IllegalArgumentException {
        if (partialProgress.size() < 2) {
            throw new IllegalArgumentException("There must be at least two people in a competition");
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

        // We know the person in first has the first place rank, and that there are at least two people in the competition.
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