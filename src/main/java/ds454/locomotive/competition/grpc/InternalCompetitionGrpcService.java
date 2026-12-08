package ds454.locomotive.competition.grpc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ds454.locomotive.competition.service.CompetitionService;
import ds454.locomotive.competition.spring.BeanProvider;
import ds454.locomotive.generated.grpc.competition.CompetitionDeleteUserRequest;
import ds454.locomotive.generated.grpc.competition.CompetitionDeleteUserResponse;
import ds454.locomotive.generated.grpc.competition.InternalCompetitionServiceGrpc;
import io.grpc.stub.StreamObserver;

/**
 * Service-to-service calls. Not wrapped in HeaderInterceptor: callers are other
 * backend services, not users with a session.
 */
public class InternalCompetitionGrpcService extends InternalCompetitionServiceGrpc.InternalCompetitionServiceImplBase {
    private static final Logger log = LoggerFactory.getLogger(InternalCompetitionGrpcService.class);

    private final CompetitionService compService = BeanProvider.getBean(CompetitionService.class);

    @Override
    public void deleteUser(CompetitionDeleteUserRequest request,
            StreamObserver<CompetitionDeleteUserResponse> responseObserver) {
        log.debug("Received deleteUser request");
        var result = CompetitionDeleteUserResponse.newBuilder();

        var svcResult = compService.deleteUser(request.getUserUuid());

        if (svcResult.isPresent()) {
            result.setProblem(svcResult.get());
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }
}
