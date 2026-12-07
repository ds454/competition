package ds454.locomotive.competition.grpc;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;

public sealed interface CompManagedChannel permits CompManagedChannel.ToSteamService {

    public static final class ToSteamService implements CompManagedChannel {

        private static final String steamServiceUri = System.getenv("STEAM_SERVICE_HOST") + ":" + System.getenv("STEAM_SERVICE_PORT");

        private static final ManagedChannel channel = Grpc.newChannelBuilder(steamServiceUri, InsecureChannelCredentials.create()).build();

        public static ManagedChannel getManagedChannel() {
            return ToSteamService.channel;
        }
    }
}
