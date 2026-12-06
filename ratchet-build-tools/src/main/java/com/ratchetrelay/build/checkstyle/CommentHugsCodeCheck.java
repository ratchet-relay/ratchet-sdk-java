package com.ratchetrelay.build.checkstyle;

import com.puppycrawl.tools.checkstyle.api.AbstractCheck;
import com.puppycrawl.tools.checkstyle.api.DetailAST;
import com.puppycrawl.tools.checkstyle.api.TokenTypes;

/**
 * A comment hugs the code it describes: no blank line follows a comment that stands on its own
 * lines. A comment after code on the same line describes that code and is not checked. In a run of
 * {@code //} lines only the last one counts. Before the {@code package} line, a comment that is not
 * Javadoc (a license header) may be followed by a blank line.
 */
public final class CommentHugsCodeCheck extends AbstractCheck {

    private static final int[] TOKENS = {
        TokenTypes.SINGLE_LINE_COMMENT, TokenTypes.BLOCK_COMMENT_BEGIN,
    };

    private Comments comments;

    /** The first line of code in the file. */
    private int firstCodeLine;

    @Override
    public int[] getDefaultTokens() {
        return TOKENS.clone();
    }

    @Override
    public int[] getAcceptableTokens() {
        return TOKENS.clone();
    }

    @Override
    public int[] getRequiredTokens() {
        return TOKENS.clone();
    }

    @Override
    public boolean isCommentNodesRequired() {
        return true;
    }

    @Override
    public void beginTree(DetailAST root) {
        comments = Comments.of(root, getLines());
        firstCodeLine = Integer.MAX_VALUE;

        for (DetailAST n = root; n != null; n = n.getNextSibling()) {
            if (!Comments.isComment(n)) {
                firstCodeLine = firstCodeLine(n);
                break;
            }
        }
    }

    @Override
    public void visitToken(DetailAST ast) {
        String[] lines = getLines();
        int first = ast.getLineNo();

        if (!Comments.startsLine(lines, first, ast.getColumnNo())) {
            return;
        }

        int last = Comments.endLine(ast);

        if (ast.getType() == TokenTypes.SINGLE_LINE_COMMENT && comments.isCommentOnly(last + 1)) {
            return;
        }

        if (!Comments.isBlank(lines, last + 1)) {
            return;
        }

        if (last < firstCodeLine && !isJavadoc(lines, ast)) {
            return;
        }

        log(last, "comment.hugs");
    }

    private static boolean isJavadoc(String[] lines, DetailAST comment) {
        if (comment.getType() != TokenTypes.BLOCK_COMMENT_BEGIN) {
            return false;
        }

        String text = lines[comment.getLineNo() - 1].substring(comment.getColumnNo());
        return text.startsWith("/**") && !text.startsWith("/**/");
    }

    /** The first line of a node's code, comments not counted. */
    private static int firstCodeLine(DetailAST n) {
        int line = n.getLineNo();

        for (DetailAST c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!Comments.isComment(c)) {
                line = Math.min(line, firstCodeLine(c));
            }
        }

        return line;
    }
}
