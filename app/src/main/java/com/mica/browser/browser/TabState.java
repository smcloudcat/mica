package com.mica.browser.browser;

/** Android-free decisions for lazy tab creation and removal. */
final class TabState {
    private TabState() {}

    static int selectedIndexAfterRemoval(int currentIndex, int removedIndex, int oldSize) {
        if (oldSize <= 1) return -1;
        // Compare with the original index before clamping to the smaller list.
        if (removedIndex < currentIndex) return currentIndex - 1;
        if (removedIndex == currentIndex) return Math.min(currentIndex, oldSize - 2);
        return currentIndex;
    }

    static boolean needsInitialNavigation(boolean webCreated, boolean isHome, String url) {
        return webCreated && !isHome && url != null && !url.isEmpty();
    }
}
