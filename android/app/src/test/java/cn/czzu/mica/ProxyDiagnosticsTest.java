package cn.czzu.mica;

import static org.junit.Assert.*;
import java.util.Map;
import org.junit.Test;

public class ProxyDiagnosticsTest {
    @Test public void failuresKeepOnlyFixedCodesAndPhase() {
        ProxyDiagnostics diagnostics = new ProxyDiagnostics();
        diagnostics.enter(ProxyDiagnostics.Phase.WAIT_CONTROLLER);
        diagnostics.failure(new java.io.EOFException("SECRET https://private.example/node?token=private"));
        assertEquals(Map.of("phase","WAIT_CONTROLLER","code","OPERATION_FAILED","kind","EOF","coreExit","NONE"),diagnostics.snapshot());
        assertFalse(diagnostics.snapshot().toString().contains("SECRET"));
        diagnostics.failure(new ActionErrors.Failure(ActionErrors.Code.NETWORK_FAILED,"SECRET"));
        assertEquals(Map.of("phase","WAIT_CONTROLLER","code","NETWORK_FAILED","kind","STATE","coreExit","NONE"),diagnostics.snapshot());
    }
    @Test public void phasesResetFailuresWithoutMutatingEarlierSnapshots() {
        ProxyDiagnostics diagnostics = new ProxyDiagnostics();
        assertEquals(Map.of("phase","IDLE","code","NONE","kind","NONE","coreExit","NONE"),diagnostics.snapshot());
        diagnostics.enter(ProxyDiagnostics.Phase.RESOLVE_NODE);
        diagnostics.failure(new java.net.ConnectException("SECRET"));
        Map<String,String> failure = diagnostics.snapshot();
        assertThrows(UnsupportedOperationException.class,()->failure.put("secret","SECRET"));
        diagnostics.enter(ProxyDiagnostics.Phase.READY);
        assertEquals("CONNECT",failure.get("kind"));
        assertEquals(Map.of("phase","READY","code","NONE","kind","NONE","coreExit","NONE"),diagnostics.snapshot());
    }
    @Test public void exceptionKindsAreAllowlistedRatherThanClassNamesOrMessages() {
        Throwable[] errors = {new java.net.ConnectException("SECRET"),new java.net.SocketTimeoutException("SECRET"),
            new java.io.InterruptedIOException("SECRET"),new java.io.EOFException("SECRET"),new java.net.SocketException("SECRET"),
            new java.io.IOException("SECRET"),new InterruptedException("SECRET"),new SecurityException("SECRET"),
            new IllegalArgumentException("SECRET"),new IllegalStateException("SECRET"),new Exception("SECRET"),null};
        String[] kinds = {"CONNECT","TIMEOUT","INTERRUPTED_IO","EOF","SOCKET","IO","INTERRUPTED","SECURITY","INVALID","STATE","OTHER","OTHER"};
        ProxyDiagnostics diagnostics = new ProxyDiagnostics();
        for(int i=0;i<errors.length;i++) {
            diagnostics.failure(errors[i]);
            assertEquals(kinds[i],diagnostics.snapshot().get("kind"));
            assertEquals(4,diagnostics.snapshot().size());
        }
    }
    @Test public void wrappedAndCyclicErrorsCannotExposeTheirContents() {
        ProxyDiagnostics diagnostics = new ProxyDiagnostics();
        diagnostics.enter(ProxyDiagnostics.Phase.SAVE_RESUME);
        diagnostics.failure(new Exception("SECRET",new ActionErrors.Failure(ActionErrors.Code.SAVE_FAILED,"SECRET")));
        assertEquals(Map.of("phase","SAVE_RESUME","code","SAVE_FAILED","kind","OTHER","coreExit","NONE"),diagnostics.snapshot());
        Throwable first=new Exception("SECRET"), second=new Exception("SECRET",first);first.initCause(second);
        diagnostics.failure(first);
        assertEquals(Map.of("phase","SAVE_RESUME","code","OPERATION_FAILED","kind","OTHER","coreExit","NONE"),diagnostics.snapshot());
    }
    @Test public void coreExitIsBoundedAndSurvivesFailureUntilNextAttempt() {
        ProxyDiagnostics diagnostics = new ProxyDiagnostics();
        diagnostics.coreExited(137);
        diagnostics.failure(new ActionErrors.Failure(ActionErrors.Code.NETWORK_FAILED,"SECRET"));
        assertEquals(Map.of("phase","CORE_EXITED","code","NETWORK_FAILED","kind","STATE","coreExit","137"),diagnostics.snapshot());
        for(int exit : new int[]{-1,256,Integer.MAX_VALUE}) {
            diagnostics.coreExited(exit);assertEquals("OTHER",diagnostics.snapshot().get("coreExit"));
        }
        diagnostics.enter(ProxyDiagnostics.Phase.WAIT_CONTROLLER);
        assertEquals("NONE",diagnostics.snapshot().get("coreExit"));
    }
}
