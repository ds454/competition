package ds454.locomotive.competition.grpc;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ds454.locomotive.competition.service.CompetitionService;
import ds454.locomotive.competition.spring.BeanProvider;
import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.competition.*;
import ds454.locomotive.generated.grpc.problem.Problem;
import ds454.locomotive.generated.grpc.problem.ProblemsList;
import io.grpc.stub.StreamObserver;

public class CompetitionGrpcService extends CompetitionServiceGrpc.CompetitionServiceImplBase {
    private static final Logger log = LoggerFactory.getLogger(CompetitionGrpcService.class);

    private final CompetitionService compService = BeanProvider.getBean(CompetitionService.class);

    @Override
    public void makeCompetition(MakeCompetitionRequest request,
            StreamObserver<MakeCompetitionResponse> responseObserver) {
        log.info("Received make competition request");
        var result = MakeCompetitionResponse.newBuilder();
        var svcResult = compService.makeCompetition(
                HeaderInterceptor.UserUuid.get(),
                HeaderInterceptor.SteamId.get(),
                request);

        switch (svcResult) {
            case Result.Success(FullCompetition comp) -> {
                log.debug("Received success from competition service");
                result.setSuccess(comp);
            }
            case Result.Failure(ProblemsList pList) -> {
                log.debug("Received failure from competition service");
                result.setProblems(pList);
            }
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getCompetitions(GetCompetitionsRequest request,
            StreamObserver<GetCompetitionsResponse> responseObserver) {
        log.debug("Received get competitions request");

        var result = GetCompetitionsResponse.newBuilder();
        var scvResult = compService.getCompetitions(
                HeaderInterceptor.UserUuid.get(),
                request);

        result.addAllCompetitions(scvResult);

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getCompetitionPendingInvitations(GetCompetitionPendingInvitationsRequest request,
            StreamObserver<GetCompetitionPendingInvitationsResponse> responseObserver) {

        log.debug("Received getCompetitionPendingInvitations request");
        var result = GetCompetitionPendingInvitationsResponse.newBuilder();
        var svcResult = compService.getPendingInvitationsForCompetition(HeaderInterceptor.UserUuid.get(), request);
        switch (svcResult) {
            case Result.Success(List<String> pendingInvites) -> result.setPendingInvitations(
                    PendingCompetitionInvitations.newBuilder().addAllUserUuid(pendingInvites).build());
            case Result.Failure(Problem problem) -> result.setProblem(problem);
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getCompetitionInvitations(GetCompetitionInvitationsRequest request,
            StreamObserver<GetCompetitionInvitationsResponse> responseObserver) {

        log.debug("Receive getCompetitionInvitations request");
        var result = GetCompetitionInvitationsResponse.newBuilder();

        var svcResult = compService.getCompetitionInvites(HeaderInterceptor.UserUuid.get());

        result.addAllCompetitions(svcResult);

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void handleCompetitionInvitation(HandleCompetitionInvitationRequest request,
            StreamObserver<HandleCompetitionInvitationResponse> responseObserver) {

        log.debug("Received handleCompetitionInvitation request");
        var result = HandleCompetitionInvitationResponse.newBuilder();

        var svcResult = compService.handleCompetitionInvitation(
                request.getCompetitionId(),
                HeaderInterceptor.UserUuid.get(),
                HeaderInterceptor.SteamId.get(),
                request.getAction());

        if (svcResult.isPresent()) {
            result.setProblem(svcResult.get());
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void cancelCompetition(CancelCompetitionRequest request,
            StreamObserver<CancelCompetitionResponse> responseObserver) {

        log.debug("Received cancelCompetition request");
        var result = CancelCompetitionResponse.newBuilder();

        var svcResult = compService.cancelCompetition(
                request.getCompetitionId(),
                HeaderInterceptor.UserUuid.get());

        if (svcResult.isPresent()) {
            result.setProblem(svcResult.get());
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getCompetitionState(GetCompetitionStateRequest request,
            StreamObserver<GetCompetitionStateResponse> responseObserver) {
        log.debug("Received getCompetitionState request");
        var result = GetCompetitionStateResponse.newBuilder();

        var svcResult = compService.getCompetitionState(
                request.getCompetitionId(),
                HeaderInterceptor.UserUuid.get());

        switch (svcResult) {
            case Result.Success(CompetitionState state) -> result.setCompetitionState(state);
            case Result.Failure(Problem problem) -> result.setProblem(problem);
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getCompetitionProgress(GetCompetitionProgressRequest request,
            StreamObserver<GetCompetitionProgressResponse> responseObserver) {
        log.debug("Received getCompetitionProgress request");
        var result = GetCompetitionProgressResponse.newBuilder();

        var svcResult = compService.getCompetitionProgress(
                request.getId(),
                HeaderInterceptor.UserUuid.get());

        switch (svcResult) {
            case Result.Success(CompetitionProgressSnapshot s) -> result.setProgress(s);
            case Result.Failure(Problem p) -> result.setProblem(p);
        }

        responseObserver.onNext(result.build());
        responseObserver.onCompleted();
    }

    @Override
    public void watchCompetitionState(GetCompetitionStateRequest request,
            StreamObserver<GetCompetitionStateResponse> responseObserver) {
        log.debug("Received watchCompetitionState request");

        // TODO: implement. Falls back to UNIMPLEMENTED until then.
        super.watchCompetitionState(request, responseObserver);
    }

    @Override
    public void watchCompetitionProgress(GetCompetitionProgressRequest request,
            StreamObserver<GetCompetitionProgressResponse> responseObserver) {
        log.debug("Received watchCompetitionProgress request");

        // TODO: implement. Falls back to UNIMPLEMENTED until then.
        super.watchCompetitionProgress(request, responseObserver);
    }

    @Override
    public void watchCompetitionInvitations(GetCompetitionInvitationsRequest request,
            StreamObserver<ShortCompetition> responseObserver) {
        log.debug("Received watchCompetitionInvitations request");

        // TODO: implement. Falls back to UNIMPLEMENTED until then.
        super.watchCompetitionInvitations(request, responseObserver);
    }

    @Override
    public void watchCompetitionPendingInvitations(GetCompetitionPendingInvitationsRequest request,
            StreamObserver<GetCompetitionPendingInvitationsResponse> responseObserver) {
        log.debug("Received watchCompetitionPendingInvitations request");

        // TODO: implement. Falls back to UNIMPLEMENTED until then.
        super.watchCompetitionPendingInvitations(request, responseObserver);
    }
}
