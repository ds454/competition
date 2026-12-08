package ds454.locomotive.competition.grpc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;

/**
 * Logs any exception a handler throws and answers the call with INTERNAL.
 *
 * Without this, grpc-java turns the exception into UNKNOWN "Application error
 * processing RPC" and nothing is logged, so the cause is lost.
 *
 * Register it last in ServerInterceptors.intercept(...): the last interceptor
 * runs first, so this one wraps everything, including HeaderInterceptor.
 */
public class ExceptionLoggingInterceptor implements ServerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(ExceptionLoggingInterceptor.class);

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {

        var method = call.getMethodDescriptor().getFullMethodName();

        ServerCall.Listener<ReqT> listener;
        try {
            listener = next.startCall(call, headers);
        } catch (RuntimeException e) {
            fail(call, method, e);
            return new ServerCall.Listener<>() {
            };
        }

        // Unary handlers run in onHalfClose, streaming ones mostly in onMessage, so
        // guard every callback.
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(listener) {
            @Override
            public void onMessage(ReqT message) {
                try {
                    super.onMessage(message);
                } catch (RuntimeException e) {
                    fail(call, method, e);
                }
            }

            @Override
            public void onHalfClose() {
                try {
                    super.onHalfClose();
                } catch (RuntimeException e) {
                    fail(call, method, e);
                }
            }

            @Override
            public void onReady() {
                try {
                    super.onReady();
                } catch (RuntimeException e) {
                    fail(call, method, e);
                }
            }

            @Override
            public void onCancel() {
                try {
                    super.onCancel();
                } catch (RuntimeException e) {
                    log.error("Exception after {} was cancelled", method, e);
                }
            }

            @Override
            public void onComplete() {
                try {
                    super.onComplete();
                } catch (RuntimeException e) {
                    log.error("Exception after {} completed", method, e);
                }
            }
        };
    }

    private static void fail(ServerCall<?, ?> call, String method, RuntimeException e) {
        log.error("Uncaught exception in {}", method, e);
        try {
            // Don't send the exception message: it can leak internals to clients.
            call.close(Status.INTERNAL.withDescription("Internal server error"), new Metadata());
        } catch (IllegalStateException alreadyClosed) {
            // The handler closed the call before it threw. The error is logged; there's
            // nothing left to send.
        }
    }
}
