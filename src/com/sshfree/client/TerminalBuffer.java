package com.sshfree.client;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

public class TerminalBuffer {

    public static final int DEFAULT_FG = -1;
    public static final int DEFAULT_BG = -2;
    public static final int FLAG_BOLD = 1;
    public static final int FLAG_DIM = 2;
    public static final int FLAG_UNDERLINE = 4;
    public static final int FLAG_REVERSE = 8;

    public static final class Line {
        public final char[] ch;
        public final int[] fg;
        public final int[] bg;
        public final byte[] flags;

        Line(int cols) {
            ch = new char[cols];
            fg = new int[cols];
            bg = new int[cols];
            flags = new byte[cols];
            Arrays.fill(ch, ' ');
            Arrays.fill(fg, DEFAULT_FG);
            Arrays.fill(bg, DEFAULT_BG);
        }

        void fillBlank(int from, int to, int bgColor) {
            if (from < 0) from = 0;
            if (to > ch.length) to = ch.length;
            for (int i = from; i < to; i++) {
                ch[i] = ' ';
                fg[i] = DEFAULT_FG;
                bg[i] = bgColor;
                flags[i] = 0;
            }
        }

        Line resized(int newCols) {
            Line n = new Line(newCols);
            int cp = Math.min(ch.length, newCols);
            System.arraycopy(ch, 0, n.ch, 0, cp);
            System.arraycopy(fg, 0, n.fg, 0, cp);
            System.arraycopy(bg, 0, n.bg, 0, cp);
            System.arraycopy(flags, 0, n.flags, 0, cp);
            return n;
        }
    }

    public interface ReplySink {
        void onReply(byte[] data);
    }

    private static final int ST_GROUND = 0;
    private static final int ST_ESC = 1;
    private static final int ST_CSI = 2;
    private static final int ST_OSC = 3;
    private static final int ST_OSC_ESC = 4;
    private static final int ST_ESC_SKIP = 5;
    private static final int ST_STR = 6;
    private static final int ST_STR_ESC = 7;

    private int cols;
    private int rows;
    private final int maxLines = 4000;
    private ArrayList<Line> lines = new ArrayList<>();
    private int cursorX;
    private int cursorY;
    private boolean wrapPending;
    private boolean cursorVisible = true;

    private boolean altScreen;
    private ArrayList<Line> mainLines;
    private int mainCursorX;
    private int mainCursorY;
    private boolean mainWrap;

    private int scrollTop;
    private int scrollBottom;

    private int savedX;
    private int savedY;
    private int savedFg;
    private int savedBg;
    private int savedFlags;
    private boolean savedValid;

    private int curFg = DEFAULT_FG;
    private int curBg = DEFAULT_BG;
    private int curFlags;
    private char lastPrinted = ' ';

    private String title = "";

    private ReplySink sink;
    private final StringBuilder reply = new StringBuilder();
    private final StringBuilder csiBuf = new StringBuilder();
    private final StringBuilder oscBuf = new StringBuilder();
    private int state = ST_GROUND;

    private final CharsetDecoder decoder;
    private byte[] carry = new byte[0];

    public TerminalBuffer(int cols, int rows) {
        this.cols = Math.max(4, cols);
        this.rows = Math.max(2, rows);
        decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        scrollBottom = this.rows - 1;
        reset();
    }

    public synchronized void setReplySink(ReplySink sink) {
        this.sink = sink;
    }

