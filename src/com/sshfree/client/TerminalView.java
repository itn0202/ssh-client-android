package com.sshfree.client;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.nio.charset.StandardCharsets;

public class TerminalView extends View {

    public interface Listener {
        void onTerminalInput(byte[] data);
        void onTerminalResize(int cols, int rows);
        void onRequestKeyboard();
        void onCtrlConsumed();
    }

    private static final int DEFAULT_FG_COLOR = 0xFFD8DEE9;
    private static final int DEFAULT_BG_COLOR = 0xFF0B1117;
    private static final int CURSOR_COLOR = 0xFF4C8DF6;
    private static final int MAX_SCROLL = 2500;
    private static final int[] PALETTE = new int[256];

    static {
        int[] base = {
                0x000000, 0xCD3131, 0x0DBC79, 0xE5E510, 0x2472C8, 0xBC3FBC, 0x11A8CD, 0xE5E5E5,
                0x666666, 0xF14C4C, 0x23D18B, 0xF5F543, 0x3B8EEA, 0xD670D6, 0x29B8DB, 0xFFFFFF
        };
        for (int i = 0; i < 16; i++) {
            PALETTE[i] = 0xFF000000 | base[i];
        }
        int[] levels = {0, 95, 135, 175, 215, 255};
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    PALETTE[16 + 36 * r + 6 * g + b] = 0xFF000000
                            | (levels[r] << 16) | (levels[g] << 8) | levels[b];
                }
            }
        }
        for (int i = 0; i < 24; i++) {
            int v = 8 + i * 10;
            PALETTE[232 + i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
    }

    private final TerminalBuffer buffer = new TerminalBuffer(80, 24);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rectPaint = new Paint();
    private final Paint cursorPaint = new Paint();
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fm;

    private float cellW;
    private float cellH;
    private float padX;
    private float padY;
    private int gridCols = 80;
    private int gridRows = 24;
    private int scrollOffset;
    private float downY;
    private float lastY;
    private float accumY;
    private boolean dragged;
    private final int touchSlop;
    private boolean ctrlArmed;
    private Listener listener;

    private final float density;
    private final float scaledDensity;

    public TerminalView(Context context) {
        this(context, null);
    }

    public TerminalView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public TerminalView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;

        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setVerticalScrollBarEnabled(false);

        textPaint.setTypeface(Typeface.MONOSPACE);
        textPaint.setTextSize(scaledDensity * 14f);
        textPaint.setColor(DEFAULT_FG_COLOR);
        fm = textPaint.getFontMetrics();
        cellW = textPaint.measureText("M");
        if (cellW < 1f) cellW = 8f;
        cellH = (float) Math.ceil(fm.descent - fm.ascent + 2f * density);
        padX = 4f * density;
        padY = 4f * density;

        cursorPaint.setColor(CURSOR_COLOR);
        indicatorPaint.setTextSize(scaledDensity * 12f);
        indicatorPaint.setColor(0xFFE6EDF3);

        buffer.setReplySink(new TerminalBuffer.ReplySink() {
            @Override
            public void onReply(byte[] data) {
                Listener l = listener;
                if (l != null) {
                    l.onTerminalInput(data);
                }
            }
        });
    }

    public void setListener(Listener listener) {
        this.listener = listener;
        if (getWidth() > 0 && getHeight() > 0) {
            computeGrid();
        }
    }

    public TerminalBuffer getBuffer() {
        return buffer;
    }

    public void feed(byte[] data, int len) {
        if (data == null || len <= 0) {
            return;
        }
        buffer.feed(data, 0, len);
        postInvalidate();
    }

    public void setCtrlArmed(boolean armed) {
        ctrlArmed = armed;
    }

    public boolean isCtrlArmed() {
        return ctrlArmed;
    }

    private float baselineOffset() {
        return (cellH - (fm.descent - fm.ascent)) / 2f - fm.ascent;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeGrid();
    }

    private void computeGrid() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || cellW <= 0f || cellH <= 0f) {
            return;
        }
        int c = (int) ((w - 2f * padX) / cellW);
        int r = (int) ((h - 2f * padY) / cellH);
        if (c < 10) c = 10;
        if (r < 3) r = 3;
        if (c != gridCols || r != gridRows || c != buffer.getCols() || r != buffer.getRows()) {
            gridCols = c;
            gridRows = r;
            buffer.resize(c, r);
            scrollOffset = 0;
            Listener l = listener;
            if (l != null) {
                l.onTerminalResize(c, r);
            }
            invalidate();
        }
    }

    private static int resolveColor(int idx) {
        if (idx == TerminalBuffer.DEFAULT_FG) {
            return DEFAULT_FG_COLOR;
        }
        if (idx == TerminalBuffer.DEFAULT_BG) {
            return DEFAULT_BG_COLOR;
        }
        if ((idx & 0xFF000000) == 0x01000000) {
            return 0xFF000000 | (idx & 0x00FFFFFF);
        }
        return PALETTE[idx & 0xFF];
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        canvas.drawColor(DEFAULT_BG_COLOR);

        synchronized (buffer) {
            int cols = buffer.getCols();
            int rows = buffer.getRows();
            int vt = buffer.getViewTop();
            int maxOff = Math.min(MAX_SCROLL, vt);
            if (scrollOffset > maxOff) scrollOffset = maxOff;
            if (scrollOffset < 0) scrollOffset = 0;
            int start = vt - scrollOffset;

            for (int r = 0; r < rows; r++) {
                TerminalBuffer.Line line = buffer.getLine(start + r);
                if (line != null) {
                    drawLine(canvas, line, cols, padY + r * cellH);
                }
            }

            if (scrollOffset == 0 && buffer.isCursorVisible()) {
                int row = buffer.getCursorY() - vt;
                int col = buffer.getCursorX();
                if (row >= 0 && row < rows && col >= 0 && col < cols) {
                    float x = padX + col * cellW;
                    float y = padY + row * cellH;
                    canvas.drawRect(x, y, x + cellW, y + cellH, cursorPaint);
                    TerminalBuffer.Line line = buffer.getLine(buffer.getCursorY());
                    char ch = (line != null && col < line.ch.length) ? line.ch[col] : ' ';
                    if (ch != ' ') {
                        textPaint.setColor(DEFAULT_BG_COLOR);
                        textPaint.setAlpha(255);
                        textPaint.setFakeBoldText(false);
                        textPaint.setUnderlineText(false);
                        canvas.drawText(new char[]{ch}, 0, 1, x, y + baselineOffset(), textPaint);
                    }
                }
            }
        }

        if (scrollOffset > 0) {
            drawIndicator(canvas, w, h);
        }
    }

    private void drawLine(Canvas canvas, TerminalBuffer.Line line, int cols, float topY) {
        float baselineY = topY + baselineOffset();
        int len = Math.min(cols, line.ch.length);
        int x = 0;
        while (x < len) {
            char c0 = line.ch[x];
            int fg0 = line.fg[x];
            int bg0 = line.bg[x];
            int fl0 = line.flags[x] & 0xFF;
            boolean blank = c0 == ' ' && bg0 == TerminalBuffer.DEFAULT_BG
                    && fg0 == TerminalBuffer.DEFAULT_FG && fl0 == 0;
            if (blank) {
                x++;
                continue;
            }
            int start = x;
            x++;
            while (x < len) {
                char c = line.ch[x];
                int fg = line.fg[x];
                int bg = line.bg[x];
                int fl = line.flags[x] & 0xFF;
                boolean bl = c == ' ' && bg == TerminalBuffer.DEFAULT_BG
                        && fg == TerminalBuffer.DEFAULT_FG && fl == 0;
                if (bl || fg != fg0 || bg != bg0 || fl != fl0) {
                    break;
                }
                x++;
            }
            int count = x - start;
            int fgColor = resolveColor(fg0);
            int bgColor = resolveColor(bg0);
            if ((fl0 & TerminalBuffer.FLAG_REVERSE) != 0) {
                int t = fgColor;
                fgColor = bgColor;
                bgColor = t;
            }
            if (bgColor != DEFAULT_BG_COLOR) {
                rectPaint.setColor(bgColor);
                float left = padX + start * cellW;
                canvas.drawRect(left, topY, left + count * cellW, topY + cellH, rectPaint);
            }
            textPaint.setColor(fgColor);
            textPaint.setFakeBoldText((fl0 & TerminalBuffer.FLAG_BOLD) != 0);
            textPaint.setUnderlineText((fl0 & TerminalBuffer.FLAG_UNDERLINE) != 0);
            textPaint.setAlpha((fl0 & TerminalBuffer.FLAG_DIM) != 0 ? 150 : 255);
            canvas.drawText(line.ch, start, count, padX + start * cellW, baselineY, textPaint);
        }
        textPaint.setAlpha(255);
        textPaint.setFakeBoldText(false);
        textPaint.setUnderlineText(false);
    }

    private void drawIndicator(Canvas canvas, int w, int h) {
        String label = "история: " + scrollOffset;
        float tw = indicatorPaint.measureText(label);
        float padH = 8f * density;
        float padV = 5f * density;
        float right = w - 8f * density;
        float bottom = h - 8f * density;
        float left = right - tw - 2f * padH;
        float top = bottom - (indicatorPaint.getFontMetrics().descent
                - indicatorPaint.getFontMetrics().ascent) - 2f * padV;
        rectPaint.setColor(0xE6222B36);
        canvas.drawRoundRect(left, top, right, bottom, 8f * density, 8f * density, rectPaint);
        Paint.FontMetrics im = indicatorPaint.getFontMetrics();
        float baseline = top + padV - im.ascent;
        canvas.drawText(label, left + padH, baseline, indicatorPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                requestFocus();
                downY = lastY = event.getY();
                accumY = 0f;
                dragged = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float y = event.getY();
                float dy = lastY - y;
                lastY = y;
                accumY += dy;
                if (Math.abs(y - downY) > touchSlop) {
                    dragged = true;
                }
                int steps = (int) (accumY / cellH);
                if (steps != 0) {
                    accumY -= steps * cellH;
                    int vt;
                    synchronized (buffer) {
                        vt = buffer.getViewTop();
                    }
                    int max = Math.min(MAX_SCROLL, vt);
                    int ns = scrollOffset - steps;
                    if (ns < 0) ns = 0;
                    if (ns > max) ns = max;
                    if (ns != scrollOffset) {
                        scrollOffset = ns;
                        dragged = true;
                        invalidate();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (event.getActionMasked() == MotionEvent.ACTION_UP && !dragged) {
                    if (scrollOffset > 0) {
                        scrollOffset = 0;
                        invalidate();
                    } else {
                        Listener l = listener;
                        if (l != null) {
                            l.onRequestKeyboard();
                        }
                    }
                }
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    public void sendSpecial(String s) {
        sendNormalized(s, false);
    }

    public void pasteText(String s) {
        sendNormalized(s, false);
    }

    private void sendBytes(byte[] b) {
        Listener l = listener;
        if (l != null) {
            l.onTerminalInput(b);
        }
    }

    private void clearCtrlArmed() {
        if (ctrlArmed) {
            ctrlArmed = false;
            Listener l = listener;
            if (l != null) {
                l.onCtrlConsumed();
            }
        }
    }

    private int applyCtrlChar(char c) {
        if (c >= 'a' && c <= 'z') return c - 'a' + 1;
        if (c >= 'A' && c <= 'Z') return c - 'A' + 1;
        if (c == ' ' || c == '@' || c == '[' || c == '\\' || c == ']' || c == '^' || c == '_') {
            return c & 0x1F;
        }
        return -1;
    }

    private void sendNormalized(String s, boolean allowCtrl) {
        if (s == null || s.isEmpty()) {
            return;
        }
        int startIdx = 0;
        if (allowCtrl && ctrlArmed) {
            int code = applyCtrlChar(s.charAt(0));
            clearCtrlArmed();
            if (code >= 0) {
                sendBytes(new byte[]{(byte) code});
                startIdx = 1;
                if (startIdx >= s.length()) {
                    return;
                }
            }
        }
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = startIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                    i++;
                }
                sb.append('\r');
            } else if (c == '\n') {
                sb.append('\r');
            } else {
                sb.append(c);
            }
        }
        if (sb.length() > 0) {
            sendBytes(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void sendDelete() {
        sendBytes(new byte[]{0x7F});
    }

    private boolean handleKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            String chars = event.getCharacters();
            if (chars != null && !chars.isEmpty()) {
                sendNormalized(chars, true);
                return true;
            }
        }
        int kc = event.getKeyCode();
        if (event.isCtrlPressed()) {
            if (kc >= KeyEvent.KEYCODE_A && kc <= KeyEvent.KEYCODE_Z) {
                sendBytes(new byte[]{(byte) (kc - KeyEvent.KEYCODE_A + 1)});
                return true;
            }
        }
        String seq = null;
        switch (kc) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                seq = "\r";
                break;
            case KeyEvent.KEYCODE_DEL:
                seq = "\u007f";
                break;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                seq = "\u001b[3~";
                break;
            case KeyEvent.KEYCODE_TAB:
                seq = "\t";
                break;
            case KeyEvent.KEYCODE_ESCAPE:
                seq = "\u001b";
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                seq = "\u001b[A";
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                seq = "\u001b[B";
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seq = "\u001b[C";
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seq = "\u001b[D";
                break;
            case KeyEvent.KEYCODE_MOVE_HOME:
                seq = "\u001b[H";
                break;
            case KeyEvent.KEYCODE_MOVE_END:
                seq = "\u001b[F";
                break;
            case KeyEvent.KEYCODE_PAGE_UP:
                seq = "\u001b[5~";
                break;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                seq = "\u001b[6~";
                break;
            case KeyEvent.KEYCODE_INSERT:
                seq = "\u001b[2~";
                break;
            case KeyEvent.KEYCODE_F1:
                seq = "\u001bOP";
                break;
            case KeyEvent.KEYCODE_F2:
                seq = "\u001bOQ";
                break;
            case KeyEvent.KEYCODE_F3:
                seq = "\u001bOR";
                break;
            case KeyEvent.KEYCODE_F4:
                seq = "\u001bOS";
                break;
            case KeyEvent.KEYCODE_F5:
                seq = "\u001b[15~";
                break;
            case KeyEvent.KEYCODE_F6:
                seq = "\u001b[17~";
                break;
            case KeyEvent.KEYCODE_F7:
                seq = "\u001b[18~";
                break;
            case KeyEvent.KEYCODE_F8:
                seq = "\u001b[19~";
                break;
            case KeyEvent.KEYCODE_F9:
                seq = "\u001b[20~";
                break;
            case KeyEvent.KEYCODE_F10:
                seq = "\u001b[21~";
                break;
            case KeyEvent.KEYCODE_F11:
                seq = "\u001b[23~";
                break;
            case KeyEvent.KEYCODE_F12:
                seq = "\u001b[24~";
                break;
            default:
                break;
        }
        if (seq != null) {
            sendBytes(seq.getBytes(StandardCharsets.UTF_8));
            return true;
        }
        int uc = event.getUnicodeChar(event.getMetaState());
        if (uc != 0) {
            sendNormalized(new String(Character.toChars(uc)), true);
            return true;
        }
        clearCtrlArmed();
        return false;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_ACTION_NONE;
        return new TermInputConnection(this, true, this);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return super.onKeyDown(keyCode, event);
        }
        if (handleKeyEvent(event)) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        if (handleKeyEvent(event)) {
            return true;
        }
        return super.onKeyMultiple(keyCode, repeatCount, event);
    }

    private static class TermInputConnection extends BaseInputConnection {
        private final TerminalView view;
        private final StringBuilder composing = new StringBuilder();

        TermInputConnection(TerminalView view, boolean fullEditor, View target) {
            super(target, fullEditor);
            this.view = view;
        }

        private void applyComposingDiff(CharSequence newText, boolean commit) {
            String next = newText == null ? "" : newText.toString();
            String prev = composing.toString();
            int minLen = Math.min(prev.length(), next.length());
            int prefix = 0;
            while (prefix < minLen && prev.charAt(prefix) == next.charAt(prefix)) {
                prefix++;
            }
            if (prefix > 0 && prefix < prev.length() && Character.isLowSurrogate(prev.charAt(prefix))) {
                prefix--;
            } else if (prefix > 0 && prefix < next.length() && Character.isLowSurrogate(next.charAt(prefix))) {
                prefix--;
            }
            int deletes = Character.codePointCount(prev, prefix, prev.length());
            for (int i = 0; i < deletes; i++) {
                view.sendDelete();
            }
            if (prefix < next.length()) {
                view.sendNormalized(next.substring(prefix), commit && prefix == 0 && deletes == 0);
            }
            composing.setLength(0);
            if (!commit) {
                composing.append(next);
            }
        }

        private void trimEditableIfNeeded() {
            Editable ed = getEditable();
            if (ed != null && composing.length() == 0 && ed.length() > 256) {
                ed.delete(0, ed.length() - 128);
            }
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            applyComposingDiff(text, true);
            boolean ok = super.commitText(text, newCursorPosition);
            trimEditableIfNeeded();
            return ok;
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            applyComposingDiff(text, false);
            return super.setComposingText(text, newCursorPosition);
        }

        @Override
        public boolean setComposingRegion(int start, int end) {
            boolean ok = super.setComposingRegion(start, end);
            Editable ed = getEditable();
            composing.setLength(0);
            if (ed != null) {
                int s = Math.max(0, Math.min(start, end));
                int e = Math.min(ed.length(), Math.max(start, end));
                if (e == ed.length() && s < e) {
                    composing.append(ed.subSequence(s, e));
                }
            }
            return ok;
        }

        @Override
        public boolean finishComposingText() {
            composing.setLength(0);
            boolean ok = super.finishComposingText();
            trimEditableIfNeeded();
            return ok;
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            int n = Math.max(0, beforeLength);
            for (int i = 0; i < n; i++) {
                view.sendDelete();
            }
            return super.deleteSurroundingText(beforeLength, afterLength);
        }

        @Override
        public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
            int n = Math.max(0, beforeLength);
            for (int i = 0; i < n; i++) {
                view.sendDelete();
            }
            return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
        }

        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            int action = event.getAction();
            if (action == KeyEvent.ACTION_DOWN) {
                int kc = event.getKeyCode();
                if (kc == KeyEvent.KEYCODE_DEL && composing.length() > 0) {
                    int idx = composing.offsetByCodePoints(composing.length(), -1);
                    composing.setLength(idx);
                } else if (kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER
                        || kc == KeyEvent.KEYCODE_ESCAPE) {
                    composing.setLength(0);
                }
                view.handleKeyEvent(event);
            } else if (action == KeyEvent.ACTION_MULTIPLE) {
                String chars = event.getCharacters();
                if (chars != null && !chars.isEmpty()) {
                    applyComposingDiff(chars, true);
                }
            }
            return true;
        }
    }
}