package ds454.locomotive.competition.service;

import ds454.locomotive.competition.grpc.CompManagedChannel;
import ds454.locomotive.competition.model.Competition;
import ds454.locomotive.competition.model.CompetitionProgressSnapshot;
import ds454.locomotive.generated.grpc.SteamServiceGrpc;

public class CompetitionProgressRefresher {

    private static final SteamServiceGrpc.SteamServiceFutureStub steamServiceAsync = SteamServiceGrpc
            .newFutureStub(CompManagedChannel.ToSteamService.getManagedChannel());

    public static CompetitionProgressSnapshot getCompetitionProgressSnapshot(Competition competition) {
        return null;
    }

}
