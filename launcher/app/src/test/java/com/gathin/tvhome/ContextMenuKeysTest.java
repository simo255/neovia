package com.gathin.tvhome;

import android.view.KeyEvent;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ContextMenuKeysTest {
    @Test public void matchesMenuBookmarkAndInfoKeys() {
        assertTrue(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_MENU));
        assertTrue(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_BOOKMARK));
        assertTrue(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_INFO));
    }

    @Test public void ignoresNonContextMenuKeys() {
        assertFalse(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_DPAD_CENTER));
        assertFalse(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_ENTER));
        assertFalse(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_BACK));
        assertFalse(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_DPAD_UP));
        assertFalse(ContextMenuKeys.isContextMenuKey(KeyEvent.KEYCODE_VOLUME_UP));
    }

    @Test public void triggersOnlyOnSingleUncanceledKeyUp() {
        assertTrue(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_UP, 0, false));
        assertTrue(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_BOOKMARK, KeyEvent.ACTION_UP, 0, false));
        assertTrue(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_INFO, KeyEvent.ACTION_UP, 0, false));
    }

    @Test public void ignoresKeyDownRepeatedAndCanceledEvents() {
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_DOWN, 0, false));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_DOWN, 1, false));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_UP, 1, false));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_UP, 0, true));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_BOOKMARK, KeyEvent.ACTION_UP, 0, true));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_INFO, KeyEvent.ACTION_UP, 2, false));
        assertFalse(ContextMenuKeys.isTrigger(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_UP, 0, false));
        assertFalse(ContextMenuKeys.isTrigger(null));
        assertFalse(ContextMenuKeys.handle(null, () -> { throw new AssertionError("must not run"); }));
    }
}
