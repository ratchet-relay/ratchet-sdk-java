package com.ratchetrelay.build.checkstyle;

import com.puppycrawl.tools.checkstyle.api.DetailAST;
import com.puppycrawl.tools.checkstyle.api.TokenTypes;
import java.util.BitSet;

/** The comments of one file, found from the comment nodes of its tree. */
final class Comments {

    /** Lines, numbered from 1, that hold only comment text (and white space). */
    private final BitSet commentOnly = new BitSet();

    private Comments() {}

    /**
     * Finds every comment of a file.
     *
     * @param root the first top-level node of the tree, with comment nodes
     * @param lines the lines of the file
     */
    static Comments of(DetailAST root, String[] lines) {
        Comments comments = new Comments();

        for (DetailAST n = root; n != null; n = n.getNextSibling()) {
            comments.visit(n, lines);
        }

        return comments;
    }

    /** True when the line (from 1) holds only comment text. */
    boolean isCommentOnly(int line) {
        return commentOnly.get(line);
    }

    /** True for a comment node. */
    static boolean isComment(DetailAST n) {
        int type = n.getType();
        return type == TokenTypes.SINGLE_LINE_COMMENT
                || type == TokenTypes.BLOCK_COMMENT_BEGIN
                || type == TokenTypes.BLOCK_COMMENT_END
                || type == TokenTypes.COMMENT_CONTENT;
    }

    /** The last line of a comment node: its own line, or the line of the end of a block comment. */
    static int endLine(DetailAST comment) {
        if (comment.getType() == TokenTypes.BLOCK_COMMENT_BEGIN) {
            DetailAST end = comment.findFirstToken(TokenTypes.BLOCK_COMMENT_END);
            return end == null ? comment.getLineNo() : end.getLineNo();
        }

        return comment.getLineNo();
    }

    /** True when only white space comes before the column on the line (from 1). */
    static boolean startsLine(String[] lines, int line, int column) {
        return lines[line - 1].substring(0, Math.min(column, lines[line - 1].length())).isBlank();
    }

    /** True when the line (from 1) is blank. Lines past the end count as not blank. */
    static boolean isBlank(String[] lines, int line) {
        return line >= 1 && line <= lines.length && lines[line - 1].isBlank();
    }

    private void visit(DetailAST n, String[] lines) {
        if (n.getType() == TokenTypes.SINGLE_LINE_COMMENT) {
            if (startsLine(lines, n.getLineNo(), n.getColumnNo())) {
                commentOnly.set(n.getLineNo());
            }
        } else if (n.getType() == TokenTypes.BLOCK_COMMENT_BEGIN) {
            markBlock(n, lines);
        }

        for (DetailAST c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            visit(c, lines);
        }
    }

    /**
     * The text after the {@code *}{@code /} that ends a block comment. The column of the end node
     * can sit a character before it, so the close is searched for from there.
     */
    private static String afterEnd(String line, DetailAST end) {
        int close = line.indexOf("*/", Math.max(0, end.getColumnNo() - 1));
        return close < 0 ? "" : line.substring(close + 2);
    }

    private void markBlock(DetailAST begin, String[] lines) {
        DetailAST end = begin.findFirstToken(TokenTypes.BLOCK_COMMENT_END);
        int first = begin.getLineNo();
        int last = end == null ? first : end.getLineNo();
        boolean codeBefore = !startsLine(lines, first, begin.getColumnNo());
        boolean codeAfter = end != null && !afterEnd(lines[last - 1], end).isBlank();

        for (int line = first; line <= last; line++) {
            if ((line == first && codeBefore) || (line == last && codeAfter)) {
                continue;
            }

            commentOnly.set(line);
        }
    }
}
