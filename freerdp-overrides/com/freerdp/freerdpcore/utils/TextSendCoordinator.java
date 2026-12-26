package com.freerdp.freerdpcore.utils;

import java.text.Normalizer;
import java.util.concurrent.atomic.AtomicLong;

/** One explicit text send. Mutations run on the session's UI thread. */
public final class TextSendCoordinator {
    // FreeRDP maps side-specific virtual keys to scan codes; generic Ctrl/Shift map to zero.
    public enum PasteMode {
        TERMINAL("Terminal Linux (Ctrl+Shift+V)", 0xA2, 0xA0, 0x56),
        DESKTOP("Windows / ứng dụng thường (Ctrl+V)", 0xA2, 0x56),
        SHIFT_INSERT("Ứng dụng hỗ trợ Shift+Insert", 0xA0, 0x2D),
        MAC("macOS (Command+V)", 0x5B, 0x56);

        private final String label;
        private final int[] keys;

        PasteMode(String label, int... keys) {
            this.label = label;
            this.keys = keys;
        }

        @Override public String toString() { return label; }
    }

    public enum Result { SENT, CLIPBOARD_FAILED, KEY_FAILED, TIMEOUT, CLIPBOARD_CHANGED }

    public interface Transport {
        boolean sendClipboard(String text, long requestId);
        boolean sendKey(int key, boolean down);
    }

    public interface Listener { void onFinished(Result result); }

    private static final AtomicLong NEXT_ID = new AtomicLong();
    private final Transport transport;
    private final Listener listener;
    private volatile long pendingId;
    private PasteMode mode;

    public TextSendCoordinator(Transport transport, Listener listener) {
        this.transport = transport;
        this.listener = listener;
    }

    public long begin(String draft, PasteMode pasteMode) {
        if (pendingId != 0 || draft.isEmpty()) return 0;
        String text = Normalizer.normalize(draft, Normalizer.Form.NFC);
        pendingId = NEXT_ID.incrementAndGet();
        mode = pasteMode;
        if (!transport.sendClipboard(text, pendingId))
            finish(Result.CLIPBOARD_FAILED);
        return pendingId;
    }

    public boolean isPending() { return pendingId != 0; }

    public void onClipboardReady(long requestId, boolean accepted) {
        if (pendingId == 0 || requestId != pendingId) return;
        if (!accepted) {
            finish(Result.CLIPBOARD_FAILED);
            return;
        }
        finish(sendChord(mode.keys) ? Result.SENT : Result.KEY_FAILED);
    }

    // Dedicated Android Copy/Paste keys act on the remote selection and clipboard.
    public boolean sendShortcut(PasteMode target, boolean copy) {
        if (isPending()) return false;
        if (!copy) return sendChord(target.keys);
        switch (target) {
            case TERMINAL: return sendChord(0xA2, 0xA0, 0x43);
            case MAC: return sendChord(0x5B, 0x43);
            case SHIFT_INSERT: return sendChord(0xA2, 0x2D);
            default: return sendChord(0xA2, 0x43);
        }
    }

    private boolean sendChord(int... keys) {
        boolean sent = true;
        int attempted = 0;
        try {
            for (int key : keys) {
                attempted++;
                if (!transport.sendKey(key, true)) {
                    sent = false;
                    break;
                }
            }
        } finally {
            // Always release every attempted key, even if a key-down was rejected.
            for (int i = attempted - 1; i >= 0; i--)
                sent = transport.sendKey(keys[i], false) && sent;
        }
        return sent;
    }

    public void timeout(long requestId) {
        if (pendingId != 0 && pendingId == requestId) finish(Result.TIMEOUT);
    }

    public void clipboardChanged() {
        if (isPending()) finish(Result.CLIPBOARD_CHANGED);
    }

    public void cancel() { pendingId = 0; }

    private void finish(Result result) {
        pendingId = 0;
        listener.onFinished(result);
    }
}
