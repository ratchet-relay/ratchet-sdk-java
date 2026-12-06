package com.ratchetrelay.build.checkstyle;

import com.puppycrawl.tools.checkstyle.api.AbstractCheck;
import com.puppycrawl.tools.checkstyle.api.DetailAST;
import com.puppycrawl.tools.checkstyle.api.TokenTypes;

/**
 * A control structure statement ({@code if}, {@code switch}, {@code for}, {@code while}, {@code
 * do}, {@code try}, {@code synchronized}) has a blank line before and after it, except at the start
 * or end of its block. An {@code if}/{@code else} chain, {@code try}/{@code catch}/{@code finally}
 * and {@code do}/{@code while} are one structure each. The comments just above a structure belong
 * to it: the blank line goes above them. A {@code switch} used as an expression is not a statement
 * and is not checked.
 */
public final class BlankLinesAroundControlCheck extends AbstractCheck {

    private static final int[] TOKENS = {
        TokenTypes.LITERAL_IF,
        TokenTypes.LITERAL_SWITCH,
        TokenTypes.LITERAL_FOR,
        TokenTypes.LITERAL_WHILE,
        TokenTypes.LITERAL_DO,
        TokenTypes.LITERAL_TRY,
        TokenTypes.LITERAL_SYNCHRONIZED,
    };

    private Comments comments;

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
    }

    @Override
    public void visitToken(DetailAST ast) {
        if (ast.getType() == TokenTypes.LITERAL_IF
                && ast.getParent().getType() == TokenTypes.LITERAL_ELSE) {
            return;
        }

        DetailAST statement =
                ast.getParent().getType() == TokenTypes.LABELED_STAT ? ast.getParent() : ast;

        if (statement.getParent() == null || statement.getParent().getType() != TokenTypes.SLIST) {
            return;
        }

        String[] lines = getLines();
        int first = firstLine(statement);
        int above = first - 1;

        while (above >= 1 && comments.isCommentOnly(above)) {
            above--;
        }

        if (previousStatement(statement) != null && above >= 1 && !Comments.isBlank(lines, above)) {
            log(first, "blank.before", ast.getText());
        }

        int last = lastLine(statement);
        DetailAST next = nextStatement(statement);

        if (next != null
                && next.getType() != TokenTypes.RCURLY
                && !Comments.isBlank(lines, last + 1)) {
            log(last, "blank.after", ast.getText());
        }
    }

    /** The statement before, skipping comments; {@code null} at the start of the block. */
    private static DetailAST previousStatement(DetailAST statement) {
        DetailAST p = statement.getPreviousSibling();

        while (p != null && Comments.isComment(p)) {
            p = p.getPreviousSibling();
        }

        return p;
    }

    /** The statement after, skipping comments; {@code null} or the closing brace at the end. */
    private static DetailAST nextStatement(DetailAST statement) {
        DetailAST n = statement.getNextSibling();

        while (n != null && Comments.isComment(n)) {
            n = n.getNextSibling();
        }

        return n;
    }

    /** The first line of the statement's code, comments not counted. */
    private static int firstLine(DetailAST n) {
        int line = n.getLineNo();

        for (DetailAST c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!Comments.isComment(c)) {
                line = Math.min(line, firstLine(c));
            }
        }

        return line;
    }

    /** The last line of the statement's code, comments not counted. */
    private static int lastLine(DetailAST n) {
        int line = n.getLineNo();

        for (DetailAST c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!Comments.isComment(c)) {
                line = Math.max(line, lastLine(c));
            }
        }

        return line;
    }
}
