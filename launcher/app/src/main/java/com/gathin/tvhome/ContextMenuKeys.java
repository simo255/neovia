package com.gathin.tvhome;

import android.view.KeyEvent;

/**
 * Shared matcher for remote keys that open context menus with a single short press.
 * Consumes both DOWN and UP for matching keys and triggers once on a non-canceled,
 * non-repeated ACTION_UP so holding a key never opens duplicate dialogs.
 */
final class ContextMenuKeys {
    private ContextMenuKeys() {}

    static boolean isContextMenuKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MENU
                || keyCode == KeyEvent.KEYCODE_BOOKMARK
                || keyCode == KeyEvent.KEYCODE_INFO;
    }

    static boolean isTrigger(int keyCode, int action, int repeatCount, boolean canceled) {
        return isContextMenuKey(keyCode)
                && action == KeyEvent.ACTION_UP
                && repeatCount == 0
                && !canceled;
    }

    static boolean isTrigger(KeyEvent event) {
        return event != null
                && isTrigger(event.getKeyCode(), event.getAction(), event.getRepeatCount(), event.isCanceled());
    }

    static boolean handle(KeyEvent event, Runnable action) {
        if (event == null || !isContextMenuKey(event.getKeyCode())) return false;
        if (isTrigger(event)) action.run();
        return true;
    }
}
