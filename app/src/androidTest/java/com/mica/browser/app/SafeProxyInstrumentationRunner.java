package com.mica.browser.app;

import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.test.InstrumentationTestRunner;

/**
 * Opt-in runner that avoids MicaApp startup, not a data/UID sandbox.
 * Only individually reviewed tests may be selected; never run the whole suite.
 */
@SuppressWarnings("deprecation")
public final class SafeProxyInstrumentationRunner extends InstrumentationTestRunner {
    private static final String SELF_CHECK =
            "com.mica.browser.app.SafeProxyRunnerDeviceTest";
    private static final String SELF_CHECK_METHOD =
            "testExplicitRunnerReplacesTargetApplicationBeforeOnCreate";
    private static final String STORE_CHECK =
            "com.mica.browser.app.ProxyStoreCheckedDeviceTest";
    private static final String NAME_CHECK =
            "com.mica.browser.app.ProxySubscriptionNameDeviceTest";
    private static final String[] NAME_METHODS = {
            "testNameAllocationDoesNotAliasExistingOrConcurrentImports",
            "testLocalizedNameAllocatorPreservesLocalizedFormat"
    };
    private static final String TX_CHECK =
            "com.mica.browser.proxy.ProxyStoreTransactionDeviceTest";
    private static final String[] TX_METHODS = {
            "testProxyStoreReadRecoversInterruptedYamlAndJsonCommit",
            "testProxyStoreReadKeepsCommittedYamlAndJson"
    };
    private static final String[] STORE_METHODS = {
            "testYamlCommitFailureThrowsAndKeepsJsonAndPreviousYaml",
            "testStaleResultDoesNotTouchEitherFileAndSuccessPreservesSelection",
            "testSerializationFailureDoesNotReplaceConfigurationWithPartialJson",
            "testUnreadableGenerationIsNotOverwrittenByReadModifyWrite",
            "testConditionalMergeClearsOnlySelectionRemovedFromThisSubscription",
            "testSameIdInAnotherSubscriptionKeepsSelection",
            "testDirectoryConfigurationIsReadFailureNotMissingGeneration",
            "testImportBadJsonDoesNotTouchYaml",
            "testImportYamlFailureKeepsJson",
            "testImportSerializationFailureKeepsBothPreviousFiles",
            "testImportPreservesOtherSubscriptionsAndSelection",
            "testImportUsesFreeNameInsteadOfReplacingNumberedSubscription",
            "testRemoveBadJsonDoesNotDeleteYaml",
            "testRemoveYamlConflictKeepsJsonSubscriptionAndExistingPath"
    };

    private static boolean allowedSelection(String selected) {
        if (SELF_CHECK.equals(selected)
                || (SELF_CHECK + "#" + SELF_CHECK_METHOD).equals(selected)) return true;
        if (NAME_CHECK.equals(selected)) return true;
        if (matchesMethod(NAME_CHECK, NAME_METHODS, selected)) return true;
        if (STORE_CHECK.equals(selected)) return true;
        if (matchesMethod(STORE_CHECK, STORE_METHODS, selected)) return true;
        if (TX_CHECK.equals(selected)) return true;
        return matchesMethod(TX_CHECK, TX_METHODS, selected);
    }

    private static boolean matchesMethod(String className, String[] methods, String selected) {
        String prefix = className + "#";
        if (selected == null || !selected.startsWith(prefix)
                || selected.length() == prefix.length()
                || selected.indexOf('#', prefix.length()) >= 0) return false;
        String method = selected.substring(prefix.length());
        for (String allowed : methods) {
            if (allowed.equals(method)) return true;
        }
        return false;
    }

    @Override public void onCreate(Bundle arguments) {
        String selected = arguments == null ? null : arguments.getString("class");
        // Exact reviewed class, optionally one reviewed test method. No lists,
        // empty methods, additional '#' separators, filters or suite combinations.
        boolean allowed = allowedSelection(selected);
        if (arguments != null) {
            for (String key : arguments.keySet()) {
                if (!"class".equals(key)) allowed = false;
            }
        }
        if (!allowed) {
            Bundle result = new Bundle();
            result.putString("stream", "Safe proxy runner cancelled: select only reviewed "
                    + "self-check or ProxyStore tests; no other selectors");
            finish(android.app.Activity.RESULT_CANCELED, result);
            return;
        }
        super.onCreate(arguments);
    }

    @Override public Application newApplication(ClassLoader targetLoader, String className,
            Context context) throws InstantiationException, IllegalAccessException,
            ClassNotFoundException {
        if (!"com.mica.browser.MicaApp".equals(className)) {
            throw new ClassNotFoundException(
                    "Safe proxy runner refuses unexpected target Application: " + className);
        }
        // androidTest classes are not necessarily visible to the target-only loader.
        // Do not instantiate the supplied MicaApp class, even temporarily.
        return super.newApplication(SafeProxyInstrumentationRunner.class.getClassLoader(),
                SafeProxyTestApplication.class.getName(), context);
    }
}
