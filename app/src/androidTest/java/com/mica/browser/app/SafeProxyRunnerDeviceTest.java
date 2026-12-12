package com.mica.browser.app;

import android.app.Application;
import android.content.Context;
import android.test.InstrumentationTestCase;

/** Verifies startup substitution only; does not read target files or preferences. */
@SuppressWarnings("deprecation")
public final class SafeProxyRunnerDeviceTest extends InstrumentationTestCase {
    public void testExplicitRunnerReplacesTargetApplicationBeforeOnCreate() {
        // The default runner may discover this class in its ordinary suite. That run
        // provides no isolation evidence and must not fail or initialize anything here.
        if (!(getInstrumentation() instanceof SafeProxyInstrumentationRunner)) return;
        assertEquals("Run only with the explicitly registered safe proxy runner",
                SafeProxyInstrumentationRunner.class, getInstrumentation().getClass());
        Context target = getInstrumentation().getTargetContext();
        assertNotNull(target);
        Context application = target.getApplicationContext();
        assertNotNull(application);
        assertEquals("MicaApp must not be constructed by this runner",
                SafeProxyTestApplication.class, application.getClass());
        assertTrue(application instanceof Application);
        assertTrue("Replacement Application.onCreate must have completed",
                ((SafeProxyTestApplication) application).wasCreated());
        assertEquals("Target package is unchanged; this is not a data sandbox",
                "com.mica.browser", target.getPackageName());
    }
}