    public void feed(byte[] data, int off, int len) {
        byte[] outReply = null;
        synchronized (this) {
            if (data == null || len <= 0) {
                return;
            }
            byte[] input;
            if (carry.length > 0) {
                input = new byte[carry.length + len];
                System.arraycopy(carry, 0, input, 0, carry.length);
                System.arraycopy(data, off, input, carry.length, len);
            } else {
                input = new byte[len];
                System.arraycopy(data, off, input, 0, len);
            }
            decoder.reset();
            ByteBuffer bb = ByteBuffer.wrap(input);
            CharBuffer cb = CharBuffer.allocate(input.length + 8);
            decoder.decode(bb, cb, false);
            cb.flip();
            while (cb.hasRemaining()) {
                processChar(cb.get());
            }
            if (bb.hasRemaining()) {
                carry = new byte[bb.remaining()];
                bb.get(carry);
            } else {
                carry = new byte[0];
            }
            if (reply.length() > 0) {
                outReply = reply.toString().getBytes(StandardCharsets.UTF_8);
                reply.setLength(0);
            }
        }
        if (outReply != null) {
            ReplySink s = sink;
            if (s != null) {
                s.onReply(outReply);
            }
        }
    }

    public synchronized void reset() {
        lines = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            lines.add(new Line(cols));
        }
        cursorX = 0;
        cursorY = 0;
        wrapPending = false;
        cursorVisible = true;
        altScreen = false;
        mainLines = null;
        scrollTop = 0;
        scrollBottom = rows - 1;
        savedValid = false;
        curFg = DEFAULT_FG;
        curBg = DEFAULT_BG;
        curFlags = 0;
        lastPrinted = ' ';
        title = "";
        reply.setLength(0);
        csiBuf.setLength(0);
        oscBuf.setLength(0);
        state = ST_GROUND;
        carry = new byte[0];
    }

    public synchronized int getCols() {
        return cols;
    }

    public synchronized int getRows() {
        return rows;
    }

    public synchronized int getViewTop() {
        return viewTop();
    }

    public synchronized int getLineCount() {
        return lines.size();
    }

    public synchronized Line getLine(int absIndex) {
        if (absIndex < 0 || absIndex >= lines.size()) {
            return null;
        }
        return lines.get(absIndex);
    }

    public synchronized int getCursorX() {
        return cursorX;
    }

    public synchronized int getCursorY() {
        return cursorY;
    }

    public synchronized boolean isCursorVisible() {
        return cursorVisible;
    }

    public synchronized String getTitle() {
        return title;
    }

    private int viewTop() {
        return Math.max(0, lines.size() - rows);
    }

    private void ensureLine(int y) {
        while (lines.size() <= y) {
            lines.add(new Line(cols));
        }
    }

    private Line lineAt(int y) {
        if (y < 0) y = 0;
        ensureLine(y);
        return lines.get(y);
    }

    private void trimHistory() {
        if (altScreen) {
            return;
        }
        if (lines.size() > maxLines) {
            int remove = lines.size() - maxLines;
            int visible = rows;
            if (remove > lines.size() - visible) {
                remove = lines.size() - visible;
            }
            if (remove > 0) {
                lines.subList(0, remove).clear();
                cursorY -= remove;
                savedY -= remove;
                if (cursorY < 0) cursorY = 0;
                if (savedY < 0) savedY = 0;
            }
        }
    }

    private void processChar(char c) {
        switch (state) {
            case ST_GROUND:
                ground(c);
                break;
            case ST_ESC:
                esc(c);
                break;
            case ST_CSI:
                csi(c);
                break;
            case ST_OSC:
                if (c == 0x07) {
                    finishOsc();
                    state = ST_GROUND;
                } else if (c == 0x1b) {
                    state = ST_OSC_ESC;
                } else if (oscBuf.length() < 512) {
                    oscBuf.append(c);
                }
                break;
            case ST_OSC_ESC:
                if (c == '\\') {
                    finishOsc();
                    state = ST_GROUND;
                } else {
                    finishOsc();
                    state = ST_GROUND;
                    processChar(c);
                }
                break;
            case ST_ESC_SKIP:
                state = ST_GROUND;
                break;
            case ST_STR:
                if (c == 0x07) {
                    state = ST_GROUND;
                } else if (c == 0x1b) {
                    state = ST_STR_ESC;
                }
                break;
            case ST_STR_ESC:
                if (c == '\\') {
                    state = ST_GROUND;
                } else {
                    state = ST_STR;
                }
                break;
            default:
                state = ST_GROUND;
                break;
        }
    }

    private void ground(char c) {
        if (c == 0x1b) {
            state = ST_ESC;
            return;
        }
        if (c == '\r') {
            cursorX = 0;
            wrapPending = false;
            return;
        }
        if (c == '\n' || c == 0x0b || c == 0x0c) {
            lineFeed();
            return;
        }
        if (c == '\b') {
            if (wrapPending) {
                wrapPending = false;
            } else if (cursorX > 0) {
                cursorX--;
            }
            return;
        }
        if (c == '\t') {
            int nx = (cursorX / 8 + 1) * 8;
            cursorX = Math.min(cols - 1, nx);
            wrapPending = false;
            return;
        }
        if (c < 0x20 || c == 0x7f) {
            return;
        }
        putChar(c);
    }

    private void putChar(char c) {
        if (c >= 0xD800 && c <= 0xDBFF) {
            c = '?';
        } else if (c >= 0xDC00 && c <= 0xDFFF) {
            return;
        }
        if (wrapPending) {
            cursorX = 0;
            lineFeed();
        }
        ensureLine(cursorY);
        Line line = lines.get(cursorY);
        if (cursorX < 0) cursorX = 0;
        if (cursorX >= cols) cursorX = cols - 1;
        line.ch[cursorX] = c;
        line.fg[cursorX] = curFg;
        line.bg[cursorX] = curBg;
        line.flags[cursorX] = (byte) curFlags;
        lastPrinted = c;
        if (cursorX == cols - 1) {
            wrapPending = true;
        } else {
            cursorX++;
        }
    }

    private void lineFeed() {
        wrapPending = false;
        int vt = viewTop();
        int topAbs = vt + scrollTop;
        int botAbs = vt + scrollBottom;
        ensureLine(cursorY);
        if (cursorY < topAbs) {
            cursorY++;
            if (cursorY > botAbs) cursorY = botAbs;
            return;
        }
        if (cursorY >= botAbs) {
            if (altScreen || !(scrollTop == 0 && scrollBottom == rows - 1)) {
                lines.remove(topAbs);
                lines.add(botAbs, new Line(cols));
                cursorY = botAbs;
            } else {
                lines.add(new Line(cols));
                cursorY = lines.size() - 1;
                trimHistory();
            }
        } else {
            cursorY++;
            ensureLine(cursorY);
            if (cursorY > botAbs) cursorY = botAbs;
        }
    }

    private void reverseIndex() {
        wrapPending = false;
        int vt = viewTop();
        int topAbs = vt + scrollTop;
        int botAbs = vt + scrollBottom;
        if (cursorY <= topAbs) {
            lines.remove(botAbs);
            lines.add(topAbs, new Line(cols));
            cursorY = topAbs;
        } else {
            cursorY--;
        }
    }

    private void esc(char c) {
        state = ST_GROUND;
        switch (c) {
            case '[':
                state = ST_CSI;
                csiBuf.setLength(0);
                break;
            case ']':
                state = ST_OSC;
                oscBuf.setLength(0);
                break;
            case 'P':
            case '^':
            case '_':
            case 'X':
                state = ST_STR;
                break;
            case '7':
                saveCursor();
                break;
            case '8':
                restoreCursor();
                break;
            case 'D':
                lineFeed();
                break;
            case 'E':
                cursorX = 0;
                lineFeed();
                break;
            case 'M':
                reverseIndex();
                break;
            case 'c':
                reset();
                break;
            case '(':
            case ')':
            case '*':
            case '+':
            case '#':
            case '%':
            case ' ':
                state = ST_ESC_SKIP;
                break;
            default:
                break;
        }
    }

    private void csi(char c) {
        if (c >= 0x40 && c <= 0x7e) {
            String p = csiBuf.toString();
            csiBuf.setLength(0);
            state = ST_GROUND;
            handleCsi(p, c);
        } else if (c >= 0x20 && c <= 0x3f) {
            if (csiBuf.length() < 256) {
                csiBuf.append(c);
            }
        } else if (c == 0x1b) {
            csiBuf.setLength(0);
            state = ST_ESC;
        } else if (c == 0x18 || c == 0x1a) {
            csiBuf.setLength(0);
            state = ST_GROUND;
        }
    }

    private void finishOsc() {
        if (oscBuf.length() == 0) {
            return;
        }
        String s = oscBuf.toString();
        oscBuf.setLength(0);
        int semi = s.indexOf(';');
        if (semi <= 0) {
            return;
        }
        String code = s.substring(0, semi);
        if (code.equals("0") || code.equals("2")) {
            String t = s.substring(semi + 1);
            if (t.length() > 200) {
                t = t.substring(0, 200);
            }
            title = t;
        }
    }

    private int[] parseNums(String s, int from) {
        ArrayList<Integer> list = new ArrayList<>();
        int val = -1;
        boolean has = false;
        for (int i = from; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') {
                if (val < 0) val = 0;
                val = val * 10 + (ch - '0');
                if (val > 100000) val = 100000;
                has = true;
            } else if (ch == ';') {
                list.add(has ? val : -1);
                val = -1;
                has = false;
            }
        }
        if (has || !list.isEmpty()) {
            list.add(has ? val : -1);
        }
        int[] arr = new int[list.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = list.get(i);
        }
        return arr;
    }

    private static int param(int[] a, int idx, int def) {
        if (idx < a.length && a[idx] >= 0) {
            return a[idx];
        }
        return def;
    }

    private static int clamp(int v, int lo, int hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }

    private void handleCsi(String p, char fin) {
        char priv = 0;
        int from = 0;
        if (p.length() > 0) {
            char c0 = p.charAt(0);
            if (c0 == '?' || c0 == '>' || c0 == '<' || c0 == '=' || c0 == '!') {
                priv = c0;
                from = 1;
            }
        }
        int[] a = parseNums(p, from);

        if (priv == '?' && (fin == 'h' || fin == 'l')) {
            setDecModes(a, fin == 'h');
            return;
        }
        if (priv == '>' && fin == 'c') {
            reply.append("\u001b[>0;10;1c");
            return;
        }
        if (priv == '!' && fin == 'p') {
            softReset();
            return;
        }
        if (fin == 'm') {
            setSgr(a);
            return;
        }
        if (fin == 'c') {
            reply.append("\u001b[?1;2c");
            return;
        }

        int vt = viewTop();
        int topAbs = vt + scrollTop;
        int botAbs = vt + scrollBottom;

        switch (fin) {
            case 'A': {
                int n = Math.max(1, param(a, 0, 1));
                int limit = (cursorY >= topAbs && cursorY <= botAbs) ? topAbs : vt;
                cursorY = Math.max(limit, cursorY - n);
                wrapPending = false;
                break;
            }
            case 'B': {
                int n = Math.max(1, param(a, 0, 1));
                int limit = (cursorY >= topAbs && cursorY <= botAbs) ? botAbs : vt + rows - 1;
                cursorY = Math.min(limit, cursorY + n);
                ensureLine(cursorY);
                wrapPending = false;
                break;
            }
            case 'C': {
                int n = Math.max(1, param(a, 0, 1));
                cursorX = clamp(cursorX + n, 0, cols - 1);
                wrapPending = false;
                break;
            }
            case 'D': {
                int n = Math.max(1, param(a, 0, 1));
                cursorX = clamp(cursorX - n, 0, cols - 1);
                wrapPending = false;
                break;
            }
            case 'E': {
                int n = Math.max(1, param(a, 0, 1));
                cursorX = 0;
                int limit = (cursorY >= topAbs && cursorY <= botAbs) ? botAbs : vt + rows - 1;
                cursorY = Math.min(limit, cursorY + n);
                ensureLine(cursorY);
                wrapPending = false;
                break;
            }
            case 'F': {
                int n = Math.max(1, param(a, 0, 1));
                cursorX = 0;
                int limit = (cursorY >= topAbs && cursorY <= botAbs) ? topAbs : vt;
                cursorY = Math.max(limit, cursorY - n);
                wrapPending = false;
                break;
            }
            case 'G': {
                int col = param(a, 0, 1) - 1;
                cursorX = clamp(col, 0, cols - 1);
                wrapPending = false;
                break;
            }
            case '`': {
                int col = param(a, 0, 1) - 1;
                cursorX = clamp(col, 0, cols - 1);
                wrapPending = false;
                break;
            }
            case 'H':
            case 'f': {
                int row = param(a, 0, 1) - 1;
                int col = param(a, 1, 1) - 1;
                row = clamp(row, 0, rows - 1);
                col = clamp(col, 0, cols - 1);
                cursorY = vt + row;
                cursorX = col;
                ensureLine(cursorY);
                wrapPending = false;
                break;
            }
            case 'd': {
                int row = param(a, 0, 1) - 1;
                row = clamp(row, 0, rows - 1);
                cursorY = vt + row;
                ensureLine(cursorY);
                wrapPending = false;
                break;
            }
            case 'e': {
                int n = Math.max(1, param(a, 0, 1));
                cursorY = Math.min(vt + rows - 1, cursorY + n);
                ensureLine(cursorY);
                wrapPending = false;
                break;
            }
            case 'a': {
                int n = Math.max(1, param(a, 0, 1));
                cursorX = clamp(cursorX + n, 0, cols - 1);
                wrapPending = false;
                break;
            }
            case 'J':
                eraseDisplay(param(a, 0, 0));
                break;
            case 'K':
                eraseLine(param(a, 0, 0));
                break;
            case 'L': {
                int n = Math.max(1, param(a, 0, 1));
                if (cursorY >= topAbs && cursorY <= botAbs) {
                    for (int i = 0; i < n; i++) {
                        lines.add(cursorY, new Line(cols));
                        lines.remove(botAbs + 1);
                    }
                    cursorX = 0;
                    wrapPending = false;
                }
                break;
            }
            case 'M': {
                int n = Math.max(1, param(a, 0, 1));
                if (cursorY >= topAbs && cursorY <= botAbs) {
                    for (int i = 0; i < n; i++) {
                        lines.remove(cursorY);
                        lines.add(botAbs, new Line(cols));
                    }
                    cursorX = 0;
                    wrapPending = false;
                }
                break;
            }
            case '@': {
                int n = Math.min(Math.max(1, param(a, 0, 1)), cols - 1);
                insertChars(cursorX, n);
                wrapPending = false;
                break;
            }
            case 'P': {
                int n = Math.min(Math.max(1, param(a, 0, 1)), cols - 1);
                deleteChars(cursorX, n);
                wrapPending = false;
                break;
            }
            case 'X': {
                int n = Math.max(1, param(a, 0, 1));
                Line ln = lineAt(cursorY);
                ln.fillBlank(cursorX, Math.min(cols, cursorX + n), curBg);
                break;
            }
            case 'S': {
                int n = Math.max(1, param(a, 0, 1));
                for (int i = 0; i < n; i++) {
                    lines.remove(topAbs);
                    lines.add(botAbs, new Line(cols));
                }
                break;
            }
            case 'T': {
                int n = Math.max(1, param(a, 0, 1));
                for (int i = 0; i < n; i++) {
                    lines.remove(botAbs);
                    lines.add(topAbs, new Line(cols));
                }
                break;
            }
            case 'r': {
                int top = param(a, 0, 1) - 1;
                int bottom = param(a, 1, rows) - 1;
                top = clamp(top, 0, rows - 1);
                bottom = clamp(bottom, 0, rows - 1);
                if (top < bottom) {
                    scrollTop = top;
                    scrollBottom = bottom;
                    cursorX = 0;
                    cursorY = vt + scrollTop;
                    wrapPending = false;
                }
                break;
            }
            case 's':
                if (priv == 0) {
                    saveCursor();
                }
                break;
            case 'u':
                if (priv == 0) {
                    restoreCursor();
                }
                break;
            case 'n': {
                int mode = param(a, 0, 0);
                if (mode == 5) {
                    reply.append("\u001b[0n");
                } else if (mode == 6) {
                    int row = cursorY - vt + 1;
                    int col = cursorX + 1;
                    if (priv == '?') {
                        reply.append("\u001b[?").append(row).append(';').append(col).append('R');
                    } else {
                        reply.append("\u001b[").append(row).append(';').append(col).append('R');
                    }
                }
                break;
            }
            case 'b': {
                int n = Math.min(10000, Math.max(1, param(a, 0, 1)));
                for (int i = 0; i < n; i++) {
                    putChar(lastPrinted);
                }
                break;
            }
            case 'I': {
                int n = Math.max(1, param(a, 0, 1));
                for (int i = 0; i < n; i++) {
                    cursorX = Math.min(cols - 1, (cursorX / 8 + 1) * 8);
                }
                wrapPending = false;
                break;
            }
            case 'Z': {
                int n = Math.max(1, param(a, 0, 1));
                for (int i = 0; i < n; i++) {
                    if (cursorX == 0) break;
                    cursorX = ((cursorX - 1) / 8) * 8;
                }
                wrapPending = false;
                break;
            }
            default:
                break;
        }
    }

    private void setDecModes(int[] a, boolean on) {
        for (int v : a) {
            if (v < 0) continue;
            if (v == 25) {
                cursorVisible = on;
            } else if (v == 1049 || v == 1047 || v == 47) {
                if (on) {
                    enterAlt();
                } else {
                    leaveAlt();
                }
            } else if (v == 1048) {
                if (on) saveCursor();
                else restoreCursor();
            }
        }
    }

    private void enterAlt() {
        if (altScreen) {
            return;
        }
        mainLines = lines;
        mainCursorX = cursorX;
        mainCursorY = cursorY;
        mainWrap = wrapPending;
        altScreen = true;
        lines = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            lines.add(new Line(cols));
        }
        cursorX = 0;
        cursorY = 0;
        wrapPending = false;
        scrollTop = 0;
        scrollBottom = rows - 1;
        curFg = DEFAULT_FG;
        curBg = DEFAULT_BG;
        curFlags = 0;
    }

    private void leaveAlt() {
        if (!altScreen) {
            return;
        }
        altScreen = false;
        lines = mainLines;
        mainLines = null;
        cursorX = clamp(mainCursorX, 0, cols - 1);
        int vt = viewTop();
        cursorY = clamp(mainCursorY, vt, Math.max(vt, lines.size() - 1));
        wrapPending = mainWrap;
        scrollTop = 0;
        scrollBottom = rows - 1;
    }

    private void softReset() {
        curFg = DEFAULT_FG;
        curBg = DEFAULT_BG;
        curFlags = 0;
        scrollTop = 0;
        scrollBottom = rows - 1;
        wrapPending = false;
        cursorVisible = true;
        savedValid = false;
    }

    private void setSgr(int[] a) {
        if (a.length == 0) {
            curFg = DEFAULT_FG;
            curBg = DEFAULT_BG;
            curFlags = 0;
            return;
        }
        for (int i = 0; i < a.length; i++) {
            int v = a[i];
            if (v < 0) v = 0;
            if (v == 0) {
                curFg = DEFAULT_FG;
                curBg = DEFAULT_BG;
                curFlags = 0;
            } else if (v == 1) {
                curFlags |= FLAG_BOLD;
            } else if (v == 2) {
                curFlags |= FLAG_DIM;
            } else if (v == 4) {
                curFlags |= FLAG_UNDERLINE;
            } else if (v == 7) {
                curFlags |= FLAG_REVERSE;
            } else if (v == 22) {
                curFlags &= ~(FLAG_BOLD | FLAG_DIM);
            } else if (v == 24) {
                curFlags &= ~FLAG_UNDERLINE;
            } else if (v == 27) {
                curFlags &= ~FLAG_REVERSE;
            } else if (v >= 30 && v <= 37) {
                curFg = v - 30;
            } else if (v == 39) {
                curFg = DEFAULT_FG;
            } else if (v >= 40 && v <= 47) {
                curBg = v - 40;
            } else if (v == 49) {
                curBg = DEFAULT_BG;
            } else if (v >= 90 && v <= 97) {
                curFg = v - 90 + 8;
            } else if (v >= 100 && v <= 107) {
                curBg = v - 100 + 8;
            } else if (v == 38 || v == 48) {
                int color = 0;
                boolean ok = false;
                if (i + 1 < a.length) {
                    int mode = a[i + 1];
                    if (mode == 5 && i + 2 < a.length) {
                        int c = a[i + 2];
                        if (c < 0) c = 0;
                        color = clamp(c, 0, 255);
                        i += 2;
                        ok = true;
                    } else if (mode == 2 && i + 4 < a.length) {
                        int r = clamp(a[i + 2] < 0 ? 0 : a[i + 2], 0, 255);
                        int g = clamp(a[i + 3] < 0 ? 0 : a[i + 3], 0, 255);
                        int b = clamp(a[i + 4] < 0 ? 0 : a[i + 4], 0, 255);
                        color = 0x01000000 | (r << 16) | (g << 8) | b;
                        i += 4;
                        ok = true;
                    }
                }
                if (ok) {
                    if (v == 38) curFg = color;
                    else curBg = color;
                }
            }
        }
    }

    private void eraseDisplay(int mode) {
        int vt = viewTop();
        int cr = clamp(cursorY - vt, 0, rows - 1);
        if (mode == 3) {
            if (!altScreen && vt > 0) {
                lines.subList(0, vt).clear();
                cursorY -= vt;
                savedY -= vt;
                if (cursorY < 0) cursorY = 0;
                if (savedY < 0) savedY = 0;
            }
            return;
        }
        if (mode == 2) {
            for (int r = 0; r < rows; r++) {
                lineAt(vt + r).fillBlank(0, cols, curBg);
            }
            return;
        }
        if (mode == 0) {
            lineAt(cursorY).fillBlank(cursorX, cols, curBg);
            for (int r = cr + 1; r < rows; r++) {
                lineAt(vt + r).fillBlank(0, cols, curBg);
            }
        } else if (mode == 1) {
            for (int r = 0; r < cr; r++) {
                lineAt(vt + r).fillBlank(0, cols, curBg);
            }
            lineAt(cursorY).fillBlank(0, cursorX + 1, curBg);
        }
    }

    private void eraseLine(int mode) {
        Line ln = lineAt(cursorY);
        if (mode == 0) {
            ln.fillBlank(cursorX, cols, curBg);
        } else if (mode == 1) {
            ln.fillBlank(0, cursorX + 1, curBg);
        } else if (mode == 2) {
            ln.fillBlank(0, cols, curBg);
        }
    }

    private void insertChars(int x, int n) {
        Line ln = lineAt(cursorY);
        if (n <= 0 || x >= cols) return;
        int move = cols - x - n;
        if (move > 0) {
            System.arraycopy(ln.ch, x, ln.ch, x + n, move);
            System.arraycopy(ln.fg, x, ln.fg, x + n, move);
            System.arraycopy(ln.bg, x, ln.bg, x + n, move);
            System.arraycopy(ln.flags, x, ln.flags, x + n, move);
        }
        ln.fillBlank(x, x + n, curBg);
    }

    private void deleteChars(int x, int n) {
        Line ln = lineAt(cursorY);
        if (n <= 0 || x >= cols) return;
        if (x + n > cols) n = cols - x;
        int move = cols - x - n;
        if (move > 0) {
            System.arraycopy(ln.ch, x + n, ln.ch, x, move);
            System.arraycopy(ln.fg, x + n, ln.fg, x, move);
            System.arraycopy(ln.bg, x + n, ln.bg, x, move);
            System.arraycopy(ln.flags, x + n, ln.flags, x, move);
        }
        ln.fillBlank(cols - n, cols, curBg);
    }

    private void saveCursor() {
        savedX = cursorX;
        savedY = cursorY;
        savedFg = curFg;
        savedBg = curBg;
        savedFlags = curFlags;
        savedValid = true;
    }

    private void restoreCursor() {
        if (!savedValid) {
            return;
        }
        cursorX = clamp(savedX, 0, cols - 1);
        int vt = viewTop();
        cursorY = clamp(savedY, vt, Math.max(vt, lines.size() - 1));
        curFg = savedFg;
        curBg = savedBg;
        curFlags = savedFlags;
        wrapPending = false;
    }

    private static boolean isLineBlank(Line ln) {
        for (int i = 0; i < ln.ch.length; i++) {
            if (ln.ch[i] != ' ' || ln.bg[i] != DEFAULT_BG || ln.flags[i] != 0) {
                return false;
            }
        }
        return true;
    }

    public synchronized void resize(int newCols, int newRows) {
        newCols = Math.max(4, newCols);
        newRows = Math.max(2, newRows);
        if (newCols == cols && newRows == rows) {
            return;
        }

        cols = newCols;
        if (altScreen) {
            rows = newRows;
            ArrayList<Line> nl = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                Line src = r < lines.size() ? lines.get(r) : null;
                Line ln = new Line(cols);
                if (src != null) {
                    int cp = Math.min(cols, src.ch.length);
                    System.arraycopy(src.ch, 0, ln.ch, 0, cp);
                    System.arraycopy(src.fg, 0, ln.fg, 0, cp);
                    System.arraycopy(src.bg, 0, ln.bg, 0, cp);
                    System.arraycopy(src.flags, 0, ln.flags, 0, cp);
                }
                nl.add(ln);
            }
            lines = nl;
            cursorX = clamp(cursorX, 0, cols - 1);
            cursorY = clamp(cursorY, 0, rows - 1);
            scrollTop = 0;
            scrollBottom = rows - 1;
            wrapPending = false;
            if (mainLines != null) {
                for (int i = 0; i < mainLines.size(); i++) {
                    mainLines.set(i, mainLines.get(i).resized(cols));
                }
                while (mainLines.size() < rows) {
                    mainLines.add(new Line(cols));
                }
                mainCursorX = clamp(mainCursorX, 0, cols - 1);
                int mvt = Math.max(0, mainLines.size() - rows);
                mainCursorY = clamp(mainCursorY, mvt, mainLines.size() - 1);
            }
            return;
        }

        for (int i = 0; i < lines.size(); i++) {
            lines.set(i, lines.get(i).resized(cols));
        }
        rows = newRows;
        while (lines.size() > rows && lines.size() - 1 > cursorY && isLineBlank(lines.get(lines.size() - 1))) {
            lines.remove(lines.size() - 1);
        }
        while (lines.size() < rows) {
            lines.add(new Line(cols));
        }
        int newVt = viewTop();
        int newBottom = newVt + rows - 1;
        cursorY = clamp(cursorY, newVt, newBottom);
        cursorX = clamp(cursorX, 0, cols - 1);
        scrollTop = 0;
        scrollBottom = rows - 1;
        wrapPending = false;
        trimHistory();
    }
}