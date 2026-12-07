/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.util.ArrayList;
import java.util.List;

import com.neosyn.cg.internal.compiler.IrFinding;
import com.neosyn.cg.internal.compiler.PushWriteOnceFix;

/**
 * One warning of the checks {@code IrPassChain} runs on the scheduled actor (T58, T160, T227),
 * returned in {@code neosyn/generateIR}'s result as {@code irWarnings}. These checks need the
 * schedule, so the editor's validator never sees them; the extension shows them as diagnostics of
 * the saved file (TRAPS T227) and offers {@link #fixTitle}/{@link #edits} as a quick fix.
 * Positions: {@code line} is 1-based; the edits are 0-based LSP positions.
 */
public class IrWarning {

    public static class TextEdit {
        public int startLine, startChar, endLine, endChar;
        public String newText;
    }

    private String uri;
    private int line;
    private String code;
    private String message;
    private String fixTitle;
    private List<TextEdit> edits = new ArrayList<>();

    static IrWarning of(String uri, IrFinding f) {
        IrWarning w = new IrWarning();
        w.uri = uri;
        w.line = f.line;
        w.code = f.code;
        w.message = f.message();
        if (f.fix != null) {
            w.fixTitle = f.fix.title;
            for (PushWriteOnceFix.Edit e : f.fix.edits) {
                TextEdit t = new TextEdit();
                t.startLine = e.startLine;
                t.startChar = e.startChar;
                t.endLine = e.endLine;
                t.endChar = e.endChar;
                t.newText = e.text;
                w.edits.add(t);
            }
        }
        return w;
    }

    String key() {
        return uri + ":" + line + ":" + message;
    }

    public String getUri() {
        return uri;
    }

    public int getLine() {
        return line;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public String getFixTitle() {
        return fixTitle;
    }

    public List<TextEdit> getEdits() {
        return edits;
    }
}
